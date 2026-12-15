package com.aissistant.app;

import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Thin JNI facade over Rust {@code platform.reference_reader}; keeps only HTTPS
 * socket I/O, DNS resolution, and cancellation on the JVM side.
 */
final class ReferenceReader {
    static final String HOSTS = "developer.android.com, source.android.com, docs.oracle.com, docs.python.org, "
            + "developer.mozilla.org, github.com, api.github.com, raw.githubusercontent.com, curl.se, "
            + "stackoverflow.com, gitlab.com, npmjs.com, pypi.org, maven.apache.org, repo1.maven.org, debian.org, f-droid.org, "
            + "mcp.exa.ai, search.parallel.ai, "
            + "api.stackexchange.com, registry.npmjs.org, en.wikipedia.org";
    private static final String MCP_ACCEPT = "application/json, text/event-stream";
    private static final int MAX_QUERY_CHARS = 300;
    private static final int MAX_RESULTS = 6;
    private static volatile HttpURLConnection active;

    static void cancel() {
        HttpURLConnection connection = active;
        if (connection != null) connection.disconnect();
    }

    static void validate(URL url) {
        String err = NativeCore.callString(
                "platform.reference_reader",
                "validateUrlParts",
                url.getProtocol(),
                url.getHost(),
                url.getUserInfo() != null,
                url.getPort());
        if (err != null && !err.isEmpty()) {
            throw new IllegalArgumentException(err);
        }
    }

    static String search(String query) throws Exception {
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("Empty search query");
        String q = query.trim();
        if (q.length() > MAX_QUERY_CHARS) q = q.substring(0, MAX_QUERY_CHARS);
        JSONArray results = new JSONArray();
        JSONArray sources = new JSONArray();
        StringBuilder problems = new StringBuilder();

        boolean webAnswered = collect(sources, problems, "exa", searchExa(q), results)
                || collect(sources, problems, "parallel", searchParallel(q), results);
        if (!webAnswered) {
            collect(sources, problems, "stackexchange", searchStackExchange(q), results);
            collect(sources, problems, "npm", searchNpm(q), results);
            collect(sources, problems, "wikipedia", searchWikipedia(q), results);
        }

        return NativeCore.callString(
                "platform.reference_reader",
                "buildSearchResponse",
                q,
                results.toString(),
                sources.toString(),
                problems.toString());
    }

    private static boolean collect(JSONArray sources, StringBuilder problems, String name,
                                   JSONArray found, JSONArray into) {
        if (found == null) {
            if (problems.length() > 0) problems.append(", ");
            problems.append(name);
            return false;
        }
        sources.put(name + ":" + found.length());
        for (int i = 0; i < found.length() && into.length() < MAX_RESULTS * 3; i++) {
            into.put(found.optJSONObject(i));
        }
        return found.length() > 0;
    }

    private static String mcpCall(String endpoint, String tool, JSONObject arguments) throws Exception {
        String payload = NativeCore.callString(
                "platform.reference_reader", "buildMcpPayload", tool, arguments.toString());
        JSONObject envelope = new JSONObject(request(endpoint, "POST", payload, MCP_ACCEPT));
        int status = envelope.optInt("http_status", 0);
        String body = envelope.optString("content", "");
        if (status >= 400) throw new java.io.IOException("HTTP " + status);
        JSONObject parsed = new JSONObject(NativeCore.callString(
                "platform.reference_reader", "parseMcpText", body));
        if (!parsed.optBoolean("ok", false)) {
            throw new java.io.IOException(parsed.optString("error", "MCP tool call failed"));
        }
        return parsed.optString("text", "");
    }

    private static JSONArray parseOrNull(String raw) throws Exception {
        return (raw == null || raw.isEmpty()) ? null : new JSONArray(raw);
    }

    private static JSONArray searchExa(String q) {
        try {
            JSONObject arguments = new JSONObject().put("query", q).put("numResults", MAX_RESULTS);
            String text = mcpCall("https://mcp.exa.ai/mcp", "web_search_exa", arguments);
            return new JSONArray(NativeCore.callString(
                    "platform.reference_reader", "parseExaBlocks", text, MAX_RESULTS));
        } catch (Exception error) {
            return null;
        }
    }

    private static JSONArray searchParallel(String q) {
        try {
            JSONObject arguments = new JSONObject().put("objective", q)
                    .put("search_queries", new JSONArray().put(q)).put("session_id", sessionId());
            String text = mcpCall("https://search.parallel.ai/mcp", "web_search", arguments);
            return parseOrNull(NativeCore.callString(
                    "platform.reference_reader", "parseParallelResults", text, MAX_RESULTS));
        } catch (Exception error) {
            return null;
        }
    }

    private static JSONArray searchStackExchange(String q) {
        try {
            String url = "https://api.stackexchange.com/2.3/search/advanced?order=desc&sort=relevance"
                    + "&pagesize=" + MAX_RESULTS + "&site=stackoverflow&q=" + enc(q);
            return parseOrNull(NativeCore.callString(
                    "platform.reference_reader", "parseStackExchangeResults", read(url), MAX_RESULTS));
        } catch (Exception error) {
            return null;
        }
    }

    private static JSONArray searchNpm(String q) {
        try {
            String body = read("https://registry.npmjs.org/-/v1/search?size=" + MAX_RESULTS + "&text=" + enc(q));
            return parseOrNull(NativeCore.callString(
                    "platform.reference_reader", "parseNpmResults", body, MAX_RESULTS));
        } catch (Exception error) {
            return null;
        }
    }

    private static JSONArray searchWikipedia(String q) {
        try {
            String body = read("https://en.wikipedia.org/w/api.php?action=query&list=search&format=json"
                    + "&srlimit=" + MAX_RESULTS + "&srsearch=" + enc(q));
            return parseOrNull(NativeCore.callString(
                    "platform.reference_reader", "parseWikipediaResults", body, MAX_RESULTS));
        } catch (Exception error) {
            return null;
        }
    }

    private static String sessionId() {
        StringBuilder id = new StringBuilder();
        for (int i = 0; i < 16; i++) id.append("0123456789abcdef".charAt((int) (Math.random() * 16)));
        return id.toString();
    }

    private static String enc(String value) {
        try { return URLEncoder.encode(value, "UTF-8"); } catch (Exception e) { return value; }
    }

    static String read(String address) throws Exception {
        return request(address, "GET", null, "text/plain, text/html, application/json");
    }

    private static String request(String address, String method, String body, String accept) throws Exception {
        if (address == null || address.length() > 4096) throw new IllegalArgumentException("Invalid reference URL");
        URL url = new URL(address);
        long deadline = System.currentTimeMillis() + 30000L;
        for (int redirects = 0; redirects <= 5; redirects++) {
            validate(url);
            for (InetAddress ip : InetAddress.getAllByName(url.getHost())) {
                byte[] bytes = ip.getAddress();
                JSONArray bArr = new JSONArray();
                for (byte b : bytes) bArr.put(b & 0xFF);
                if (!NativeCore.callBoolean("platform.reference_reader", "isPublicIpBytes", bArr.toString())) {
                    throw new java.io.IOException("Reference host resolved to a non-public address");
                }
            }
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            active = connection;
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(5000);
                connection.setRequestMethod(method);
                connection.setRequestProperty("Accept", accept);
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("Cookie", "");
                connection.setRequestProperty("Authorization", "");
                connection.setRequestProperty("User-Agent", "AI-ssistant-reference/1.0");
                if (body != null) {
                    connection.setDoOutput(true);
                    connection.setRequestProperty("Content-Type", "application/json");
                    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                    connection.setFixedLengthStreamingMode(payload.length);
                    OutputStream out = connection.getOutputStream();
                    try { out.write(payload); } finally { out.close(); }
                }
                int status = connection.getResponseCode();
                if (System.currentTimeMillis() > deadline) throw new java.io.IOException("Reference request timed out");
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new java.io.IOException("Redirect missing Location");
                    url = new URL(url, location);
                    continue;
                }
                String type = connection.getContentType();
                if (type == null) type = "unknown";
                if (!NativeCore.callBoolean("platform.reference_reader", "isSupportedMediaType", type)) {
                    throw new java.io.IOException("Unsupported reference content type: " + type);
                }
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                boolean truncated = false;
                if (input != null) try {
                    byte[] buffer = new byte[4096];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        if (System.currentTimeMillis() > deadline) throw new java.io.IOException("Reference request timed out");
                        int room = 256 * 1024 - bytes.size();
                        if (count > room) { bytes.write(buffer, 0, room); truncated = true; break; }
                        bytes.write(buffer, 0, count);
                    }
                } finally { input.close(); }
                JSONObject spec = new JSONObject()
                        .put("requested_url", address)
                        .put("final_url", url.toExternalForm())
                        .put("http_status", status)
                        .put("content_type", type)
                        .put("truncated", truncated)
                        .put("raw_text", new String(bytes.toByteArray(), StandardCharsets.UTF_8));
                return NativeCore.callString(
                        "platform.reference_reader", "buildReadEnvelope", spec.toString(), System.currentTimeMillis());
            } finally {
                if (active == connection) active = null;
                connection.disconnect();
            }
        }
        throw new java.io.IOException("Too many reference redirects");
    }
}

package com.aissistant.app.local;

import com.aissistant.app.data.ModelRepository;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;

/**
 * Loopback OpenAI-compatible HTTP gateway ({@code 127.0.0.1:4891}) allowing external apps and
 * Termux scripts on the device to use both configured Cloud models and On-Device GGUF models.
 */
public final class LocalOpenAiGateway {

    public static final int DEFAULT_PORT = 4891;
    public static final String DEFAULT_API_KEY = "local123456";
    private static final int MAX_HEADER_BYTES = 64 * 1024;
    private static final int MAX_BODY_BYTES = 16 * 1024 * 1024;
    private static final int MAX_CONCURRENT_REQUESTS = 16;

    /** Number of leading characters kept visible when masking an API key preview. */
    public static int secretPrefixLength(int totalLength) {
        if (totalLength >= 10) return 3;
        if (totalLength >= 6) return 2;
        return 0;
    }

    /** Number of trailing characters kept visible when masking an API key preview. */
    public static int secretSuffixLength(int totalLength) {
        if (totalLength >= 10) return 4;
        if (totalLength >= 6) return 2;
        return 0;
    }

    /** Formats a secret with visible prefix and suffix and up to 6 bullet characters in between. */
    public static String maskSecretPreview(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        int len = raw.length();
        int pre = secretPrefixLength(len);
        int suf = secretSuffixLength(len);
        int mid = Math.max(0, len - pre - suf);
        int dots = (pre == 0 && suf == 0) ? len : Math.min(Math.max(mid, 3), 6);
        StringBuilder sb = new StringBuilder(pre + dots + suf);
        if (pre > 0) sb.append(raw, 0, pre);
        for (int i = 0; i < dots; i++) sb.append('\u2022');
        if (suf > 0) sb.append(raw, len - suf, len);
        return sb.toString();
    }

    public static class LocalLease implements Closeable {
        public final String baseUrl;
        public final String apiKey;
        public final String modelName;

        public LocalLease(String baseUrl, String apiKey, String modelName) {
            this.baseUrl = baseUrl == null ? "" : baseUrl;
            this.apiKey = apiKey == null ? "" : apiKey;
            this.modelName = modelName == null ? "local" : modelName;
        }

        @Override
        public void close() {
        }
    }

    public interface Backend {
        JSONArray listModels();
        JSONObject activeModel();
        JSONObject providerFor(JSONObject model);
        LocalLease acquireLocalEndpoint(JSONObject model) throws IOException;
    }

    private static final LocalOpenAiGateway INSTANCE = new LocalOpenAiGateway();
    public static LocalOpenAiGateway get() { return INSTANCE; }

    private final Object lifecycleLock = new Object();
    private volatile boolean running;
    private volatile ServerSocket serverSocket;
    private volatile int listeningPort;
    private volatile String configuredKey = DEFAULT_API_KEY;
    private volatile Backend backend;
    private ExecutorService workers;
    private Thread acceptThread;
    private final Semaphore requestPermits = new Semaphore(MAX_CONCURRENT_REQUESTS);

    public LocalOpenAiGateway() { }

    public boolean isRunning() {
        ServerSocket ss = serverSocket;
        return running && ss != null && !ss.isClosed();
    }

    public int listeningPort() {
        return isRunning() ? listeningPort : -1;
    }

    public void updateBackend(Backend backend) {
        if (backend != null) this.backend = backend;
    }

    public void start(int port, String apiKey, Backend backend) throws IOException {
        if (backend == null) throw new IllegalArgumentException("backend is required");
        String normKey = (apiKey == null || apiKey.trim().isEmpty()) ? DEFAULT_API_KEY : apiKey.trim();
        synchronized (lifecycleLock) {
            if (isRunning() && listeningPort == port) {
                this.configuredKey = normKey;
                this.backend = backend;
                return;
            }
            stopLocked();

            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 32);

            this.serverSocket = ss;
            this.listeningPort = ss.getLocalPort();
            this.configuredKey = normKey;
            this.backend = backend;
            this.running = true;
            this.workers = Executors.newCachedThreadPool(new ThreadFactory() {
                private int count;
                @Override public synchronized Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "openai-gw-" + (++count));
                    t.setDaemon(true);
                    return t;
                }
            });
            Thread accepter = new Thread(new Runnable() {
                @Override public void run() { acceptLoop(ss); }
            }, "openai-gw-accept");
            accepter.setDaemon(true);
            this.acceptThread = accepter;
            accepter.start();
        }
    }

    public void stop() {
        synchronized (lifecycleLock) {
            stopLocked();
        }
    }

    private void stopLocked() {
        running = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        listeningPort = -1;
        if (ss != null) {
            try { ss.close(); } catch (Throwable ignored) { }
        }
        if (workers != null) {
            workers.shutdownNow();
            workers = null;
        }
        acceptThread = null;
    }

    private void acceptLoop(final ServerSocket ss) {
        while (running && !ss.isClosed()) {
            try {
                final Socket sock = ss.accept();
                if (!requestPermits.tryAcquire()) {
                    try {
                        writeJsonError(new BufferedOutputStream(sock.getOutputStream()), 503,
                                "Gateway busy, too many concurrent requests", "server_error", "overloaded");
                    } catch (Throwable ignored) { }
                    closeQuietly(sock);
                    continue;
                }
                ExecutorService pool = workers;
                if (pool == null || pool.isShutdown()) {
                    requestPermits.release();
                    closeQuietly(sock);
                    break;
                }
                pool.execute(new Runnable() {
                    @Override public void run() {
                        try {
                            handleClient(sock);
                        } finally {
                            requestPermits.release();
                            closeQuietly(sock);
                        }
                    }
                });
            } catch (IOException e) {
                if (!running || ss.isClosed()) break;
            } catch (Throwable ignored) {
                if (!running || ss.isClosed()) break;
            }
        }
    }

    private void handleClient(Socket sock) {
        try {
            sock.setSoTimeout(30_000);
            BufferedInputStream in = new BufferedInputStream(sock.getInputStream(), 8192);
            BufferedOutputStream out = new BufferedOutputStream(sock.getOutputStream(), 8192);

            String headerBlock = readHeaderBlock(in);
            if (headerBlock == null || headerBlock.isEmpty()) return;

            String[] lines = headerBlock.split("\r?\n");
            if (lines.length == 0) return;
            String[] parts = lines[0].trim().split(" ", 3);
            if (parts.length < 2) {
                writeJsonError(out, 400, "Malformed HTTP request line", "invalid_request_error", "bad_request");
                return;
            }
            String method = parts[0].trim().toUpperCase(Locale.US);
            String rawTarget = parts[1].trim();
            String rawPath = rawTarget;
            String query = "";
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                rawPath = rawTarget.substring(0, qIdx);
                query = rawTarget.substring(qIdx);
            }

            Map<String, String> headers = new LinkedHashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    String k = lines[i].substring(0, colon).trim().toLowerCase(Locale.US);
                    String v = lines[i].substring(colon + 1).trim();
                    headers.put(k, v);
                }
            }

            if ("100-continue".equalsIgnoreCase(headers.get("expect"))) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }

            byte[] reqBody = readBody(in, headers);

            if ("OPTIONS".equals(method)) {
                writeCorsPreflight(out);
                return;
            }

            Backend curBackend = this.backend;
            if ("GET".equals(method) && ("/health".equals(rawPath) || "/healthz".equals(rawPath))) {
                JSONObject active = curBackend != null ? curBackend.activeModel() : null;
                JSONObject res = new JSONObject();
                res.put("status", "ok");
                res.put("port", listeningPort());
                res.put("active_model", active == null ? "" : displayModelId(active));
                writeJson(out, 200, res.toString());
                return;
            }

            if (!isAuthorized(headers)) {
                writeJsonError(out, 401,
                        "Invalid API key.",
                        "authentication_error", "invalid_api_key");
                return;
            }

            if (curBackend == null) {
                writeJsonError(out, 503, "Gateway backend unavailable", "server_error", "unavailable");
                return;
            }

            if ("GET".equals(method) && ("/v1/models".equals(rawPath) || "/models".equals(rawPath))) {
                writeJson(out, 200, buildModelsListJson(curBackend).toString());
                return;
            }

            if ("POST".equals(method) && isForwardablePath(rawPath)) {
                sock.setSoTimeout(320_000);
                handleProxyPost(out, rawPath, query, reqBody, curBackend);
                return;
            }

            writeJsonError(out, 404, "Unsupported endpoint: " + method + " " + rawPath,
                    "invalid_request_error", "not_found");
        } catch (BodyTooLargeException tooBig) {
            try {
                writeJsonError(new BufferedOutputStream(sock.getOutputStream()), 413,
                        "Request body exceeds 16 MB limit", "invalid_request_error", "payload_too_large");
            } catch (Throwable ignored) { }
        } catch (Throwable t) {
            try {
                writeJsonError(new BufferedOutputStream(sock.getOutputStream()), 500,
                        t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage(),
                        "server_error", "internal_error");
            } catch (Throwable ignored) { }
        }
    }

    private boolean isAuthorized(Map<String, String> headers) {
        String expected = configuredKey;
        if (expected == null || expected.isEmpty()) return true;
        String auth = headers.get("authorization");
        if (auth != null) {
            String trimmed = auth.trim();
            if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
                if (expected.equals(trimmed.substring(7).trim())) return true;
            } else if (expected.equals(trimmed)) {
                return true;
            }
        }
        String xApiKey = headers.get("x-api-key");
        return xApiKey != null && expected.equals(xApiKey.trim());
    }

    private static boolean isForwardablePath(String path) {
        return "/v1/chat/completions".equals(path)
                || "/chat/completions".equals(path)
                || "/v1/responses".equals(path)
                || "/responses".equals(path)
                || "/v1/completions".equals(path)
                || "/completions".equals(path)
                || "/v1/embeddings".equals(path)
                || "/embeddings".equals(path)
                || path.startsWith("/v1/");
    }

    private JSONObject buildModelsListJson(Backend curBackend) throws Exception {
        JSONArray models = curBackend.listModels();
        JSONObject active = curBackend.activeModel();
        String activeId = active == null ? "" : active.optString("id", "");
        JSONArray data = new JSONArray();
        if (models != null) {
            for (int i = 0; i < models.length(); i++) {
                JSONObject m = models.optJSONObject(i);
                if (m == null || !m.optBoolean("enabled", true)) continue;
                boolean isLocal = ModelRepository.isLocalModel(m);
                JSONObject provider = isLocal ? null : curBackend.providerFor(m);
                if (!isLocal && provider == null) continue;

                JSONObject item = new JSONObject();
                item.put("id", displayModelId(m));
                item.put("object", "model");
                item.put("created", 0);
                item.put("owned_by", isLocal ? "on-device" : provider.optString("name", "cloud"));
                item.put("aissistant_id", m.optString("id", ""));
                item.put("aissistant_label", m.optString("label", ""));
                item.put("aissistant_type", isLocal ? "on-device" : "cloud");
                item.put("active", !activeId.isEmpty() && activeId.equals(m.optString("id", "")));
                data.put(item);
            }
        }
        JSONObject root = new JSONObject();
        root.put("object", "list");
        root.put("data", data);
        return root;
    }

    private void handleProxyPost(OutputStream out, String rawPath, String query, byte[] reqBody,
                                 Backend curBackend) throws Exception {
        JSONObject reqJson;
        try {
            String raw = reqBody.length == 0 ? "{}" : new String(reqBody, StandardCharsets.UTF_8);
            reqJson = new JSONObject(raw);
        } catch (Throwable parseErr) {
            writeJsonError(out, 400, "Invalid JSON request body", "invalid_request_error", "invalid_json");
            return;
        }

        String requestedModel = reqJson.optString("model", "").trim();
        JSONObject target = resolveModel(curBackend.listModels(), curBackend.activeModel(), requestedModel, curBackend);
        if (target == null) {
            writeJsonError(out, 404,
                    "Unknown or unavailable model '" + requestedModel + "'. Query GET /v1/models or pass \"model\": \"active\".",
                    "invalid_request_error", "model_not_found");
            return;
        }

        boolean clientStream = reqJson.optBoolean("stream", false);
        String subpath = toUpstreamSubpath(rawPath);
        boolean isLocal = ModelRepository.isLocalModel(target);

        if (isLocal) {
            try (LocalLease lease = curBackend.acquireLocalEndpoint(target)) {
                if (lease == null || lease.baseUrl.isEmpty()) {
                    writeJsonError(out, 502, "Local model runtime unavailable", "server_error", "local_unavailable");
                    return;
                }
                reqJson.put("model", lease.modelName.isEmpty() ? "local" : lease.modelName);
                String upstreamUrl = buildUpstreamUrl(lease.baseUrl, subpath, query);
                forwardJsonRequest(out, upstreamUrl, lease.apiKey,
                        reqJson.toString().getBytes(StandardCharsets.UTF_8), clientStream);
            }
            return;
        }

        JSONObject provider = curBackend.providerFor(target);
        if (provider == null) {
            writeJsonError(out, 502, "Missing provider configuration for model " + displayModelId(target),
                    "server_error", "missing_provider");
            return;
        }
        String baseUrl = provider.optString("baseUrl", "").trim();
        if (baseUrl.isEmpty()) {
            writeJsonError(out, 502, "Provider baseUrl is empty for " + provider.optString("name", ""),
                    "server_error", "missing_base_url");
            return;
        }
        if (pointsToThisGateway(baseUrl, listeningPort())) {
            writeJsonError(out, 400,
                    "Refusing recursive proxy to local gateway port " + listeningPort(),
                    "invalid_request_error", "recursive_proxy");
            return;
        }

        String upstreamModel = target.optString("name", "").trim();
        if (!upstreamModel.isEmpty()) {
            reqJson.put("model", upstreamModel);
        }
        String upstreamUrl = buildUpstreamUrl(baseUrl, subpath, query);
        forwardJsonRequest(out, upstreamUrl, provider.optString("apiKey", ""),
                reqJson.toString().getBytes(StandardCharsets.UTF_8), clientStream);
    }

    private void forwardJsonRequest(OutputStream clientOut, String upstreamUrl, String upstreamKey,
                                    byte[] payload, boolean clientStream) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(upstreamUrl).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(30_000);
            conn.setReadTimeout(300_000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "text/event-stream, application/json");
            if (upstreamKey != null && !upstreamKey.trim().isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + upstreamKey.trim());
            }
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream upOut = conn.getOutputStream()) {
                upOut.write(payload);
                upOut.flush();
            }

            int status = conn.getResponseCode();
            String contentType = conn.getContentType();
            InputStream upIn = status < 400 ? conn.getInputStream() : conn.getErrorStream();
            if (upIn == null) upIn = conn.getErrorStream();

            boolean sse = status < 400 && ((contentType != null
                    && contentType.toLowerCase(Locale.US).contains("text/event-stream"))
                    || (clientStream && contentType == null));
            if (sse && upIn != null) {
                streamChunkedSse(clientOut, status, contentType != null ? contentType : "text/event-stream; charset=utf-8", upIn);
                return;
            }

            byte[] respBytes = readAll(upIn);
            String outCt = (contentType == null || contentType.trim().isEmpty())
                    ? "application/json; charset=utf-8" : contentType;
            writeBytesResponse(clientOut, status, outCt, respBytes);
        } catch (IOException err) {
            writeJsonError(clientOut, 502,
                    "Upstream request failed: " + (err.getMessage() == null ? err.getClass().getSimpleName() : err.getMessage()),
                    "server_error", "upstream_error");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static JSONObject resolveModel(JSONArray models, JSONObject active, String requested, Backend backend) {
        if (models == null || models.length() == 0) return null;
        String req = requested == null ? "" : requested.trim();
        boolean useActiveAlias = req.isEmpty()
                || "active".equalsIgnoreCase(req)
                || "default".equalsIgnoreCase(req)
                || "auto".equalsIgnoreCase(req)
                || "local".equalsIgnoreCase(req);
        if (useActiveAlias) {
            if (isUsableModel(active, backend)) return active;
            for (int i = 0; i < models.length(); i++) {
                JSONObject candidate = models.optJSONObject(i);
                if (isUsableModel(candidate, backend)) return candidate;
            }
            return null;
        }

        String activeId = active == null ? "" : active.optString("id", "");
        for (int i = 0; i < models.length(); i++) {
            JSONObject candidate = models.optJSONObject(i);
            if (isUsableModel(candidate, backend) && req.equals(candidate.optString("id", ""))) {
                return candidate;
            }
        }
        JSONObject nameMatch = null;
        for (int i = 0; i < models.length(); i++) {
            JSONObject candidate = models.optJSONObject(i);
            if (isUsableModel(candidate, backend) && req.equals(candidate.optString("name", "").trim())) {
                if (candidate.optString("id", "").equals(activeId)) return candidate;
                if (nameMatch == null) nameMatch = candidate;
            }
        }
        if (nameMatch != null) return nameMatch;

        JSONObject labelMatch = null;
        for (int i = 0; i < models.length(); i++) {
            JSONObject candidate = models.optJSONObject(i);
            if (!isUsableModel(candidate, backend)) continue;
            if (req.equalsIgnoreCase(candidate.optString("name", "").trim())
                    || req.equalsIgnoreCase(candidate.optString("label", "").trim())) {
                if (candidate.optString("id", "").equals(activeId)) return candidate;
                if (labelMatch == null) labelMatch = candidate;
            }
        }
        return labelMatch;
    }

    private static boolean isUsableModel(JSONObject model, Backend backend) {
        if (model == null || !model.optBoolean("enabled", true)) return false;
        if (ModelRepository.isLocalModel(model)) return true;
        return backend == null || backend.providerFor(model) != null;
    }

    static boolean pointsToThisGateway(String baseUrl, int gatewayPort) {
        if (baseUrl == null || gatewayPort <= 0) return false;
        try {
            URI uri = URI.create(baseUrl.trim());
            String host = uri.getHost();
            if (host == null) return false;
            String low = host.toLowerCase(Locale.US);
            if (low.startsWith("[") && low.endsWith("]")) low = low.substring(1, low.length() - 1);
            boolean loopback = "127.0.0.1".equals(low) || "localhost".equals(low)
                    || "::1".equals(low) || "0:0:0:0:0:0:0:1".equals(low);
            if (!loopback) return false;
            int port = uri.getPort();
            if (port < 0) {
                port = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
            }
            return port == gatewayPort;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static String toUpstreamSubpath(String rawPath) {
        String path = rawPath == null || rawPath.isEmpty() ? "/chat/completions" : rawPath;
        if ("/v1".equals(path)) return "";
        if (path.startsWith("/v1/")) return path.substring(3);
        return path.startsWith("/") ? path : ("/" + path);
    }

    static String buildUpstreamUrl(String baseUrl, String subpath, String query) {
        String root = baseUrl == null ? "" : baseUrl.trim();
        while (root.endsWith("/")) root = root.substring(0, root.length() - 1);
        if (root.endsWith("/chat/completions")) {
            root = root.substring(0, root.length() - "/chat/completions".length());
        }
        String sub = subpath == null ? "" : subpath;
        String q = query == null ? "" : query;
        return root + sub + q;
    }

    private static String displayModelId(JSONObject model) {
        if (model == null) return "";
        String name = model.optString("name", "").trim();
        return name.isEmpty() ? model.optString("id", "") : name;
    }

    private static String readHeaderBlock(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(512);
        int b;
        int match = 0; // tracks \r\n\r\n or \n\n
        while ((b = in.read()) != -1) {
            buf.write(b);
            if (buf.size() > MAX_HEADER_BYTES) {
                throw new IOException("HTTP headers too large");
            }
            if (b == '\r') {
                if (match == 0 || match == 2) match++;
                else match = 1;
            } else if (b == '\n') {
                if (match == 1) match = 2;
                else if (match == 3) break;
                else if (match == 4) break;
                else match = 4;
            } else {
                match = 0;
            }
        }
        if (buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static byte[] readBody(InputStream in, Map<String, String> headers) throws IOException {
        String te = headers.get("transfer-encoding");
        if (te != null && te.toLowerCase(Locale.US).contains("chunked")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (true) {
                String sizeLine = readAsciiLine(in);
                int semi = sizeLine.indexOf(';');
                if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
                int len = Integer.parseInt(sizeLine.trim(), 16);
                if (len == 0) {
                    while (true) {
                        String trailer = readAsciiLine(in);
                        if (trailer.isEmpty()) break;
                    }
                    break;
                }
                if (out.size() + len > MAX_BODY_BYTES) throw new BodyTooLargeException();
                byte[] chunk = readExact(in, len);
                out.write(chunk);
                readAsciiLine(in); // trailing CRLF after chunk
            }
            return out.toByteArray();
        }
        String cl = headers.get("content-length");
        if (cl == null || cl.trim().isEmpty()) return new byte[0];
        int len = Integer.parseInt(cl.trim());
        if (len <= 0) return new byte[0];
        if (len > MAX_BODY_BYTES) throw new BodyTooLargeException();
        return readExact(in, len);
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(64);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 8192) throw new IOException("Line too long");
        }
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static byte[] readExact(InputStream in, int len) throws IOException {
        byte[] out = new byte[len];
        int pos = 0;
        while (pos < len) {
            int n = in.read(out, pos, len - pos);
            if (n < 0) throw new EOFException("Unexpected EOF reading request body");
            pos += n;
        }
        return out;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static void streamChunkedSse(OutputStream out, int status, String contentType, InputStream upIn) throws IOException {
        StringBuilder hdr = new StringBuilder();
        hdr.append("HTTP/1.1 ").append(status).append(' ').append(reasonPhrase(status)).append("\r\n");
        hdr.append("Content-Type: ").append(contentType).append("\r\n");
        hdr.append("Cache-Control: no-cache\r\n");
        hdr.append("Transfer-Encoding: chunked\r\n");
        appendCorsHeaders(hdr);
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();

        byte[] buf = new byte[4096];
        int n;
        while ((n = upIn.read(buf)) > 0) {
            String sizeHex = Integer.toHexString(n) + "\r\n";
            out.write(sizeHex.getBytes(StandardCharsets.US_ASCII));
            out.write(buf, 0, n);
            out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }
        out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void writeCorsPreflight(OutputStream out) throws IOException {
        StringBuilder hdr = new StringBuilder();
        hdr.append("HTTP/1.1 204 No Content\r\n");
        appendCorsHeaders(hdr);
        hdr.append("Content-Length: 0\r\nConnection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void writeJson(OutputStream out, int status, String json) throws IOException {
        writeBytesResponse(out, status, "application/json; charset=utf-8",
                json.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeJsonError(OutputStream out, int status, String message, String type, String code) throws IOException {
        JSONObject err = new JSONObject();
        try {
            JSONObject inner = new JSONObject();
            inner.put("message", message == null ? "error" : message);
            inner.put("type", type);
            inner.put("code", code);
            err.put("error", inner);
        } catch (Throwable ignored) { }
        writeJson(out, status, err.toString());
    }

    private static void writeBytesResponse(OutputStream out, int status, String contentType, byte[] body) throws IOException {
        byte[] payload = body == null ? new byte[0] : body;
        StringBuilder hdr = new StringBuilder();
        hdr.append("HTTP/1.1 ").append(status).append(' ').append(reasonPhrase(status)).append("\r\n");
        hdr.append("Content-Type: ").append(contentType).append("\r\n");
        hdr.append("Content-Length: ").append(payload.length).append("\r\n");
        appendCorsHeaders(hdr);
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
        if (payload.length > 0) out.write(payload);
        out.flush();
    }

    private static void appendCorsHeaders(StringBuilder hdr) {
        hdr.append("Access-Control-Allow-Origin: *\r\n");
        hdr.append("Access-Control-Allow-Headers: Authorization, Content-Type, x-api-key\r\n");
        hdr.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n");
    }

    private static String reasonPhrase(int status) {
        switch (status) {
            case 200: return "OK";
            case 201: return "Created";
            case 204: return "No Content";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 413: return "Payload Too Large";
            case 429: return "Too Many Requests";
            case 500: return "Internal Server Error";
            case 502: return "Bad Gateway";
            case 503: return "Service Unavailable";
            default: return "OK";
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) { }
        }
    }

    private static final class BodyTooLargeException extends IOException { }
}

package com.aissistant.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.List;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Device-scoped, bounded routes to tools observed by a local inventory probe.
 * Stores routes plus verified shared-cache provenance; never task/output/credentials.
 */
final class ToolMemory {
    private static final String DIRECTORY = "agent-memory";
    private static final String FILE_NAME = "tool-routes.json";
    private static final int MAX_ROUTES = 48;
    /* Routes are durable and fully listable; provider context needs only a compact reusable cache. */
    private static final int MAX_SUMMARY_ROUTES = 18;
    private static final int MAX_SUMMARY_CHARS = 1800;
    private static final Pattern ASSIGNMENT = Pattern.compile(
            "(?:^|\\s)([A-Za-z][A-Za-z0-9_.+-]{0,63})=(/[^\\s;()]{1,500})");

    private ToolMemory() { }

    /** Adds only routes exposed by a fresh local tool-inventory probe. */
    static void recordProbe(File filesDir, String probe) {
        if (filesDir == null || probe == null || probe.trim().isEmpty()) return;
        try {
            TreeMap<String, Route> routes = load(filesDir);
            long observedAt = System.currentTimeMillis();
            Matcher matcher = ASSIGNMENT.matcher(probe);
            while (matcher.find()) {
                put(routes, matcher.group(1), matcher.group(2), "inventory probe", observedAt);
            }
            String[] lines = probe.split("\\r?\\n");
            for (String line : lines) recordRegisteredRoute(routes, line, observedAt);
            for (String line : lines) recordProvenance(routes, line, observedAt);
            while (routes.size() > MAX_ROUTES) routes.pollFirstEntry();
            write(filesDir, routes);
        } catch (Throwable ignored) { }
    }

    /** Historical context for later sessions. Every route still needs agent_tool_require. */
    static String summary(File filesDir) {
        return summaryWithLimits(filesDir, MAX_SUMMARY_ROUTES, MAX_SUMMARY_CHARS,
                "KNOWN TOOL MEMORY (device-scoped routes observed in earlier probes; "
                        + "call agent_tool_require before use and re-probe only if that route fails):");
    }

    /** Compact device-scoped route summary for bounded local models. */
    static String compactSummary(File filesDir, int maxRoutes, int maxChars) {
        return summaryWithLimits(filesDir, maxRoutes, maxChars, "CACHED TOOLS:");
    }

    private static String summaryWithLimits(File filesDir, int maxRoutes, int maxChars, String header) {
        if (filesDir == null || maxRoutes <= 0 || maxChars <= 0) return "";
        try {
            TreeMap<String, Route> routes = load(filesDir);
            if (routes.isEmpty()) return "";
            List<Route> ordered = new java.util.ArrayList<>(routes.values());
            java.util.Collections.sort(ordered, new java.util.Comparator<Route>() {
                @Override public int compare(Route a, Route b) {
                    boolean aShared = "SHARED".equals(a.scope);
                    boolean bShared = "SHARED".equals(b.scope);
                    if (aShared != bShared) return aShared ? -1 : 1;
                    if (aShared && bShared) {
                        int ts = Long.compare(b.observedAt, a.observedAt);
                        if (ts != 0) return ts;
                    }
                    return a.name.compareTo(b.name);
                }
            });
            StringBuilder text = new StringBuilder(header);
            int count = 0;
            for (Route route : ordered) {
                if (count++ >= maxRoutes || text.length() >= maxChars) break;
                String lowerPath = route.path.toLowerCase(java.util.Locale.US);
                text.append("\n- ").append(route.name).append(": ").append(route.path)
                        .append(lowerPath.endsWith(".jar")
                                ? " [JAR; invoke with agent_tool_exec " + route.name + "]"
                                : lowerPath.endsWith(".apk") ? " [APK]" : "")
                        .append(" [").append(route.source).append("]")
                        .append(route.version.isEmpty() ? "" : " [v" + route.version + ", " + route.scope + "]")
                        .append(" [owner=" + route.owner + "]")
                        .append(route.sha256.isEmpty() ? "" : " [SHA-256 verified]");
            }
            if (text.length() > maxChars) {
                return text.substring(0, Math.max(0, maxChars - 3)) + "...";
            }
            return text.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Mobile-sized page for the shared tool-cache section of CapabilityCatalog. */
    static String list(File filesDir, int page) {
        if (filesDir == null) return "Downloaded tools unavailable.";
        try {
            TreeMap<String, Route> routes = load(filesDir);
            if (routes.isEmpty()) return "Downloaded tools: none registered.";
            final int pageSize = 12;
            int pages = Math.max(1, (routes.size() + pageSize - 1) / pageSize);
            if (page < 1 || page > pages) throw new IllegalArgumentException(
                    "Downloaded-tools page out of range; choose 1 through " + pages);
            List<Route> rows = new java.util.ArrayList<>(routes.values());
            int start = (page - 1) * pageSize;
            int end = Math.min(rows.size(), start + pageSize);
            StringBuilder out = new StringBuilder("Downloaded tools ").append(start + 1).append('-').append(end)
                    .append(" of ").append(rows.size()).append(" (page ").append(page).append('/').append(pages).append("):\n");
            for (int i = start; i < end; i++) {
                Route route = rows.get(i);
                out.append("- ").append(route.name).append(" v").append(route.version.isEmpty() ? "unknown" : route.version)
                        .append(" [").append(route.scope).append(", owner=").append(route.owner).append("] ").append(route.path)
                        .append(route.sha256.isEmpty() ? "" : " [SHA-256 verified]").append('\n');
            }
            if (page < pages) out.append("Next page: call list_capabilities with {\"category\":\"downloaded\",\"page\":")
                    .append(page + 1).append("}.");
            return out.toString().trim();
        } catch (Throwable ignored) {
            return "Downloaded tools unavailable.";
        }
    }

    static int count(File filesDir) {
        if (filesDir == null) return 0;
        try { return load(filesDir).size(); } catch (Throwable ignored) { return 0; }
    }

    static void clear(File filesDir) {
        if (filesDir == null) return;
        try { Files.deleteIfExists(file(filesDir).toPath()); } catch (Throwable ignored) { }
    }

    private static void recordRegisteredRoute(Map<String, Route> routes, String line, long observedAt) {
        if (line == null) return;
        String[] fields = line.contains("\t") ? line.split("\\t", -1) : line.split("\\s*\\|\\s*", -1);
        if (fields.length < 5) return;
        String source = "shared " + fields[1].trim() + "/" + fields[2].trim();
        put(routes, fields[0], fields[3], source, observedAt, fields[1], fields[2], "", "");
    }

    /** Associates a source record only with a route already observed in this same probe. */
    private static void recordProvenance(Map<String, Route> routes, String line, long observedAt) {
        if (line == null) return;
        String[] fields = line.split("\\t", -1);
        if (fields.length < 5 || !fields[3].startsWith("https://") || !SHA256.matcher(fields[4].trim()).matches()) return;
        String name = fields[0].trim().toLowerCase(java.util.Locale.US);
        Route route = routes.get(name);
        if (route == null || !fields[1].trim().equals(route.version) || !fields[2].trim().equals(route.abi)) return;
        routes.put(name, new Route(route.name, route.path, route.source, observedAt, route.version, route.abi,
                fields[3].trim(), fields[4].trim().toLowerCase(java.util.Locale.US), "SHARED"));
    }

    private static void put(Map<String, Route> routes, String rawName, String rawPath,
                            String rawSource, long observedAt) {
        put(routes, rawName, rawPath, rawSource, observedAt, "", "", "", "");
    }

    private static void put(Map<String, Route> routes, String rawName, String rawPath,
                            String rawSource, long observedAt, String version, String abi,
                            String sourceUrl, String sha256) {
        String name = rawName == null ? "" : rawName.trim().toLowerCase(java.util.Locale.US);
        String path = rawPath == null ? "" : rawPath.trim();
        if (!name.matches("[a-z][a-z0-9_.+-]{0,63}") || !path.matches("/[^\\r\\n]{1,511}")) return;
        String source = rawSource == null ? "inventory probe" : rawSource.replaceAll("[\\r\\n\\t]", " ").trim();
        if (source.isEmpty() || source.length() > 120) source = "inventory probe";
        Route previous = routes.get(name);
        String safeVersion = safePart(version);
        String safeAbi = safePart(abi);
        if (safeVersion.isEmpty() && previous != null) safeVersion = previous.version;
        if (safeAbi.isEmpty() && previous != null) safeAbi = previous.abi;
        String safeUrl = safeHttps(sourceUrl);
        if (safeUrl.isEmpty() && previous != null) safeUrl = previous.sourceUrl;
        String safeSha = SHA256.matcher(sha256 == null ? "" : sha256).matches()
                ? sha256.toLowerCase(java.util.Locale.US) : previous == null ? "" : previous.sha256;
        String scope = (path.contains("/shared/") || path.contains("/apks/")
                || path.contains("/py/bin/") || path.contains("/npm/")
                || source.startsWith("shared ")) ? "SHARED" : "DEVICE_RUNTIME";
        routes.put(name, new Route(name, path, source, observedAt, safeVersion, safeAbi, safeUrl, safeSha, scope));
    }

    private static TreeMap<String, Route> load(File filesDir) {
        TreeMap<String, Route> routes = new TreeMap<>();
        try {
            File input = file(filesDir);
            if (!input.isFile() || input.length() <= 0 || input.length() > 64 * 1024L) return routes;
            JSONArray rows = new JSONArray(new String(Files.readAllBytes(input.toPath()), StandardCharsets.UTF_8));
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                put(routes, row.optString("name", ""), row.optString("path", ""),
                        row.optString("source", "inventory probe"), row.optLong("observedAt", 0L),
                        row.optString("version", ""), row.optString("abi", ""),
                        row.optString("sourceUrl", ""), row.optString("sha256", ""));
            }
        } catch (Throwable ignored) { }
        return routes;
    }

    private static void write(File filesDir, Map<String, Route> routes) throws Exception {
        File destination = file(filesDir);
        File parent = destination.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return;
        JSONArray rows = new JSONArray();
        for (Route route : routes.values()) {
            rows.put(new JSONObject().put("name", route.name).put("path", route.path)
                    .put("source", route.source).put("observedAt", route.observedAt)
                    .put("version", route.version).put("abi", route.abi)
                    .put("sourceUrl", route.sourceUrl).put("sha256", route.sha256)
                    .put("scope", route.scope).put("owner", route.owner));
        }
        File temporary = new File(destination.getParentFile(), destination.getName() + ".tmp");
        try (FileOutputStream stream = new FileOutputStream(temporary)) {
            stream.write(rows.toString().getBytes(StandardCharsets.UTF_8));
            stream.getFD().sync();
        }
        try {
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static File file(File filesDir) {
        return new File(new File(filesDir, DIRECTORY), FILE_NAME);
    }

    private static final class Route {
        final String name;
        final String path;
        final String source;
        final long observedAt;
        final String version;
        final String abi;
        final String sourceUrl;
        final String sha256;
        final String scope;
        final String owner;

        Route(String name, String path, String source, long observedAt, String version, String abi,
              String sourceUrl, String sha256, String scope) {
            this.name = name;
            this.path = path;
            this.source = source;
            this.observedAt = observedAt;
            this.version = version == null ? "" : version;
            this.abi = abi == null ? "" : abi;
            this.sourceUrl = sourceUrl == null ? "" : sourceUrl;
            this.sha256 = sha256 == null ? "" : sha256;
            this.scope = scope == null ? "DEVICE_RUNTIME" : scope;
            this.owner = "SHARED".equals(this.scope) ? "shared-tool-cache" : "device-runtime";
        }
    }

    private static String safePart(String value) {
        String v = value == null ? "" : value.trim();
        return v.matches("[A-Za-z0-9._+-]{1,80}") ? v : "";
    }

    private static String safeHttps(String value) {
        String v = value == null ? "" : value.trim();
        return v.startsWith("https://") && v.length() <= 1024 && !v.contains("@") ? v : "";
    }

    private static final Pattern SHA256 = Pattern.compile("(?i)[a-f0-9]{64}");
}

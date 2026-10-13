package com.aissistant.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Device-scoped, bounded routes to tools observed by a local inventory probe.
 * Stores only name, executable route, source and time; never task/output/credentials.
 */
final class ToolMemory {
    private static final String DIRECTORY = "agent-memory";
    private static final String FILE_NAME = "tool-routes.json";
    private static final int MAX_ROUTES = 48;
    private static final int MAX_SUMMARY_ROUTES = 20;
    private static final int MAX_SUMMARY_CHARS = 5000;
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
            while (routes.size() > MAX_ROUTES) routes.pollFirstEntry();
            write(filesDir, routes);
        } catch (Throwable ignored) { }
    }

    /** Historical context for later sessions. Every route still needs agent_tool_require. */
    static String summary(File filesDir) {
        if (filesDir == null) return "";
        try {
            TreeMap<String, Route> routes = load(filesDir);
            if (routes.isEmpty()) return "";
            StringBuilder text = new StringBuilder(
                    "KNOWN TOOL MEMORY (device-scoped routes observed in earlier probes; "
                            + "call agent_tool_require before use and re-probe only if that route fails):");
            int count = 0;
            for (Route route : routes.values()) {
                if (count++ >= MAX_SUMMARY_ROUTES || text.length() >= MAX_SUMMARY_CHARS) break;
                text.append("\n- ").append(route.name).append(": ").append(route.path)
                        .append(route.path.toLowerCase(java.util.Locale.US).endsWith(".jar")
                                ? " [JAR; invoke with agent_tool_exec " + route.name + "]"
                                : "")
                        .append(" [").append(route.source).append("]");
            }
            return text.toString();
        } catch (Throwable ignored) {
            return "";
        }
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
        put(routes, fields[0], fields[3], source, observedAt);
    }

    private static void put(Map<String, Route> routes, String rawName, String rawPath,
                            String rawSource, long observedAt) {
        String name = rawName == null ? "" : rawName.trim().toLowerCase(java.util.Locale.US);
        String path = rawPath == null ? "" : rawPath.trim();
        if (!name.matches("[a-z][a-z0-9_.+-]{0,63}") || !path.matches("/[^\\r\\n]{1,511}")) return;
        String source = rawSource == null ? "inventory probe" : rawSource.replaceAll("[\\r\\n\\t]", " ").trim();
        if (source.isEmpty() || source.length() > 120) source = "inventory probe";
        routes.put(name, new Route(name, path, source, observedAt));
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
                        row.optString("source", "inventory probe"), row.optLong("observedAt", 0L));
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
                    .put("source", route.source).put("observedAt", route.observedAt));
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

        Route(String name, String path, String source, long observedAt) {
            this.name = name;
            this.path = path;
            this.source = source;
            this.observedAt = observedAt;
        }
    }
}

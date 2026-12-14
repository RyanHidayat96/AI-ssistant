package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Counts the transient part of one agent run. The transcript keeps every raw entry; the UI may
 * collapse these entries behind a single task-activity card after the run ends.
 */
public final class RunActivitySummary {

    public static final String ROLE_PROGRESS = "agent_progress";
    public static final String ROLE_TOOL = "tool";
    public static final String ROLE_SUMMARY = "run_activity";

    private RunActivitySummary() { }

    public static boolean isActivityRole(String role) {
        return ROLE_PROGRESS.equals(role) || ROLE_TOOL.equals(role);
    }

    /** Activity rows stay visible during work; successful terminal cards collapse them on demand. */
    public static boolean isCollapsibleActivityRole(String role) {
        return isActivityRole(role);
    }

    public static Counts count(JSONArray bubbles, int fromInclusive, int toExclusive) {
        Counts out = new Counts();
        if (bubbles == null) return out;
        int from = Math.max(0, fromInclusive);
        int to = Math.max(from, Math.min(toExclusive, bubbles.length()));
        for (int i = from; i < to; i++) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble == null) continue;
            String role = bubble.optString("role", "");
            if (ROLE_PROGRESS.equals(role)) out.updates++;
            if (ROLE_TOOL.equals(role)) {
                out.toolBubbles++;
                if (bubble.optString("text", "").trim().startsWith("$ ")) out.commands++;
            }
        }
        return out;
    }

    /** Latest user-facing milestone for the collapsed activity card. Raw output stays in the transcript. */
    public static String lastProgressText(JSONArray bubbles, int fromInclusive, int toExclusive) {
        List<String> recent = recentProgressTexts(bubbles, fromInclusive, toExclusive, 1);
        return recent.isEmpty() ? "" : recent.get(recent.size() - 1);
    }

    /** Latest milestones in chronological order for the compact live activity card. */
    public static List<String> recentProgressTexts(JSONArray bubbles, int fromInclusive, int toExclusive, int max) {
        ArrayList<String> recent = new ArrayList<>();
        if (bubbles == null) return recent;
        int from = Math.max(0, fromInclusive);
        int to = Math.max(from, Math.min(toExclusive, bubbles.length()));
        for (int i = to - 1; i >= from; i--) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble == null || !ROLE_PROGRESS.equals(bubble.optString("role", ""))) continue;
            String text = bubble.optString("text", "").replaceAll("\\s+", " ").trim();
            if (text.isEmpty()) continue;
            recent.add(0, text.length() <= 220 ? text : text.substring(0, 217).trim() + "…");
            if (recent.size() >= Math.max(1, max)) break;
        }
        return recent;
    }

    /**
     * Bounded timeline for an activity card. Consecutive repeats are transport noise, not new
     * user-facing milestones. Keep order so a reader can see what changed most recently.
     */
    public static List<String> recentDistinctProgressTexts(JSONArray bubbles, int fromInclusive,
                                                            int toExclusive, int max) {
        ArrayList<String> reverse = new ArrayList<>();
        if (bubbles == null || max <= 0) return reverse;
        int from = Math.max(0, fromInclusive);
        int to = Math.max(from, Math.min(toExclusive, bubbles.length()));
        String previous = "";
        for (int i = to - 1; i >= from; i--) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble == null || !ROLE_PROGRESS.equals(bubble.optString("role", ""))) continue;
            String text = compact(bubble.optString("text", ""), 220);
            // A model decline is transport noise when runtime redirects it into real work. It
            // must never become a milestone in the compact terminal card.
            if (text.isEmpty() || TaskRunPolicy.looksLikeRefusal(text) || text.equals(previous)) continue;
            reverse.add(text);
            previous = text;
            if (reverse.size() >= max) break;
        }
        java.util.Collections.reverse(reverse);
        return reverse;
    }

    /** Latest executable command for the compact activity-card preview. */
    public static String lastCommandText(JSONArray bubbles, int fromInclusive, int toExclusive) {
        if (bubbles == null) return "";
        int from = Math.max(0, fromInclusive);
        int to = Math.max(from, Math.min(toExclusive, bubbles.length()));
        for (int i = to - 1; i >= from; i--) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble == null || !ROLE_TOOL.equals(bubble.optString("role", ""))) continue;
            String text = bubble.optString("text", "").trim();
            if (text.startsWith("$ ")) return compact(text, 140);
        }
        return "";
    }

    /** Finds final assistant response after the last transient record in one completed run. */
    public static int finalResponseIndex(JSONArray bubbles, int fromInclusive, int toExclusive) {
        if (bubbles == null) return -1;
        int from = Math.max(0, fromInclusive);
        int to = Math.max(from, Math.min(toExclusive, bubbles.length()));
        int lastActivity = from - 1;
        for (int i = from; i < to; i++) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble != null && isActivityRole(bubble.optString("role", ""))) lastActivity = i;
        }
        for (int i = lastActivity + 1; i < to; i++) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble != null && "assistant".equals(bubble.optString("role", ""))) return i;
        }
        return -1;
    }

    /** Finds final assistant response after the last transient record in one completed run. */
    public static int finalResponseIndex(ArrayList<Object[]> snapshot, int fromInclusive, int toExclusive) {
        if (snapshot == null) return -1;
        int from = Math.max(0, fromInclusive);
        int to = Math.max(from, Math.min(toExclusive, snapshot.size()));
        int lastActivity = from - 1;
        for (int i = from; i < to; i++) {
            Object[] item = snapshot.get(i);
            if (item != null && item.length > 0 && isActivityRole((String) item[0])) lastActivity = i;
        }
        for (int i = lastActivity + 1; i < to; i++) {
            Object[] item = snapshot.get(i);
            if (item != null && item.length > 0 && "assistant".equals((String) item[0])) {
                return item.length > 3 && item[3] instanceof Integer ? ((Integer) item[3]).intValue() : i;
            }
        }
        return -1;
    }

    /** Returns only paths that a tool result or structured tool metadata explicitly reported as changed. */
    public static List<String> changedFiles(JSONArray bubbles, int fromInclusive, int toExclusive, int max) {
        LinkedHashSet<String> files = new LinkedHashSet<>();
        if (bubbles == null || max <= 0) return new ArrayList<>();
        int from = Math.max(0, fromInclusive);
        int to = Math.max(from, Math.min(toExclusive, bubbles.length()));
        for (int i = from; i < to && files.size() < max; i++) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble == null || !ROLE_TOOL.equals(bubble.optString("role", ""))) continue;
            if ("edit".equals(bubble.optString("tool_kind", ""))) {
                String targetPath = bubble.optString("tool_target_path", "").trim();
                if (!targetPath.isEmpty()) {
                    addNormalizedPath(files, targetPath, max);
                    if (files.size() >= max) break;
                }
            }
            String output = bubble.optString("text", "");
            if (output.startsWith("$ ")) continue;
            String[] lines = output.split("\\r?\\n");
            for (String line : lines) {
                addChangedPath(files, line, max);
                if (files.size() >= max) break;
            }
        }
        return new ArrayList<>(files);
    }

    /** Bounded command-group metadata for a collapsed, expandable activity row. */
    public static ToolGroup toolGroup(JSONArray bubbles, int fromInclusive, int count) {
        ToolGroup group = new ToolGroup();
        if (bubbles == null || count <= 0) return group;
        int from = Math.max(0, fromInclusive);
        int to = Math.min(bubbles.length(), from + count);
        for (int i = from; i < to; i++) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble == null || !ROLE_TOOL.equals(bubble.optString("role", ""))) continue;
            long timestamp = bubble.optLong("t", 0L);
            if (timestamp > 0L && group.firstAtMs == 0L) group.firstAtMs = timestamp;
            if (timestamp > 0L) group.lastAtMs = timestamp;
            String text = bubble.optString("text", "").trim();
            if (text.startsWith("$ ")) {
                group.commands++;
                group.latestCommand = compact(text, 160);
            } else if (!text.isEmpty()) {
                group.outputs++;
                group.latestOutput = compact(text, 220);
                if (TaskRunPolicy.failed(text)) group.failed = true;
            }
        }
        return group;
    }

    /** Warnings remain visible in a terminal/live card even when raw tool rows are collapsed. */
    public static int warningCount(JSONArray bubbles, int fromInclusive, int toExclusive) {
        if (bubbles == null) return 0;
        int warnings = 0;
        int from = Math.max(0, fromInclusive);
        int to = Math.max(from, Math.min(toExclusive, bubbles.length()));
        for (int i = from; i < to; i++) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble == null || !ROLE_TOOL.equals(bubble.optString("role", ""))) continue;
            String text = bubble.optString("text", "");
            if (TaskRunPolicy.failed(text) || text.toLowerCase(java.util.Locale.US).contains("warning")) warnings++;
        }
        return warnings;
    }

    public static String elapsedLabel(long startedAtMs, long endedAtMs, long nowMs) {
        long end = endedAtMs > 0L ? endedAtMs : nowMs;
        long seconds = Math.max(0L, end - Math.max(0L, startedAtMs)) / 1000L;
        long minutes = seconds / 60L;
        return minutes > 0L ? minutes + "m " + (seconds % 60L) + "s" : seconds + "s";
    }

    private static String compact(String raw, int max) {
        String oneLine = raw == null ? "" : raw.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, Math.max(1, max - 1)).trim() + "…";
    }

    private static void addChangedPath(LinkedHashSet<String> files, String raw, int max) {
        if (raw == null || files.size() >= max) return;
        String line = raw.trim();
        String path = "";
        if (line.startsWith("--- a/") || line.startsWith("+++ b/")) path = line.substring(6).trim();
        else if (line.startsWith("Edited ")) path = extractFileToolsPath(line.substring(7), " [");
        else if (line.startsWith("Created ")) path = extractFileToolsPath(line.substring(8), " (");
        else if (line.startsWith("Overwrote ")) path = extractFileToolsPath(line.substring(10), " (");
        else if (line.startsWith("Reverted creation (deleted ")) {
            String rest = line.substring(27);
            int rp = rest.indexOf(')');
            path = rp > 0 ? rest.substring(0, rp).trim() : rest.trim();
        } else if (line.startsWith("Reverted ")) path = extractFileToolsPath(line.substring(9), " (");
        else if (line.matches("^[MADRCTU?!]{1,2}\\s+.+$")) path = line.replaceFirst("^[MADRCTU?!]{1,2}\\s+", "");
        else if (line.matches("^.+?\\s+\\|\\s+\\d+.*$")) path = line.replaceFirst("^(.+?)\\s+\\|\\s+\\d+.*$", "$1").trim();
        addNormalizedPath(files, path, max);
    }

    private static String extractFileToolsPath(String rest, String delimiter) {
        if (rest == null) return "";
        int idx = rest.indexOf(delimiter);
        return (idx > 0 ? rest.substring(0, idx) : rest).trim();
    }

    private static void addNormalizedPath(LinkedHashSet<String> files, String rawPath, int max) {
        if (rawPath == null || files.size() >= max) return;
        String path = rawPath.replace('\\', '/').trim();
        if (path.startsWith("/dev/null") || path.startsWith("-") || path.length() > 240) return;
        if (!(path.contains("/") || path.contains("."))) return;
        if (path.matches(".*[\\[\\]{}<>|].*")) return;
        files.add(path);
    }

    /** A terminal card records every nonempty run; completed runs hide raw activity behind it. */
    public static boolean shouldCollapse(Counts counts) {
        return counts != null && counts.activityBubbles() > 0;
    }

    /** Terminal runs (completed, stopped, paused) collapse raw activity into their structured card. */
    public static boolean isCollapsedActivityRole(String role, String outcome) {
        String normalized = outcome == null ? "" : outcome.trim().toLowerCase(Locale.US);
        return ("completed".equals(normalized) || "stopped".equals(normalized) || "paused".equals(normalized))
                && isActivityRole(role);
    }

    public static final class Counts {
        public int updates;
        public int commands;
        public int toolBubbles;

        public int activityBubbles() {
            return updates + toolBubbles;
        }
    }

    public static final class ToolGroup {
        public int commands;
        public int outputs;
        public String latestCommand = "";
        public String latestOutput = "";
        public boolean failed;
        public long firstAtMs;
        public long lastAtMs;

        public long durationSeconds() {
            return firstAtMs <= 0L || lastAtMs < firstAtMs ? 0L : (lastAtMs - firstAtMs) / 1000L;
        }
    }
}

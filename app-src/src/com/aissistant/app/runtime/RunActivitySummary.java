package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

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

    /** Tool records can hide behind a terminal card; user-facing milestones remain in the transcript. */
    public static boolean isCollapsibleActivityRole(String role) {
        return ROLE_TOOL.equals(role);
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

    /** Returns only paths that a tool result explicitly reported as changed. */
    public static List<String> changedFiles(JSONArray bubbles, int fromInclusive, int toExclusive, int max) {
        LinkedHashSet<String> files = new LinkedHashSet<>();
        if (bubbles == null || max <= 0) return new ArrayList<>();
        int from = Math.max(0, fromInclusive);
        int to = Math.max(from, Math.min(toExclusive, bubbles.length()));
        for (int i = from; i < to && files.size() < max; i++) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble == null || !ROLE_TOOL.equals(bubble.optString("role", ""))) continue;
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

    private static void addChangedPath(LinkedHashSet<String> files, String raw, int max) {
        if (raw == null || files.size() >= max) return;
        String line = raw.trim();
        String path = "";
        if (line.startsWith("--- a/") || line.startsWith("+++ b/")) path = line.substring(6).trim();
        else if (line.matches("^[MADRCTU?!]{1,2}\\s+.+$")) path = line.replaceFirst("^[MADRCTU?!]{1,2}\\s+", "");
        else if (line.matches("^.+?\\s+\\|\\s+\\d+.*$")) path = line.replaceFirst("^(.+?)\\s+\\|\\s+\\d+.*$", "$1").trim();
        path = path.replace('\\', '/').trim();
        if (path.startsWith("/dev/null") || path.startsWith("-") || path.length() > 240) return;
        if (!(path.contains("/") || path.contains("."))) return;
        if (path.matches(".*[\\[\\]{}<>|].*")) return;
        files.add(path);
    }

    /** A terminal card records every nonempty run; completed runs hide raw activity behind it. */
    public static boolean shouldCollapse(Counts counts) {
        return counts != null && counts.activityBubbles() > 0;
    }

    /** A completed task yields to its final answer; stopped or paused work keeps milestones readable. */
    public static boolean isCollapsedActivityRole(String role, String outcome) {
        if ("running".equals(outcome) || "completed".equals(outcome)) return isActivityRole(role);
        return isCollapsibleActivityRole(role);
    }

    public static final class Counts {
        public int updates;
        public int commands;
        public int toolBubbles;

        public int activityBubbles() {
            return updates + toolBubbles;
        }
    }
}

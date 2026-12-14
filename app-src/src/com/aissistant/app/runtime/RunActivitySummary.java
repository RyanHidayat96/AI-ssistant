package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.util.ArrayList;
import java.util.List;

/**
 * Thin JNI facade over Rust {@code runtime-orchestrator-rs} run-activity summarization.
 */
public final class RunActivitySummary {

    public static final String ROLE_PROGRESS = "agent_progress";
    public static final String ROLE_TOOL = "tool";
    public static final String ROLE_SUMMARY = "run_activity";

    private RunActivitySummary() { }

    public static boolean isActivityRole(String role) {
        return ROLE_PROGRESS.equals(role) || ROLE_TOOL.equals(role);
    }

    public static boolean isCollapsibleActivityRole(String role) {
        return isActivityRole(role);
    }

    public static Counts count(JSONArray bubbles, int fromInclusive, int toExclusive) {
        Counts out = new Counts();
        if (bubbles == null) return out;
        String raw = AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "activityCount",
                bubbles.toString(), fromInclusive, toExclusive);
        try {
            JSONObject o = new JSONObject(raw);
            out.updates = o.optInt("updates", 0);
            out.commands = o.optInt("commands", 0);
            out.toolBubbles = o.optInt("toolBubbles", 0);
        } catch (Throwable ignored) { }
        return out;
    }

    public static String lastProgressText(JSONArray bubbles, int fromInclusive, int toExclusive) {
        List<String> recent = recentProgressTexts(bubbles, fromInclusive, toExclusive, 1);
        return recent.isEmpty() ? "" : recent.get(recent.size() - 1);
    }

    public static List<String> recentProgressTexts(JSONArray bubbles, int fromInclusive, int toExclusive, int max) {
        if (bubbles == null) return new ArrayList<>();
        return jsonStringList(AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "activityRecentProgress",
                bubbles.toString(), fromInclusive, toExclusive, max));
    }

    public static List<String> recentDistinctProgressTexts(JSONArray bubbles, int fromInclusive,
                                                            int toExclusive, int max) {
        if (bubbles == null || max <= 0) return new ArrayList<>();
        return jsonStringList(AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "activityRecentDistinctProgress",
                bubbles.toString(), fromInclusive, toExclusive, max));
    }

    public static String lastCommandText(JSONArray bubbles, int fromInclusive, int toExclusive) {
        if (bubbles == null) return "";
        return AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "activityLastCommand",
                bubbles.toString(), fromInclusive, toExclusive);
    }

    public static int finalResponseIndex(JSONArray bubbles, int fromInclusive, int toExclusive) {
        if (bubbles == null) return -1;
        return AissistantCoreNative.callInt(
                "runtime-orchestrator-rs", "activityFinalResponseIndex",
                bubbles.toString(), fromInclusive, toExclusive);
    }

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

    public static List<String> changedFiles(JSONArray bubbles, int fromInclusive, int toExclusive, int max) {
        if (bubbles == null || max <= 0) return new ArrayList<>();
        return jsonStringList(AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "activityChangedFiles",
                bubbles.toString(), fromInclusive, toExclusive, max));
    }

    public static ToolGroup toolGroup(JSONArray bubbles, int fromInclusive, int count) {
        ToolGroup group = new ToolGroup();
        if (bubbles == null || count <= 0) return group;
        String raw = AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "activityToolGroup",
                bubbles.toString(), fromInclusive, count);
        try {
            JSONObject o = new JSONObject(raw);
            group.commands = o.optInt("commands", 0);
            group.outputs = o.optInt("outputs", 0);
            group.latestCommand = o.optString("latestCommand", "");
            group.latestOutput = o.optString("latestOutput", "");
            group.failed = o.optBoolean("failed", false);
            group.firstAtMs = o.optLong("firstAtMs", 0L);
            group.lastAtMs = o.optLong("lastAtMs", 0L);
        } catch (Throwable ignored) { }
        return group;
    }

    public static int warningCount(JSONArray bubbles, int fromInclusive, int toExclusive) {
        if (bubbles == null) return 0;
        return AissistantCoreNative.callInt(
                "runtime-orchestrator-rs", "activityWarningCount",
                bubbles.toString(), fromInclusive, toExclusive);
    }

    public static String elapsedLabel(long startedAtMs, long endedAtMs, long nowMs) {
        return AissistantCoreNative.callString(
                "runtime-orchestrator-rs", "activityElapsedLabel",
                startedAtMs, endedAtMs, nowMs);
    }

    public static boolean shouldCollapse(Counts counts) {
        return counts != null && counts.activityBubbles() > 0;
    }

    public static boolean isCollapsedActivityRole(String role, String outcome) {
        return AissistantCoreNative.callBoolean(
                "runtime-orchestrator-rs", "activityIsCollapsedRole", role, outcome);
    }

    private static List<String> jsonStringList(String rawJson) {
        ArrayList<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(rawJson);
            for (int i = 0; i < arr.length(); i++) {
                out.add(arr.optString(i, ""));
            }
        } catch (Throwable ignored) { }
        return out;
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

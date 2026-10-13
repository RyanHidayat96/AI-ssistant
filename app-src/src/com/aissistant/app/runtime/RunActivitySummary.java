package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;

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
        if (bubbles == null) return "";
        int from = Math.max(0, fromInclusive);
        int to = Math.max(from, Math.min(toExclusive, bubbles.length()));
        for (int i = to - 1; i >= from; i--) {
            JSONObject bubble = bubbles.optJSONObject(i);
            if (bubble == null || !ROLE_PROGRESS.equals(bubble.optString("role", ""))) continue;
            String text = bubble.optString("text", "").replaceAll("\\s+", " ").trim();
            if (text.isEmpty()) continue;
            return text.length() <= 220 ? text : text.substring(0, 217).trim() + "…";
        }
        return "";
    }

    /** Any completed transient activity belongs behind the terminal answer. */
    public static boolean shouldCollapse(Counts counts) {
        return counts != null && counts.activityBubbles() > 0;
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

package com.aissistant.app;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Counts the transient part of one agent run. The transcript keeps every raw entry; the UI may
 * collapse these entries behind a single task-activity card after the run ends.
 */
final class RunActivitySummary {

    static final String ROLE_PROGRESS = "agent_progress";
    static final String ROLE_TOOL = "tool";
    static final String ROLE_SUMMARY = "run_activity";

    private RunActivitySummary() { }

    static boolean isActivityRole(String role) {
        return ROLE_PROGRESS.equals(role) || ROLE_TOOL.equals(role);
    }

    static Counts count(JSONArray bubbles, int fromInclusive, int toExclusive) {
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

    /** Avoid adding a control for a one-line task where hiding detail provides no benefit. */
    static boolean shouldCollapse(Counts counts) {
        return counts != null && counts.activityBubbles() >= 3;
    }

    static final class Counts {
        int updates;
        int commands;
        int toolBubbles;

        int activityBubbles() {
            return updates + toolBubbles;
        }
    }
}

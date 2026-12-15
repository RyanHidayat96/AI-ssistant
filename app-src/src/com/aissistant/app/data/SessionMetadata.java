package com.aissistant.app.data;

import org.json.JSONArray;
import org.json.JSONObject;

/** Presentation and draft state live beside, never inside, immutable transcript rows. */
public final class SessionMetadata {
    public static final String KEY = "session_meta";
    private static final int MAX_TAGS = 12;
    private static final int MAX_TAG_CHARS = 40;
    private static final int MAX_DRAFT_CHARS = 16_000;

    private SessionMetadata() { }

    public static JSONObject ensure(JSONObject session) {
        if (session == null) return new JSONObject();
        JSONObject meta = session.optJSONObject(KEY);
        if (meta == null) {
            meta = new JSONObject();
            try { session.put(KEY, meta); } catch (Throwable ignored) { }
        }
        try {
            if (meta.optJSONArray("tags") == null) meta.put("tags", new JSONArray());
            if (!meta.has("pinned")) meta.put("pinned", false);
            if (!meta.has("draft")) meta.put("draft", "");
            if (!meta.has("last_opened_index")) meta.put("last_opened_index", -1);
            if (!meta.has("last_opened_at_ms")) meta.put("last_opened_at_ms", 0L);
            if (!meta.has("selection")) meta.put("selection", -1);
            if (!meta.has("workspace_path")) meta.put("workspace_path", "");
            if (!meta.has("workspace_label")) meta.put("workspace_label", "");
        } catch (Throwable ignored) { }
        return meta;
    }

    public static String workspacePath(JSONObject session) {
        return session == null ? "" : ensure(session).optString("workspace_path", "").trim();
    }

    public static String workspaceLabel(JSONObject session) {
        return session == null ? "" : ensure(session).optString("workspace_label", "").trim();
    }

    public static void setWorkspace(JSONObject session, String path, String label) {
        if (session == null) return;
        try {
            JSONObject meta = ensure(session);
            String cleanPath = path == null ? "" : path.trim();
            String cleanLabel = label == null ? "" : label.trim();
            meta.put("workspace_path", cleanPath);
            meta.put("workspace_label", cleanLabel);
        } catch (Throwable ignored) { }
    }

    public static void clearWorkspace(JSONObject session) {
        setWorkspace(session, "", "");
    }

    public static void setDraft(JSONObject session, String draft) {
        try { ensure(session).put("draft", bounded(draft, MAX_DRAFT_CHARS)); } catch (Throwable ignored) { }
    }

    public static void setPinned(JSONObject session, boolean pinned) {
        try { ensure(session).put("pinned", pinned); } catch (Throwable ignored) { }
    }

    public static void setTags(JSONObject session, JSONArray tags) {
        JSONArray safe = new JSONArray();
        if (tags != null) for (int i = 0; i < tags.length() && safe.length() < MAX_TAGS; i++) {
            String tag = bounded(tags.optString(i, "").trim(), MAX_TAG_CHARS);
            if (!tag.isEmpty()) safe.put(tag);
        }
        try { ensure(session).put("tags", safe); } catch (Throwable ignored) { }
    }

    public static void markOpened(JSONObject session, int bubbleIndex, int selection, long atMs) {
        try {
            JSONObject meta = ensure(session);
            meta.put("last_opened_index", Math.max(-1, bubbleIndex));
            meta.put("selection", Math.max(-1, selection));
            meta.put("last_opened_at_ms", Math.max(0L, atMs));
        } catch (Throwable ignored) { }
    }

    /** Explicit metadata wins; otherwise derive a lightweight state badge from latest activity card. */
    public static String status(JSONObject session) {
        JSONObject meta = ensure(session);
        String explicit = meta.optString("status", "").trim();
        if (!explicit.isEmpty()) return explicit;
        JSONArray bubbles = session == null ? null : session.optJSONArray("bubbles");
        if (bubbles == null) return "";
        for (int i = bubbles.length() - 1; i >= 0; i--) {
            JSONObject row = bubbles.optJSONObject(i);
            if (row == null || !"run_activity".equals(row.optString("role", ""))) continue;
            String outcome = row.optString("outcome", "").trim();
            if (!outcome.isEmpty()) return outcome;
        }
        return "";
    }

    private static String bounded(String value, int max) {
        String text = value == null ? "" : value;
        return text.length() <= max ? text : text.substring(0, max) + "…[truncated]";
    }
}

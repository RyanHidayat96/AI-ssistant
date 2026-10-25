package com.aissistant.app.ui.drawer;

import com.aissistant.app.data.SessionMetadata;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Encapsulates session item metadata for presentation in the slide-out navigation drawer:
 * Title, timestamp, active model badge, message preview snippet, and active selection state.
 */
public final class SessionItem {

    private final String id;
    private final String title;
    private final long updatedAtMs;
    private final String modelLabel;
    private final String previewSnippet;
    private final int bubbleCount;
    private final boolean isActive;
    private final boolean isPinned;
    private final String status;
    private final String tags;

    public SessionItem(String id, String title, long updatedAtMs, String modelLabel,
                       String previewSnippet, int bubbleCount, boolean isActive) {
        this(id, title, updatedAtMs, modelLabel, previewSnippet, bubbleCount, isActive, false, "", "");
    }

    public SessionItem(String id, String title, long updatedAtMs, String modelLabel,
                       String previewSnippet, int bubbleCount, boolean isActive,
                       boolean isPinned, String status, String tags) {
        this.id = id == null || id.trim().isEmpty() ? "sess_" + System.currentTimeMillis() : id.trim();
        this.title = title == null || title.trim().isEmpty() ? "New Chat" : title.trim();
        this.updatedAtMs = updatedAtMs > 0 ? updatedAtMs : System.currentTimeMillis();
        this.modelLabel = modelLabel == null ? "" : modelLabel.trim();
        this.previewSnippet = previewSnippet == null ? "" : previewSnippet.trim();
        this.bubbleCount = Math.max(0, bubbleCount);
        this.isActive = isActive;
        this.isPinned = isPinned;
        this.status = status == null ? "" : status.trim();
        this.tags = tags == null ? "" : tags.trim();
    }

    public String id() { return id; }
    public String title() { return title; }
    public long updatedAtMs() { return updatedAtMs; }
    public String modelLabel() { return modelLabel; }
    public String previewSnippet() { return previewSnippet; }
    public int bubbleCount() { return bubbleCount; }
    public boolean isActive() { return isActive; }
    public boolean isPinned() { return isPinned; }
    public String status() { return status; }
    public String tags() { return tags; }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("title", title);
            o.put("updated", updatedAtMs);
            o.put("model", modelLabel);
            o.put("preview", previewSnippet);
            o.put("bubble_count", bubbleCount);
            o.put("is_active", isActive);
            o.put("is_pinned", isPinned);
            o.put("status", status);
            o.put("tags", tags);
        } catch (JSONException ignored) { }
        return o;
    }

    public static SessionItem fromJson(JSONObject o, String currentActiveId) {
        if (o == null) return new SessionItem("", "New Chat", 0L, "", "", 0, false);
        String sid = o.optString("id", "");
        boolean active = sid.equals(currentActiveId);
        JSONArray bubbles = o.optJSONArray("bubbles");
        int count = bubbles != null ? bubbles.length() : 0;

        String preview = "";
        if (bubbles != null && bubbles.length() > 0) {
            JSONObject last = bubbles.optJSONObject(bubbles.length() - 1);
            if (last != null) {
                preview = last.optString("text", "").replace("\n", " ").trim();
                if (preview.length() > 80) preview = preview.substring(0, 80) + "...";
            }
        }
        JSONObject meta = o.optJSONObject(SessionMetadata.KEY);
        if (meta == null) meta = new JSONObject();
        JSONArray tags = meta.optJSONArray("tags");

        return new SessionItem(
                sid,
                o.optString("title", "New Chat"),
                o.optLong("updated", o.optLong("t", 0L)),
                o.optString("model", ""),
                preview,
                count,
                active,
                meta.optBoolean("pinned", false),
                SessionMetadata.status(o),
                tags == null ? "" : tags.toString()
        );
    }
}

package com.aissistant.app.ui.drawer;

import org.json.JSONException;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

/**
 * Navigation drawer session item DTO backed by Rust {@code aissistant-ui} normalization.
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
    private final String workspacePath;
    private final String workspaceLabel;

    public SessionItem(String id, String title, long updatedAtMs, String modelLabel,
                       String previewSnippet, int bubbleCount, boolean isActive) {
        this(id, title, updatedAtMs, modelLabel, previewSnippet, bubbleCount, isActive, false, "", "", "", "");
    }

    public SessionItem(String id, String title, long updatedAtMs, String modelLabel,
                       String previewSnippet, int bubbleCount, boolean isActive,
                       boolean isPinned, String status, String tags) {
        this(id, title, updatedAtMs, modelLabel, previewSnippet, bubbleCount, isActive, isPinned, status, tags, "", "");
    }

    public SessionItem(String id, String title, long updatedAtMs, String modelLabel,
                       String previewSnippet, int bubbleCount, boolean isActive,
                       boolean isPinned, String status, String tags,
                       String workspacePath, String workspaceLabel) {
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
        this.workspacePath = workspacePath == null ? "" : workspacePath.trim();
        this.workspaceLabel = workspaceLabel == null ? "" : workspaceLabel.trim();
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
    public String workspacePath() { return workspacePath; }
    public String workspaceLabel() { return workspaceLabel; }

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
            o.put("workspace_path", workspacePath);
            o.put("workspace_label", workspaceLabel);
        } catch (JSONException ignored) { }
        return o;
    }

    public static SessionItem fromJson(JSONObject o, String currentActiveId) {
        if (o == null) return new SessionItem("", "New Chat", 0L, "", "", 0, false);
        String raw = NativeCore.callString(
                "ui.inline_markdown", "parseSessionItem",
                o.toString(), currentActiveId == null ? "" : currentActiveId);
        try {
            JSONObject d = new JSONObject(raw);
            return new SessionItem(
                    d.optString("id", ""),
                    d.optString("title", "New Chat"),
                    d.optLong("updatedAtMs", 0L),
                    d.optString("modelLabel", ""),
                    d.optString("previewSnippet", ""),
                    d.optInt("bubbleCount", 0),
                    d.optBoolean("isActive", false),
                    d.optBoolean("isPinned", false),
                    d.optString("status", ""),
                    d.optString("tags", ""),
                    d.optString("workspacePath", ""),
                    d.optString("workspaceLabel", "")
            );
        } catch (Throwable ignored) {
            return new SessionItem("", "New Chat", 0L, "", "", 0, false);
        }
    }
}

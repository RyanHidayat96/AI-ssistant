package com.aissistant.app.ui.model;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.regex.Pattern;

/**
 * Unified model representing a single chat bubble item in the AI-ssistant conversation UI.
 * Encapsulates role, text, rich elements (code blocks, tables, thinking), and streaming state.
 */
public final class UiMessageItem {

    public static final String ROLE_USER = "user";
    public static final String ROLE_ASSISTANT = "assistant";
    public static final String ROLE_TOOL = "tool";
    public static final String ROLE_NOTE = "note";
    public static final String ROLE_PROGRESS = "agent_progress";

    private static final Pattern CODE_FENCE_PATTERN = Pattern.compile("(?s)```[a-zA-Z0-9_-]*\\n.*?(?:```|$)");
    private static final Pattern TABLE_PATTERN = Pattern.compile("(?m)^\\|.+?\\|[ \\t]*$\\r?\\n\\|[ \\t]*:?[-]+:?[ \\t]*(?:\\|[ \\t]*:?[-]+:?[ \\t]*)*\\|[ \\t]*$");

    private final String id;
    private final String role;
    private final String rawText;
    private final long timestampMs;
    private final boolean isStreaming;
    private final String modelLabel;
    private final String thinkingContent;
    private final boolean hasCodeBlocks;
    private final boolean hasTables;
    private final boolean hasThinking;
    private final JSONObject metadata;

    public UiMessageItem(String id, String role, String rawText, long timestampMs,
                         boolean isStreaming, String modelLabel, String thinkingContent,
                         JSONObject metadata) {
        this.id = id == null || id.trim().isEmpty() ? "msg_" + System.currentTimeMillis() : id.trim();
        this.role = role == null ? ROLE_NOTE : role.trim().toLowerCase();
        this.rawText = rawText == null ? "" : rawText;
        this.timestampMs = timestampMs > 0 ? timestampMs : System.currentTimeMillis();
        this.isStreaming = isStreaming;
        this.modelLabel = modelLabel == null ? "" : modelLabel.trim();
        this.thinkingContent = thinkingContent == null ? "" : thinkingContent.trim();
        this.hasCodeBlocks = CODE_FENCE_PATTERN.matcher(this.rawText).find();
        this.hasTables = TABLE_PATTERN.matcher(this.rawText).find();
        this.hasThinking = !this.thinkingContent.isEmpty() || this.rawText.contains("<think>");
        this.metadata = metadata == null ? new JSONObject() : metadata;
    }

    public String id() { return id; }
    public String role() { return role; }
    public String rawText() { return rawText; }
    public long timestampMs() { return timestampMs; }
    public boolean isStreaming() { return isStreaming; }
    public String modelLabel() { return modelLabel; }
    public String thinkingContent() { return thinkingContent; }
    public boolean hasCodeBlocks() { return hasCodeBlocks; }
    public boolean hasTables() { return hasTables; }
    public boolean hasThinking() { return hasThinking; }
    public JSONObject metadata() { return metadata; }

    public boolean isUser() {
        return ROLE_USER.equals(role);
    }

    public boolean isAssistant() {
        return ROLE_ASSISTANT.equals(role);
    }

    public boolean isToolOrProgress() {
        return ROLE_TOOL.equals(role) || ROLE_PROGRESS.equals(role);
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("role", role);
            o.put("text", rawText);
            o.put("t", timestampMs);
            o.put("streaming", isStreaming);
            o.put("model", modelLabel);
            o.put("thinking", thinkingContent);
            o.put("has_code", hasCodeBlocks);
            o.put("has_tables", hasTables);
            o.put("has_thinking", hasThinking);
            o.put("metadata", metadata);
        } catch (JSONException ignored) { }
        return o;
    }

    public static UiMessageItem fromJson(JSONObject o) {
        if (o == null) return new UiMessageItem("", ROLE_NOTE, "", 0, false, "", "", null);
        return new UiMessageItem(
                o.optString("id", ""),
                o.optString("role", ROLE_NOTE),
                o.optString("text", ""),
                o.optLong("t", 0),
                o.optBoolean("streaming", false),
                o.optString("model", ""),
                o.optString("thinking", ""),
                o.optJSONObject("metadata")
        );
    }
}

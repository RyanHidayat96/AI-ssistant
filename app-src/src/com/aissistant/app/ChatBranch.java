package com.aissistant.app;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Transcript branching and multi-variant response tree helpers.
 * Keeps destructive user-edit branch helper {@link #beforeEditedUser} backward-compatible
 * while supporting ChatGPT-style non-destructive variants (< 1/N >) and session forks.
 */
public final class ChatBranch {
    private ChatBranch() { }

    /** Returns every turn before the edited user message, or null if the visible message changed. */
    public static JSONArray beforeEditedUser(JSONArray bubbles, int editedIndex, String expectedText) {
        if (bubbles == null || editedIndex < 0 || editedIndex >= bubbles.length()) return null;
        JSONObject edited = bubbles.optJSONObject(editedIndex);
        if (edited == null || !"user".equals(edited.optString("role", ""))
                || !same(expectedText, edited.optString("text", ""))) return null;
        JSONArray branch = new JSONArray();
        for (int i = 0; i < editedIndex; i++) {
            JSONObject row = bubbles.optJSONObject(i);
            if (row != null) branch.put(row);
        }
        return branch;
    }

    /** Records a regenerated assistant response variant non-destructively and makes it active. */
    public static boolean recordVariant(JSONObject assistantBubble, String newText,
                                        String newReasoning, long thinkingMs, String modelLabel) {
        if (assistantBubble == null) return false;
        try {
            JSONArray variants = assistantBubble.optJSONArray("variants");
            if (variants == null || variants.length() == 0) {
                variants = new JSONArray();
                JSONObject v0 = new JSONObject();
                v0.put("text", assistantBubble.optString("text", ""));
                if (!assistantBubble.optString("reasoning", "").isEmpty()) {
                    v0.put("reasoning", assistantBubble.optString("reasoning", ""));
                }
                if (assistantBubble.optLong("thinking_ms", 0L) > 0L) {
                    v0.put("thinking_ms", assistantBubble.optLong("thinking_ms", 0L));
                }
                if (!assistantBubble.optString("model", "").isEmpty()) {
                    v0.put("model", assistantBubble.optString("model", ""));
                }
                v0.put("t", assistantBubble.optLong("t", System.currentTimeMillis()));
                variants.put(v0);
                assistantBubble.put("variants", variants);
            }
            JSONObject next = new JSONObject();
            long now = System.currentTimeMillis();
            next.put("text", newText == null ? "" : newText);
            if (newReasoning != null && !newReasoning.isEmpty()) next.put("reasoning", newReasoning);
            if (thinkingMs > 0L) next.put("thinking_ms", thinkingMs);
            if (modelLabel != null && !modelLabel.isEmpty()) next.put("model", modelLabel);
            next.put("t", now);
            variants.put(next);
            return selectVariant(assistantBubble, variants.length() - 1);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Switches the active variant index and synchronizes top-level bubble fields. */
    public static boolean selectVariant(JSONObject assistantBubble, int index) {
        if (assistantBubble == null) return false;
        JSONArray variants = assistantBubble.optJSONArray("variants");
        if (variants == null || index < 0 || index >= variants.length()) return false;
        JSONObject chosen = variants.optJSONObject(index);
        if (chosen == null) return false;
        try {
            assistantBubble.put("active_variant", index);
            assistantBubble.put("text", chosen.optString("text", ""));
            if (chosen.has("reasoning")) assistantBubble.put("reasoning", chosen.optString("reasoning", ""));
            else assistantBubble.remove("reasoning");
            if (chosen.has("thinking_ms")) assistantBubble.put("thinking_ms", chosen.optLong("thinking_ms", 0L));
            else assistantBubble.remove("thinking_ms");
            if (chosen.has("model")) assistantBubble.put("model", chosen.optString("model", ""));
            else assistantBubble.remove("model");
            if (chosen.optLong("t", 0L) > 0L) assistantBubble.put("t", chosen.optLong("t", 0L));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static int variantCount(JSONObject assistantBubble) {
        if (assistantBubble == null) return 1;
        JSONArray variants = assistantBubble.optJSONArray("variants");
        return variants == null || variants.length() == 0 ? 1 : variants.length();
    }

    public static int activeVariantIndex(JSONObject assistantBubble) {
        if (assistantBubble == null) return 0;
        int count = variantCount(assistantBubble);
        int idx = assistantBubble.optInt("active_variant", 0);
        return Math.max(0, Math.min(count - 1, idx));
    }

    /** Deep-copies transcript bubbles {@code 0..inclusiveEndIndex} for "Branch in new chat". */
    public static JSONArray forkPrefix(JSONArray bubbles, int inclusiveEndIndex) {
        JSONArray out = new JSONArray();
        if (bubbles == null || inclusiveEndIndex < 0) return out;
        int limit = Math.min(inclusiveEndIndex, bubbles.length() - 1);
        for (int i = 0; i <= limit; i++) {
            JSONObject row = bubbles.optJSONObject(i);
            if (row == null) continue;
            try {
                out.put(new JSONObject(row.toString()));
            } catch (Throwable ignored) { }
        }
        return out;
    }

    private static boolean same(String first, String second) {
        return first == null ? second == null || second.isEmpty() : first.equals(second);
    }
}

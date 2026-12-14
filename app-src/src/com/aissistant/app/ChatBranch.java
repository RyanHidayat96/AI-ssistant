package com.aissistant.app;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

/** Thin JNI facade over Rust {@code agent-domain-rs} transcript branching and response variants. */
public final class ChatBranch {
    private ChatBranch() { }

    public static JSONArray beforeEditedUser(JSONArray bubbles, int editedIndex, String expectedText) {
        if (bubbles == null) return null;
        try {
            JSONObject res = new JSONObject(AissistantCoreNative.callString(
                    "agent-domain-rs", "branchBeforeEditedUser",
                    bubbles.toString(), editedIndex, expectedText));
            return res.optBoolean("found", false) ? res.optJSONArray("bubbles") : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean recordVariant(JSONObject assistantBubble, String newText,
                                        String newReasoning, long thinkingMs, String modelLabel) {
        if (assistantBubble == null) return false;
        try {
            JSONObject res = new JSONObject(AissistantCoreNative.callString(
                    "agent-domain-rs", "branchRecordVariant",
                    assistantBubble.toString(), newText, newReasoning, thinkingMs, modelLabel));
            return applyBubbleMutation(assistantBubble, res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean selectVariant(JSONObject assistantBubble, int index) {
        if (assistantBubble == null) return false;
        try {
            JSONObject res = new JSONObject(AissistantCoreNative.callString(
                    "agent-domain-rs", "branchSelectVariant",
                    assistantBubble.toString(), index));
            return applyBubbleMutation(assistantBubble, res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static int variantCount(JSONObject assistantBubble) {
        if (assistantBubble == null) return 1;
        return AissistantCoreNative.callInt(
                "agent-domain-rs", "branchVariantCount", assistantBubble.toString());
    }

    public static int activeVariantIndex(JSONObject assistantBubble) {
        if (assistantBubble == null) return 0;
        return AissistantCoreNative.callInt(
                "agent-domain-rs", "branchActiveVariantIndex", assistantBubble.toString());
    }

    public static JSONArray forkPrefix(JSONArray bubbles, int inclusiveEndIndex) {
        if (bubbles == null || inclusiveEndIndex < 0) return new JSONArray();
        try {
            return new JSONArray(AissistantCoreNative.callString(
                    "agent-domain-rs", "branchForkPrefix",
                    bubbles.toString(), inclusiveEndIndex));
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    private static boolean applyBubbleMutation(JSONObject target, JSONObject res) throws Exception {
        if (!res.optBoolean("ok", false)) return false;
        JSONObject updated = res.optJSONObject("bubble");
        if (updated == null) return false;
        if (updated.has("variants")) target.put("variants", updated.getJSONArray("variants"));
        if (updated.has("active_variant")) target.put("active_variant", updated.getInt("active_variant"));
        target.put("text", updated.optString("text", ""));
        if (updated.has("reasoning")) target.put("reasoning", updated.optString("reasoning", ""));
        else target.remove("reasoning");
        if (updated.has("thinking_ms")) target.put("thinking_ms", updated.getLong("thinking_ms"));
        else target.remove("thinking_ms");
        if (updated.has("model")) target.put("model", updated.optString("model", ""));
        else target.remove("model");
        if (updated.optLong("t", 0L) > 0L) target.put("t", updated.getLong("t"));
        return true;
    }
}

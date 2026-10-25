package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;

/** Immutable per-turn selection context. Later settings changes cannot rewrite a queued turn. */
public final class TurnSnapshot {
    private TurnSnapshot() { }

    public static JSONObject capture(JSONObject model, int reasoning, JSONArray skillIds,
                                     String attachmentPath, String attachmentName, String targetMention) {
        JSONObject out = new JSONObject();
        try {
            out.put("model_id", model == null ? "" : model.optString("id", ""));
            out.put("model_name", model == null ? "" : model.optString("name", ""));
            out.put("provider_id", model == null ? "" : model.optString("providerId", ""));
            out.put("reasoning", Math.max(0, reasoning));
            out.put("skill_ids", skillIds == null ? new JSONArray() : new JSONArray(skillIds.toString()));
            out.put("attachment_path", UntrustedDataBoundary.redactSensitiveData(attachmentPath == null ? "" : attachmentPath));
            out.put("attachment_name", UntrustedDataBoundary.redactSensitiveData(attachmentName == null ? "" : attachmentName));
            out.put("target_mention", UntrustedDataBoundary.redactSensitiveData(targetMention == null ? "" : targetMention));
            out.put("captured_at_ms", System.currentTimeMillis());
        } catch (Throwable ignored) { }
        return out;
    }
}

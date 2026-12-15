package com.aissistant.app.runtime;

import org.json.JSONArray;
import org.json.JSONObject;

/** Immutable per-turn selection context. Later settings changes cannot rewrite a queued turn. */
public final class TurnSnapshot {
    private TurnSnapshot() { }

    public static JSONObject capture(JSONObject model, int reasoning, JSONArray skillIds,
                                     String attachmentPath, String attachmentName, String targetMention) {
        JSONArray attachments = new JSONArray();
        String p = attachmentPath == null ? "" : attachmentPath.trim();
        String n = attachmentName == null ? "" : attachmentName.trim();
        if (!p.isEmpty() || !n.isEmpty()) {
            try {
                JSONObject item = new JSONObject();
                item.put("path", p);
                item.put("name", n);
                attachments.put(item);
            } catch (Throwable ignored) { }
        }
        return capture(model, reasoning, skillIds, attachments, targetMention);
    }

    public static JSONObject capture(JSONObject model, int reasoning, JSONArray skillIds,
                                     JSONArray attachments, String targetMention) {
        JSONObject out = new JSONObject();
        try {
            out.put("model_id", model == null ? "" : model.optString("id", ""));
            out.put("model_name", model == null ? "" : model.optString("name", ""));
            out.put("provider_id", model == null ? "" : model.optString("providerId", ""));
            out.put("reasoning", Math.max(0, reasoning));
            out.put("skill_ids", skillIds == null ? new JSONArray() : new JSONArray(skillIds.toString()));
            JSONArray redactedList = new JSONArray();
            String firstPath = "";
            String firstName = "";
            if (attachments != null) {
                for (int i = 0; i < attachments.length(); i++) {
                    JSONObject src = attachments.optJSONObject(i);
                    if (src == null) continue;
                    String p = UntrustedDataBoundary.redactSensitiveData(src.optString("path", ""));
                    String n = UntrustedDataBoundary.redactSensitiveData(src.optString("name", ""));
                    if (firstPath.isEmpty() && !p.isEmpty()) firstPath = p;
                    if (firstName.isEmpty() && !n.isEmpty()) firstName = n;
                    JSONObject copy = new JSONObject();
                    copy.put("path", p);
                    copy.put("name", n);
                    if (src.has("size")) copy.put("size", src.optLong("size", -1L));
                    if (src.has("mime")) copy.put("mime", src.optString("mime", ""));
                    if (src.has("isImage")) copy.put("isImage", src.optBoolean("isImage", false));
                    redactedList.put(copy);
                }
            }
            out.put("attachment_path", firstPath);
            out.put("attachment_name", firstName);
            out.put("attachments", redactedList);
            out.put("target_mention", UntrustedDataBoundary.redactSensitiveData(targetMention == null ? "" : targetMention));
            out.put("captured_at_ms", System.currentTimeMillis());
        } catch (Throwable ignored) { }
        return out;
    }
}

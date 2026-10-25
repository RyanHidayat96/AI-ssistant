package com.aissistant.app.runtime;

import org.json.JSONObject;

import java.util.UUID;

/** Immutable user-control event. Payload is never inferred again from a mutable composer view. */
public final class ComposerIntent {
    public static final String TYPE_SEND = "SEND";
    public static final String TYPE_STEER = "STEER";
    public static final String TYPE_FOLLOW_UP = "FOLLOW_UP";
    public static final String TYPE_STOP = "STOP";
    public static final String TYPE_MANUAL_RETRY = "MANUAL_RETRY";
    public static final String TYPE_RESUME = "RESUME";
    public static final String TYPE_EDIT_FORK = "EDIT_FORK";
    public static final String TYPE_RETRY_PROVIDER = "RETRY_PROVIDER";

    public static final String STATE_QUEUED = "QUEUED";
    public static final String STATE_DISPATCHING = "DISPATCHING";
    public static final String STATE_ACKNOWLEDGED = "ACKNOWLEDGED";
    public static final String STATE_COMPLETED = "COMPLETED";
    public static final String STATE_CANCELLED = "CANCELLED";

    private final String intentId;
    private final String clientMessageId;
    private final String type;
    private final String payload;
    private final JSONObject turnSnapshot;
    private final long createdAtMs;
    private final String state;

    public ComposerIntent(String intentId, String clientMessageId, String type, String payload,
                          JSONObject turnSnapshot, long createdAtMs, String state) {
        this.intentId = safe(intentId, "intent_" + UUID.randomUUID());
        this.clientMessageId = safe(clientMessageId, "msg_" + UUID.randomUUID());
        this.type = safe(type, TYPE_SEND);
        this.payload = UntrustedDataBoundary.redactSensitiveData(payload == null ? "" : payload);
        this.turnSnapshot = copy(turnSnapshot);
        this.createdAtMs = createdAtMs > 0L ? createdAtMs : System.currentTimeMillis();
        this.state = state == null || state.trim().isEmpty() ? STATE_QUEUED : state.trim();
    }

    public static ComposerIntent create(String type, String payload, JSONObject turnSnapshot) {
        return new ComposerIntent("", "", type, payload, turnSnapshot, System.currentTimeMillis(), STATE_QUEUED);
    }

    public String intentId() { return intentId; }
    public String clientMessageId() { return clientMessageId; }
    public String type() { return type; }
    public String payload() { return payload; }
    public JSONObject turnSnapshot() { return copy(turnSnapshot); }
    public long createdAtMs() { return createdAtMs; }
    public String state() { return state; }

    public ComposerIntent withState(String nextState) {
        return new ComposerIntent(intentId, clientMessageId, type, payload, turnSnapshot, createdAtMs, nextState);
    }

    public JSONObject toJson() {
        JSONObject out = new JSONObject();
        try {
            out.put("intent_id", intentId); out.put("client_message_id", clientMessageId);
            out.put("type", type); out.put("payload", payload); out.put("turn_snapshot", turnSnapshot);
            out.put("created_at_ms", createdAtMs); out.put("state", state);
        } catch (Throwable ignored) { }
        return out;
    }

    public static ComposerIntent fromJson(JSONObject json) {
        if (json == null) return create(TYPE_SEND, "", new JSONObject());
        return new ComposerIntent(json.optString("intent_id", ""), json.optString("client_message_id", ""),
                json.optString("type", TYPE_SEND), json.optString("payload", ""),
                json.optJSONObject("turn_snapshot"), json.optLong("created_at_ms", 0L),
                json.optString("state", STATE_QUEUED));
    }

    private static JSONObject copy(JSONObject value) {
        try { return value == null ? new JSONObject() : new JSONObject(value.toString()); }
        catch (Throwable ignored) { return new JSONObject(); }
    }

    private static String safe(String value, String fallback) {
        String out = value == null ? "" : value.trim();
        return out.isEmpty() ? fallback : out;
    }
}

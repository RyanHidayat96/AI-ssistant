package com.aissistant.app.data.run;

import com.aissistant.app.runtime.UntrustedDataBoundary;
import org.json.JSONException;
import org.json.JSONObject;

/** Durable, non-secret ownership record for a target-app operation. */
public final class TargetOperationLease {
    public static final String STATE_NONE = "NONE";
    public static final String STATE_RESERVED = "RESERVED";
    public static final String STATE_ACTIVE = "ACTIVE";
    public static final String STATE_RELEASED = "RELEASED";

    private final String packageName;
    private final int windowId;
    private final String action;
    private final String state;
    private final long acquiredAtMs;
    private final long expiresAtMs;

    public TargetOperationLease(String packageName, int windowId, String action, String state,
                                long acquiredAtMs, long expiresAtMs) {
        this.packageName = packageName != null && packageName.matches("[A-Za-z0-9_.-]{3,255}")
                ? packageName : "";
        this.windowId = Math.max(-1, windowId);
        this.action = safeAction(action);
        this.state = validState(state) ? state : STATE_NONE;
        this.acquiredAtMs = Math.max(0L, acquiredAtMs);
        this.expiresAtMs = Math.max(0L, expiresAtMs);
    }

    public static TargetOperationLease empty() {
        return new TargetOperationLease("", -1, "", STATE_NONE, 0L, 0L);
    }

    public static TargetOperationLease reserve(String packageName, int windowId, String action, long nowMs) {
        return new TargetOperationLease(packageName, windowId, action, STATE_RESERVED, nowMs,
                nowMs + 15_000L);
    }

    public TargetOperationLease activate(String nextAction, long nowMs) {
        return new TargetOperationLease(packageName, windowId, nextAction, STATE_ACTIVE,
                nowMs, nowMs + 12_000L);
    }

    public TargetOperationLease release(long nowMs) {
        return new TargetOperationLease(packageName, windowId, action, STATE_RELEASED,
                acquiredAtMs, Math.max(nowMs, expiresAtMs));
    }

    public boolean isUsable(long nowMs) {
        return !packageName.isEmpty() && (STATE_RESERVED.equals(state) || STATE_ACTIVE.equals(state))
                && (expiresAtMs <= 0L || nowMs <= expiresAtMs);
    }

    public String packageName() { return packageName; }
    public int windowId() { return windowId; }
    public String action() { return action; }
    public String state() { return state; }
    public long acquiredAtMs() { return acquiredAtMs; }
    public long expiresAtMs() { return expiresAtMs; }

    public JSONObject toJson() {
        JSONObject out = new JSONObject();
        try {
            out.put("package_name", packageName);
            out.put("window_id", windowId);
            out.put("action", action);
            out.put("state", state);
            out.put("acquired_at_ms", acquiredAtMs);
            out.put("expires_at_ms", expiresAtMs);
        } catch (JSONException ignored) { }
        return out;
    }

    public static TargetOperationLease fromJson(JSONObject value) {
        if (value == null) return empty();
        return new TargetOperationLease(value.optString("package_name", ""), value.optInt("window_id", -1),
                value.optString("action", ""), value.optString("state", STATE_NONE),
                value.optLong("acquired_at_ms", 0L), value.optLong("expires_at_ms", 0L));
    }

    private static boolean validState(String value) {
        return STATE_NONE.equals(value) || STATE_RESERVED.equals(value)
                || STATE_ACTIVE.equals(value) || STATE_RELEASED.equals(value);
    }

    private static String safeAction(String value) {
        String text = UntrustedDataBoundary.redactSensitiveData(value == null ? "" : value.trim());
        return text.matches("[A-Za-z0-9_.:-]{0,100}") ? text : "";
    }
}

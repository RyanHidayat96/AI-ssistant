package com.aissistant.app.data.run;

import com.aissistant.app.runtime.UntrustedDataBoundary;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Record of a single tool execution with declared effect class and verification state.
 */
public final class ToolInvocation {

    public static final String EFFECT_READ_ONLY = "READ_ONLY";
    public static final String EFFECT_WORKSPACE_MUTATION = "WORKSPACE_MUTATION";
    public static final String EFFECT_SYSTEM_MUTATION = "SYSTEM_MUTATION";
    public static final String EFFECT_NETWORK_EGRESS = "NETWORK_EGRESS";

    public static final String STATE_UNVERIFIED = "UNVERIFIED";
    public static final String STATE_VERIFIED = "VERIFIED";
    public static final String STATE_UNCERTAIN = "UNCERTAIN";
    public static final String STATE_FAILED = "FAILED";

    private final String invocationId;
    private final String toolId;
    private final String effectClass;
    private final String idempotencyKey;
    private final String inputsSummary;
    private final String resultSummary;
    private final String verificationState;
    private final long executedAtMs;
    private final long durationMs;
    private final ToolContract contract;

    public ToolInvocation(String invocationId, String toolId, String effectClass,
                          String idempotencyKey, String inputsSummary, String resultSummary,
                          String verificationState, long executedAtMs, long durationMs) {
        this(invocationId, toolId, effectClass, idempotencyKey, inputsSummary, resultSummary,
                verificationState, executedAtMs, durationMs, ToolContract.legacy(effectClass));
    }

    public ToolInvocation(String invocationId, String toolId, String effectClass,
                          String idempotencyKey, String inputsSummary, String resultSummary,
                          String verificationState, long executedAtMs, long durationMs,
                          ToolContract contract) {
        this.invocationId = invocationId == null ? "" : invocationId;
        this.toolId = toolId == null ? "" : toolId;
        this.effectClass = effectClass == null ? EFFECT_READ_ONLY : effectClass;
        this.idempotencyKey = idempotencyKey == null ? "" : idempotencyKey;
        this.inputsSummary = UntrustedDataBoundary.redactSensitiveData(inputsSummary);
        this.resultSummary = UntrustedDataBoundary.redactSensitiveData(resultSummary);
        this.verificationState = verificationState == null ? STATE_UNVERIFIED : verificationState;
        this.executedAtMs = executedAtMs > 0 ? executedAtMs : System.currentTimeMillis();
        this.durationMs = Math.max(0, durationMs);
        this.contract = contract != null ? contract : ToolContract.legacy(this.effectClass);
    }

    public String invocationId() { return invocationId; }
    public String toolId() { return toolId; }
    public String effectClass() { return effectClass; }
    public String idempotencyKey() { return idempotencyKey; }
    public String inputsSummary() { return inputsSummary; }
    public String resultSummary() { return resultSummary; }
    public String verificationState() { return verificationState; }
    public long executedAtMs() { return executedAtMs; }
    public long durationMs() { return durationMs; }
    public ToolContract contract() { return contract; }

    public boolean isMutating() {
        return !EFFECT_READ_ONLY.equals(effectClass);
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("invocation_id", invocationId);
            json.put("tool_id", toolId);
            json.put("effect_class", effectClass);
            json.put("idempotency_key", idempotencyKey);
            json.put("inputs_summary", inputsSummary);
            json.put("result_summary", resultSummary);
            json.put("verification_state", verificationState);
            json.put("executed_at_ms", executedAtMs);
            json.put("duration_ms", durationMs);
            json.put("contract", contract.toJson());
        } catch (JSONException ignored) { }
        return json;
    }

    public static ToolInvocation fromJson(JSONObject json) {
        if (json == null) return new ToolInvocation("", "", EFFECT_READ_ONLY, "", "", "", STATE_FAILED, 0L, 0L);
        return new ToolInvocation(
                json.optString("invocation_id", ""),
                json.optString("tool_id", ""),
                json.optString("effect_class", EFFECT_READ_ONLY),
                json.optString("idempotency_key", ""),
                json.optString("inputs_summary", ""),
                json.optString("result_summary", ""),
                json.optString("verification_state", STATE_UNVERIFIED),
                json.optLong("executed_at_ms", 0L),
                json.optLong("duration_ms", 0L),
                ToolContract.fromJson(json.optJSONObject("contract"),
                        json.optString("effect_class", EFFECT_READ_ONLY))
        );
    }
}

package com.aissistant.app.data.run;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Immutable contract snapshot for one tool invocation.
 *
 * <p>It describes execution policy, not model instructions. Keeping this with an invocation
 * lets exports and recovery explain how a tool was expected to behave even after registry code
 * changes in a later app release.</p>
 */
public final class ToolContract {
    public static final String VERSION = "tool-contract/v1";
    public static final String AVAILABILITY_DECLARED = "DECLARED_RUNTIME_CHECK";
    public static final String IDEMPOTENCY_NONE = "NONE";
    public static final String IDEMPOTENCY_KEY_REQUIRED = "KEY_REQUIRED_FOR_EFFECT";

    private final String version;
    private final String inputSchemaRef;
    private final String outputSchemaRef;
    private final String effectClass;
    private final String idempotencyBehavior;
    private final String source;
    private final String availability;
    private final long timeoutMs;
    private final int outputCapChars;
    private final boolean evidenceRequired;
    private final String remediation;

    public ToolContract(String version, String inputSchemaRef, String outputSchemaRef,
                        String effectClass, String idempotencyBehavior, String source,
                        String availability, long timeoutMs, int outputCapChars,
                        boolean evidenceRequired, String remediation) {
        this.version = blank(version, VERSION);
        this.inputSchemaRef = blank(inputSchemaRef, "builtin");
        this.outputSchemaRef = blank(outputSchemaRef, "redacted-bounded-evidence/v1");
        this.effectClass = blank(effectClass, ToolInvocation.EFFECT_READ_ONLY);
        this.idempotencyBehavior = blank(idempotencyBehavior, IDEMPOTENCY_NONE);
        this.source = blank(source, "unknown");
        this.availability = blank(availability, AVAILABILITY_DECLARED);
        this.timeoutMs = Math.max(1_000L, timeoutMs);
        this.outputCapChars = Math.max(1_024, outputCapChars);
        this.evidenceRequired = evidenceRequired;
        this.remediation = remediation == null ? "" : remediation.trim();
    }

    public String version() { return version; }
    public String inputSchemaRef() { return inputSchemaRef; }
    public String outputSchemaRef() { return outputSchemaRef; }
    public String effectClass() { return effectClass; }
    public String idempotencyBehavior() { return idempotencyBehavior; }
    public String source() { return source; }
    public String availability() { return availability; }
    public long timeoutMs() { return timeoutMs; }
    public int outputCapChars() { return outputCapChars; }
    public boolean evidenceRequired() { return evidenceRequired; }
    public String remediation() { return remediation; }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("version", version);
            json.put("input_schema_ref", inputSchemaRef);
            json.put("output_schema_ref", outputSchemaRef);
            json.put("effect_class", effectClass);
            json.put("idempotency_behavior", idempotencyBehavior);
            json.put("source", source);
            json.put("availability", availability);
            json.put("timeout_ms", timeoutMs);
            json.put("output_cap_chars", outputCapChars);
            json.put("evidence_required", evidenceRequired);
            json.put("remediation", remediation);
        } catch (JSONException ignored) { }
        return json;
    }

    public static ToolContract fromJson(JSONObject json, String fallbackEffectClass) {
        if (json == null) return legacy(fallbackEffectClass);
        return new ToolContract(json.optString("version", VERSION),
                json.optString("input_schema_ref", "builtin"),
                json.optString("output_schema_ref", "redacted-bounded-evidence/v1"),
                json.optString("effect_class", fallbackEffectClass),
                json.optString("idempotency_behavior", IDEMPOTENCY_NONE),
                json.optString("source", "unknown"),
                json.optString("availability", AVAILABILITY_DECLARED),
                json.optLong("timeout_ms", 30_000L), json.optInt("output_cap_chars", 32_000),
                json.optBoolean("evidence_required", false), json.optString("remediation", ""));
    }

    public static ToolContract legacy(String effectClass) {
        return new ToolContract("legacy", "unknown", "unknown", effectClass,
                IDEMPOTENCY_NONE, "legacy-record", AVAILABILITY_DECLARED,
                30_000L, 32_000, false, "Revalidate tool contract against current registry.");
    }

    private static String blank(String value, String fallback) {
        String normalized = value == null ? "" : value.trim();
        return normalized.isEmpty() ? fallback : normalized;
    }
}

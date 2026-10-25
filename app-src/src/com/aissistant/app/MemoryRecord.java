package com.aissistant.app;

import com.aissistant.app.runtime.UntrustedDataBoundary;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;

/**
 * Small reusable-memory envelope. It deliberately stores a claim plus its lifecycle metadata,
 * never raw transcript or tool output. Session checkpoints and evidence remain in their own
 * durable stores because they have different retention and retrieval rules.
 */
final class MemoryRecord {
    static final String TIER_DEVICE_FACT = "DEVICE_FACT";
    static final String TIER_TOOL_CAPABILITY = "TOOL_CAPABILITY";
    static final String TIER_USER_APPROVED_LEARNING = "USER_APPROVED_LEARNING";

    static final String SCOPE_DEVICE = "DEVICE";
    static final String SCOPE_SHARED_TOOL_CACHE = "SHARED_TOOL_CACHE";
    static final String SCOPE_USER = "USER";

    static final String CONFIDENCE_LOW = "LOW";
    static final String CONFIDENCE_MEDIUM = "MEDIUM";
    static final String CONFIDENCE_HIGH = "HIGH";

    static final String FRESHNESS_STABLE = "STABLE";
    static final String FRESHNESS_VOLATILE = "VOLATILE";

    final String id;
    final String tier;
    final String summary;
    final String provenance;
    final String scope;
    final String confidence;
    final String freshness;
    final long createdAtMs;
    final long expiresAtMs;
    final long invalidatedAtMs;

    MemoryRecord(String id, String tier, String summary, String provenance, String scope,
                 String confidence, String freshness, long createdAtMs, long expiresAtMs,
                 long invalidatedAtMs) {
        this.id = validId(id) ? id : "mem_" + UUID.randomUUID().toString().replace("-", "");
        this.tier = allowed(tier, TIER_DEVICE_FACT, TIER_TOOL_CAPABILITY, TIER_USER_APPROVED_LEARNING)
                ? tier : TIER_USER_APPROVED_LEARNING;
        this.summary = UntrustedDataBoundary.redactSensitiveData(summary == null ? "" : summary.trim());
        this.provenance = safeLabel(provenance, "UNKNOWN");
        this.scope = allowed(scope, SCOPE_DEVICE, SCOPE_SHARED_TOOL_CACHE, SCOPE_USER)
                ? scope : SCOPE_DEVICE;
        this.confidence = allowed(confidence, CONFIDENCE_LOW, CONFIDENCE_MEDIUM, CONFIDENCE_HIGH)
                ? confidence : CONFIDENCE_MEDIUM;
        this.freshness = allowed(freshness, FRESHNESS_STABLE, FRESHNESS_VOLATILE)
                ? freshness : FRESHNESS_VOLATILE;
        this.createdAtMs = createdAtMs > 0L ? createdAtMs : System.currentTimeMillis();
        this.expiresAtMs = Math.max(0L, expiresAtMs);
        this.invalidatedAtMs = Math.max(0L, invalidatedAtMs);
    }

    static MemoryRecord durableLearning(String summary) {
        return new MemoryRecord("", TIER_USER_APPROVED_LEARNING, summary,
                "EXPLICIT_SAVE_LEARNING_TOOL", SCOPE_USER, CONFIDENCE_HIGH,
                FRESHNESS_STABLE, System.currentTimeMillis(), 0L, 0L);
    }

    static MemoryRecord deviceFact(String summary, String provenance, long expiryMs) {
        return new MemoryRecord("", TIER_DEVICE_FACT, summary, provenance, SCOPE_DEVICE,
                CONFIDENCE_HIGH, expiryMs > 0L ? FRESHNESS_VOLATILE : FRESHNESS_STABLE,
                System.currentTimeMillis(), expiryMs, 0L);
    }

    boolean reusableAt(long nowMs) {
        return !summary.isEmpty() && invalidatedAtMs <= 0L && (expiresAtMs <= 0L || nowMs <= expiresAtMs);
    }

    MemoryRecord invalidate(long nowMs) {
        return new MemoryRecord(id, tier, summary, provenance, scope, confidence, freshness,
                createdAtMs, expiresAtMs, Math.max(1L, nowMs));
    }

    JSONObject toJson() {
        JSONObject row = new JSONObject();
        try {
            row.put("id", id);
            row.put("tier", tier);
            row.put("summary", summary);
            // Retain legacy timestamp for old readers and exports.
            row.put("t", createdAtMs);
            row.put("provenance", provenance);
            row.put("scope", scope);
            row.put("confidence", confidence);
            row.put("freshness", freshness);
            row.put("created_at_ms", createdAtMs);
            row.put("expires_at_ms", expiresAtMs);
            row.put("invalidated_at_ms", invalidatedAtMs);
        } catch (JSONException ignored) { }
        return row;
    }

    static MemoryRecord fromJson(JSONObject row) {
        if (row == null) return new MemoryRecord("", "", "", "", "", "", "", 0L, 0L, 0L);
        return new MemoryRecord(row.optString("id", ""),
                row.optString("tier", TIER_USER_APPROVED_LEARNING), row.optString("summary", ""),
                row.optString("provenance", "LEGACY_LEARNING"), row.optString("scope", SCOPE_USER),
                row.optString("confidence", CONFIDENCE_MEDIUM), row.optString("freshness", FRESHNESS_STABLE),
                row.optLong("created_at_ms", row.optLong("t", 0L)), row.optLong("expires_at_ms", 0L),
                row.optLong("invalidated_at_ms", 0L));
    }

    String contextLine() {
        return "[" + tier + "; " + scope + "; " + confidence + "; " + freshness
                + "; source=" + provenance + "] " + summary;
    }

    private static boolean validId(String value) {
        return value != null && value.matches("mem_[A-Za-z0-9_-]{8,80}");
    }

    private static boolean allowed(String value, String a, String b, String c) {
        return a.equals(value) || b.equals(value) || c.equals(value);
    }

    private static boolean allowed(String value, String a, String b) {
        return a.equals(value) || b.equals(value);
    }

    private static String safeLabel(String value, String fallback) {
        String text = value == null ? "" : value.trim();
        return text.matches("[A-Z0-9_./-]{1,80}") ? text : fallback;
    }
}

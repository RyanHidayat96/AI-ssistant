package com.aissistant.app.data.run;

import com.aissistant.app.runtime.UntrustedDataBoundary;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Append-only structured event recording transitions in an agent task run.
 */
public final class RunEvent {

    public static final String TYPE_RUN_STARTED = "RUN_STARTED";
    public static final String TYPE_PLAN_UPDATED = "PLAN_UPDATED";
    public static final String TYPE_STEP_STARTED = "STEP_STARTED";
    public static final String TYPE_STEP_COMPLETED = "STEP_COMPLETED";
    public static final String TYPE_TOOL_ATTEMPT = "TOOL_ATTEMPT";
    public static final String TYPE_TOOL_RESULT = "TOOL_RESULT";
    public static final String TYPE_EVIDENCE_CAPTURED = "EVIDENCE_CAPTURED";
    public static final String TYPE_ATTACHMENT_CAPTURED = "ATTACHMENT_CAPTURED";
    public static final String TYPE_MEDIA_CAPTURED = "MEDIA_CAPTURED";
    public static final String TYPE_SCREENSHOT_CAPTURED = "SCREENSHOT_CAPTURED";
    public static final String TYPE_COMMAND_CHUNK = "COMMAND_CHUNK";
    public static final String TYPE_WORKSPACE_CHANGED = "WORKSPACE_CHANGED";
    public static final String TYPE_DIFF_READY = "DIFF_READY";
    public static final String TYPE_ARTIFACT_PRODUCED = "ARTIFACT_PRODUCED";
    public static final String TYPE_CATALOG_PROBED = "CATALOG_PROBED";
    public static final String TYPE_INTEGRATION_LIFECYCLE = "INTEGRATION_LIFECYCLE";
    public static final String TYPE_NOTIFICATION_STATE = "NOTIFICATION_STATE";
    public static final String TYPE_AUTOMATION_STATE = "AUTOMATION_STATE";
    public static final String TYPE_TARGET_LEASE = "TARGET_LEASE";
    public static final String TYPE_BORDER_STATE = "BORDER_STATE";
    public static final String TYPE_REPAIR = "REPAIR";
    public static final String TYPE_MIGRATION = "MIGRATION";
    public static final String TYPE_CLEANUP = "CLEANUP";
    public static final String TYPE_RECOVERY_SCHEDULED = "RECOVERY_SCHEDULED";
    public static final String TYPE_INTENT_ENQUEUED = "INTENT_ENQUEUED";
    public static final String TYPE_INTENT_DISPATCHED = "INTENT_DISPATCHED";
    public static final String TYPE_INTENT_ACKNOWLEDGED = "INTENT_ACKNOWLEDGED";
    public static final String TYPE_INTENT_CANCELLED = "INTENT_CANCELLED";
    public static final String TYPE_RUN_STOPPED = "RUN_STOPPED";
    public static final String TYPE_RUN_PAUSED = "RUN_PAUSED";
    public static final String TYPE_RUN_BLOCKED = "RUN_BLOCKED";
    public static final String TYPE_RUN_COMPLETED = "RUN_COMPLETED";

    public static final String TYPE_RUN_FAILED = "RUN_FAILED";

    public static final String VISIBILITY_VISIBLE = "VISIBLE";
    public static final String VISIBILITY_INTERNAL = "INTERNAL";
    public static final String EFFECT_NONE = "NONE";

    public static final String REDACTION_CLEAN = "CLEAN";
    public static final String REDACTION_REDACTED = "REDACTED";
    public static final String PROFILE_SCOPE_DEVICE_DEFAULT = "device:default";

    private final String eventId;
    private final String runId;
    private final String turnId;
    private final long epoch;
    private final long sequence;
    private final long timestampMs;
    private final String eventType;
    private final int payloadVersion;
    private final String visibility;
    private final String effectClass;
    private final String correlationId;
    private final String causationId;
    private final String idempotencyKey;
    private final String profileScope;
    private final String payloadRef;
    private final long terminalRevision;
    private final String source;
    private final String payloadSummary;
    private final String evidenceHandle;
    private final String redactionStatus;

    public RunEvent(long sequence, long timestampMs, String eventType, String source,
                    String payloadSummary, String evidenceHandle, String redactionStatus) {
        this(legacyEventId(sequence, timestampMs, eventType), "", "", 0L, sequence, timestampMs,
                eventType, 1, VISIBILITY_VISIBLE, EFFECT_NONE, "", "", "", 0L,
                source, payloadSummary, evidenceHandle, redactionStatus);
    }

    public RunEvent(String eventId, String runId, String turnId, long epoch, long sequence,
                    long timestampMs, String eventType, int payloadVersion, String visibility,
                    String effectClass, String correlationId, String causationId,
                    String idempotencyKey, long terminalRevision, String source,
                    String payloadSummary, String evidenceHandle, String redactionStatus) {
        this(eventId, runId, turnId, epoch, sequence, timestampMs, eventType, payloadVersion,
                visibility, effectClass, correlationId, causationId, idempotencyKey,
                PROFILE_SCOPE_DEVICE_DEFAULT, "", terminalRevision, source, payloadSummary,
                evidenceHandle, redactionStatus);
    }

    public RunEvent(String eventId, String runId, String turnId, long epoch, long sequence,
                    long timestampMs, String eventType, int payloadVersion, String visibility,
                    String effectClass, String correlationId, String causationId,
                    String idempotencyKey, String profileScope, String payloadRef,
                    long terminalRevision, String source, String payloadSummary,
                    String evidenceHandle, String redactionStatus) {
        this.eventId = safeId(eventId, legacyEventId(sequence, timestampMs, eventType));
        this.runId = UntrustedDataBoundary.redactSensitiveData(runId);
        this.turnId = UntrustedDataBoundary.redactSensitiveData(turnId);
        this.epoch = Math.max(0L, epoch);
        this.sequence = sequence;
        this.timestampMs = timestampMs > 0 ? timestampMs : System.currentTimeMillis();
        this.eventType = eventType == null ? "EVENT" : eventType;
        this.payloadVersion = Math.max(1, payloadVersion);
        this.visibility = VISIBILITY_INTERNAL.equals(visibility) ? VISIBILITY_INTERNAL : VISIBILITY_VISIBLE;
        this.effectClass = effectClass == null || effectClass.trim().isEmpty() ? EFFECT_NONE
                : UntrustedDataBoundary.redactSensitiveData(effectClass);
        this.correlationId = UntrustedDataBoundary.redactSensitiveData(correlationId);
        this.causationId = UntrustedDataBoundary.redactSensitiveData(causationId);
        this.idempotencyKey = UntrustedDataBoundary.redactSensitiveData(idempotencyKey);
        this.profileScope = cleanScope(profileScope);
        this.payloadRef = UntrustedDataBoundary.redactSensitiveData(payloadRef);
        this.terminalRevision = Math.max(0L, terminalRevision);
        this.source = source == null ? "runtime" : UntrustedDataBoundary.redactSensitiveData(source);
        this.payloadSummary = UntrustedDataBoundary.redactSensitiveData(payloadSummary);
        this.evidenceHandle = UntrustedDataBoundary.redactSensitiveData(evidenceHandle);
        this.redactionStatus = redactionStatus == null ? REDACTION_CLEAN : redactionStatus;
    }

    public String eventId() { return eventId; }
    public String runId() { return runId; }
    public String turnId() { return turnId; }
    public long epoch() { return epoch; }
    public long sequence() { return sequence; }
    public long timestampMs() { return timestampMs; }
    public String eventType() { return eventType; }
    public int payloadVersion() { return payloadVersion; }
    public String visibility() { return visibility; }
    public String effectClass() { return effectClass; }
    public String correlationId() { return correlationId; }
    public String causationId() { return causationId; }
    public String idempotencyKey() { return idempotencyKey; }
    public String profileScope() { return profileScope; }
    public String payloadRef() { return payloadRef; }
    public long terminalRevision() { return terminalRevision; }
    public String source() { return source; }
    public String payloadSummary() { return payloadSummary; }
    public String evidenceHandle() { return evidenceHandle; }
    public String redactionStatus() { return redactionStatus; }

    public boolean isTerminal() {
        return TYPE_RUN_STOPPED.equals(eventType) || TYPE_RUN_COMPLETED.equals(eventType)
                || TYPE_RUN_PAUSED.equals(eventType) || TYPE_RUN_BLOCKED.equals(eventType)
                || TYPE_RUN_FAILED.equals(eventType);
    }

    public static String canonicalEventId(String runId, long epoch, long sequence) {
        String safeRun = safeId(runId, "run");
        return safeRun + ":e" + Math.max(0L, epoch) + ":s" + Math.max(0L, sequence);
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("event_id", eventId);
            json.put("run_id", runId);
            json.put("turn_id", turnId);
            json.put("epoch", epoch);
            json.put("sequence", sequence);
            json.put("timestamp_ms", timestampMs);
            json.put("event_type", eventType);
            json.put("payload_version", payloadVersion);
            json.put("visibility", visibility);
            json.put("effect_class", effectClass);
            json.put("correlation_id", correlationId);
            json.put("causation_id", causationId);
            json.put("idempotency_key", idempotencyKey);
            json.put("profile_scope", profileScope);
            json.put("payload_ref", payloadRef);
            json.put("terminal_revision", terminalRevision);
            json.put("source", source);
            json.put("payload_summary", payloadSummary);
            json.put("evidence_handle", evidenceHandle);
            json.put("redaction_status", redactionStatus);
        } catch (JSONException ignored) { }
        return json;
    }

    public static RunEvent fromJson(JSONObject json) {
        if (json == null) return new RunEvent(0L, System.currentTimeMillis(), "UNKNOWN", "runtime", "", "", REDACTION_CLEAN);
        long sequence = json.optLong("sequence", 0L);
        long timestamp = json.optLong("timestamp_ms", System.currentTimeMillis());
        String type = json.optString("event_type", "EVENT");
        return new RunEvent(
                json.optString("event_id", legacyEventId(sequence, timestamp, type)),
                json.optString("run_id", ""),
                json.optString("turn_id", ""),
                json.optLong("epoch", 0L),
                sequence,
                timestamp,
                type,
                json.optInt("payload_version", 1),
                json.optString("visibility", VISIBILITY_VISIBLE),
                json.optString("effect_class", EFFECT_NONE),
                json.optString("correlation_id", ""),
                json.optString("causation_id", ""),
                json.optString("idempotency_key", ""),
                json.optString("profile_scope", PROFILE_SCOPE_DEVICE_DEFAULT),
                json.optString("payload_ref", ""),
                json.optLong("terminal_revision", 0L),
                json.optString("source", "runtime"),
                json.optString("payload_summary", ""),
                json.optString("evidence_handle", ""),
                json.optString("redaction_status", REDACTION_CLEAN)
        );
    }

    private static String legacyEventId(long sequence, long timestampMs, String eventType) {
        return "legacy:" + Math.max(0L, sequence) + ":" + Math.max(0L, timestampMs) + ":"
                + safeId(eventType, "EVENT");
    }

    private static String safeId(String value, String fallback) {
        String clean = value == null ? "" : value.trim();
        return clean.isEmpty() ? fallback : clean;
    }

    private static String cleanScope(String value) {
        String scope = UntrustedDataBoundary.redactSensitiveData(value == null ? "" : value.trim());
        return scope.isEmpty() ? PROFILE_SCOPE_DEVICE_DEFAULT : scope;
    }
}

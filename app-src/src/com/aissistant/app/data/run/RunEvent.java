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
    public static final String TYPE_RECOVERY_SCHEDULED = "RECOVERY_SCHEDULED";
    public static final String TYPE_RUN_STOPPED = "RUN_STOPPED";
    public static final String TYPE_RUN_COMPLETED = "RUN_COMPLETED";

    public static final String REDACTION_CLEAN = "CLEAN";
    public static final String REDACTION_REDACTED = "REDACTED";

    private final long sequence;
    private final long timestampMs;
    private final String eventType;
    private final String source;
    private final String payloadSummary;
    private final String evidenceHandle;
    private final String redactionStatus;

    public RunEvent(long sequence, long timestampMs, String eventType, String source,
                    String payloadSummary, String evidenceHandle, String redactionStatus) {
        this.sequence = sequence;
        this.timestampMs = timestampMs > 0 ? timestampMs : System.currentTimeMillis();
        this.eventType = eventType == null ? "EVENT" : eventType;
        this.source = source == null ? "runtime" : UntrustedDataBoundary.redactSensitiveData(source);
        this.payloadSummary = UntrustedDataBoundary.redactSensitiveData(payloadSummary);
        this.evidenceHandle = UntrustedDataBoundary.redactSensitiveData(evidenceHandle);
        this.redactionStatus = redactionStatus == null ? REDACTION_CLEAN : redactionStatus;
    }

    public long sequence() { return sequence; }
    public long timestampMs() { return timestampMs; }
    public String eventType() { return eventType; }
    public String source() { return source; }
    public String payloadSummary() { return payloadSummary; }
    public String evidenceHandle() { return evidenceHandle; }
    public String redactionStatus() { return redactionStatus; }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("sequence", sequence);
            json.put("timestamp_ms", timestampMs);
            json.put("event_type", eventType);
            json.put("source", source);
            json.put("payload_summary", payloadSummary);
            json.put("evidence_handle", evidenceHandle);
            json.put("redaction_status", redactionStatus);
        } catch (JSONException ignored) { }
        return json;
    }

    public static RunEvent fromJson(JSONObject json) {
        if (json == null) return new RunEvent(0L, System.currentTimeMillis(), "UNKNOWN", "runtime", "", "", REDACTION_CLEAN);
        return new RunEvent(
                json.optLong("sequence", 0L),
                json.optLong("timestamp_ms", System.currentTimeMillis()),
                json.optString("event_type", "EVENT"),
                json.optString("source", "runtime"),
                json.optString("payload_summary", ""),
                json.optString("evidence_handle", ""),
                json.optString("redaction_status", REDACTION_CLEAN)
        );
    }
}

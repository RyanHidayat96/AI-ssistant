package com.aissistant.app.data.run;

import org.json.JSONException;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

/**
 * A single discrete step within an execution plan.
 */
public final class PlanStep {

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_IN_PROGRESS = "in_progress";
    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_BLOCKED = "blocked";
    public static final String STATUS_SKIPPED = "skipped";

    private final String id;
    private final String description;
    private final String status;
    private final long startedAtMs;
    private final long completedAtMs;
    private final String verificationEvidenceId;
    private final String successPredicate;
    private final String effectClass;
    private final String fallbackBoundary;

    public PlanStep(String id, String description, String status, long startedAtMs,
                    long completedAtMs, String verificationEvidenceId) {
        this(id, description, status, startedAtMs, completedAtMs, verificationEvidenceId,
                "", RunEvent.EFFECT_NONE, "");
    }

    public PlanStep(String id, String description, String status, long startedAtMs,
                    long completedAtMs, String verificationEvidenceId, String successPredicate,
                    String effectClass, String fallbackBoundary) {
        this.id = id == null ? "" : id;
        this.description = description == null ? "" : description.trim();
        this.status = status == null ? STATUS_PENDING : status;
        this.startedAtMs = startedAtMs;
        this.completedAtMs = completedAtMs;
        this.verificationEvidenceId = verificationEvidenceId == null ? "" : verificationEvidenceId;
        this.successPredicate = successPredicate == null ? "" : successPredicate.trim();
        this.effectClass = effectClass == null || effectClass.trim().isEmpty()
                ? RunEvent.EFFECT_NONE : effectClass.trim();
        this.fallbackBoundary = fallbackBoundary == null ? "" : fallbackBoundary.trim();
    }

    public String id() { return id; }
    public String description() { return description; }
    public String status() { return status; }
    public long startedAtMs() { return startedAtMs; }
    public long completedAtMs() { return completedAtMs; }
    public String verificationEvidenceId() { return verificationEvidenceId; }
    public String successPredicate() { return successPredicate; }
    public String effectClass() { return effectClass; }
    public String fallbackBoundary() { return fallbackBoundary; }

    public PlanStep withStatus(String newStatus, long timestampMs, String evidenceId) {
        long started = STATUS_IN_PROGRESS.equals(newStatus) && startedAtMs <= 0 ? timestampMs : startedAtMs;
        long completed = (STATUS_COMPLETED.equals(newStatus) || STATUS_BLOCKED.equals(newStatus)
                || STATUS_SKIPPED.equals(newStatus)) ? timestampMs : completedAtMs;
        String ev = evidenceId != null && !evidenceId.isEmpty() ? evidenceId : this.verificationEvidenceId;
        return new PlanStep(this.id, this.description, newStatus, started, completed, ev,
                successPredicate, effectClass, fallbackBoundary);
    }

    public static boolean isStepDescriptionWordBounded(String description) {
        if (AissistantCoreNative.canUseNative(description)) {
            return AissistantCoreNative.callBoolean(
                    "data-planstep-rs", "isStepDescriptionWordBounded", description);
        }
        if (description == null || description.trim().isEmpty()) return false;
        String[] words = description.trim().split("\\s+");
        return words.length >= 3 && words.length <= 10;
    }

    public static String normalizeStepDescription(String description, int maxWords) {
        if (AissistantCoreNative.canUseNative(description)) {
            return AissistantCoreNative.callString(
                    "data-planstep-rs", "normalizeStepDescription", description, maxWords);
        }
        if (description == null || description.trim().isEmpty()) return "Perform task step";
        String[] words = description.trim().split("\\s+");
        if (words.length <= maxWords) return description.trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < maxWords; i++) {
            if (i > 0) sb.append(' ');
            sb.append(words[i]);
        }
        return sb.toString();
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("id", id);
            json.put("description", description);
            json.put("status", status);
            json.put("started_at_ms", startedAtMs);
            json.put("completed_at_ms", completedAtMs);
            json.put("verification_evidence_id", verificationEvidenceId);
            json.put("success_predicate", successPredicate);
            json.put("effect_class", effectClass);
            json.put("fallback_boundary", fallbackBoundary);
        } catch (JSONException ignored) { }
        return json;
    }

    public static PlanStep fromJson(JSONObject json) {
        if (json == null) return new PlanStep("", "", STATUS_PENDING, 0L, 0L, "");
        return new PlanStep(
                json.optString("id", ""),
                json.optString("description", ""),
                json.optString("status", STATUS_PENDING),
                json.optLong("started_at_ms", 0L),
                json.optLong("completed_at_ms", 0L),
                json.optString("verification_evidence_id", ""),
                json.optString("success_predicate", ""),
                json.optString("effect_class", RunEvent.EFFECT_NONE),
                json.optString("fallback_boundary", "")
        );
    }
}

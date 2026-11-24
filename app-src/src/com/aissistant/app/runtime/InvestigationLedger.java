package com.aissistant.app.runtime;

import com.aissistant.app.data.run.Evidence;
import rustanything.AissistantCoreNative;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Formats bounded, provenance-preserving evidence for the next model turn
 * and enforces decision-focused investigation stop rules.
 */
public final class InvestigationLedger {
    private static final int OBSERVATION_LIMIT = 2100;
    public static final int MAX_DIAGNOSTIC_PROBES = 5;

    public static final class Finding {
        public final String id;
        public final String fact;
        public final String relationTier;
        public final boolean isBlocker;
        public final boolean provesNextAction;
        public final long timestampMs;

        public Finding(String id, String fact, String relationTier, boolean isBlocker, boolean provesNextAction, long timestampMs) {
            this.id = id == null ? "" : id;
            this.fact = fact == null ? "" : fact;
            this.relationTier = relationTier == null ? Evidence.REL_OBSERVED : relationTier;
            this.isBlocker = isBlocker;
            this.provesNextAction = provesNextAction;
            this.timestampMs = timestampMs;
        }
    }

    private final List<Finding> findings = new ArrayList<>();
    private int diagnosticProbes = 0;

    public InvestigationLedger() { }

    public void recordProbe() {
        diagnosticProbes++;
    }

    public int diagnosticProbes() {
        return diagnosticProbes;
    }

    public void recordFinding(String fact, String relationTier, boolean isBlocker, boolean provesNextAction) {
        String id = "find_" + (findings.size() + 1);
        findings.add(new Finding(id, fact, relationTier, isBlocker, provesNextAction, System.currentTimeMillis()));
    }

    public List<Finding> findings() {
        return Collections.unmodifiableList(findings);
    }

    /**
     * Decision-focused investigation: stop diagnostic probing once a finding establishes
     * the next action, proves a concrete blocker, or hits the probe budget.
     */
    public boolean shouldStopInvestigation() {
        for (Finding f : findings) {
            if (f.isBlocker || f.provesNextAction) return true;
        }
        return diagnosticProbes >= MAX_DIAGNOSTIC_PROBES;
    }

    public String investigationStopGuidance() {
        for (Finding f : findings) {
            if (f.isBlocker) {
                return "A concrete blocker has been proven (" + f.fact + "). Stop diagnostic probing and report the blocker or choose an alternative route.";
            }
            if (f.provesNextAction) {
                return "Sufficient evidence established for next action (" + f.fact + "). Stop inspection and proceed to action.";
            }
        }
        if (diagnosticProbes >= MAX_DIAGNOSTIC_PROBES) {
            return "Diagnostic probing budget reached (" + MAX_DIAGNOSTIC_PROBES + " probes). Stop broad inspection and decide the next action.";
        }
        return "";
    }

    /**
     * Transitions relation tier:
     * HYPOTHESIS -> (verified) -> DERIVED -> (verified) -> DECISION
     */
    public static String transitionTier(String currentTier, boolean verifiedByEvidence) {
        if (AissistantCoreNative.canUseNative(currentTier)) {
            return AissistantCoreNative.callString(
                    "runtime-investigation-rs", "transitionTier", currentTier, verifiedByEvidence);
        }
        if (currentTier == null) return Evidence.REL_OBSERVED;
        if (Evidence.REL_HYPOTHESIS.equals(currentTier)) {
            return verifiedByEvidence ? Evidence.REL_DERIVED : Evidence.REL_HYPOTHESIS;
        }
        if (Evidence.REL_DERIVED.equals(currentTier)) {
            return verifiedByEvidence ? Evidence.REL_DECISION : Evidence.REL_DERIVED;
        }
        return currentTier;
    }

    /**
     * A claim is never accepted as verified without an artifact path, hash, exit code, or explicit verification.
     */
    public static boolean isClaimVerified(String artifactPath, String hash, Integer exitCode, boolean explicitVerified) {
        if (AissistantCoreNative.canUseNative(artifactPath, hash)) {
            return AissistantCoreNative.callBoolean(
                    "runtime-investigation-rs", "isClaimVerified",
                    artifactPath, hash, exitCode, explicitVerified);
        }
        if (explicitVerified) return true;
        if (artifactPath != null && !artifactPath.trim().isEmpty()) return true;
        if (hash != null && hash.trim().length() >= 8) return true;
        if (exitCode != null && exitCode == 0) return true;
        return false;
    }

    /**
     * Labels raw tool output without pretending it proves the requested outcome.
     * Failed or ambiguous output remains UNKNOWN until a fresh check reconciles it.
     */
    public static String modelRecord(String action, String output, String evidenceId) {
        if (AissistantCoreNative.canUseNative(action, output, evidenceId)) {
            return AissistantCoreNative.callString(
                    "runtime-investigation-rs", "modelRecord", action, output, evidenceId);
        }
        String rawAction = compact(action);
        String rawOutput = output == null || output.trim().isEmpty() ? "(no output)" : output.trim();
        boolean failed = TaskRunPolicy.failed(rawOutput);
        String type = failed ? "UNKNOWN" : "OBSERVATION";
        String limitation = failed
                ? "The operation did not establish the requested fact; use a fresh check to observe the current target before replaying an effect."
                : "Raw tool evidence is scoped to this operation and does not by itself prove the requested outcome.";
        StringBuilder record = new StringBuilder(2600);
        record.append("EVIDENCE RECORD\n")
                .append("TYPE: ").append(type).append('\n')
                .append("SOURCE: ").append(rawAction).append('\n')
                .append("OBSERVATION:\n").append(excerpt(rawOutput, OBSERVATION_LIMIT)).append('\n')
                .append("LIMITATIONS: ").append(limitation).append('\n')
                .append("EVIDENCE ID: ").append(evidenceId == null ? "unavailable" : evidenceId).append('\n')
                .append("NEXT DECISION: distinguish what this record proves from what remains unknown; use the smallest next check.");
        return record.toString();
    }

    public static String historicalRecord(String output) {
        if (AissistantCoreNative.canUseNative(output)) {
            return AissistantCoreNative.callString(
                    "runtime-investigation-rs", "historicalRecord", output);
        }
        return excerpt(output == null ? "(no output)" : output, 2400)
                + "\n[HISTORICAL EVIDENCE RETRIEVED: this retrieval was not saved again. "
                + "Use its source facts; do not read evidence of this retrieval.]";
    }

    private static String compact(String value) {
        if (value == null || value.trim().isEmpty()) return "tool action";
        return value.replaceAll("\\s+", " ").trim();
    }

    private static String excerpt(String value, int cap) {
        if (value == null) return "";
        if (value.length() <= cap) return value;
        int half = Math.max(1, cap / 2);
        return value.substring(0, half) + "\n[... " + (value.length() - cap)
                + " characters omitted; read saved evidence for the omitted range ...]\n"
                + value.substring(value.length() - half);
    }
}

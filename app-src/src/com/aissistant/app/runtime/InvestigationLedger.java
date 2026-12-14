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
        if (currentTier == null) return Evidence.REL_OBSERVED;
        return AissistantCoreNative.callString(
                "runtime-investigation-rs", "transitionTier", currentTier, verifiedByEvidence);
    }

    /**
     * A claim is never accepted as verified without an artifact path, hash, exit code, or explicit verification.
     */
    public static boolean isClaimVerified(String artifactPath, String hash, Integer exitCode, boolean explicitVerified) {
        return AissistantCoreNative.callBoolean(
                "runtime-investigation-rs", "isClaimVerified",
                artifactPath == null ? "" : artifactPath,
                hash == null ? "" : hash,
                exitCode,
                explicitVerified);
    }

    /**
     * Labels raw tool output without pretending it proves the requested outcome.
     * Failed or ambiguous output remains UNKNOWN until a fresh check reconciles it.
     */
    public static String modelRecord(String action, String output, String evidenceId) {
        return AissistantCoreNative.callString(
                "runtime-investigation-rs", "modelRecord",
                action == null ? "" : action,
                output == null ? "" : output,
                evidenceId == null ? "unavailable" : evidenceId);
    }

    public static String historicalRecord(String output) {
        return AissistantCoreNative.callString(
                "runtime-investigation-rs", "historicalRecord",
                output == null ? "" : output);
    }
}

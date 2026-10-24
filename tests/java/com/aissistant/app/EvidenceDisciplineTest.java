package com.aissistant.app;

import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.runtime.InvestigationLedger;
import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Phase 5 Exit Proof: Unit tests verifying evidence lifecycle, classification transitions,
 * ledger stop decisions, verification rules, and memory promotion filters.
 */
public final class EvidenceDisciplineTest {

    public static void run() throws Exception {
        testEvidenceLifecycle();
        testClassificationTransitions();
        testLedgerStopDecisions();
        testVerificationRules();
        testMemoryPromotionFilters();
        System.out.println("EvidenceDisciplineTest: PASS");
    }

    /** 1. Evidence lifecycle */
    private static void testEvidenceLifecycle() throws Exception {
        String source = "run_shell";
        String content = "package:com.example.camera360 version:10.1.2";
        String evId = Evidence.contentAddressedId(source, content);
        check(evId.startsWith("ev_") && evId.length() == 19, "Content-addressed evidence ID generated");

        long now = System.currentTimeMillis();
        long expiry = now + 60_000L;
        Evidence ev = new Evidence(evId, source, now, "abcdef0123456789", Evidence.CONFIDENCE_HIGH,
                expiry, Evidence.REL_OBSERVED, content, "/data/local/tmp/evidence.txt");

        check(ev.isVerified(), "Evidence with path and hash is verified");
        check(!ev.isExpired(now), "Evidence not expired before expiry time");
        check(ev.isExpired(now + 60_001L), "Evidence expired after expiry time");

        // JSON roundtrip
        JSONObject json = ev.toJson();
        Evidence restored = Evidence.fromJson(json);
        check(restored.evidenceId().equals(evId), "Evidence ID preserved in JSON");
        check(restored.sha256().equals("abcdef0123456789"), "SHA256 preserved in JSON");
        check(restored.relation().equals(Evidence.REL_OBSERVED), "Relation preserved in JSON");

        // Size bounding
        String bounded = Evidence.boundedSnippet("Short text", 50);
        check("Short text".equals(bounded), "Short snippet untouched");

        String longText = new String(new char[200]).replace('\0', 'Z');
        String truncated = Evidence.boundedSnippet(longText, 50);
        check(truncated.length() == 50 + "... [truncated]".length(), "Snippet bounded with indicator");
    }

    /** 2. Classification transitions */
    private static void testClassificationTransitions() throws Exception {
        // HYPOTHESIS unverified -> stays HYPOTHESIS
        check(Evidence.REL_HYPOTHESIS.equals(InvestigationLedger.transitionTier(Evidence.REL_HYPOTHESIS, false)),
                "Unverified hypothesis remains HYPOTHESIS");

        // HYPOTHESIS verified -> promotes to DERIVED
        check(Evidence.REL_DERIVED.equals(InvestigationLedger.transitionTier(Evidence.REL_HYPOTHESIS, true)),
                "Verified hypothesis promotes to DERIVED");

        // DERIVED verified -> promotes to DECISION
        check(Evidence.REL_DECISION.equals(InvestigationLedger.transitionTier(Evidence.REL_DERIVED, true)),
                "Verified derived fact promotes to DECISION");

        // OBSERVED remains OBSERVED
        check(Evidence.REL_OBSERVED.equals(InvestigationLedger.transitionTier(Evidence.REL_OBSERVED, true)),
                "Observed evidence remains OBSERVED");
    }

    /** 3. Ledger stop decisions */
    private static void testLedgerStopDecisions() throws Exception {
        InvestigationLedger ledger = new InvestigationLedger();
        check(!ledger.shouldStopInvestigation(), "Fresh ledger does not stop investigation");

        // 1. Concrete blocker proven stops investigation
        InvestigationLedger blockerLedger = new InvestigationLedger();
        blockerLedger.recordFinding("Architecture arm64-v8a incompatible with 32-bit binary", Evidence.REL_OBSERVED, true, false);
        check(blockerLedger.shouldStopInvestigation(), "Proven blocker stops investigation");
        check(blockerLedger.investigationStopGuidance().contains("concrete blocker"), "Guidance indicates blocker");

        // 2. Next action established stops investigation
        InvestigationLedger actionLedger = new InvestigationLedger();
        actionLedger.recordFinding("Found target launch activity in AndroidManifest.xml", Evidence.REL_OBSERVED, false, true);
        check(actionLedger.shouldStopInvestigation(), "Established next action stops investigation");
        check(actionLedger.investigationStopGuidance().contains("Sufficient evidence"), "Guidance indicates action ready");

        // 3. Probing budget exhaustion stops broad inspection
        InvestigationLedger probeLedger = new InvestigationLedger();
        for (int i = 0; i < InvestigationLedger.MAX_DIAGNOSTIC_PROBES; i++) {
            probeLedger.recordProbe();
        }
        check(probeLedger.shouldStopInvestigation(), "Probing budget reached stops broad inspection");
        check(probeLedger.investigationStopGuidance().contains("budget reached"), "Guidance indicates probe limit reached");
    }

    /** 4. Verification rules */
    private static void testVerificationRules() throws Exception {
        // Pure unverified claim
        check(!InvestigationLedger.isClaimVerified(null, null, null, false), "Unverified claim rejected");
        check(!InvestigationLedger.isClaimVerified("", "", 1, false), "Exit code 1 without path or hash is unverified");

        // Verified by artifact path
        check(InvestigationLedger.isClaimVerified("/data/local/tmp/app.apk", null, null, false), "Artifact path verifies claim");

        // Verified by SHA-256 hash
        check(InvestigationLedger.isClaimVerified(null, "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", null, false),
                "Hash verifies claim");

        // Verified by exit code 0
        check(InvestigationLedger.isClaimVerified(null, null, 0, false), "Zero exit code verifies claim");

        // Explicit verification flag
        check(InvestigationLedger.isClaimVerified(null, null, null, true), "Explicit flag verifies claim");
    }

    /** 5. Memory promotion filters */
    private static void testMemoryPromotionFilters() throws Exception {
        Path tempDir = Files.createTempDirectory("aissistant-memory-test");
        try {
            AgentMemory memory = new AgentMemory(tempDir.toFile(), "test_session");

            // 1. Valid factual learning accepted
            String validFact = "Android toybox provides grep, sed, and awk without requiring Termux.";
            String result = memory.saveLearning(validFact);
            check(result.contains("Durable learning saved"), "Valid factual learning promoted to long-term memory");

            // 2. Speculative notes rejected
            try {
                memory.saveLearning("Maybe the target app might be using Flutter or React Native.");
                throw new AssertionError("Speculative learning must be rejected");
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains("Speculative notes rejected"), "Speculative filter enforced");
            }

            // 3. Transient turn logs rejected
            try {
                memory.saveLearning("Turn 1 calling tool run_shell to inspect files in /sdcard.");
                throw new AssertionError("Turn log must be rejected");
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains("Transient turn logs rejected"), "Turn log filter enforced");
            }

            // 4. Private credentials rejected
            try {
                memory.saveLearning("The user provided OpenAI token: Bearer sk-abcdef1234567890.");
                throw new AssertionError("Credentials must be rejected");
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains("Private credentials rejected"), "Credential filter enforced");
            }
        } finally {
            deleteRecursively(tempDir.toFile());
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursively(child);
            }
        }
        file.delete();
    }
}

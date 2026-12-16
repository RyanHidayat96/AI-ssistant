package com.aissistant.app;

import com.aissistant.app.inspect.engine.LedgerInspectEngine;
import com.aissistant.app.inspect.model.EvidenceBundle;
import com.aissistant.app.inspect.model.ReconstructionLedger;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/**
 * Unit test suite for Phase 1: Inspect Reconstruction Obligation & Evidence Ledger.
 */
public final class LedgerInspectTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testObligationLedgerBuild();
        testCoverageEvaluation();
        testUnknownLifecycle();
        testCallPathAndGraph();
        testEvidenceBundleExportImport();
        System.out.println("LedgerInspectTest: PASS");
    }

    private static void testObligationLedgerBuild() {
        LedgerInspectEngine engine = new LedgerInspectEngine();
        JSONObject ledgerJson = engine.buildReconstructionObligationLedger("com.example.targetapp", null);

        check(ledgerJson != null, "Ledger JSON must not be null");
        check("com.example.targetapp".equals(ledgerJson.optString("target")), "Target must match");
        JSONObject obs = ledgerJson.optJSONObject("obligations");
        check(obs != null && obs.length() >= 5, "Should have at least 5 default obligations");
        check(obs.has("obl_manifest"), "Should contain obl_manifest");
        check(obs.has("obl_license_verdict"), "Should contain obl_license_verdict");
    }

    private static void testCoverageEvaluation() {
        LedgerInspectEngine engine = new LedgerInspectEngine();
        engine.buildReconstructionObligationLedger("com.test.app", null);

        JSONObject cov0 = engine.evaluateReconstructionCoverage("com.test.app");
        check(cov0.optDouble("coverage_percentage") == 0.0, "Initial coverage should be 0.0%");
        check(!cov0.optBoolean("is_complete"), "Should not be complete initially");

        // Resolve one obligation directly on the underlying model
        ReconstructionLedger ledger = engine.getOrCreateLedger("com.test.app");
        ledger.resolveObligation("obl_manifest");

        JSONObject cov1 = engine.evaluateReconstructionCoverage("com.test.app");
        check(cov1.optDouble("coverage_percentage") > 0.0, "Coverage should increase after obligation resolved");
    }

    private static void testUnknownLifecycle() {
        LedgerInspectEngine engine = new LedgerInspectEngine();
        JSONObject rec = engine.recordUnknown("com.crypto.target", "unk_algo", "Determine symmetric cipher", "AES-256");
        check("UNRESOLVED".equals(rec.optString("status")), "Initial status UNRESOLVED");

        JSONArray unks = engine.listUnknowns("com.crypto.target");
        check(unks.length() == 1, "Should list 1 unknown");

        JSONObject updated = engine.updateUnknown("com.crypto.target", "unk_algo", "RESOLVED", "Found EVP_aes_256_cbc symbols");
        check(updated.optBoolean("updated"), "Should update successfully");
        check("RESOLVED".equals(updated.optString("status")), "Status should be RESOLVED");

        JSONObject ver = engine.verifyUnknownResolution("com.crypto.target", "unk_algo");
        check(ver.optBoolean("verified"), "Resolution must be verified");
        check(ver.optString("evidence").contains("EVP_aes_256_cbc"), "Evidence must match");
    }

    private static void testCallPathAndGraph() {
        LedgerInspectEngine engine = new LedgerInspectEngine();
        JSONArray intermediate = new JSONArray();
        intermediate.put("checkLicenseBranch");
        intermediate.put("parseSignatureKey");

        JSONObject pathRes = engine.buildCallPath("com.target.binary", "onClickVIP", "unlockFeature", intermediate);
        check(pathRes.optInt("length") == 4, "Call path should have 4 nodes");

        JSONObject graph = engine.getCallGraph("com.target.binary");
        check(graph.optInt("total_nodes") == 4, "Graph should have 4 nodes");
        check(graph.optInt("total_edges") == 3, "Graph should have 3 edges");
    }

    private static void testEvidenceBundleExportImport() {
        try {
            LedgerInspectEngine engine = new LedgerInspectEngine();
            EvidenceBundle bundle = engine.getOrCreateBundle("com.example.targetapp");
            bundle.addObservation("apktool d base.apk", "Decoded manifest and smali assets", "");
            bundle.addArtifact("/data/local/tmp/smali/TargetManager.smali", "112233445566", "smali");

            File tmpDir = new File(System.getProperty("java.io.tmpdir"), "inspect_test_" + System.currentTimeMillis());
            tmpDir.mkdirs();
            File bundleFile = new File(tmpDir, "targetapp_evidence.json");

            JSONObject exportRes = engine.exportEvidenceBundle("com.example.targetapp", bundleFile.getAbsolutePath(), tmpDir);
            check(bundleFile.exists() && bundleFile.length() > 0, "Exported file must exist and have content");

            LedgerInspectEngine engine2 = new LedgerInspectEngine();
            JSONObject importRes = engine2.importEvidenceBundle(bundleFile.getAbsolutePath());
            check(importRes.optBoolean("imported"), "Import must report success");

            EvidenceBundle restored = engine2.getOrCreateBundle("com.example.targetapp");
            check(restored.observations().size() == 1, "Restored observations count must be 1");
            check(restored.artifacts().size() == 1, "Restored artifacts count must be 1");
            check("112233445566".equals(restored.artifacts().get(0).optString("sha256")), "Restored artifact hash must match");

            // Clean up
            bundleFile.delete();
            tmpDir.delete();
        } catch (Exception e) {
            throw new RuntimeException("Export/import test failed", e);
        }
    }
}

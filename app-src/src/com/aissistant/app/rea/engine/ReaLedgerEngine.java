package com.aissistant.app.rea.engine;

import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.rea.model.EvidenceBundle;
import com.aissistant.app.rea.model.ReconstructionLedger;
import com.aissistant.app.runtime.InvestigationLedger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thin JNI orchestrator over Rust {@code rea-extra-engines-rs} ledgers & evidence bundles,
 * mirroring hypotheses/observations into per-target {@link InvestigationLedger}.
 */
public final class ReaLedgerEngine {

    private static final String DEFAULT_TARGET = "default_target";

    private final Map<String, ReconstructionLedger> ledgers = new ConcurrentHashMap<>();
    private final Map<String, EvidenceBundle> bundles = new ConcurrentHashMap<>();
    private final Map<String, InvestigationLedger> investigationLedgers = new ConcurrentHashMap<>();

    public ReaLedgerEngine() { }

    private String normalizeTarget(String target) {
        if (target == null || target.trim().isEmpty()) return DEFAULT_TARGET;
        return target.trim();
    }

    public synchronized ReconstructionLedger getOrCreateLedger(String target) {
        String key = normalizeTarget(target);
        ReconstructionLedger ledger = ledgers.get(key);
        if (ledger == null) {
            ledger = new ReconstructionLedger(key);
            ledgers.put(key, ledger);
        }
        return ledger;
    }

    public synchronized EvidenceBundle getOrCreateBundle(String target) {
        String key = normalizeTarget(target);
        EvidenceBundle bundle = bundles.get(key);
        if (bundle == null) {
            bundle = new EvidenceBundle("bundle_" + key + "_" + System.currentTimeMillis(), key,
                    System.currentTimeMillis(), "AI-ssistant ReaLedgerEngine");
            bundles.put(key, bundle);
        }
        return bundle;
    }

    public synchronized InvestigationLedger getOrCreateInvestigation(String target) {
        String key = normalizeTarget(target);
        InvestigationLedger inv = investigationLedgers.get(key);
        if (inv == null) {
            inv = new InvestigationLedger();
            investigationLedgers.put(key, inv);
        }
        return inv;
    }

    public JSONObject buildReconstructionObligationLedger(String target, JSONObject options) {
        ReconstructionLedger ledger = getOrCreateLedger(target);
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "ledgerBuildDefaults",
                ledger.nativeHandle(), options == null ? null : options.toString()));
    }

    public JSONObject evaluateReconstructionCoverage(String target) {
        ReconstructionLedger ledger = getOrCreateLedger(target);
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "ledgerEvaluateCoverage", ledger.nativeHandle()));
    }

    public JSONObject recordUnknown(String target, String id, String description, String hypothesis) {
        String tgt = normalizeTarget(target);
        ReconstructionLedger ledger = getOrCreateLedger(tgt);
        String unkId = (id == null || id.trim().isEmpty())
                ? "unk_" + System.currentTimeMillis()
                : id.trim();

        ledger.recordUnknown(unkId, description, hypothesis);

        InvestigationLedger inv = getOrCreateInvestigation(tgt);
        inv.recordFinding("Unknown: " + description + " (Hypothesis: " + hypothesis + ")",
                Evidence.REL_HYPOTHESIS, false, false);

        JSONObject result = new JSONObject();
        try {
            result.put("target", tgt);
            result.put("id", unkId);
            result.put("description", description);
            result.put("hypothesis", hypothesis);
            result.put("status", "UNRESOLVED");
        } catch (JSONException ignored) { }
        return result;
    }

    public JSONObject updateUnknown(String target, String id, String status, String evidence) {
        String tgt = normalizeTarget(target);
        ReconstructionLedger ledger = getOrCreateLedger(tgt);
        boolean success = false;
        if ("RESOLVED".equalsIgnoreCase(status)) {
            success = ledger.resolveUnknown(id, evidence);
            if (success) {
                InvestigationLedger inv = getOrCreateInvestigation(tgt);
                inv.recordFinding("Resolved Unknown: " + id + " -> " + evidence,
                        Evidence.REL_OBSERVED, false, true);
            }
        }

        JSONObject result = new JSONObject();
        try {
            result.put("target", tgt);
            result.put("id", id);
            result.put("status", success ? "RESOLVED" : status);
            result.put("evidence", evidence);
            result.put("updated", success);
        } catch (JSONException ignored) { }
        return result;
    }

    public JSONArray listUnknowns(String target) {
        ReconstructionLedger ledger = getOrCreateLedger(target);
        JSONArray arr = new JSONArray();
        for (JSONObject u : ledger.unknownsList()) {
            arr.put(u);
        }
        return arr;
    }

    public JSONObject verifyUnknownResolution(String target, String id) {
        ReconstructionLedger ledger = getOrCreateLedger(target);
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "ledgerVerifyUnknown", ledger.nativeHandle(), id));
    }

    public JSONObject buildCallPath(String target, String fromSymbol, String toSymbol, JSONArray intermediateCalls) {
        ReconstructionLedger ledger = getOrCreateLedger(target);
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "ledgerBuildCallPath",
                ledger.nativeHandle(), fromSymbol, toSymbol,
                intermediateCalls == null ? null : intermediateCalls.toString()));
    }

    public JSONObject getCallGraph(String target) {
        ReconstructionLedger ledger = getOrCreateLedger(target);
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "ledgerGetCallGraph", ledger.nativeHandle()));
    }

    public JSONObject exportEvidenceBundle(String target, String exportPath, File baseDir) throws IOException {
        String tgt = normalizeTarget(target);
        EvidenceBundle bundle = getOrCreateBundle(tgt);
        ReconstructionLedger ledger = getOrCreateLedger(tgt);
        JSONObject res = parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "bundleExportFile",
                bundle.nativeHandle(), ledger.nativeHandle(), exportPath,
                baseDir != null ? baseDir.getAbsolutePath() : null));
        if (res.has("error")) {
            throw new IOException(res.optString("error", "Failed to export evidence bundle"));
        }
        return res;
    }

    public JSONObject importEvidenceBundle(String importPath) throws IOException {
        if (importPath == null || importPath.trim().isEmpty()) {
            throw new IllegalArgumentException("Import path cannot be empty");
        }
        JSONObject res = parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "bundleImportFile", importPath));
        if (res.has("error")) {
            throw new IOException(res.optString("error", "Failed to import evidence bundle"));
        }
        long bundleHandle = res.optLong("bundle_handle", 0L);
        long ledgerHandle = res.optLong("ledger_handle", 0L);
        String tgt = normalizeTarget(res.optString("target", ""));
        synchronized (this) {
            if (bundleHandle > 0L) {
                bundles.put(tgt, new EvidenceBundle(bundleHandle));
            }
            if (ledgerHandle > 0L) {
                ledgers.put(tgt, new ReconstructionLedger(ledgerHandle));
            }
        }
        res.remove("bundle_handle");
        res.remove("ledger_handle");
        return res;
    }

    private static JSONObject parseObject(String raw) {
        try {
            return raw == null || raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }
}

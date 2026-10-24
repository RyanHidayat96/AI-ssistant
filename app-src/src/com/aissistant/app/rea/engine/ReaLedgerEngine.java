package com.aissistant.app.rea.engine;

import com.aissistant.app.data.run.Evidence;
import com.aissistant.app.rea.model.EvidenceBundle;
import com.aissistant.app.rea.model.ReconstructionLedger;
import com.aissistant.app.runtime.InvestigationLedger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Engine implementing REA's Reconstruction Obligation Ledger, provenance tracking,
 * call path analysis, and portable evidence bundles.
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

    /**
     * Builds or initializes the reconstruction obligation ledger for a given target.
     * Generates standard initial reverse-engineering obligations if not present.
     */
    public JSONObject buildReconstructionObligationLedger(String target, JSONObject options) {
        String tgt = normalizeTarget(target);
        ReconstructionLedger ledger = getOrCreateLedger(tgt);

        // Populate initial obligations based on options or defaults
        if (ledger.obligations().isEmpty()) {
            ledger.addObligation("obl_manifest", "Inspect AndroidManifest components, permissions, and activities");
            ledger.addObligation("obl_entrypoint", "Locate main entrypoint, Application class, and native JNI bindings");
            ledger.addObligation("obl_license_verdict", "Identify license, subscription, or VIP check verdict function");
            ledger.addObligation("obl_crypto_keys", "Discover hardcoded symmetric keys, salts, or keystore usages");
            ledger.addObligation("obl_antitamper", "Map root detection, integrity signature check, or anti-debug guards");
        }

        if (options != null) {
            JSONArray customObligations = options.optJSONArray("obligations");
            if (customObligations != null) {
                for (int i = 0; i < customObligations.length(); i++) {
                    JSONObject ob = customObligations.optJSONObject(i);
                    if (ob != null) {
                        String id = ob.optString("id", "obl_" + System.currentTimeMillis() + "_" + i);
                        String desc = ob.optString("description", "");
                        ledger.addObligation(id, desc);
                    }
                }
            }
        }

        return ledger.toJson();
    }

    /**
     * Evaluates reconstruction coverage for the target, returning percentage and itemized breakdown.
     */
    public JSONObject evaluateReconstructionCoverage(String target) {
        String tgt = normalizeTarget(target);
        ReconstructionLedger ledger = getOrCreateLedger(tgt);
        JSONObject res = new JSONObject();
        try {
            double coverage = ledger.coveragePercentage();
            res.put("target", tgt);
            res.put("coverage_percentage", coverage);
            res.put("is_complete", coverage >= 100.0);
            res.put("total_obligations", ledger.obligations().size());
            res.put("resolved_obligations", ledger.resolvedObligations().size());
            res.put("total_unknowns", ledger.unknownsList().size());

            int resolvedUnknowns = 0;
            for (JSONObject u : ledger.unknownsList()) {
                if ("RESOLVED".equals(u.optString("status"))) resolvedUnknowns++;
            }
            res.put("resolved_unknowns", resolvedUnknowns);
            res.put("call_paths_count", ledger.callPaths().size());
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Records an unknown question/hypothesis into the ledger and the investigation store.
     */
    public JSONObject recordUnknown(String target, String id, String description, String hypothesis) {
        String tgt = normalizeTarget(target);
        ReconstructionLedger ledger = getOrCreateLedger(tgt);
        String unkId = (id == null || id.trim().isEmpty())
                ? "unk_" + System.currentTimeMillis()
                : id.trim();

        ledger.recordUnknown(unkId, description, hypothesis);

        // Also mirror to investigation ledger as a hypothesis finding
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

    /**
     * Updates an unknown fact with resolution evidence.
     */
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

    /**
     * Lists all recorded unknowns for the specified target.
     */
    public JSONArray listUnknowns(String target) {
        String tgt = normalizeTarget(target);
        ReconstructionLedger ledger = getOrCreateLedger(tgt);
        JSONArray arr = new JSONArray();
        for (JSONObject u : ledger.unknownsList()) {
            arr.put(u);
        }
        return arr;
    }

    /**
     * Verifies whether an unknown resolution is backed by decisive evidence.
     */
    public JSONObject verifyUnknownResolution(String target, String id) {
        String tgt = normalizeTarget(target);
        ReconstructionLedger ledger = getOrCreateLedger(tgt);
        JSONObject res = new JSONObject();
        try {
            res.put("target", tgt);
            res.put("id", id);
            boolean resolved = false;
            String evidence = "";
            for (JSONObject u : ledger.unknownsList()) {
                if (id != null && id.equals(u.optString("id"))) {
                    resolved = "RESOLVED".equals(u.optString("status"));
                    evidence = u.optString("resolution_evidence", "");
                    break;
                }
            }
            res.put("verified", resolved && !evidence.isEmpty());
            res.put("evidence", evidence);
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Builds and records a verified call path from a caller symbol to a callee symbol.
     */
    public JSONObject buildCallPath(String target, String fromSymbol, String toSymbol, JSONArray intermediateCalls) {
        String tgt = normalizeTarget(target);
        ReconstructionLedger ledger = getOrCreateLedger(tgt);

        JSONArray path = new JSONArray();
        path.put(fromSymbol == null ? "entry" : fromSymbol);
        if (intermediateCalls != null) {
            for (int i = 0; i < intermediateCalls.length(); i++) {
                String node = intermediateCalls.optString(i, "");
                if (!node.isEmpty()) path.put(node);
            }
        }
        path.put(toSymbol == null ? "terminal" : toSymbol);

        ledger.addCallPath(path);

        JSONObject res = new JSONObject();
        try {
            res.put("target", tgt);
            res.put("from", fromSymbol);
            res.put("to", toSymbol);
            res.put("length", path.length());
            res.put("path", path);
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Assembles all call paths for a target into an adjacency graph format.
     */
    public JSONObject getCallGraph(String target) {
        String tgt = normalizeTarget(target);
        ReconstructionLedger ledger = getOrCreateLedger(tgt);
        JSONObject graph = new JSONObject();
        try {
            graph.put("target", tgt);
            Set<String> nodes = new HashSet<>();
            JSONArray edges = new JSONArray();

            for (JSONArray path : ledger.callPaths()) {
                for (int i = 0; i < path.length(); i++) {
                    nodes.add(path.optString(i));
                    if (i < path.length() - 1) {
                        JSONObject edge = new JSONObject();
                        edge.put("source", path.optString(i));
                        edge.put("target", path.optString(i + 1));
                        edges.put(edge);
                    }
                }
            }

            JSONArray nodesArr = new JSONArray();
            for (String n : nodes) nodesArr.put(n);

            graph.put("nodes", nodesArr);
            graph.put("edges", edges);
            graph.put("total_nodes", nodes.size());
            graph.put("total_edges", edges.length());
        } catch (JSONException ignored) { }
        return graph;
    }

    /**
     * Exports the current analysis evidence bundle to a JSON file.
     */
    public JSONObject exportEvidenceBundle(String target, String exportPath, File baseDir) throws IOException {
        String tgt = normalizeTarget(target);
        EvidenceBundle bundle = getOrCreateBundle(tgt);
        ReconstructionLedger ledger = getOrCreateLedger(tgt);

        // Enrich bundle with latest ledger snapshot
        JSONObject bundleJson = bundle.toJson();
        try {
            bundleJson.put("reconstruction_ledger", ledger.toJson());
        } catch (JSONException ignored) { }

        String outPath = exportPath;
        if (outPath == null || outPath.trim().isEmpty()) {
            File dir = baseDir != null ? baseDir : new File(System.getProperty("java.io.tmpdir"));
            outPath = new File(dir, "rea_bundle_" + tgt + "_" + System.currentTimeMillis() + ".json").getAbsolutePath();
        }

        File outFile = new File(outPath);
        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();

        File tmp = new File(outPath + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(bundleJson.toString(2).getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } catch (JSONException e) {
            throw new IOException("Failed to serialize bundle JSON", e);
        }

        if (outFile.exists()) outFile.delete();
        if (!tmp.renameTo(outFile)) {
            throw new IOException("Failed to rename atomic bundle file to " + outFile.getAbsolutePath());
        }

        JSONObject res = new JSONObject();
        try {
            res.put("target", tgt);
            res.put("bundle_id", bundle.bundleId());
            res.put("exported_path", outFile.getAbsolutePath());
            res.put("size_bytes", outFile.length());
        } catch (JSONException ignored) { }
        return res;
    }

    /**
     * Imports an evidence bundle from a JSON file, reconstituting the target's findings.
     */
    public JSONObject importEvidenceBundle(String importPath) throws IOException {
        if (importPath == null || importPath.trim().isEmpty()) {
            throw new IllegalArgumentException("Import path cannot be empty");
        }
        File file = new File(importPath);
        if (!file.exists() || !file.canRead()) {
            throw new IOException("Evidence bundle file not found or unreadable: " + importPath);
        }

        byte[] bytes = new byte[(int) file.length()];
        try (FileInputStream fis = new FileInputStream(file)) {
            int read = 0;
            while (read < bytes.length) {
                int r = fis.read(bytes, read, bytes.length - read);
                if (r < 0) break;
                read += r;
            }
        }

        String raw = new String(bytes, StandardCharsets.UTF_8);
        JSONObject json;
        try {
            json = new JSONObject(raw);
        } catch (JSONException e) {
            throw new IOException("Malformed bundle JSON", e);
        }

        EvidenceBundle bundle = EvidenceBundle.fromJson(json);
        String tgt = normalizeTarget(bundle.target());
        bundles.put(tgt, bundle);

        JSONObject ledgerJson = json.optJSONObject("reconstruction_ledger");
        if (ledgerJson != null) {
            ReconstructionLedger ledger = ReconstructionLedger.fromJson(ledgerJson);
            ledgers.put(tgt, ledger);
        }

        JSONObject res = new JSONObject();
        try {
            res.put("target", tgt);
            res.put("bundle_id", bundle.bundleId());
            res.put("observations_count", bundle.observations().size());
            res.put("artifacts_count", bundle.artifacts().size());
            res.put("imported", true);
        } catch (JSONException ignored) { }
        return res;
    }
}

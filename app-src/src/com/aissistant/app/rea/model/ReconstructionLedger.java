package com.aissistant.app.rea.model;

import org.json.JSONArray;
import rustanything.AissistantCoreNative;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tracks reverse-engineering reconstruction obligations, unresolved unknowns,
 * and overall analysis coverage.
 */
public final class ReconstructionLedger {

    private final String target;
    private final Map<String, String> obligations = new HashMap<>();
    private final Set<String> resolvedObligations = new HashSet<>();
    private final Map<String, JSONObject> unknowns = new HashMap<>();
    private final List<JSONArray> callPaths = new ArrayList<>();

    public ReconstructionLedger(String target) {
        this.target = target == null ? "" : target;
    }

    public String target() { return target; }

    public synchronized void addObligation(String id, String description) {
        if (id == null || id.trim().isEmpty()) return;
        obligations.put(id.trim(), description == null ? "" : description.trim());
    }

    public synchronized boolean resolveObligation(String id) {
        if (id == null || !obligations.containsKey(id.trim())) return false;
        return resolvedObligations.add(id.trim());
    }

    public synchronized void recordUnknown(String id, String description, String hypothesis) {
        if (id == null || id.trim().isEmpty()) return;
        JSONObject u = new JSONObject();
        try {
            u.put("id", id.trim());
            u.put("description", description == null ? "" : description.trim());
            u.put("hypothesis", hypothesis == null ? "" : hypothesis.trim());
            u.put("status", "UNRESOLVED");
            u.put("recorded_at_ms", System.currentTimeMillis());
        } catch (JSONException ignored) { }
        unknowns.put(id.trim(), u);
    }

    public synchronized boolean resolveUnknown(String id, String evidence) {
        if (id == null) return false;
        JSONObject u = unknowns.get(id.trim());
        if (u == null) return false;
        try {
            u.put("status", "RESOLVED");
            u.put("resolution_evidence", evidence == null ? "" : evidence.trim());
            u.put("resolved_at_ms", System.currentTimeMillis());
            return true;
        } catch (JSONException ignored) {
            return false;
        }
    }

    public synchronized void addCallPath(JSONArray path) {
        if (path != null && path.length() > 0) {
            callPaths.add(path);
        }
    }

    public static double computeCoveragePercentage(int totalObligations, int resolvedObligations,
                                                   int totalUnknowns, int resolvedUnknowns) {
        if (AissistantCoreNative.isLoaded()) {
            return AissistantCoreNative.callDouble(
                    "rea-model-rs", "computeCoveragePercentage",
                    totalObligations, resolvedObligations, totalUnknowns, resolvedUnknowns);
        }
        int total = Math.max(0, totalObligations) + Math.max(0, totalUnknowns);
        if (total == 0) return 100.0;
        int resolved = Math.max(0, resolvedObligations) + Math.max(0, resolvedUnknowns);
        return Math.round(((double) resolved / (double) total) * 1000.0) / 10.0;
    }

    public synchronized double coveragePercentage() {
        int resolvedUnknowns = 0;
        for (JSONObject u : unknowns.values()) {
            if ("RESOLVED".equals(u.optString("status"))) resolvedUnknowns++;
        }
        return computeCoveragePercentage(obligations.size(), resolvedObligations.size(),
                unknowns.size(), resolvedUnknowns);
    }

    public synchronized Map<String, String> obligations() {
        return Collections.unmodifiableMap(new HashMap<>(obligations));
    }

    public synchronized Set<String> resolvedObligations() {
        return Collections.unmodifiableSet(new HashSet<>(resolvedObligations));
    }

    public synchronized List<JSONObject> unknownsList() {
        return Collections.unmodifiableList(new ArrayList<>(unknowns.values()));
    }

    public synchronized List<JSONArray> callPaths() {
        return Collections.unmodifiableList(new ArrayList<>(callPaths));
    }

    public synchronized JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("target", target);
            o.put("coverage_percentage", coveragePercentage());

            JSONObject obs = new JSONObject();
            for (Map.Entry<String, String> e : obligations.entrySet()) {
                obs.put(e.getKey(), e.getValue());
            }
            o.put("obligations", obs);

            JSONArray resObs = new JSONArray();
            for (String r : resolvedObligations) resObs.put(r);
            o.put("resolved_obligations", resObs);

            JSONArray unkArr = new JSONArray();
            for (JSONObject u : unknowns.values()) unkArr.put(u);
            o.put("unknowns", unkArr);

            JSONArray cpArr = new JSONArray();
            for (JSONArray p : callPaths) cpArr.put(p);
            o.put("call_paths", cpArr);
        } catch (JSONException ignored) { }
        return o;
    }

    public static ReconstructionLedger fromJson(JSONObject o) {
        if (o == null) return new ReconstructionLedger("");
        ReconstructionLedger ledger = new ReconstructionLedger(o.optString("target", ""));

        JSONObject obs = o.optJSONObject("obligations");
        if (obs != null) {
            Iterator<String> it = obs.keys();
            while (it.hasNext()) {
                String k = it.next();
                ledger.addObligation(k, obs.optString(k, ""));
            }
        }

        JSONArray resObs = o.optJSONArray("resolved_obligations");
        if (resObs != null) {
            for (int i = 0; i < resObs.length(); i++) {
                ledger.resolveObligation(resObs.optString(i, ""));
            }
        }

        JSONArray unks = o.optJSONArray("unknowns");
        if (unks != null) {
            for (int i = 0; i < unks.length(); i++) {
                JSONObject u = unks.optJSONObject(i);
                if (u != null) {
                    String id = u.optString("id", "");
                    ledger.recordUnknown(id, u.optString("description", ""), u.optString("hypothesis", ""));
                    if ("RESOLVED".equals(u.optString("status"))) {
                        ledger.resolveUnknown(id, u.optString("resolution_evidence", ""));
                    }
                }
            }
        }

        JSONArray cpArr = o.optJSONArray("call_paths");
        if (cpArr != null) {
            for (int i = 0; i < cpArr.length(); i++) {
                JSONArray p = cpArr.optJSONArray(i);
                if (p != null) ledger.addCallPath(p);
            }
        }

        return ledger;
    }
}

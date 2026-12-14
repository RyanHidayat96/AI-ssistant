package com.aissistant.app.rea.model;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Thin JNI handle facade over Rust {@code rea-extra-engines-rs} reconstruction ledger,
 * delegating scalar coverage computation to {@code rea-model-rs}.
 */
public final class ReconstructionLedger {

    private final long nativeHandle;

    public ReconstructionLedger(String target) {
        this.nativeHandle = AissistantCoreNative.callLong(
                "rea-extra-engines-rs", "ledgerNew", target == null ? "" : target);
    }

    public ReconstructionLedger(long nativeHandle) {
        this.nativeHandle = nativeHandle;
    }

    public long nativeHandle() {
        return nativeHandle;
    }

    public String target() {
        return AissistantCoreNative.callString(
                "rea-extra-engines-rs", "ledgerTarget", nativeHandle);
    }

    public synchronized void addObligation(String id, String description) {
        AissistantCoreNative.invoke(
                "rea-extra-engines-rs", "ledgerAddObligation", void.class,
                nativeHandle, id, description);
    }

    public synchronized boolean resolveObligation(String id) {
        return AissistantCoreNative.callBoolean(
                "rea-extra-engines-rs", "ledgerResolveObligation", nativeHandle, id);
    }

    public synchronized void recordUnknown(String id, String description, String hypothesis) {
        AissistantCoreNative.invoke(
                "rea-extra-engines-rs", "ledgerRecordUnknown", void.class,
                nativeHandle, id, description, hypothesis);
    }

    public synchronized boolean resolveUnknown(String id, String evidence) {
        return AissistantCoreNative.callBoolean(
                "rea-extra-engines-rs", "ledgerResolveUnknown", nativeHandle, id, evidence);
    }

    public synchronized void addCallPath(JSONArray path) {
        if (path != null && path.length() > 0) {
            AissistantCoreNative.invoke(
                    "rea-extra-engines-rs", "ledgerAddCallPath", void.class,
                    nativeHandle, path.toString());
        }
    }

    public static double computeCoveragePercentage(int totalObligations, int resolvedObligations,
                                                   int totalUnknowns, int resolvedUnknowns) {
        return AissistantCoreNative.callDouble(
                "rea-model-rs", "computeCoveragePercentage",
                totalObligations, resolvedObligations, totalUnknowns, resolvedUnknowns);
    }

    public synchronized double coveragePercentage() {
        return AissistantCoreNative.callDouble(
                "rea-extra-engines-rs", "ledgerCoverage", nativeHandle);
    }

    public synchronized Map<String, String> obligations() {
        Map<String, String> out = new HashMap<>();
        JSONObject obs = toJson().optJSONObject("obligations");
        if (obs != null) {
            Iterator<String> it = obs.keys();
            while (it.hasNext()) {
                String k = it.next();
                out.put(k, obs.optString(k, ""));
            }
        }
        return Collections.unmodifiableMap(out);
    }

    public synchronized Set<String> resolvedObligations() {
        Set<String> out = new HashSet<>();
        JSONArray arr = toJson().optJSONArray("resolved_obligations");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String v = arr.optString(i, "");
                if (!v.isEmpty()) out.add(v);
            }
        }
        return Collections.unmodifiableSet(out);
    }

    public synchronized List<JSONObject> unknownsList() {
        List<JSONObject> out = new ArrayList<>();
        JSONArray arr = toJson().optJSONArray("unknowns");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null) out.add(item);
            }
        }
        return Collections.unmodifiableList(out);
    }

    public synchronized List<JSONArray> callPaths() {
        List<JSONArray> out = new ArrayList<>();
        JSONArray arr = toJson().optJSONArray("call_paths");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONArray p = arr.optJSONArray(i);
                if (p != null) out.add(p);
            }
        }
        return Collections.unmodifiableList(out);
    }

    public synchronized JSONObject toJson() {
        try {
            return new JSONObject(AissistantCoreNative.callString(
                    "rea-extra-engines-rs", "ledgerToJson", nativeHandle));
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    public static ReconstructionLedger fromJson(JSONObject o) {
        long h = AissistantCoreNative.callLong(
                "rea-extra-engines-rs", "ledgerFromJson", o == null ? "{}" : o.toString());
        return new ReconstructionLedger(h);
    }
}

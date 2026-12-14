package com.aissistant.app.rea.model;

import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thin JNI handle facade over Rust {@code rea-extra-engines-rs} portable evidence bundle.
 */
public final class EvidenceBundle {

    private final long nativeHandle;

    public EvidenceBundle(String bundleId, String target, long createdAtMs, String provenance) {
        this.nativeHandle = NativeCore.callLong(
                "rea.extra", "bundleNew",
                bundleId, target, createdAtMs, provenance);
    }

    public EvidenceBundle(long nativeHandle) {
        this.nativeHandle = nativeHandle;
    }

    public long nativeHandle() {
        return nativeHandle;
    }

    public String bundleId() {
        return meta().optString("bundle_id", "");
    }

    public String target() {
        return meta().optString("target", "");
    }

    public long createdAtMs() {
        return meta().optLong("created_at_ms", 0L);
    }

    public String provenance() {
        return meta().optString("provenance", "AI-ssistant REA Engine");
    }

    public synchronized void addObservation(String sourceAction, String observation, String limitation) {
        NativeCore.invoke(
                "rea.extra", "bundleAddObservation", void.class,
                nativeHandle, sourceAction, observation, limitation);
    }

    public synchronized void addArtifact(String path, String hash, String type) {
        NativeCore.invoke(
                "rea.extra", "bundleAddArtifact", void.class,
                nativeHandle, path, hash, type);
    }

    public synchronized List<JSONObject> observations() {
        List<JSONObject> out = new ArrayList<>();
        JSONArray arr = toJson().optJSONArray("observations");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null) out.add(item);
            }
        }
        return Collections.unmodifiableList(out);
    }

    public synchronized List<JSONObject> artifacts() {
        List<JSONObject> out = new ArrayList<>();
        JSONArray arr = toJson().optJSONArray("artifacts");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null) out.add(item);
            }
        }
        return Collections.unmodifiableList(out);
    }

    public synchronized JSONObject toJson() {
        try {
            return new JSONObject(NativeCore.callString(
                    "rea.extra", "bundleToJson", nativeHandle));
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    public static EvidenceBundle fromJson(JSONObject o) {
        long h = NativeCore.callLong(
                "rea.extra", "bundleFromJson", o == null ? "{}" : o.toString());
        return new EvidenceBundle(h);
    }

    private JSONObject meta() {
        try {
            return new JSONObject(NativeCore.callString(
                    "rea.extra", "bundleMeta", nativeHandle));
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }
}

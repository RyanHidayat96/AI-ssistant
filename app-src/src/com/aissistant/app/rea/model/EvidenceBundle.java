package com.aissistant.app.rea.model;

import org.json.JSONArray;
import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thin JNI handle facade over Rust {@code rea-extra-engines-rs} portable evidence bundle.
 */
public final class EvidenceBundle {

    private final long nativeHandle;

    public EvidenceBundle(String bundleId, String target, long createdAtMs, String provenance) {
        this.nativeHandle = AissistantCoreNative.callLong(
                "rea-extra-engines-rs", "bundleNew",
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
        AissistantCoreNative.invoke(
                "rea-extra-engines-rs", "bundleAddObservation", void.class,
                nativeHandle, sourceAction, observation, limitation);
    }

    public synchronized void addArtifact(String path, String hash, String type) {
        AissistantCoreNative.invoke(
                "rea-extra-engines-rs", "bundleAddArtifact", void.class,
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
            return new JSONObject(AissistantCoreNative.callString(
                    "rea-extra-engines-rs", "bundleToJson", nativeHandle));
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    public static EvidenceBundle fromJson(JSONObject o) {
        long h = AissistantCoreNative.callLong(
                "rea-extra-engines-rs", "bundleFromJson", o == null ? "{}" : o.toString());
        return new EvidenceBundle(h);
    }

    private JSONObject meta() {
        try {
            return new JSONObject(AissistantCoreNative.callString(
                    "rea-extra-engines-rs", "bundleMeta", nativeHandle));
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }
}

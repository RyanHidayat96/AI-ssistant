package com.aissistant.app.rea.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Portable evidence package containing reverse-engineering findings,
 * verified artifacts, observations, and unknowns.
 */
public final class EvidenceBundle {

    private final String bundleId;
    private final String target;
    private final long createdAtMs;
    private final String provenance;
    private final List<JSONObject> observations = new ArrayList<>();
    private final List<JSONObject> artifacts = new ArrayList<>();

    public EvidenceBundle(String bundleId, String target, long createdAtMs, String provenance) {
        this.bundleId = bundleId == null || bundleId.trim().isEmpty()
                ? "bundle_" + System.currentTimeMillis()
                : bundleId.trim();
        this.target = target == null ? "" : target.trim();
        this.createdAtMs = createdAtMs <= 0 ? System.currentTimeMillis() : createdAtMs;
        this.provenance = provenance == null ? "AI-ssistant REA Engine" : provenance.trim();
    }

    public String bundleId() { return bundleId; }
    public String target() { return target; }
    public long createdAtMs() { return createdAtMs; }
    public String provenance() { return provenance; }

    public synchronized void addObservation(String sourceAction, String observation, String limitation) {
        JSONObject o = new JSONObject();
        try {
            o.put("source_action", sourceAction == null ? "" : sourceAction);
            o.put("observation", observation == null ? "" : observation);
            o.put("limitation", limitation == null ? "" : limitation);
            o.put("timestamp", System.currentTimeMillis());
            observations.add(o);
        } catch (JSONException ignored) { }
    }

    public synchronized void addArtifact(String path, String hash, String type) {
        JSONObject a = new JSONObject();
        try {
            a.put("path", path == null ? "" : path);
            a.put("sha256", hash == null ? "" : hash);
            a.put("type", type == null ? "binary" : type);
            a.put("timestamp", System.currentTimeMillis());
            artifacts.add(a);
        } catch (JSONException ignored) { }
    }

    public synchronized List<JSONObject> observations() {
        return Collections.unmodifiableList(new ArrayList<>(observations));
    }

    public synchronized List<JSONObject> artifacts() {
        return Collections.unmodifiableList(new ArrayList<>(artifacts));
    }

    public synchronized JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("bundle_id", bundleId);
            o.put("target", target);
            o.put("created_at_ms", createdAtMs);
            o.put("provenance", provenance);

            JSONArray obsArr = new JSONArray();
            for (JSONObject ob : observations) obsArr.put(ob);
            o.put("observations", obsArr);

            JSONArray artArr = new JSONArray();
            for (JSONObject art : artifacts) artArr.put(art);
            o.put("artifacts", artArr);
        } catch (JSONException ignored) { }
        return o;
    }

    public static EvidenceBundle fromJson(JSONObject o) {
        if (o == null) return new EvidenceBundle("", "", 0, "");
        EvidenceBundle b = new EvidenceBundle(
                o.optString("bundle_id", ""),
                o.optString("target", ""),
                o.optLong("created_at_ms", 0),
                o.optString("provenance", "")
        );

        JSONArray obsArr = o.optJSONArray("observations");
        if (obsArr != null) {
            for (int i = 0; i < obsArr.length(); i++) {
                JSONObject item = obsArr.optJSONObject(i);
                if (item != null) {
                    b.addObservation(
                            item.optString("source_action", ""),
                            item.optString("observation", ""),
                            item.optString("limitation", "")
                    );
                }
            }
        }

        JSONArray artArr = o.optJSONArray("artifacts");
        if (artArr != null) {
            for (int i = 0; i < artArr.length(); i++) {
                JSONObject item = artArr.optJSONObject(i);
                if (item != null) {
                    b.addArtifact(
                            item.optString("path", ""),
                            item.optString("sha256", ""),
                            item.optString("type", "binary")
                    );
                }
            }
        }

        return b;
    }
}

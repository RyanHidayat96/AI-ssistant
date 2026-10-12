package com.aissistant.app.data;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Set;

/**
 * Owns persisted provider/model data, selection, and migration.
 *
 * UI code receives JSON records for rendering but never reads or writes preference keys directly.
 */
public final class ModelRepository {

    private final ModelStore store;

    public ModelRepository(ModelStore store) {
        this.store = store;
    }

    public JSONArray providers() {
        try {
            String raw = store.providersJson();
            return raw == null || raw.isEmpty() ? new JSONArray() : new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    public JSONArray models() {
        try {
            String raw = store.modelsJson();
            return raw == null || raw.isEmpty() ? new JSONArray() : new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    public void saveProviders(JSONArray providers) {
        store.saveProviders(providers == null ? "[]" : providers.toString());
    }

    public void saveModels(JSONArray models) {
        store.saveModels(models == null ? "[]" : models.toString());
    }

    public JSONObject findById(JSONArray rows, String id) {
        if (rows == null || id == null) return null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && id.equals(row.optString("id"))) return row;
        }
        return null;
    }

    public JSONObject activeModel() {
        return findById(models(), store.activeModelId());
    }

    public JSONObject providerFor(JSONObject model) {
        return model == null ? null : findById(providers(), model.optString("providerId"));
    }

    public boolean hasActiveModel() {
        JSONObject model = activeModel();
        return model != null && model.optBoolean("enabled", true) && providerFor(model) != null;
    }

    public boolean activeModelSupportsVision() {
        JSONObject model = activeModel();
        return model == null || model.optBoolean("vision", true);
    }

    public String label(JSONObject model) {
        if (model == null) return "model";
        String label = model.optString("label", "");
        return label.isEmpty() ? model.optString("name", "model") : label;
    }

    public String activeLabel() {
        return label(activeModel());
    }

    public String activeModelName() {
        JSONObject model = activeModel();
        return model == null ? "" : model.optString("name", "");
    }

    public String activeBaseUrl() {
        JSONObject provider = providerFor(activeModel());
        return provider == null ? "" : provider.optString("baseUrl", "");
    }

    public String activeApiKey() {
        JSONObject provider = providerFor(activeModel());
        return provider == null ? "" : provider.optString("apiKey", "");
    }

    public JSONObject firstEnabledModel(String excludedId) {
        JSONArray models = models();
        for (int i = 0; i < models.length(); i++) {
            JSONObject model = models.optJSONObject(i);
            if (model == null) continue;
            if (excludedId != null && excludedId.equals(model.optString("id"))) continue;
            if (model.optBoolean("enabled", true) && providerFor(model) != null) return model;
        }
        return null;
    }

    public JSONObject nextEnabledModelAfter(String afterId, Set<String> triedIds) {
        JSONArray models = models();
        if (models.length() == 0) return null;
        int start = 0;
        for (int i = 0; i < models.length(); i++) {
            JSONObject model = models.optJSONObject(i);
            if (model != null && afterId != null && afterId.equals(model.optString("id"))) {
                start = (i + 1) % models.length();
                break;
            }
        }
        for (int offset = 0; offset < models.length(); offset++) {
            JSONObject model = models.optJSONObject((start + offset) % models.length());
            if (model == null) continue;
            String id = model.optString("id");
            if (id.isEmpty() || triedIds != null && triedIds.contains(id)) continue;
            if (model.optBoolean("enabled", true) && providerFor(model) != null) return model;
        }
        return null;
    }

    /** Ensures stored active id points at an enabled model with a provider. */
    public void ensureActiveSelection() {
        JSONObject active = activeModel();
        if (active != null && active.optBoolean("enabled", true) && providerFor(active) != null) return;
        JSONObject next = firstEnabledModel(null);
        store.setActiveModelId(next == null ? "" : next.optString("id"));
    }

    /** One-time migration from the old single-endpoint preference shape. */
    public void migrateLegacyEndpoint() {
        try {
            if (providers().length() > 0 || store.legacyBaseUrl().isEmpty()) return;
            String providerId = "p" + System.currentTimeMillis();
            String modelId = "m" + (System.currentTimeMillis() + 1);
            JSONArray providers = new JSONArray();
            JSONObject provider = new JSONObject();
            provider.put("id", providerId);
            provider.put("name", "Default");
            provider.put("baseUrl", store.legacyBaseUrl());
            provider.put("apiKey", store.legacyApiKey());
            providers.put(provider);
            JSONArray models = new JSONArray();
            JSONObject model = new JSONObject();
            model.put("id", modelId);
            model.put("providerId", providerId);
            model.put("name", store.legacyModel());
            model.put("label", store.legacyModel());
            model.put("enabled", true);
            models.put(model);
            saveProviders(providers);
            saveModels(models);
            store.setActiveModelId(modelId);
            store.clearLegacyEndpoint();
        } catch (Throwable ignored) { }
    }
}

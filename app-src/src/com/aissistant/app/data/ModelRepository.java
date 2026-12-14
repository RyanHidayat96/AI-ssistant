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

    public static final String PROVIDER_TYPE_OPENAI = "openai";
    public static final String PROVIDER_TYPE_LOCAL_GGUF = "local_gguf";
    public static final String LOCAL_PROVIDER_ID = "local-gguf-provider";
    public static final String LOCAL_BASE_URL = "local://gguf";

    private final ModelStore store;
    private final ProviderSecretStore secretStore;

    public ModelRepository(ModelStore store) {
        this.store = store;
        this.secretStore = store instanceof ProviderSecretStore ? (ProviderSecretStore) store : null;
    }

    public JSONArray providers() {
        try {
            String raw = store.providersJson();
            JSONArray rows = raw == null || raw.isEmpty() ? new JSONArray() : new JSONArray(raw);
            return loadProviders(rows);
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
        store.saveProviders(storeProviders(providers));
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
        if (model == null) return true;
        return model.optBoolean("vision", !isLocalModel(model));
    }

    public static boolean isLocalProvider(JSONObject provider) {
        if (provider == null) return false;
        return PROVIDER_TYPE_LOCAL_GGUF.equals(provider.optString("type", ""))
                || LOCAL_BASE_URL.equalsIgnoreCase(provider.optString("baseUrl", "").trim())
                || LOCAL_PROVIDER_ID.equals(provider.optString("id", ""));
    }

    public static boolean isLocalModel(JSONObject model) {
        if (model == null) return false;
        return LOCAL_PROVIDER_ID.equals(model.optString("providerId", ""))
                || !model.optString("localPath", "").trim().isEmpty();
    }

    public JSONObject ensureLocalProvider(String displayName) {
        JSONArray ps = providers();
        JSONObject existing = findById(ps, LOCAL_PROVIDER_ID);
        if (existing != null) return existing;
        JSONObject p = new JSONObject();
        try {
            p.put("id", LOCAL_PROVIDER_ID);
            p.put("type", PROVIDER_TYPE_LOCAL_GGUF);
            p.put("name", (displayName == null || displayName.trim().isEmpty())
                    ? "Local GGUF (On-Device)" : displayName.trim());
            p.put("baseUrl", LOCAL_BASE_URL);
            ps.put(p);
            saveProviders(ps);
        } catch (Throwable ignored) { }
        return p;
    }

    public JSONObject upsertLocalModel(String id, String label, String filename, String localPath,
                                       long sizeBytes, int ctxSize, int threads,
                                       boolean toolsEnabled, boolean uncensored) {
        ensureLocalProvider(null);
        JSONArray ms = models();
        String safeId = (id == null || id.trim().isEmpty())
                ? "local-" + Math.abs((localPath == null ? label : localPath).hashCode())
                : id.trim();
        JSONObject target = findById(ms, safeId);
        boolean isNew = (target == null);
        if (isNew) {
            target = new JSONObject();
            ms.put(target);
        }
        try {
            target.put("id", safeId);
            target.put("providerId", LOCAL_PROVIDER_ID);
            target.put("name", (filename == null || filename.trim().isEmpty()) ? safeId : filename.trim());
            target.put("label", (label == null || label.trim().isEmpty()) ? target.optString("name") : label.trim());
            target.put("localPath", localPath == null ? "" : localPath.trim());
            target.put("sizeBytes", Math.max(0L, sizeBytes));
            target.put("ctxSize", Math.max(1024, ctxSize));
            target.put("threads", Math.max(0, threads));
            target.put("toolsEnabled", toolsEnabled);
            target.put("uncensored", uncensored);
            target.put("vision", false);
            if (isNew || !target.has("enabled")) target.put("enabled", true);
            saveModels(ms);
        } catch (Throwable ignored) { }
        return target;
    }

    public boolean removeLocalModel(String id) {
        if (id == null || id.trim().isEmpty()) return false;
        JSONArray ms = models();
        JSONArray next = new JSONArray();
        boolean removed = false;
        for (int i = 0; i < ms.length(); i++) {
            JSONObject row = ms.optJSONObject(i);
            if (row != null && id.equals(row.optString("id"))) {
                removed = true;
            } else if (row != null) {
                next.put(row);
            }
        }
        if (removed) {
            saveModels(next);
            ensureActiveSelection();
        }
        return removed;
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

    /** Moves old plaintext provider keys into the opaque credential store on first read. */
    private JSONArray loadProviders(JSONArray rows) throws Exception {
        if (secretStore == null) return rows;
        boolean changed = false;
        JSONArray visible = new JSONArray();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject raw = rows.optJSONObject(i);
            if (raw == null) continue;
            JSONObject copy = new JSONObject(raw.toString());
            String providerId = copy.optString("id", "").trim();
            String plaintext = copy.optString("apiKey", "").trim();
            String reference = copy.optString("apiKeyRef", "").trim();
            boolean rowChanged = false;
            if (!plaintext.isEmpty() && !providerId.isEmpty()) {
                String migrated = secretStore.putProviderSecret(providerId, plaintext);
                if (!migrated.isEmpty()) {
                    copy.put("apiKeyRef", migrated);
                    copy.remove("apiKey");
                    reference = migrated;
                    changed = true;
                    rowChanged = true;
                }
            }
            if (!reference.isEmpty()) copy.put("apiKey", secretStore.readProviderSecret(reference));
            visible.put(copy);
            // Do not discard a legacy plaintext row if Keystore write failed. The next read
            // can retry migration; losing a user's provider configuration is worse than a
            // temporary compatibility fallback.
            if (rowChanged) {
                JSONObject persisted = new JSONObject(copy.toString());
                persisted.remove("apiKey");
                rows.put(i, persisted);
            }
        }
        if (changed) store.saveProviders(rows.toString());
        return visible;
    }

    /** Persists provider metadata without credential values. Empty explicit input removes old secret. */
    private String storeProviders(JSONArray input) {
        if (input == null) return "[]";
        if (secretStore == null) return input.toString();
        JSONArray stored = new JSONArray();
        for (int i = 0; i < input.length(); i++) {
            JSONObject supplied = input.optJSONObject(i);
            if (supplied == null) continue;
            try {
                JSONObject copy = new JSONObject(supplied.toString());
                String providerId = copy.optString("id", "").trim();
                String oldReference = copy.optString("apiKeyRef", "").trim();
                if (copy.has("apiKey")) {
                    String value = copy.optString("apiKey", "").trim();
                    copy.remove("apiKey");
                    if (value.isEmpty()) {
                        if (!oldReference.isEmpty()) secretStore.deleteProviderSecret(oldReference);
                        copy.remove("apiKeyRef");
                    } else if (!providerId.isEmpty()) {
                        String reference = secretStore.putProviderSecret(providerId, value);
                        if (!reference.isEmpty()) {
                            copy.put("apiKeyRef", reference);
                            if (!oldReference.isEmpty() && !oldReference.equals(reference)) {
                                secretStore.deleteProviderSecret(oldReference);
                            }
                        } else if (!oldReference.isEmpty()) {
                            // Existing secret stays usable if its replacement could not be
                            // committed. New secret is not persisted in plaintext.
                            copy.put("apiKeyRef", oldReference);
                        }
                    }
                }
                stored.put(copy);
            } catch (Throwable ignored) { }
        }
        return stored.toString();
    }
}

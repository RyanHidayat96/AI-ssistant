package com.aissistant.app.data;

import org.json.JSONArray;
import org.json.JSONObject;
import com.aissistant.core.NativeCore;

import java.util.Set;

/**
 * Owns persisted provider/model credential integration, delegating selection,
 * classification, and local-model mutation to Rust {@code aissistant-data}.
 */
public final class ModelRepository {

    public static final String PROVIDER_TYPE_OPENAI = "openai";
    public static final String PROVIDER_TYPE_LOCAL_GGUF = "local_gguf";
    public static final String API_FORMAT_OPENAI = "openai";
    public static final String API_FORMAT_ANTHROPIC = "anthropic";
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
        if (rows == null || id == null || id.isEmpty()) return null;
        JSONObject found = parseNullableObject(NativeCore.callString(
                "data.domain", "modelFindById", rows.toString(), id));
        if (found == null) return null;
        String targetId = found.optString("id", id);
        for (int i = 0; i < rows.length(); i++) {
            JSONObject item = rows.optJSONObject(i);
            if (item != null && targetId.equals(item.optString("id", ""))) {
                return item;
            }
        }
        return found;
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
        return provider != null && NativeCore.callBoolean(
                "data.domain", "modelIsLocalProvider", provider.toString());
    }

    public static boolean isLocalModel(JSONObject model) {
        return model != null && NativeCore.callBoolean(
                "data.domain", "modelIsLocalModel", model.toString());
    }

    public static String normalizeApiFormat(String rawFormat, String baseUrl) {
        String normalized = NativeCore.callString(
                "platform.aiclient", "normalizeApiFormat",
                rawFormat == null ? "" : rawFormat,
                baseUrl == null ? "" : baseUrl);
        return API_FORMAT_ANTHROPIC.equals(normalized) ? API_FORMAT_ANTHROPIC : API_FORMAT_OPENAI;
    }

    public static String apiFormatFor(JSONObject provider) {
        if (provider == null || isLocalProvider(provider)) return API_FORMAT_OPENAI;
        return normalizeApiFormat(
                provider.optString("apiFormat", ""),
                provider.optString("baseUrl", ""));
    }

    public JSONObject ensureLocalProvider(String displayName) {
        JSONArray ps = providers();
        try {
            JSONObject res = new JSONObject(NativeCore.callString(
                    "data.domain", "modelEnsureLocalProvider", ps.toString(), displayName));
            if (res.optBoolean("created", false)) {
                saveProviders(res.optJSONArray("providers"));
            }
            JSONObject p = res.optJSONObject("provider");
            return p != null ? p : new JSONObject();
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    public JSONObject upsertLocalModel(String id, String label, String filename, String localPath,
                                       long sizeBytes, int ctxSize, int threads,
                                       boolean toolsEnabled, boolean uncensored) {
        ensureLocalProvider(null);
        JSONArray ms = models();
        try {
            JSONObject res = new JSONObject(NativeCore.callString(
                    "data.domain", "modelUpsertLocal",
                    ms.toString(), id, label, filename, localPath,
                    sizeBytes, ctxSize, threads, toolsEnabled, uncensored));
            saveModels(res.optJSONArray("models"));
            JSONObject m = res.optJSONObject("model");
            return m != null ? m : new JSONObject();
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    public boolean removeLocalModel(String id) {
        if (id == null || id.trim().isEmpty()) return false;
        try {
            JSONObject res = new JSONObject(NativeCore.callString(
                    "data.domain", "modelRemove", models().toString(), id));
            boolean removed = res.optBoolean("removed", false);
            if (removed) {
                saveModels(res.optJSONArray("models"));
                ensureActiveSelection();
            }
            return removed;
        } catch (Throwable ignored) {
            return false;
        }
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
        return parseNullableObject(NativeCore.callString(
                "data.domain", "modelFirstEnabled",
                models().toString(), providers().toString(), excludedId));
    }

    public JSONObject nextEnabledModelAfter(String afterId, Set<String> triedIds) {
        JSONArray tried = new JSONArray();
        if (triedIds != null) {
            for (String s : triedIds) tried.put(s);
        }
        return parseNullableObject(NativeCore.callString(
                "data.domain", "modelNextEnabledAfter",
                models().toString(), providers().toString(), afterId, tried.toString()));
    }

    public JSONObject selectCompliantModel(String afterId, String requiredProviderId,
                                            Set<String> blockedIds, Set<String> triedIds,
                                            boolean allowLocalFallback) {
        JSONArray blocked = new JSONArray();
        if (blockedIds != null) {
            for (String s : blockedIds) blocked.put(s);
        }
        JSONArray tried = new JSONArray();
        if (triedIds != null) {
            for (String s : triedIds) tried.put(s);
        }
        JSONArray ms = models();
        String chosenId = NativeCore.callString(
                "data.domain", "modelSelectCompliantId",
                ms.toString(), afterId, requiredProviderId,
                blocked.toString(), tried.toString(), allowLocalFallback);
        if (chosenId == null || chosenId.isEmpty()) return null;
        return findById(ms, chosenId);
    }

    public void ensureActiveSelection() {
        JSONObject active = activeModel();
        if (active != null && active.optBoolean("enabled", true) && providerFor(active) != null) return;
        JSONObject next = firstEnabledModel(null);
        store.setActiveModelId(next == null ? "" : next.optString("id"));
    }

    public void migrateLegacyEndpoint() {
        try {
            if (providers().length() > 0 || store.legacyBaseUrl().isEmpty()) return;
            JSONObject res = new JSONObject(NativeCore.callString(
                    "data.domain", "modelBuildLegacyMigration",
                    store.legacyBaseUrl(), store.legacyApiKey(), store.legacyModel()));
            saveProviders(res.optJSONArray("providers"));
            saveModels(res.optJSONArray("models"));
            store.setActiveModelId(res.optString("model_id", ""));
            store.clearLegacyEndpoint();
        } catch (Throwable ignored) { }
    }

    private static String sanitizeApiKey(String raw) {
        if (raw == null) return "";
        try {
            return NativeCore.callString("platform.aiclient", "sanitizeApiKey", raw);
        } catch (Throwable ignored) {
            return raw.trim();
        }
    }

    private JSONArray loadProviders(JSONArray rows) throws Exception {
        if (secretStore == null) return rows;
        boolean changed = false;
        JSONArray visible = new JSONArray();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject raw = rows.optJSONObject(i);
            if (raw == null) continue;
            JSONObject copy = new JSONObject(raw.toString());
            String providerId = copy.optString("id", "").trim();
            String plaintext = sanitizeApiKey(copy.optString("apiKey", ""));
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
            if (rowChanged) {
                JSONObject persisted = new JSONObject(copy.toString());
                persisted.remove("apiKey");
                rows.put(i, persisted);
            }
        }
        if (changed) store.saveProviders(rows.toString());
        return visible;
    }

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
                    String value = sanitizeApiKey(copy.optString("apiKey", ""));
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
                            copy.put("apiKeyRef", oldReference);
                        }
                    }
                }
                stored.put(copy);
            } catch (Throwable ignored) { }
        }
        return stored.toString();
    }

    /**
     * Filters and ranks models for the Choose Model picker on every typed character.
     * Matches all whitespace-delimited tokens across label, model id/name, and provider name,
     * ranking prefix and path-segment matches ahead of substring matches while keeping order stable.
     */
    public static java.util.List<JSONObject> filterPickerModels(
            java.util.List<JSONObject> enabled,
            java.util.Map<String, String> providerNamesById,
            String rawQuery) {
        java.util.ArrayList<JSONObject> out = new java.util.ArrayList<>();
        if (enabled == null || enabled.isEmpty()) return out;
        String q = rawQuery == null ? "" : rawQuery.trim().toLowerCase(java.util.Locale.ENGLISH);
        if (q.isEmpty()) {
            out.addAll(enabled);
            return out;
        }
        String[] tokens = q.split("\\s+");
        java.util.ArrayList<JSONObject> rank0 = new java.util.ArrayList<>();
        java.util.ArrayList<JSONObject> rank1 = new java.util.ArrayList<>();
        java.util.ArrayList<JSONObject> rank2 = new java.util.ArrayList<>();
        java.util.ArrayList<JSONObject> rank3 = new java.util.ArrayList<>();
        for (int i = 0; i < enabled.size(); i++) {
            JSONObject m = enabled.get(i);
            if (m == null) continue;
            String label = m.optString("label", "").trim().toLowerCase(java.util.Locale.ENGLISH);
            String name = m.optString("name", "").trim().toLowerCase(java.util.Locale.ENGLISH);
            String prov = providerNamesById == null ? "" : providerNamesById.getOrDefault(
                    m.optString("providerId", ""), "");
            prov = prov == null ? "" : prov.trim().toLowerCase(java.util.Locale.ENGLISH);
            boolean allMatched = true;
            for (String tok : tokens) {
                if (tok.isEmpty()) continue;
                if (!label.contains(tok) && !name.contains(tok) && !prov.contains(tok)) {
                    allMatched = false;
                    break;
                }
            }
            if (!allMatched) continue;
            if (label.startsWith(q) || name.startsWith(q) || hasSlashSegmentPrefix(name, q)) {
                rank0.add(m);
            } else if (hasWordBoundaryPrefix(label, q) || hasWordBoundaryPrefix(name, q)) {
                rank1.add(m);
            } else if (prov.startsWith(q)) {
                rank2.add(m);
            } else {
                rank3.add(m);
            }
        }
        out.addAll(rank0);
        out.addAll(rank1);
        out.addAll(rank2);
        out.addAll(rank3);
        return out;
    }

    private static boolean hasSlashSegmentPrefix(String value, String prefix) {
        if (value.isEmpty() || prefix.isEmpty()) return false;
        String[] parts = value.split("/");
        for (String part : parts) {
            if (part.startsWith(prefix)) return true;
        }
        return false;
    }

    private static boolean hasWordBoundaryPrefix(String value, String prefix) {
        if (value.isEmpty() || prefix.isEmpty()) return false;
        int len = value.length();
        int plen = prefix.length();
        for (int i = 0; i <= len - plen; i++) {
            boolean atBoundary = i == 0;
            if (!atBoundary) {
                char prev = value.charAt(i - 1);
                atBoundary = prev == '/' || prev == '-' || prev == '_'
                        || prev == ':' || prev == '.' || prev == ' ';
            }
            if (atBoundary && value.startsWith(prefix, i)) return true;
        }
        return false;
    }

    private static JSONObject parseNullableObject(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try {
            return new JSONObject(raw);
        } catch (Throwable ignored) {
            return null;
        }
    }
}

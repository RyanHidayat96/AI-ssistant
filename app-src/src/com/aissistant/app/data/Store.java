package com.aissistant.app.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.aissistant.app.ReleaseRollout;

/**
 * Endpoint configuration + all chat sessions, kept in the app's PRIVATE SharedPreferences so the
 * API key never lands in a world-readable file. Nothing here is ever sent anywhere except the
 * endpoint the user configured.
 *
 * Sessions are one JSON array under "sessions"; the active one's id lives under "activeId".
 * A single legacy transcript ("history") from older builds is migrated by MainActivity.
 */
/**
 * Durable local settings store.
 *
 * This class owns preference keys only. Domain repositories decide how those values are
 * structured, migrated, and selected.
 */
public final class Store implements ModelStore, SessionStore, ProviderCooldownStore, ProviderSecretStore {

    private static final String PREF = "aissistant";
    public static final String LANGUAGE_SYSTEM = "system";
    public static final String LANGUAGE_INDONESIAN = "id";
    public static final String LANGUAGE_ENGLISH = "en";
    private final SharedPreferences sp;
    private final ProviderSecretStore providerSecrets;

    public Store(Context ctx) {
        this.sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        this.providerSecrets = new AndroidKeystoreProviderSecretStore(ctx.getApplicationContext());
    }

    // ---- release rollout and forward-only preference migration --------------------------

    /** Unknown flags cannot be persisted or accidentally turn on an unreviewed code path. */
    public boolean releaseFlagEnabled(String flag) {
        if (!ReleaseRollout.isKnown(flag)) return false;
        return sp.getBoolean("releaseFlag." + flag, ReleaseRollout.defaultEnabled(flag));
    }

    public void setReleaseFlagEnabled(String flag, boolean enabled) {
        if (!ReleaseRollout.isKnown(flag)) return;
        sp.edit().putBoolean("releaseFlag." + flag, enabled).apply();
    }

    public int releaseMigrationVersion() {
        return Math.max(0, sp.getInt("releaseMigrationVersion", 0));
    }

    /** Version marker only: individual repositories retain their own backward-compatible readers. */
    public ReleaseRollout.Migration migrateReleaseState() {
        ReleaseRollout.Migration migration = ReleaseRollout.migrationFrom(releaseMigrationVersion());
        if (migration.changed) sp.edit().putInt("releaseMigrationVersion", migration.toVersion).apply();
        return migration;
    }

    // ---- agent parameters ---------------------------------------------------------------

    public int temperature() { return sp.getInt("temperature", 30); }        // percent, 0..100
    public int timeoutSec() { return sp.getInt("timeoutSec", 180); }
    public boolean autoRun() { return true; }  // always live; a stored "false" from earlier builds must not queue commands
    public boolean modelFallbackEnabled() { return sp.getBoolean("modelFallbackEnabled", false); }
    public void setModelFallbackEnabled(boolean enabled) { sp.edit().putBoolean("modelFallbackEnabled", enabled).apply(); }
    public int localDefaultCtxSize() { return Math.max(0, sp.getInt("localDefaultCtxSize", 0)); }
    public void setLocalDefaultCtxSize(int ctx) { sp.edit().putInt("localDefaultCtxSize", Math.max(0, ctx)).apply(); }
    public int localThreads() { return Math.max(0, sp.getInt("localThreads", 0)); }
    public void setLocalThreads(int threads) { sp.edit().putInt("localThreads", Math.max(0, threads)).apply(); }
    public int localIdleUnloadMinutes() { return Math.max(0, sp.getInt("localIdleUnloadMinutes", 10)); }
    public void setLocalIdleUnloadMinutes(int mins) { sp.edit().putInt("localIdleUnloadMinutes", Math.max(0, mins)).apply(); }
    public String localBackendMode() {
        return com.aissistant.app.local.LocalHardwareProfile.normalizeBackendMode(
                sp.getString("localBackendMode", com.aissistant.app.local.LocalHardwareProfile.BACKEND_AUTO), false);
    }
    public void setLocalBackendMode(String mode) {
        sp.edit().putString("localBackendMode",
                com.aissistant.app.local.LocalHardwareProfile.normalizeBackendMode(mode, false)).apply();
    }
    public int localGpuLayers() {
        return com.aissistant.app.local.LocalHardwareProfile.clampGpuLayers(sp.getInt("localGpuLayers", 0));
    }
    public void setLocalGpuLayers(int layers) {
        sp.edit().putInt("localGpuLayers",
                com.aissistant.app.local.LocalHardwareProfile.clampGpuLayers(layers)).apply();
    }
    public boolean localApiServerExposed() { return sp.getBoolean("localApiServerExposed", false); }
    public void setLocalApiServerExposed(boolean exposed) { sp.edit().putBoolean("localApiServerExposed", exposed).apply(); }
    public int localApiPort() {
        int port = sp.getInt("localApiPort", 4891);
        return (port >= 1024 && port <= 65535) ? port : 4891;
    }
    public void setLocalApiPort(int port) {
        int safe = (port >= 1024 && port <= 65535) ? port : 4891;
        sp.edit().putInt("localApiPort", safe).apply();
    }
    public String localApiKey() {
        String ref = sp.getString("localApiKeyRef", "");
        if (ref == null || ref.trim().isEmpty()) return "local123456";
        String val = readProviderSecret(ref);
        return (val == null || val.trim().isEmpty()) ? "local123456" : val.trim();
    }
    public void setLocalApiKey(String key) {
        String oldRef = sp.getString("localApiKeyRef", "");
        String clean = key == null ? "" : key.trim();
        if (clean.isEmpty() || "local123456".equals(clean)) {
            if (oldRef != null && !oldRef.isEmpty()) deleteProviderSecret(oldRef);
            sp.edit().remove("localApiKeyRef").apply();
            return;
        }
        String nextRef = putProviderSecret("local_openai_gateway", clean);
        sp.edit().putString("localApiKeyRef", nextRef == null ? "" : nextRef).apply();
        if (oldRef != null && !oldRef.isEmpty() && !oldRef.equals(nextRef)) {
            deleteProviderSecret(oldRef);
        }
    }
    public String localApiDefaultModel() {
        String v = sp.getString("localApiDefaultModel", "");
        if (v == null) return "";
        String clean = v.trim();
        return "active".equalsIgnoreCase(clean) ? "" : clean;
    }
    public void setLocalApiDefaultModel(String modelId) {
        String clean = modelId == null ? "" : modelId.trim();
        if ("active".equalsIgnoreCase(clean)) clean = "";
        sp.edit().putString("localApiDefaultModel", clean).apply();
    }
    public boolean agentTeamworkEnabled() { return sp.getBoolean("agentTeamworkEnabled", false); }
    public void setAgentTeamworkEnabled(boolean enabled) { sp.edit().putBoolean("agentTeamworkEnabled", enabled).apply(); }

    // ---- fast UI accelerator ------------------------------------------------------------
    public boolean fastUiEnabled() { return sp.getBoolean("fastUiEnabled", false); }
    public void setFastUiEnabled(boolean enabled) { sp.edit().putBoolean("fastUiEnabled", enabled).apply(); }

    public String fastUiBaseUrl() {
        String v = sp.getString("fastUiBaseUrl", "");
        return v == null ? "" : v.trim();
    }
    public void setFastUiBaseUrl(String url) {
        sp.edit().putString("fastUiBaseUrl", url == null ? "" : url.trim()).apply();
    }

    public String fastUiModel() {
        String v = sp.getString("fastUiModel", "");
        return v == null ? "" : v.trim();
    }
    public void setFastUiModel(String model) {
        sp.edit().putString("fastUiModel", model == null ? "" : model.trim()).apply();
    }

    public String fastUiApiKey() {
        String ref = sp.getString("fastUiApiKeyRef", "");
        if (ref == null || ref.trim().isEmpty()) return "";
        String val = readProviderSecret(ref);
        return val == null ? "" : val;
    }

    public void setFastUiApiKey(String key) {
        String oldRef = sp.getString("fastUiApiKeyRef", "");
        String clean = key == null ? "" : key.trim();
        if (clean.isEmpty()) {
            if (oldRef != null && !oldRef.isEmpty()) deleteProviderSecret(oldRef);
            sp.edit().remove("fastUiApiKeyRef").apply();
            return;
        }
        String nextRef = putProviderSecret("fast_ui_accelerator", clean);
        sp.edit().putString("fastUiApiKeyRef", nextRef == null ? "" : nextRef).apply();
        if (oldRef != null && !oldRef.isEmpty() && !oldRef.equals(nextRef)) {
            deleteProviderSecret(oldRef);
        }
    }

    public boolean isFastUiReady() {
        return fastUiEnabled()
                && !fastUiBaseUrl().trim().isEmpty()
                && !fastUiModel().trim().isEmpty()
                && !fastUiApiKey().trim().isEmpty();
    }
    public String recentWorkspacesJson() { return sp.getString("recentWorkspacesJson", "[]"); }
    public void setRecentWorkspacesJson(String json) { sp.edit().putString("recentWorkspacesJson", json == null ? "[]" : json).apply(); }
    public int thinking() { return sp.getInt("thinking", 3); }   // 0 off, 1 low, 2 high, 3 auto

    /** Provider cooldown survives a turn/app restart so a 429 cannot become a request storm. */
    public long providerRateLimitUntil(String providerId) {
        return sp.getLong(rateLimitKey(providerId, "until"), 0L);
    }

    public int providerRateLimitStreak(String providerId) {
        return Math.max(0, sp.getInt(rateLimitKey(providerId, "streak"), 0));
    }

    public void setProviderRateLimitCooldown(String providerId, long untilMs, int streak) {
        if (providerId == null || providerId.trim().isEmpty()) return;
        sp.edit()
                .putLong(rateLimitKey(providerId, "until"), Math.max(0L, untilMs))
                .putInt(rateLimitKey(providerId, "streak"), Math.max(0, Math.min(16, streak)))
                .apply();
    }

    public void clearProviderRateLimitCooldown(String providerId) {
        if (providerId == null || providerId.trim().isEmpty()) return;
        sp.edit().remove(rateLimitKey(providerId, "until"))
                .remove(rateLimitKey(providerId, "streak")).apply();
    }

    private static String rateLimitKey(String providerId, String field) {
        return "providerRateLimit." + (providerId == null ? "" : providerId.trim()) + "." + field;
    }

    /** cached inventory of the device's tools, injected into the system prompt */
    public String toolProbe() { return sp.getString("toolProbe", ""); }
    public long toolProbeAt() { return sp.getLong("toolProbeAt", 0L); }
    public void setToolProbe(String s) { sp.edit().putString("toolProbe", s).putLong("toolProbeAt", System.currentTimeMillis()).apply(); }

    public void save(int temperature, int timeoutSec, boolean autoRun, int thinking, boolean modelFallbackEnabled) {
        sp.edit()
                .putInt("temperature", Math.max(0, Math.min(100, temperature)))
                .putInt("timeoutSec", Math.max(20, Math.min(1800, timeoutSec)))
                .putBoolean("autoRun", autoRun)
                .putInt("thinking", Math.max(0, Math.min(3, thinking)))
                .putBoolean("modelFallbackEnabled", modelFallbackEnabled)
                .apply();
    }

    // ---- theme, haptics & personalization ------------------------------------------------

    public String themeMode() {
        String m = sp.getString("themeMode", "oled");
        return "light".equals(m) ? "light" : "oled";
    }

    public void setThemeMode(String mode) {
        sp.edit().putString("themeMode", "light".equalsIgnoreCase(mode) ? "light" : "oled").apply();
    }

    public String accentPreset() {
        String a = sp.getString("accentPreset", "emerald");
        return (a == null || a.trim().isEmpty()) ? "emerald" : a.trim();
    }

    public void setAccentPreset(String preset) {
        sp.edit().putString("accentPreset", preset == null || preset.trim().isEmpty() ? "emerald" : preset.trim()).apply();
    }

    public boolean hapticsEnabled() {
        return sp.getBoolean("hapticsEnabled", true);
    }

    public void setHapticsEnabled(boolean enabled) {
        sp.edit().putBoolean("hapticsEnabled", enabled).apply();
    }

    public String customInstructions() {
        return sp.getString("customInstructions", "");
    }

    public void setCustomInstructions(String text) {
        String clean = text == null ? "" : text.trim();
        if (clean.length() > 2000) clean = clean.substring(0, 2000);
        sp.edit().putString("customInstructions", clean).apply();
    }

    public boolean referenceChatHistory() {
        return sp.getBoolean("referenceChatHistory", false);
    }

    public void setReferenceChatHistory(boolean enabled) {
        sp.edit().putBoolean("referenceChatHistory", enabled).apply();
    }

    // ---- language -----------------------------------------------------------------------

    public String languageMode() {
        return normalizeLanguageMode(sp.getString("languageMode", LANGUAGE_SYSTEM));
    }

    public void setLanguageMode(String mode) {
        sp.edit().putString("languageMode", normalizeLanguageMode(mode)).apply();
    }

    private static String normalizeLanguageMode(String mode) {
        if (LANGUAGE_INDONESIAN.equals(mode) || LANGUAGE_ENGLISH.equals(mode)) return mode;
        return LANGUAGE_SYSTEM;
    }

    // ---- app lock -----------------------------------------------------------------------

    public boolean appLockEnabled() {
        return sp.getBoolean("appLockEnabled", false)
                && !sp.getString("appLockHash", "").isEmpty()
                && !sp.getString("appLockSalt", "").isEmpty();
    }
    public String appLockHash() { return sp.getString("appLockHash", ""); }
    public String appLockSalt() { return sp.getString("appLockSalt", ""); }
    public String appLockKdf() { return sp.getString("appLockKdf", ""); }
    public int appLockIterations() { return sp.getInt("appLockIterations", 0); }
    public boolean fingerprintUnlockEnabled() { return sp.getBoolean("fingerprintUnlockEnabled", false); }

    public void enableAppLock(String hash, String salt, String kdf, int iterations) {
        if (hash == null || hash.isEmpty() || salt == null || salt.isEmpty()) return;
        sp.edit()
                .putBoolean("appLockEnabled", true)
                .putString("appLockHash", hash)
                .putString("appLockSalt", salt)
                .putString("appLockKdf", kdf == null ? "" : kdf)
                .putInt("appLockIterations", iterations)
                .apply();
    }

    public void disableAppLock() {
        sp.edit()
                .putBoolean("appLockEnabled", false)
                .putBoolean("fingerprintUnlockEnabled", false)
                .remove("appLockHash")
                .remove("appLockSalt")
                .remove("appLockKdf")
                .remove("appLockIterations")
                .apply();
    }

    public void setFingerprintUnlockEnabled(boolean enabled) {
        sp.edit().putBoolean("fingerprintUnlockEnabled", enabled && appLockEnabled()).apply();
    }

    // ---- providers & models -------------------------------------------------------------

    @Override public String providersJson() { return sp.getString("providers", ""); }
    @Override public void saveProviders(String json) { sp.edit().putString("providers", json == null ? "" : json).apply(); }

    @Override public String putProviderSecret(String providerId, String secret) {
        return providerSecrets.putProviderSecret(providerId, secret);
    }

    @Override public String readProviderSecret(String reference) {
        return providerSecrets.readProviderSecret(reference);
    }

    @Override public void deleteProviderSecret(String reference) {
        providerSecrets.deleteProviderSecret(reference);
    }

    @Override public String modelsJson() { return sp.getString("models", ""); }
    @Override public void saveModels(String json) { sp.edit().putString("models", json == null ? "" : json).apply(); }

    @Override public String activeModelId() { return sp.getString("activeModelId", ""); }
    @Override public void setActiveModelId(String id) { sp.edit().putString("activeModelId", id == null ? "" : id).apply(); }

    // ---- permission gate (installs etc.) -------------------------------------------------

    public boolean allowAlways(String cat) { return sp.getBoolean("allow_" + cat, false); }
    public void setAllowAlways(String cat, boolean b) { sp.edit().putBoolean("allow_" + cat, b).apply(); }

    /** per-conversation grant ("di percakapan ini") - keyed by session id so it survives a restart */
    public boolean allowChat(String cat, String sid) { return sp.getBoolean("allowc_" + cat + "_" + sid, false); }
    public void setAllowChat(String cat, String sid, boolean b) {
        if (sid == null || sid.isEmpty()) return;
        sp.edit().putBoolean("allowc_" + cat + "_" + sid, b).apply();
    }

    // ---- legacy single endpoint (migration source only) ---------------------------------

    @Override public String legacyBaseUrl() { return sp.getString("baseUrl", ""); }
    @Override public String legacyApiKey() { return sp.getString("apiKey", ""); }
    @Override public String legacyModel() { return sp.getString("model", ""); }
    @Override public void clearLegacyEndpoint() { sp.edit().remove("baseUrl").remove("apiKey").remove("model").apply(); }

    // ---- chat sessions ------------------------------------------------------------------

    @Override public String sessionsJson() { return sp.getString("sessions", ""); }

    @Override public void saveSessions(String json) {
        sp.edit().putString("sessions", json == null ? "" : json).apply();
    }

    @Override public String activeId() { return sp.getString("activeId", ""); }

    @Override public void setActiveId(String id) {
        sp.edit().putString("activeId", id == null ? "" : id).apply();
    }

    // ---- legacy single-transcript (pre-sessions builds) ---------------------------------

    @Override public String legacyHistory() { return sp.getString("history", ""); }

    @Override public void clearLegacyHistory() { sp.edit().remove("history").apply(); }
}

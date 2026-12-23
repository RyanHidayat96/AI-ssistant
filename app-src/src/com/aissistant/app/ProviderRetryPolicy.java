package com.aissistant.app;

/** Pure recovery decisions shared by transport, UI classification, and offline tests. */
public final class ProviderRetryPolicy {
    enum Failure { NONE, ACCOUNT_LIMIT, UPSTREAM_OVERLOAD, BILLING, AUTH, REQUEST_SIZE, TRANSIENT, OTHER }
    /** Ordinary transport retries never block a live turn longer than this. */
    static final long MAX_AUTOMATIC_WAIT_MS = 20_000L;
    /** A foreground agent may preserve one short account cooldown, then retry the same provider once. */
    static final long MAX_SESSION_COOLDOWN_RESUME_MS = 120_000L;
    static final int MAX_SESSION_COOLDOWN_RESUMES = 1;
    static final long MAX_PROVIDER_COOLDOWN_MS = 4L * 60L * 60L * 1000L;

    private ProviderRetryPolicy() { }

    static Failure classify(int status, String message) {
        return Failure.valueOf(classifyName(status, message));
    }

    public static String classifyName(int status, String message) {
        return com.aissistant.core.NativeCore.callString(
                "platform.provider_retry", "classifyName",
                status, message == null ? "" : message);
    }

    /** Endpoint plus credential: duplicate model cards share a cooldown, new credentials do not. */
    public static String providerKey(String baseUrl, String apiKey) {
        return com.aissistant.core.NativeCore.providerKey(
                baseUrl == null ? "" : baseUrl,
                apiKey == null ? "" : apiKey);
    }

    /** Valid server hints win. Zero is a valid hint; -1 means absent or invalid. */
    static long retryAfterMs(String raw, long nowMs) {
        if (raw == null) return -1L;
        return com.aissistant.core.NativeCore.callLong(
                "platform.provider_retry", "retryAfterMs", raw, nowMs);
    }

    public static long retryAfterBodyMs(String body) {
        if (body == null) return -1L;
        return com.aissistant.core.NativeCore.callLong(
                "platform.provider_retry", "retryAfterBodyMs", body);
    }

    /** Retry delay for an upstream outage. Account limits use persistentCooldownMs instead. */
    static long retryDelayMs(Failure failure, int previousFailures, long hintMs, double jitter) {
        return retryDelayMsByName(failure == null ? "" : failure.name(), previousFailures, hintMs, jitter);
    }

    public static long retryDelayMsByName(String failureName, int previousFailures, long hintMs, double jitter) {
        return com.aissistant.core.NativeCore.callLong(
                "platform.provider_retry", "retryDelayMsByName",
                failureName == null ? "" : failureName, previousFailures, hintMs, jitter);
    }

    /**
     * Durable account throttling: 60s, 2m, 4m ... up to 4h. A server hint can only extend it.
     * Jitter starts on the first unhinted cooldown so concurrent sessions do not retry together.
     */
    public static long persistentCooldownMs(int previousLimits, long hintMs, double jitter) {
        return com.aissistant.core.NativeCore.callLong(
                "platform.provider_retry", "persistentCooldownMs",
                previousLimits, hintMs, jitter);
    }

    static boolean persistsCooldown(Failure failure) {
        return failure == Failure.ACCOUNT_LIMIT;
    }

    public static boolean isDnsOrTlsOutage(int status, String message) {
        if (message == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "platform.provider_retry", "isDnsOrTlsOutage", status, message);
    }

    public static boolean isContextLimit(int status, String message) {
        return com.aissistant.core.NativeCore.callBoolean(
                "platform.provider_retry", "isContextLimit",
                status, message == null ? "" : message);
    }

    public static boolean isOutputLimit(int status, String message) {
        if (message == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "platform.provider_retry", "isOutputLimit", status, message);
    }

    public static boolean isMalformedStream(String message) {
        if (message == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "platform.provider_retry", "isMalformedStream", message);
    }

    static boolean retriesInTransport(Failure failure) {
        return failure == Failure.ACCOUNT_LIMIT || failure == Failure.UPSTREAM_OVERLOAD
                || failure == Failure.TRANSIENT;
    }

    /** Never keep a foreground session alive indefinitely or turn a rate limit into a request storm. */
    public static boolean shouldResumeSameProviderSession(long waitMs, int completedResumes) {
        return com.aissistant.core.NativeCore.callBoolean(
                "platform.provider_retry", "shouldResumeSameProviderSession",
                waitMs, completedResumes);
    }

    public static String classifyParamRejection(int status, String error) {
        if ((status != 400 && status != 422) || error == null) return "NONE";
        return com.aissistant.core.NativeCore.callString(
                "platform.provider_retry", "classifyParamRejection", status, error);
    }

    public static boolean canRetryPlain(int status, String error) {
        if ((status != 400 && status != 422) || error == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "platform.provider_retry", "canRetryPlain", status, error);
    }
}

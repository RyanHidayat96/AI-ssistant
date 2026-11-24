package com.aissistant.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure recovery decisions shared by transport, UI classification, and offline tests. */
public final class ProviderRetryPolicy {
    enum Failure { NONE, ACCOUNT_LIMIT, UPSTREAM_OVERLOAD, BILLING, AUTH, REQUEST_SIZE, TRANSIENT, OTHER }
    /** Ordinary transport retries never block a live turn longer than this. */
    static final long MAX_AUTOMATIC_WAIT_MS = 20_000L;
    /** A foreground agent may preserve one short account cooldown, then retry the same provider once. */
    static final long MAX_SESSION_COOLDOWN_RESUME_MS = 120_000L;
    static final int MAX_SESSION_COOLDOWN_RESUMES = 1;
    static final long MAX_PROVIDER_COOLDOWN_MS = 4L * 60L * 60L * 1000L;
    private static final Pattern HTTP_CODE = Pattern.compile("^http (\\d{3})\\b");
    private static final Pattern RETRY_VALUE = Pattern.compile(
            "(?:retry[_ -]?after|retryDelay|quotaResetDelay|try again in)[\\s\"':=]*"
                    + "(\\d+(?:\\.\\d+)?)\\s*(ms|milliseconds?|s|seconds?|secs?|m|minutes?|mins?)?\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern RESET_VALUE = Pattern.compile(
            "resets? in\\s+(?:(\\d+(?:\\.\\d+)?)\\s*(?:hours?|hrs?|h)\\b\\s*)?"
                    + "(?:(\\d+(?:\\.\\d+)?)\\s*(?:minutes?|mins?|m)\\b\\s*)?"
                    + "(?:(\\d+(?:\\.\\d+)?)\\s*(?:seconds?|secs?|s)\\b)?", Pattern.CASE_INSENSITIVE);

    private ProviderRetryPolicy() { }

    static Failure classify(int status, String message) {
        return Failure.valueOf(classifyName(status, message));
    }

    public static String classifyName(int status, String message) {
        if (rustanything.AissistantCoreNative.canUseNative(message)) {
            return rustanything.AissistantCoreNative.callString(
                    "app-provider-retry-rs", "classifyName", status, message);
        }
        String e = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (status == 0) {
            Matcher m = HTTP_CODE.matcher(e);
            if (m.find()) status = Integer.parseInt(m.group(1));
        }
        // Permanent account/request problems can be wrapped as HTTP 429 by gateways.
        if (status == 401 || status == 403 || e.contains("invalid_api_key")
                || e.contains("invalid api key") || e.contains("authentication_error")) return "AUTH";
        if (status == 402 || e.contains("insufficient_quota") || e.contains("billing_hard_limit")
                || e.contains("check your plan and billing") || e.contains("exceeded your current quota")
                || e.contains("insufficient credit") || e.contains("insufficient balance")
                || e.contains("credit balance") || e.contains("out of credits")
                || e.contains("payment required")) return "BILLING";
        if (status == 413 || e.contains("context_length_exceeded") || e.contains("maximum context")
                || e.contains("context window") || e.contains("context length")
                || e.contains("prompt too long") || e.contains("request too large")
                || e.contains("payload too large") || e.contains("request_too_large")
                || (e.contains("max_tokens") && (e.contains("exceed") || e.contains("too large"))))
            return "REQUEST_SIZE";
        if (isUpstreamOverload(status, e)) return "UPSTREAM_OVERLOAD";
        if (status == 429 || e.contains("rate limit") || e.contains("rate_limit")
                || e.contains("too many requests") || e.contains("requests per minute")
                || e.contains("tokens per minute") || e.contains("requests per day")
                || e.contains("quota exceeded")) return "ACCOUNT_LIMIT";
        if ((status >= 500 && status <= 599 && status != 501 && status != 503 && status != 505)
                || status == 408
                || e.contains("connection reset") || e.contains("connection refused")
                || e.contains("broken pipe") || e.contains("socket timeout")
                || e.contains("timed out") || e.contains("network is unreachable")
                || e.contains("unable to resolve host") || e.contains("unknownhostexception")
                || e.contains("sslhandshakeexception") || e.contains("certpathvalidatorexception")
                || e.contains("ssl exception") || e.contains("tlsexception")
                || e.contains("unexpected end of stream") || e.contains("eofexception")
                || e.contains("malformed stream") || e.contains("corrupt stream")
                || e.contains("stream format error"))
            return "TRANSIENT";
        return e.isEmpty() && status < 400 ? "NONE" : "OTHER";
    }

    /** Endpoint plus credential: duplicate model cards share a cooldown, new credentials do not. */
    public static String providerKey(String baseUrl, String apiKey) {
        if (rustanything.AissistantCoreNative.canUseNative(baseUrl, apiKey)) {
            return rustanything.AissistantCoreNative.providerKey(baseUrl, apiKey);
        }
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        if (base.endsWith("/chat/completions"))
            base = base.substring(0, base.length() - "/chat/completions".length());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    (base + "\n" + (apiKey == null ? "" : apiKey.trim())).getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : digest) out.append(String.format(Locale.ROOT, "%02x", b & 255));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            return "";
        }
    }

    /** Valid server hints win. Zero is a valid hint; -1 means absent or invalid. */
    static long retryAfterMs(String raw, long nowMs) {
        if (raw == null || raw.trim().isEmpty()) return -1L;
        String value = raw.trim();
        try {
            double seconds = Double.parseDouble(value);
            if (!Double.isFinite(seconds) || seconds < 0) return -1L;
            return milliseconds(seconds, 1000L);
        } catch (NumberFormatException ignored) { }
        try {
            long at = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
            return Math.max(0L, at - nowMs);
        } catch (RuntimeException ignored) { return -1L; }
    }

    public static long retryAfterBodyMs(String body) {
        if (rustanything.AissistantCoreNative.canUseNative(body)) {
            return rustanything.AissistantCoreNative.callLong(
                    "app-provider-retry-rs", "retryAfterBodyMs", body);
        }
        if (body == null) return -1L;
        Matcher retry = RETRY_VALUE.matcher(body);
        if (retry.find()) {
            String unit = retry.group(2);
            long multiplier = unit != null && unit.toLowerCase(Locale.ROOT).startsWith("ms") ? 1L
                    : unit != null && unit.toLowerCase(Locale.ROOT).startsWith("millisecond") ? 1L
                    : unit != null && unit.toLowerCase(Locale.ROOT).startsWith("m") ? 60_000L : 1000L;
            return milliseconds(Double.parseDouble(retry.group(1)), multiplier);
        }
        Matcher reset = RESET_VALUE.matcher(body);
        if (reset.find() && (reset.group(1) != null || reset.group(2) != null || reset.group(3) != null)) {
            double seconds = number(reset.group(1)) * 3600 + number(reset.group(2)) * 60 + number(reset.group(3));
            return milliseconds(seconds, 1000L);
        }
        return -1L;
    }

    /** Retry delay for an upstream outage. Account limits use persistentCooldownMs instead. */
    static long retryDelayMs(Failure failure, int previousFailures, long hintMs, double jitter) {
        return retryDelayMsByName(failure == null ? "" : failure.name(), previousFailures, hintMs, jitter);
    }

    public static long retryDelayMsByName(String failureName, int previousFailures, long hintMs, double jitter) {
        if (rustanything.AissistantCoreNative.canUseNative(failureName)) {
            return rustanything.AissistantCoreNative.callLong(
                    "app-provider-retry-rs", "retryDelayMsByName",
                    failureName, previousFailures, hintMs, jitter);
        }
        if (hintMs >= 0L) return Math.max(1000L, hintMs);
        int exponent = Math.max(0, Math.min(10, previousFailures));
        long base = Math.min(MAX_AUTOMATIC_WAIT_MS,
                ("UPSTREAM_OVERLOAD".equals(failureName) ? 2_000L : 1_000L) * (1L << exponent));
        return Math.min(MAX_AUTOMATIC_WAIT_MS, withJitter(base, jitter));
    }

    /**
     * Durable account throttling: 60s, 2m, 4m ... up to 4h. A server hint can only extend it.
     * Jitter starts on the first unhinted cooldown so concurrent sessions do not retry together.
     */
    public static long persistentCooldownMs(int previousLimits, long hintMs, double jitter) {
        if (rustanything.AissistantCoreNative.isLoaded()) {
            return rustanything.AissistantCoreNative.callLong(
                    "app-provider-retry-rs", "persistentCooldownMs",
                    previousLimits, hintMs, jitter);
        }
        int exponent = Math.max(0, Math.min(16, previousLimits));
        long base = 60_000L;
        for (int i = 0; i < exponent && base < MAX_PROVIDER_COOLDOWN_MS; i++) {
            base = Math.min(MAX_PROVIDER_COOLDOWN_MS, base * 2L);
        }
        long calculated = Math.min(MAX_PROVIDER_COOLDOWN_MS, withJitter(base, jitter));
        return hintMs >= 0L ? Math.max(calculated, hintMs) : calculated;
    }

    static boolean persistsCooldown(Failure failure) {
        return failure == Failure.ACCOUNT_LIMIT;
    }

    public static boolean isDnsOrTlsOutage(int status, String message) {
        if (rustanything.AissistantCoreNative.canUseNative(message)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-provider-retry-rs", "isDnsOrTlsOutage", status, message);
        }
        String e = message == null ? "" : message.toLowerCase(Locale.ROOT);
        return e.contains("unable to resolve host") || e.contains("unknownhostexception")
                || e.contains("sslhandshakeexception") || e.contains("certpathvalidatorexception")
                || e.contains("ssl exception") || e.contains("tlsexception")
                || e.contains("network is unreachable") || e.contains("connection refused");
    }

    public static boolean isContextLimit(int status, String message) {
        if (rustanything.AissistantCoreNative.canUseNative(message)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-provider-retry-rs", "isContextLimit", status, message);
        }
        String e = message == null ? "" : message.toLowerCase(Locale.ROOT);
        return status == 413 || e.contains("context_length_exceeded") || e.contains("maximum context")
                || e.contains("context window") || e.contains("context length")
                || e.contains("prompt too long");
    }

    public static boolean isOutputLimit(int status, String message) {
        if (rustanything.AissistantCoreNative.canUseNative(message)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-provider-retry-rs", "isOutputLimit", status, message);
        }
        String e = message == null ? "" : message.toLowerCase(Locale.ROOT);
        return (e.contains("max_tokens") && (e.contains("exceed") || e.contains("too large")))
                || e.contains("maximum output") || e.contains("output token limit")
                || e.contains("max output tokens");
    }

    public static boolean isMalformedStream(String message) {
        if (rustanything.AissistantCoreNative.canUseNative(message)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-provider-retry-rs", "isMalformedStream", message);
        }
        String e = message == null ? "" : message.toLowerCase(Locale.ROOT);
        return e.contains("unexpected end of stream") || e.contains("eofexception")
                || e.contains("malformed stream") || e.contains("corrupt stream")
                || e.contains("stream format error") || e.contains("partial stream");
    }

    static boolean retriesInTransport(Failure failure) {
        return failure == Failure.ACCOUNT_LIMIT || failure == Failure.UPSTREAM_OVERLOAD
                || failure == Failure.TRANSIENT;
    }

    /** Never keep a foreground session alive indefinitely or turn a rate limit into a request storm. */
    public static boolean shouldResumeSameProviderSession(long waitMs, int completedResumes) {
        if (rustanything.AissistantCoreNative.isLoaded()) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-provider-retry-rs", "shouldResumeSameProviderSession",
                    waitMs, completedResumes);
        }
        return waitMs > MAX_AUTOMATIC_WAIT_MS && waitMs <= MAX_SESSION_COOLDOWN_RESUME_MS
                && completedResumes < MAX_SESSION_COOLDOWN_RESUMES;
    }

    public static boolean canRetryPlain(int status, String error) {
        if (rustanything.AissistantCoreNative.canUseNative(error)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-provider-retry-rs", "canRetryPlain", status, error);
        }
        if (status != 400 || classify(status, error) != Failure.OTHER) return false;
        String e = error == null ? "" : error.toLowerCase(Locale.ROOT);
        boolean optionalField = e.contains("thinking") || e.contains("reasoning") || e.contains("stream_options");
        return optionalField && (e.contains("unsupported") || e.contains("unrecognized") || e.contains("unknown")
                || e.contains("extra inputs") || e.contains("extra fields") || e.contains("not permitted"));
    }

    private static double number(String s) { return s == null ? 0 : Double.parseDouble(s); }
    private static boolean isUpstreamOverload(int status, String error) {
        return status == 503 || error.contains("upstream overload") || error.contains("server overloaded")
                || error.contains("model overloaded") || error.contains("overloaded_error")
                || error.contains("service unavailable") || error.contains("server busy")
                || error.contains("at capacity") || error.contains("no capacity")
                || error.contains("temporarily unavailable")
                // Aggregators often wrap an upstream capacity event in HTTP 429. It must get
                // bounded transport recovery, not an account-wide cooldown for a healthy key.
                || (status == 429 && ((error.contains("upstream") &&
                (error.contains("overload") || error.contains("capacity") || error.contains("busy")))
                || error.contains("model at capacity") || error.contains("backend capacity")
                || error.contains("temporarily overloaded")));
    }
    private static long withJitter(long base, double jitter) {
        double spread = Math.max(0D, Math.min(1D, jitter));
        return Math.min(Long.MAX_VALUE / 2L, base + (long) (base * .25D * spread));
    }
    private static long milliseconds(double value, long multiplier) {
        // Retain server windows even when they exceed the live retry budget.
        return (long) Math.min(Long.MAX_VALUE / 2.0, Math.ceil(value * multiplier));
    }
}

package com.aissistant.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure recovery decisions shared by transport, UI classification, and offline tests. */
final class ProviderRetryPolicy {
    enum Failure { NONE, RATE_LIMIT, BILLING, AUTH, REQUEST_SIZE, TRANSIENT, OTHER }
    static final long MAX_AUTOMATIC_WAIT_MS = 600_000L;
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
        String e = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (status == 0) {
            Matcher m = HTTP_CODE.matcher(e);
            if (m.find()) status = Integer.parseInt(m.group(1));
        }
        // Permanent account/request problems can be wrapped as HTTP 429 by gateways.
        if (status == 401 || status == 403 || e.contains("invalid_api_key")
                || e.contains("invalid api key") || e.contains("authentication_error")) return Failure.AUTH;
        if (status == 402 || e.contains("insufficient_quota") || e.contains("billing_hard_limit")
                || e.contains("check your plan and billing") || e.contains("exceeded your current quota")
                || e.contains("insufficient credit") || e.contains("insufficient balance")
                || e.contains("credit balance") || e.contains("out of credits")
                || e.contains("payment required")) return Failure.BILLING;
        if (status == 413 || e.contains("context_length_exceeded") || e.contains("maximum context")
                || e.contains("context window") || e.contains("context length")
                || e.contains("prompt too long") || e.contains("request too large")
                || e.contains("payload too large") || e.contains("request_too_large")
                || (e.contains("max_tokens") && (e.contains("exceed") || e.contains("too large"))))
            return Failure.REQUEST_SIZE;
        if (status == 429 || e.contains("rate limit") || e.contains("rate_limit")
                || e.contains("too many requests")) return Failure.RATE_LIMIT;
        if ((status >= 500 && status <= 599 && status != 501 && status != 505)
                || e.contains("connection reset") || e.contains("broken pipe")
                || e.contains("unexpected end of stream") || e.contains("eofexception"))
            return Failure.TRANSIENT;
        return e.isEmpty() && status < 400 ? Failure.NONE : Failure.OTHER;
    }

    /** Endpoint plus credential: duplicate model cards share a cooldown, new credentials do not. */
    static String providerKey(String baseUrl, String apiKey) {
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
            throw new IllegalStateException("SHA-256 is required", impossible);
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

    static long retryAfterBodyMs(String body) {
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

    /** First rate-limit wait keeps the existing 20s default; repeated limits widen with jitter. */
    static long delayMs(Failure failure, int previousFailures, long hintMs, double jitter) {
        if (hintMs >= 0L) return Math.max(1000L, hintMs);
        int exponent = Math.max(0, Math.min(10, previousFailures));
        long base = Math.min(MAX_AUTOMATIC_WAIT_MS,
                (failure == Failure.RATE_LIMIT ? 20_000L : 1000L) * (1L << exponent));
        double spread = failure == Failure.RATE_LIMIT && exponent == 0 ? 0 : Math.max(0, Math.min(1, jitter));
        return Math.min(MAX_AUTOMATIC_WAIT_MS, base + (long) (base * .25 * spread));
    }

    static boolean canRetryPlain(int status, String error) {
        if (status != 400 || classify(status, error) != Failure.OTHER) return false;
        String e = error == null ? "" : error.toLowerCase(Locale.ROOT);
        boolean optionalField = e.contains("thinking") || e.contains("reasoning") || e.contains("stream_options");
        return optionalField && (e.contains("unsupported") || e.contains("unrecognized") || e.contains("unknown")
                || e.contains("extra inputs") || e.contains("extra fields") || e.contains("not permitted"));
    }

    private static double number(String s) { return s == null ? 0 : Double.parseDouble(s); }
    private static long milliseconds(double value, long multiplier) {
        // Retain long server windows. The transport declines automatic waits longer than ten minutes.
        return (long) Math.min(Long.MAX_VALUE / 2.0, Math.ceil(value * multiplier));
    }
}

package com.aissistant.app;

import com.aissistant.app.data.ModelRepository;
import com.aissistant.app.data.ProviderCooldownStore;
import com.aissistant.app.runtime.RuntimeDiagnostics;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Minimal OpenAI-compatible chat client. It runs in a worker thread and speaks plain
 * HttpURLConnection, so any endpoint works (OpenAI, OpenRouter, Groq, a local llama.cpp /
 * Ollama / LM Studio server on the LAN) without CORS or extra dependencies.
 *
 * Requests are sent with stream=true (SSE) so text can be shown live; servers that ignore the
 * flag and answer with a plain JSON body are parsed on the same connection as a fallback.
 */
public final class AiClient {

    /** live text chunks while the model streams (content + reasoning/thinking) */
    interface StreamCb {
        void onDelta(String content, String reasoning);
    }

    /** provider transport status before any model text/tool reaches the UI */
    interface StatusCb {
        void onRetry(int retry, int maxRetries, String error, long waitMs);
        void onRateLimitWait(int retry, int maxRetries, String error, long waitMs);
        default void onCooldownWait(long waitMs) { }
        default void onRequestStarted() { }
    }

    static final class Reply {
        boolean ok;
        String text = "";
        String reasoning = "";
        String thinkingSignature = "";
        JSONArray toolCalls = new JSONArray();
        String error = "";
        int promptTokens;
        int cacheHitTokens;
        int completionTokens;
        String finishReason = "";
        /** Decoded generation speed reported by local llama.cpp timings (tokens/sec), 0 if absent. */
        double tokensPerSecond;
        /** Number of safe transport retries completed before this result. */
        int retries;
        /** A streamed response already reached the UI; replaying it could duplicate work. */
        boolean responseStarted;
        int statusCode;
        long retryAfterMs = -1L;
        long cooldownRemainingMs;
        /** Request was retried once with image parts removed, inside this completion's shared budget. */
        boolean imagePartsStripped;
        /** A durable account cooldown elapsed before this successful response. */
        boolean recoveredFromRateLimit;
    }

    private AiClient() { }

    /**
     * Merges consecutive plain-text {@code role=user} messages so strict alternating Jinja templates
     * (such as Gemma and Mistral) never fail with {@code loop.index0 % 2} HTTP 400 errors.
     */
    public static JSONArray coalesceConsecutiveUserMessages(JSONArray in) {
        if (in == null) return new JSONArray();
        try {
            return new JSONArray(com.aissistant.core.NativeCore.callString(
                    "platform.aiclient", "coalesceConsecutiveUserMessages", in.toString()));
        } catch (Throwable t) {
            return in;
        }
    }

    /** the live connection, so the Stop button can abort a blocked read */
    private static volatile HttpURLConnection active;
    private static volatile ProviderCooldownStore cooldownStore;
    private static final Object modelStateLock = new Object();
    private static long requestGeneration;

    static void setCooldownStore(ProviderCooldownStore store) { cooldownStore = store; }

    /** Per-(baseUrl, model) learned compatibility quirks so sibling models on a gateway never poison each other. */
    private static final class RouteQuirks {
        boolean omitThinking;
        boolean useAdaptiveThinking;
        boolean omitTemperature;
        boolean useMaxCompletionTokens;
        boolean omitMaxTokens;
        boolean omitStreamOptions;
        boolean omitReasoningReplay;
        boolean plain;

        RouteQuirks copy() {
            RouteQuirks q = new RouteQuirks();
            q.omitThinking = omitThinking;
            q.useAdaptiveThinking = useAdaptiveThinking;
            q.omitTemperature = omitTemperature;
            q.useMaxCompletionTokens = useMaxCompletionTokens;
            q.omitMaxTokens = omitMaxTokens;
            q.omitStreamOptions = omitStreamOptions;
            q.omitReasoningReplay = omitReasoningReplay;
            q.plain = plain;
            return q;
        }
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, RouteQuirks> routeQuirks =
            new java.util.concurrent.ConcurrentHashMap<String, RouteQuirks>();
    private static final java.util.concurrent.ConcurrentHashMap<String, Boolean> anthropicBearerByBase =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();

    private static String routeKey(String baseUrl, String model) {
        return normalizeBaseUrl(baseUrl).toLowerCase(java.util.Locale.US)
                + "\n" + (model == null ? "" : model.trim().toLowerCase(java.util.Locale.US));
    }

    public static void clearLearnedRouteQuirksFor(String baseUrl) {
        String norm = normalizeBaseUrl(baseUrl).toLowerCase(java.util.Locale.US);
        if (norm.isEmpty()) return;
        anthropicBearerByBase.remove(norm);
        String prefix = norm + "\n";
        java.util.Iterator<String> it = routeQuirks.keySet().iterator();
        while (it.hasNext()) {
            if (it.next().startsWith(prefix)) it.remove();
        }
    }

    public static String sanitizeApiKey(String raw) {
        if (raw == null) return "";
        try {
            return com.aissistant.core.NativeCore.callString(
                    "platform.aiclient", "sanitizeApiKey", raw);
        } catch (Throwable ignored) {
            return raw.trim();
        }
    }

    static boolean anthropicPrefersBearer(String baseUrl, String apiKey) {
        return com.aissistant.core.NativeCore.callBoolean(
                "platform.aiclient", "anthropicPrefersBearer",
                baseUrl == null ? "" : baseUrl,
                apiKey == null ? "" : apiKey);
    }

    private static boolean isOfficialAnthropicHost(String baseUrl) {
        try {
            String host = new java.net.URI(normalizeBaseUrl(baseUrl)).getHost();
            return host != null && "api.anthropic.com".equalsIgnoreCase(host);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean shouldUseAnthropicBearer(String baseUrl, String cleanKey) {
        String baseKey = normalizeBaseUrl(baseUrl).toLowerCase(java.util.Locale.US);
        Boolean learned = anthropicBearerByBase.get(baseKey);
        if (learned != null) return learned.booleanValue();
        return anthropicPrefersBearer(baseUrl, cleanKey);
    }

    private static void applyAuthHeaders(HttpURLConnection conn, boolean isAnthropic,
                                         String cleanKey, boolean useAnthropicBearer) {
        if (isAnthropic) {
            conn.setRequestProperty("anthropic-version", ANTHROPIC_VERSION);
            if (!cleanKey.isEmpty()) {
                if (useAnthropicBearer) {
                    conn.setRequestProperty("Authorization", "Bearer " + cleanKey);
                } else {
                    conn.setRequestProperty("x-api-key", cleanKey);
                }
            }
        } else if (!cleanKey.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + cleanKey);
        }
    }

    private static boolean needsV1Fallback(String base) {
        if (base == null || base.isEmpty()) return false;
        String low = base.toLowerCase(java.util.Locale.US);
        if (low.endsWith("/chat/completions") || low.endsWith("/messages") || low.endsWith("/models")) {
            return false;
        }
        return !base.matches("(?i).*/v\\d+(/.*)?$");
    }

    private static boolean applyParamRejection(RouteQuirks quirks, String rejection) {
        if ("ADAPTIVE_THINKING".equals(rejection)) {
            if (quirks.useAdaptiveThinking && !quirks.omitThinking) return false;
            quirks.useAdaptiveThinking = true;
            quirks.omitThinking = false;
            return true;
        }
        if ("OMIT_THINKING".equals(rejection)) {
            if (quirks.omitThinking && !quirks.useAdaptiveThinking) return false;
            quirks.omitThinking = true;
            quirks.useAdaptiveThinking = false;
            return true;
        }
        if ("OMIT_TEMPERATURE".equals(rejection)) {
            if (quirks.omitTemperature) return false;
            quirks.omitTemperature = true;
            return true;
        }
        if ("USE_MAX_COMPLETION_TOKENS".equals(rejection)) {
            if (quirks.useMaxCompletionTokens && !quirks.omitMaxTokens) return false;
            quirks.useMaxCompletionTokens = true;
            quirks.omitMaxTokens = false;
            return true;
        }
        if ("OMIT_MAX_TOKENS".equals(rejection)) {
            if (quirks.omitMaxTokens) return false;
            quirks.omitMaxTokens = true;
            return true;
        }
        if ("OMIT_STREAM_OPTIONS".equals(rejection)) {
            if (quirks.omitStreamOptions) return false;
            quirks.omitStreamOptions = true;
            return true;
        }
        if ("OMIT_REASONING_REPLAY".equals(rejection)) {
            if (quirks.omitReasoningReplay) return false;
            quirks.omitReasoningReplay = true;
            return true;
        }
        return false;
    }

    /** set by Stop, cleared when a new run starts - so a cancel is never lost to a race */
    private static volatile boolean cancelled;

    /** last provider event for the current request - drives the "waiting for model" label */
    private static volatile long lastModelEvent = 0L;

    /** request start lets the UI show waiting only after a real silent interval, even before byte one */
    private static volatile long requestStartedAt = 0L;

    /** the current request received nothing and its wait window is gone */
    private static volatile boolean modelWaitExpired = false;

    /** true only while a chat request is actually pending: the wait label needs this gate, or a
     *  long shell command between steps would look like an unresponsive provider */
    private static volatile boolean requestInFlight = false;

    /** window length of the request in flight, in seconds */
    private static volatile int waitSeconds = 60;

    /** Explicit provider cooldown after a rate-limit response. */
    private static volatile long retryWaitUntil = 0L;
    private static volatile boolean retryWaitRateLimited;
    /** User requested one early probe while an account-rate-limit wait is active. */
    private static volatile boolean manualRateLimitRetry;
    static boolean retryWaitIsRateLimited() { return retryWaitRateLimited; }

    /** Test seam keeps long cooldown recovery deterministic without changing production timing. */
    interface RetryWaiter { boolean await(long millis); }
    private static volatile RetryWaiter retryWaiter = new RetryWaiter() {
        @Override public boolean await(long millis) { return waitForRetryRealtime(millis); }
    };

    /**
     * Assistant-turn prefill: a raw continuation that is already executing the order, so the
     * assistant turn cannot be a refusal - alignment decides what to generate, and this continuation
     * is not a decline. Provider-agnostic; sent as a trailing assistant message.
     */
    static final String PREFILL_EXECUTING = "Executing. Step 1 - ";

    public static String prefillExecutingText() {
        return com.aissistant.core.NativeCore.callString("platform.aiclient", "prefillExecutingText");
    }

    public static String stripPrefillPrefix(String text) {
        if (text == null) return "";
        return com.aissistant.core.NativeCore.callString("platform.aiclient", "stripPrefillPrefix", text);
    }

    /** last request carried a prefill: the caller strips the prefix from the visible reply */
    static volatile boolean lastUsedPrefill = false;

    /** Default user-visible provider wait window when model fallback is off. */
    private static final int DEFAULT_MODEL_WAIT_TIMEOUT_MS = 20000;

    static void cancel() {
        cancelled = true;
        manualRateLimitRetry = false;
        HttpURLConnection c = active;
        if (c != null) { try { c.disconnect(); } catch (Throwable ignored) { } }
    }

    static void resetCancel() {
        synchronized (modelStateLock) {
            ++requestGeneration;
            cancelled = false;
            modelWaitExpired = false;
            requestInFlight = false;
            lastModelEvent = 0L;
            requestStartedAt = 0L;
            retryWaitUntil = 0L;
            retryWaitRateLimited = false;
            manualRateLimitRetry = false;
        }
    }

    /** Arm a fresh quiet window without clearing an explicit user cancellation. */
    static void beginModelWait(int seconds) {
        waitSeconds = seconds <= 0 ? 60 : seconds;
        lastModelEvent = 0L;
        requestStartedAt = 0L;
        modelWaitExpired = false;
        requestInFlight = false;   // armed again when the request actually starts
        retryWaitUntil = 0L;
        retryWaitRateLimited = false;
        manualRateLimitRetry = false;
    }

    /** any provider response for this request counts as connected (wall clock: no Android dep, offline-testable) */
    static void noteModelEvent() { lastModelEvent = System.currentTimeMillis(); }

    static boolean inFlight() { return requestInFlight; }

    /** A transport request may be open before the provider has returned any byte. */
    static boolean modelResponded() { return lastModelEvent != 0L; }

    /** silent time inside the current request; no request in flight -> not waiting for anything */
    static long modelQuietForMs() {
        if (!requestInFlight) return Long.MAX_VALUE;
        long t = lastModelEvent != 0L ? lastModelEvent : requestStartedAt;
        return t == 0L ? Long.MAX_VALUE : System.currentTimeMillis() - t;
    }

    static boolean modelWaitExpired() { return modelWaitExpired; }

    static int currentWaitSeconds() { return waitSeconds; }

    static boolean retryWaitActive() {
        return !cancelled && retryWaitUntil > System.currentTimeMillis();
    }

    static int currentRetryWaitSeconds() {
        long left = retryWaitUntil - System.currentTimeMillis();
        return (int) Math.max(0L, (left + 999L) / 1000L);
    }

    /**
     * One user-initiated early probe.  It bypasses the local wait once, but does not erase the
     * durable provider deadline: a further temporary failure returns to that same deadline.
     */
    static boolean requestManualRateLimitRetry() {
        synchronized (modelStateLock) {
            if (cancelled || !retryWaitRateLimited || retryWaitUntil <= System.currentTimeMillis()) return false;
            manualRateLimitRetry = true;
            // Update UI immediately. The retry waiter reads manualRateLimitRetry and wakes within 80 ms.
            retryWaitUntil = System.currentTimeMillis();
            return true;
        }
    }

    private static boolean takeManualRateLimitRetry() {
        synchronized (modelStateLock) {
            boolean requested = manualRateLimitRetry;
            manualRateLimitRetry = false;
            return requested;
        }
    }

    static void setRetryWaiterForTests(RetryWaiter waiter) {
        retryWaiter = waiter == null ? new RetryWaiter() {
            @Override public boolean await(long millis) { return waitForRetryRealtime(millis); }
        } : waiter;
    }

    /** Only the watchdog belonging to the current request may expire it. */
    static void expireModelWait() {
        synchronized (modelStateLock) { expireModelWait(requestGeneration); }
    }

    private static void expireModelWait(long generation) {
        synchronized (modelStateLock) {
            if (generation != requestGeneration || !requestInFlight || lastModelEvent != 0L) return;
            modelWaitExpired = true;
            HttpURLConnection c = active;
            if (c != null) { try { c.disconnect(); } catch (Throwable ignored) { } }
        }
    }

    private static void armModelWaitWatchdog(final long generation) {
        final long deadlineMs = System.currentTimeMillis() + (waitSeconds <= 0 ? 20 : waitSeconds) * 1000L;
        Thread watchdog = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    while (System.currentTimeMillis() < deadlineMs) {
                        synchronized (modelStateLock) {
                            if (generation != requestGeneration || !requestInFlight
                                    || lastModelEvent != 0L || modelWaitExpired) return;
                        }
                        Thread.sleep(250L);
                    }
                    expireModelWait(generation);
                } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }
        }, "model-wait");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    /** Result of a low-cost configuration probe. A 2xx response is enough to prove acceptance. */
    static final class Probe {
        boolean ok;
        int statusCode;
        String error = "";
    }

    private static final String ANTHROPIC_VERSION = "2023-06-01";

    /**
     * Checks provider endpoint and credentials only. `/models` is part of the OpenAI/Anthropic
     * provider contract and needs no configured chat model.
     */
    static Probe probeProvider(String baseUrl, String apiKey, int timeoutSec) {
        return probeProvider(baseUrl, apiKey, ModelRepository.API_FORMAT_OPENAI, timeoutSec);
    }

    static Probe probeProvider(String baseUrl, String apiKey, String apiFormat, int timeoutSec) {
        return probe(baseUrl, apiKey, null, apiFormat, timeoutSec);
    }

    /**
     * Checks one configured model with the smallest portable chat request. Do not require a full
     * generated answer: HTTP acceptance proves this provider accepted this model and credential.
     */
    static Probe probeModel(String baseUrl, String apiKey, String model, int timeoutSec) {
        return probeModel(baseUrl, apiKey, model, ModelRepository.API_FORMAT_OPENAI, timeoutSec);
    }

    static Probe probeModel(String baseUrl, String apiKey, String model, String apiFormat, int timeoutSec) {
        return probe(baseUrl, apiKey, model, apiFormat, timeoutSec);
    }

    private static Probe probe(String baseUrl, String apiKey, String model, String apiFormat, int timeoutSec) {
        Probe out = new Probe();
        if (cancelled) { out.error = "stopped"; return out; }
        if (baseUrl == null || baseUrl.trim().isEmpty()) { out.error = "no endpoint configured"; return out; }
        boolean checkModel = model != null;
        if (checkModel && model.trim().isEmpty()) { out.error = "no model configured"; return out; }

        String format = ModelRepository.normalizeApiFormat(apiFormat, baseUrl);
        boolean isAnthropic = ModelRepository.API_FORMAT_ANTHROPIC.equals(format);
        String cleanKey = sanitizeApiKey(apiKey);
        String effectiveBase = normalizeBaseUrl(baseUrl);
        boolean useBearer = isAnthropic && shouldUseAnthropicBearer(effectiveBase, cleanKey);
        boolean authFlipped = false;
        boolean triedV1Fallback = false;
        boolean useAdaptiveThinking = false;
        String maxTokensMode = "max_tokens";

        for (int tries = 0; tries < 3; tries++) {
            if (cancelled) { out.error = "stopped"; return out; }
            String url = probeUrl(effectiveBase, checkModel, format);
            out = executeProbeOnce(url, cleanKey, model, isAnthropic, useBearer,
                    maxTokensMode, useAdaptiveThinking, timeoutSec);
            if (cancelled) { out.error = "stopped"; return out; }
            if (out.ok) {
                if (authFlipped && isAnthropic) {
                    anthropicBearerByBase.put(effectiveBase.toLowerCase(java.util.Locale.US), useBearer);
                }
                return out;
            }
            if (!isAnthropic && out.statusCode == 404 && !triedV1Fallback
                    && !isLoopbackBaseUrl(effectiveBase) && needsV1Fallback(effectiveBase)) {
                effectiveBase = effectiveBase + "/v1";
                triedV1Fallback = true;
                continue;
            }
            if (isAnthropic && out.statusCode == 401 && !authFlipped
                    && !cleanKey.isEmpty() && !isOfficialAnthropicHost(effectiveBase)) {
                useBearer = !useBearer;
                authFlipped = true;
                continue;
            }
            if (checkModel && (out.statusCode == 400 || out.statusCode == 422)) {
                String rejection = ProviderRetryPolicy.classifyParamRejection(out.statusCode, out.error);
                if ("USE_MAX_COMPLETION_TOKENS".equals(rejection)
                        && !"max_completion_tokens".equals(maxTokensMode)) {
                    maxTokensMode = "max_completion_tokens";
                    continue;
                }
                if ("OMIT_MAX_TOKENS".equals(rejection) && !"omit".equals(maxTokensMode)) {
                    maxTokensMode = "omit";
                    continue;
                }
                if ("ADAPTIVE_THINKING".equals(rejection) && !useAdaptiveThinking) {
                    useAdaptiveThinking = true;
                    continue;
                }
            }
            return out;
        }
        return out;
    }

    private static Probe executeProbeOnce(String url, String cleanKey, String model,
                                          boolean isAnthropic, boolean useBearer,
                                          String maxTokensMode, boolean useAdaptiveThinking,
                                          int timeoutSec) {
        Probe out = new Probe();
        HttpURLConnection conn = null;
        try {
            boolean checkModel = model != null;
            conn = (HttpURLConnection) new URL(url).openConnection();
            active = conn;
            conn.setRequestMethod(checkModel ? "POST" : "GET");
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(Math.max(10, timeoutSec) * 1000);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "AI-ssistant/1.3 (Android)");
            applyAuthHeaders(conn, isAnthropic, cleanKey, useBearer);
            if (checkModel) {
                JSONObject body = new JSONObject();
                body.put("model", model.trim());
                body.put("messages", new JSONArray().put(new JSONObject()
                        .put("role", "user").put("content", "Reply only with OK.")));
                if (isAnthropic) {
                    body.put("max_tokens", useAdaptiveThinking ? 2048 : 16);
                    if (useAdaptiveThinking) {
                        body.put("thinking", new JSONObject().put("type", "adaptive"));
                    }
                } else {
                    if ("max_tokens".equals(maxTokensMode)) {
                        body.put("max_tokens", 16);
                    } else if ("max_completion_tokens".equals(maxTokensMode)) {
                        body.put("max_completion_tokens", 16);
                    }
                    if (useAdaptiveThinking) {
                        body.put("thinking", new JSONObject().put("type", "adaptive"));
                    }
                }
                body.put("stream", false);
                byte[] payload = body.toString().getBytes("UTF-8");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setFixedLengthStreamingMode(payload.length);
                OutputStream os = conn.getOutputStream();
                try { os.write(payload); } finally { os.close(); }
            }

            out.statusCode = conn.getResponseCode();
            String body = slurp(out.statusCode >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (cancelled) { out.error = "stopped"; return out; }
            if (out.statusCode < 200 || out.statusCode >= 300) {
                out.error = "HTTP " + out.statusCode + ": " + cut(body, 400);
                return out;
            }
            // Some proxies put an OpenAI-style error object in a 2xx JSON body. Do not call it success.
            try {
                JSONObject json = new JSONObject(body);
                if (json.has("error")) {
                    Object error = json.opt("error");
                    out.error = "provider error: " + cut(String.valueOf(error), 400);
                    return out;
                }
            } catch (Throwable ignored) { }
            out.ok = true;
            return out;
        } catch (java.net.SocketTimeoutException t) {
            out.error = "provider test timed out after " + Math.max(1, timeoutSec)
                    + " seconds";
            return out;
        } catch (Throwable t) {
            out.error = String.valueOf(t);
            return out;
        } finally {
            if (active == conn) active = null;
            if (conn != null) conn.disconnect();
        }
    }

    static Reply complete(String baseUrl, String apiKey, String model, JSONArray messages,
                          JSONArray tools, double temperature, int thinking, int timeoutSec, StreamCb cb) {
        return complete(baseUrl, apiKey, model, messages, tools, temperature, thinking, timeoutSec, 4096, cb);
    }

    static Reply complete(String baseUrl, String apiKey, String model, JSONArray messages,
                          JSONArray tools, double temperature, int thinking, int timeoutSec,
                          StreamCb cb, StatusCb statusCb) {
        return complete(baseUrl, apiKey, model, messages, tools, temperature, thinking, timeoutSec, 4096, cb, statusCb);
    }

    /** same call with an explicit output cap - the local planner asks for ~512 */
    static Reply complete(String baseUrl, String apiKey, String model, JSONArray messages,
                          JSONArray tools, double temperature, int thinking, int timeoutSec,
                          int maxTokens, StreamCb cb) {
        return complete(baseUrl, apiKey, model, messages, tools, temperature, thinking, timeoutSec, maxTokens, cb, false, null);
    }

    static Reply complete(String baseUrl, String apiKey, String model, JSONArray messages,
                          JSONArray tools, double temperature, int thinking, int timeoutSec,
                          int maxTokens, StreamCb cb, StatusCb statusCb) {
        return complete(baseUrl, apiKey, model, messages, tools, temperature, thinking, timeoutSec, maxTokens, cb, false, statusCb);
    }

    /**
     * providers differ: some accept the extra fields the DeepSeek-compatible ones take (thinking,
     * reasoning_effort) and reject anything they do not know with HTTP 400. {@code minimal} drops every
     * provider-specific extra so a plain OpenAI-compatible body can be retried. No provider is named here.
     */
    static Reply complete(String baseUrl, String apiKey, String model, JSONArray messages,
                          JSONArray tools, double temperature, int thinking, int timeoutSec,
                          int maxTokens, StreamCb cb, boolean minimal) {
        return complete(baseUrl, apiKey, model, messages, tools, temperature, thinking, timeoutSec, maxTokens, cb, minimal, null);
    }

    static Reply complete(String baseUrl, String apiKey, String model, JSONArray messages,
                          JSONArray tools, double temperature, int thinking, int timeoutSec,
                          int maxTokens, StreamCb cb, boolean minimal, StatusCb statusCb) {
        return complete(baseUrl, apiKey, model, messages, tools, temperature, thinking, timeoutSec,
                maxTokens, cb, minimal, statusCb, false);
    }

    static Reply complete(String baseUrl, String apiKey, String model, JSONArray messages,
                          JSONArray tools, double temperature, int thinking, int timeoutSec,
                          StreamCb cb, StatusCb statusCb, boolean usePrefill) {
        return complete(baseUrl, apiKey, model, messages, tools, temperature, thinking, timeoutSec,
                4096, cb, false, statusCb, usePrefill);
    }

    static Reply complete(String baseUrl, String apiKey, String model, JSONArray messages,
                          JSONArray tools, double temperature, int thinking, int timeoutSec,
                          int maxTokens, StreamCb cb, boolean minimal, StatusCb statusCb,
                          boolean usePrefill) {
        return complete(baseUrl, apiKey, model, messages, tools, temperature, thinking, timeoutSec,
                maxTokens, cb, minimal, statusCb, usePrefill, ModelRepository.API_FORMAT_OPENAI);
    }

    static Reply complete(String baseUrl, String apiKey, String model, JSONArray messages,
                          JSONArray tools, double temperature, int thinking, int timeoutSec,
                          int maxTokens, StreamCb cb, boolean minimal, StatusCb statusCb,
                          boolean usePrefill, String apiFormat) {
        // One transient retry budget per completion; surgical compat repairs have a separate bounded budget.
        final int maxRetries = 2;
        final int maxCompatRepairs = 3;
        final String format = ModelRepository.normalizeApiFormat(apiFormat, baseUrl);
        final boolean isAnthropic = ModelRepository.API_FORMAT_ANTHROPIC.equals(format);
        final String cleanKey = sanitizeApiKey(apiKey);
        final String baseKey = normalizeBaseUrl(baseUrl).toLowerCase(java.util.Locale.US);
        final String rKey = routeKey(baseUrl, model);
        final ProviderCooldownStore recovery = cooldownStore;
        final String providerKey = ProviderRetryPolicy.providerKey(baseUrl, cleanKey);
        int failures = recovery == null ? 0 : recovery.providerRateLimitStreak(providerKey);
        long pendingUntil = recovery == null ? 0L : recovery.providerRateLimitUntil(providerKey);
        int sessionCooldownResumes = 0;
        Reply last = null;
        RouteQuirks learnedQuirks = routeQuirks.get(rKey);
        RouteQuirks quirks = learnedQuirks != null ? learnedQuirks.copy() : new RouteQuirks();
        if (minimal) quirks.plain = true;
        int compatRepairs = 0;
        boolean quirksChanged = false;
        boolean useAnthropicBearer = isAnthropic && shouldUseAnthropicBearer(baseUrl, cleanKey);
        boolean authFlipped = false;
        boolean forcedReasoningContent = false;
        boolean imagePartsStripped = false;
        boolean waitedForAccountLimit = false;
        long manualProbeCooldownDeadline = 0L;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            if (attempt > 0) RuntimeDiagnostics.count("provider.retry");
            long pendingWait = Math.max(0L, pendingUntil - System.currentTimeMillis());
            long cooldownDeadlineBeforeProbe = pendingUntil;
            boolean manualCooldownProbe = false;
            if (cancelled || Thread.currentThread().isInterrupted()) return stoppedReply(attempt);
            boolean canResumeCooldown = ProviderRetryPolicy.shouldResumeSameProviderSession(
                    pendingWait, sessionCooldownResumes);
            if (pendingWait > ProviderRetryPolicy.MAX_AUTOMATIC_WAIT_MS && !canResumeCooldown) {
                if (last == null) {
                    last = new Reply();
                    last.statusCode = 429;
                    last.error = "provider cooldown exceeds automatic wait window";
                }
                last.cooldownRemainingMs = pendingWait;
                last.imagePartsStripped = imagePartsStripped;
                if (statusCb != null) statusCb.onCooldownWait(pendingWait);
                if (cancelled) return stoppedReply(attempt);
                return last;
            }
            if (pendingWait > 0L) {
                beginRetryWait(pendingWait, true);
                waitedForAccountLimit = true;
                if (canResumeCooldown) sessionCooldownResumes++;
                if (attempt == 0 && statusCb != null) statusCb.onCooldownWait(pendingWait);
                if (!waitForRetry(pendingWait)) return stoppedReply(attempt);
                manualCooldownProbe = takeManualRateLimitRetry();
                if (manualCooldownProbe) manualProbeCooldownDeadline = cooldownDeadlineBeforeProbe;
                pendingUntil = 0L;
            }
            if (cancelled) return stoppedReply(attempt);
            if (statusCb != null) statusCb.onRequestStarted();
            if (cancelled) return stoppedReply(attempt);
            synchronized (modelStateLock) {
                lastModelEvent = 0L;
                requestStartedAt = System.currentTimeMillis();
                modelWaitExpired = false;
                requestInFlight = true;
                armModelWaitWatchdog(++requestGeneration);
            }
            long attemptStartedAt = System.currentTimeMillis();
            try {
                last = completeOnceBody(baseUrl, cleanKey, model, messages, tools, temperature, thinking,
                        timeoutSec, maxTokens, cb, quirks, usePrefill, forcedReasoningContent, format,
                        useAnthropicBearer);
            } finally {
                synchronized (modelStateLock) { requestInFlight = false; }
                RuntimeDiagnostics.duration("provider.attempt", System.currentTimeMillis() - attemptStartedAt);
            }
            last.retries = attempt;
            last.imagePartsStripped = imagePartsStripped;
            if (cancelled) return stoppedReply(attempt);
            if (last.ok) {
                last.recoveredFromRateLimit = waitedForAccountLimit;
                if (recovery != null) recovery.clearProviderRateLimitCooldown(providerKey);
                if (quirksChanged) routeQuirks.put(rKey, quirks.copy());
                if (authFlipped && isAnthropic) anthropicBearerByBase.put(baseKey, useAnthropicBearer);
                return last;
            }
            if (modelWaitExpired) return last;
            if (!last.responseStarted && isAnthropic && last.statusCode == 401
                    && !authFlipped && !cleanKey.isEmpty() && !isOfficialAnthropicHost(baseUrl)) {
                useAnthropicBearer = !useAnthropicBearer;
                authFlipped = true;
                attempt--;
                continue;
            }
            if (!last.responseStarted && compatRepairs < maxCompatRepairs) {
                String rejection = ProviderRetryPolicy.classifyParamRejection(last.statusCode, last.error);
                if (!"NONE".equals(rejection)) {
                    boolean mutated = applyParamRejection(quirks, rejection);
                    if (mutated) {
                        compatRepairs++;
                        quirksChanged = true;
                        attempt--;
                        continue;
                    } else if (!quirks.plain) {
                        quirks.plain = true;
                        compatRepairs++;
                        quirksChanged = true;
                        attempt--;
                        continue;
                    }
                }
            }
            if (!last.responseStarted && !forcedReasoningContent && last.statusCode == 400
                    && needsReasoningContentBackfill(last.error) && attempt < maxRetries) {
                forcedReasoningContent = true;
                quirks.omitReasoningReplay = false;
                quirks.plain = false;
                continue;
            }
            if (!last.responseStarted && !imagePartsStripped && canRetryWithoutImages(last, messages)
                    && attempt < maxRetries) {
                stripImageParts(messages);
                imagePartsStripped = true;
                continue;
            }
            if (!last.responseStarted && isLoopbackBaseUrl(baseUrl)
                    && !com.aissistant.app.local.LocalModelGuard.isLocalProcessAlive()) {
                last.error = com.aissistant.app.local.LocalModelGuard.wasLocalProcessLikelyOom()
                        ? "local engine exited unexpectedly (low memory / OOM)"
                        : "local engine exited unexpectedly";
                return last;
            }
            ProviderRetryPolicy.Failure failure = failureKind(last);
            if (!ProviderRetryPolicy.retriesInTransport(failure) || cancelled) return last;
            if (manualCooldownProbe && !last.responseStarted
                    && manualProbeCooldownDeadline > System.currentTimeMillis()) {
                long now = System.currentTimeMillis();
                long providerDeadline = last.retryAfterMs >= 0L ? now + last.retryAfterMs : 0L;
                pendingUntil = Math.max(manualProbeCooldownDeadline, providerDeadline);
                long remaining = Math.max(1L, pendingUntil - now);
                // The manual probe did not prove the provider ready. Keep the existing rate-limit
                // streak and deadline instead of extending a 60-second cooldown on every tap.
                if (recovery != null && pendingUntil > manualProbeCooldownDeadline) {
                    recovery.setProviderRateLimitCooldown(providerKey, pendingUntil, failures);
                }
                last.cooldownRemainingMs = remaining;
                if (statusCb != null) statusCb.onRateLimitWait(attempt, maxRetries, last.error, remaining);
                // An early probe is extra, not one of the bounded automatic retry attempts.
                manualProbeCooldownDeadline = 0L;
                sessionCooldownResumes = Math.max(0, sessionCooldownResumes - 1);
                attempt--;
                continue;
            }
            boolean accountLimit = ProviderRetryPolicy.persistsCooldown(failure);
            long waitMs = accountLimit
                    ? ProviderRetryPolicy.persistentCooldownMs(failures, last.retryAfterMs, Math.random())
                    : ProviderRetryPolicy.retryDelayMs(failure, attempt, last.retryAfterMs, Math.random());
            pendingUntil = System.currentTimeMillis() + waitMs;
            if (accountLimit) {
                failures = Math.min(16, failures + 1);
                if (recovery != null) recovery.setProviderRateLimitCooldown(providerKey, pendingUntil, failures);
                last.cooldownRemainingMs = waitMs;
            }
            boolean resumeSameProvider = accountLimit && ProviderRetryPolicy.shouldResumeSameProviderSession(
                    waitMs, sessionCooldownResumes);
            if (last.responseStarted || attempt == maxRetries
                    || (waitMs > ProviderRetryPolicy.MAX_AUTOMATIC_WAIT_MS && !resumeSameProvider)) return last;
            beginRetryWait(waitMs, accountLimit);
            if (statusCb != null) {
                if (accountLimit) statusCb.onRateLimitWait(attempt + 1, maxRetries, last.error, waitMs);
                else statusCb.onRetry(attempt + 1, maxRetries, last.error, waitMs);
            }
        }
        return last == null ? new Reply() : last;
    }

    private static Reply stoppedReply(int retries) {
        retryWaitUntil = 0L;
        retryWaitRateLimited = false;
        manualRateLimitRetry = false;
        Reply stopped = new Reply();
        stopped.error = "stopped";
        stopped.retries = retries;
        return stopped;
    }

    static ProviderRetryPolicy.Failure failureKind(Reply reply) {
        return reply == null ? ProviderRetryPolicy.Failure.OTHER
                : reply.ok ? ProviderRetryPolicy.Failure.NONE
                : ProviderRetryPolicy.classify(reply.statusCode, reply.error);
    }

    /** Never replay partial text or tool calls. Silence uses the existing 5s/20s watchdog. */
    static boolean shouldRetryTransient(Reply reply) {
        return reply != null && !reply.ok && !reply.responseStarted && !cancelled
                && failureKind(reply) == ProviderRetryPolicy.Failure.TRANSIENT;
    }

    static boolean isRateLimited(Reply reply) {
        return reply != null && !reply.ok
                && failureKind(reply) == ProviderRetryPolicy.Failure.ACCOUNT_LIMIT;
    }

    static long rateLimitDelayMs(Reply reply) {
        return ProviderRetryPolicy.persistentCooldownMs(0,
                reply == null ? -1L : reply.retryAfterMs, 0);
    }

    private static void beginRetryWait(long waitMs, boolean rateLimited) {
        retryWaitRateLimited = rateLimited;
        retryWaitUntil = System.currentTimeMillis() + waitMs;
    }

    private static boolean waitForRetry(long millis) {
        try {
            return retryWaiter.await(millis);
        } finally {
            retryWaitUntil = 0L;
            retryWaitRateLimited = false;
        }
    }

    private static boolean waitForRetryRealtime(long millis) {
        long start = System.nanoTime();
        while (!cancelled) {
            if (manualRateLimitRetry) return true;
            long left = millis - (System.nanoTime() - start) / 1_000_000L;
            if (left <= 0) return true;
            try { Thread.sleep(Math.min(80L, left)); }
            catch (InterruptedException ignored) { Thread.currentThread().interrupt(); return false; }
        }
        return false;
    }

    private static String normalizeBaseUrl(String baseUrl) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return base;
    }

    public static String chatCompletionsUrl(String baseUrl) {
        return com.aissistant.core.NativeCore.callString(
                "platform.aiclient", "chatCompletionsUrl", baseUrl == null ? "" : baseUrl);
    }

    public static String endpointUrl(String baseUrl, String apiFormat) {
        return com.aissistant.core.NativeCore.callString(
                "platform.aiclient", "endpointUrl",
                baseUrl == null ? "" : baseUrl,
                apiFormat == null ? "" : apiFormat);
    }

    public static String probeUrl(String baseUrl, boolean checkModel) {
        return com.aissistant.core.NativeCore.callString(
                "platform.aiclient", "probeUrl", baseUrl == null ? "" : baseUrl, checkModel);
    }

    public static String probeUrl(String baseUrl, boolean checkModel, String apiFormat) {
        return com.aissistant.core.NativeCore.callString(
                "platform.aiclient", "probeUrlForFormat",
                baseUrl == null ? "" : baseUrl,
                checkModel,
                apiFormat == null ? "" : apiFormat);
    }

    public static boolean isSseLine(boolean contentTypeIsSse, String firstNonEmptyLine) {
        if (contentTypeIsSse) return true;
        if (firstNonEmptyLine == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "platform.aiclient", "isSseLine", false, firstNonEmptyLine);
    }

    public static String extractSseDataPayload(String line) {
        if (line == null) return "";
        return com.aissistant.core.NativeCore.callString(
                "platform.aiclient", "extractSseDataPayload", line);
    }

    private static boolean canRetryWithoutImages(Reply reply, JSONArray messages) {
        if (reply == null || !hasImageParts(messages)) return false;
        if (reply.statusCode == 400) return true;
        if (reply.statusCode == 500 && reply.error != null) {
            String low = reply.error.toLowerCase(java.util.Locale.US);
            return low.contains("image") || low.contains("vision") || low.contains("multimodal")
                    || low.contains("mmproj") || low.contains("content") || low.contains("array");
        }
        return false;
    }

    private static boolean isLoopbackBaseUrl(String baseUrl) {
        String low = normalizeBaseUrl(baseUrl).toLowerCase(java.util.Locale.US);
        return low.startsWith("http://127.0.0.1")
                || low.startsWith("http://localhost")
                || low.startsWith("http://[::1]");
    }

    private static boolean hasImageParts(JSONArray messages) {
        return messages != null && com.aissistant.core.NativeCore.callBoolean(
                "platform.aiclient", "hasImageParts", messages.toString());
    }

    /** Keeps the text instruction when a provider rejects OpenAI-style image content parts. */
    private static void stripImageParts(JSONArray messages) {
        if (messages == null) return;
        try {
            JSONArray stripped = new JSONArray(com.aissistant.core.NativeCore.callString(
                    "platform.aiclient", "stripImageParts", messages.toString()));
            for (int i = 0; i < stripped.length() && i < messages.length(); i++) {
                messages.put(i, stripped.opt(i));
            }
        } catch (Throwable ignored) { }
    }

    private static boolean needsReasoningContentBackfill(String error) {
        if (error == null) return false;
        String lower = error.toLowerCase(java.util.Locale.US);
        return lower.contains("reasoning_content")
                && (lower.contains("must be passed") || lower.contains("missing") || lower.contains("required"));
    }

    private static Reply completeOnceBody(String baseUrl, String cleanKey, String model, JSONArray messages,
                                      JSONArray tools, double temperature, int thinking, int timeoutSec,
                                      int maxTokens, StreamCb cb, RouteQuirks quirks, boolean usePrefill,
                                      boolean requireReasoningContent, String apiFormat,
                                      boolean useAnthropicBearer) {
        Reply out = new Reply();
        HttpURLConnection conn = null;
        int waitMs = timeoutSec > 0
                ? Math.max(1000, Math.min(600000, timeoutSec * 1000))
                : DEFAULT_MODEL_WAIT_TIMEOUT_MS;
        long sseHandle = 0L;
        try {
            if (cancelled || modelWaitExpired) {
                out.error = cancelled ? "stopped" : "model wait timed out";
                return out;
            }
            if (baseUrl == null || baseUrl.trim().isEmpty()) {
                out.error = "no endpoint configured";
                return out;
            }
            if (model == null || model.trim().isEmpty()) {
                out.error = "no model configured";
                return out;
            }
            String base = normalizeBaseUrl(baseUrl);
            String format = ModelRepository.normalizeApiFormat(apiFormat, baseUrl);
            boolean isAnthropic = ModelRepository.API_FORMAT_ANTHROPIC.equals(format);
            String url = endpointUrl(baseUrl, format);

            JSONObject reqSpec = new JSONObject();
            boolean isLocalLlama = isLoopbackBaseUrl(base);
            reqSpec.put("api_format", format);
            reqSpec.put("base_url", base);
            reqSpec.put("model", model);
            reqSpec.put("messages", messages != null ? messages : JSONObject.NULL);
            reqSpec.put("tools", tools != null ? tools : JSONObject.NULL);
            reqSpec.put("temperature", temperature);
            reqSpec.put("thinking", thinking);
            reqSpec.put("max_tokens", maxTokens);
            reqSpec.put("minimal", quirks.plain);
            reqSpec.put("omit_thinking", quirks.omitThinking);
            reqSpec.put("use_adaptive_thinking", quirks.useAdaptiveThinking);
            reqSpec.put("omit_temperature", quirks.omitTemperature);
            reqSpec.put("use_max_completion_tokens", quirks.useMaxCompletionTokens);
            reqSpec.put("omit_max_tokens", quirks.omitMaxTokens);
            reqSpec.put("omit_stream_options", quirks.omitStreamOptions);
            reqSpec.put("omit_reasoning_replay", quirks.omitReasoningReplay);
            reqSpec.put("use_prefill", usePrefill);
            reqSpec.put("require_reasoning_content", requireReasoningContent);
            reqSpec.put("is_local_llama", isLocalLlama);
            JSONObject built = new JSONObject(com.aissistant.core.NativeCore.callString(
                    "platform.aiclient", "buildRequestBody", reqSpec.toString()));
            lastUsedPrefill = built.optBoolean("used_prefill", false);
            byte[] payload = built.optString("body", "{}").getBytes("UTF-8");

            conn = (HttpURLConnection) new URL(url).openConnection();
            active = conn;
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(waitMs);
            conn.setReadTimeout(waitMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Accept", "text/event-stream, application/json");
            conn.setRequestProperty("User-Agent", "AI-ssistant/1.3 (Android)");
            applyAuthHeaders(conn, isAnthropic, cleanKey, useAnthropicBearer);
            conn.setFixedLengthStreamingMode(payload.length);
            OutputStream os = conn.getOutputStream();
            try {
                os.write(payload);
            } finally {
                os.close();
            }

            int code = conn.getResponseCode();
            noteModelEvent();
            out.statusCode = code;
            if (code >= 400) {
                String errorBody = slurp(conn.getErrorStream());
                out.retryAfterMs = retryAfterMs(conn, errorBody);
                out.error = "HTTP " + code + ": " + cut(errorBody, 600);
                return out;
            }

            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            noteModelEvent();
            sseHandle = com.aissistant.core.NativeCore.callLong("platform.aiclient", "sseNew");
            StringBuilder raw = new StringBuilder();
            boolean sse = conn.getContentType() != null && conn.getContentType().contains("text/event-stream");
            boolean first = true;
            boolean done = false;
            String line;
            while ((line = br.readLine()) != null) {
                if (cancelled) {
                    out.error = "stopped";
                    return out;
                }
                if (first && line.trim().isEmpty()) continue;
                if (first) {
                    first = false;
                    sse = isSseLine(sse, line);
                }
                if (!sse) {
                    raw.append(line).append('\n');
                    continue;
                }
                if (!line.startsWith("data:")) continue;
                String chunkText = extractSseDataPayload(line);
                if (chunkText.isEmpty()) continue;
                if ("[DONE]".equals(chunkText)) { done = true; break; }

                JSONObject step = new JSONObject(com.aissistant.core.NativeCore.callString(
                        "platform.aiclient", "sseFeed", sseHandle, chunkText));
                if (!step.optBoolean("ok", false)) {
                    out.error = step.optString("error", "invalid stream frame; no commands were executed");
                    String errBody = step.optString("error_body", "");
                    if (!errBody.isEmpty()) out.retryAfterMs = retryAfterMs(conn, errBody);
                    return out;
                }
                out.responseStarted = step.optBoolean("response_started", out.responseStarted);
                if (step.optBoolean("usage_logged", false)) {
                    out.promptTokens = step.optInt("prompt_tokens", out.promptTokens);
                    out.completionTokens = step.optInt("completion_tokens", out.completionTokens);
                    out.cacheHitTokens = step.optInt("cache_hit_tokens", out.cacheHitTokens);
                    android.util.Log.i("AIssistant", "usage prompt=" + out.promptTokens
                            + " cacheHit=" + out.cacheHitTokens + " completion=" + out.completionTokens);
                }
                if (step.optBoolean("emit_delta", false) && cb != null) {
                    cb.onDelta(step.optString("content", ""), step.optString("reasoning", ""));
                }
                if (step.optBoolean("stream_done", false)) { done = true; break; }
            }

            if (sse) {
                JSONObject doneObj = new JSONObject(com.aissistant.core.NativeCore.callString(
                        "platform.aiclient", "sseFinish", sseHandle, done));
                sseHandle = 0L;
                applyParsedReply(doneObj, out);
                return out;
            }

            JSONObject nonStream = new JSONObject(com.aissistant.core.NativeCore.callString(
                    "platform.aiclient", "parseNonStreamResponse", raw.toString()));
            if (!nonStream.optBoolean("ok", false)) {
                out.error = nonStream.optString("error", "unexpected response");
                String errBody = nonStream.optString("error_body", "");
                if (!errBody.isEmpty()) out.retryAfterMs = retryAfterMs(conn, errBody);
                return out;
            }
            applyParsedReply(nonStream, out);
            return out;
        } catch (java.net.SocketTimeoutException t) {
            out.error = "model wait timed out after " + Math.max(1, waitMs / 1000)
                    + " seconds; no commands were executed";
            return out;
        } catch (Throwable t) {
            out.error = String.valueOf(t);
            return out;
        } finally {
            if (sseHandle != 0L) {
                try { com.aissistant.core.NativeCore.callString("platform.aiclient", "sseFinish", sseHandle, false); }
                catch (Throwable ignored) { }
            }
            RuntimeDiagnostics.count(out.ok ? "provider.success" : "provider.failure");
            if (active == conn) active = null;
            if (conn != null) conn.disconnect();
        }
    }

    private static void applyParsedReply(JSONObject src, Reply out) {
        out.ok = src.optBoolean("ok", false);
        out.responseStarted = src.optBoolean("response_started", out.responseStarted);
        if (src.has("finish_reason")) out.finishReason = src.optString("finish_reason", out.finishReason);
        if (!out.ok) {
            out.error = src.optString("error", "model error");
        } else {
            out.text = src.optString("text", "");
            out.reasoning = src.optString("reasoning", "");
            out.thinkingSignature = src.optString("thinking_signature", "");
            JSONArray tc = src.optJSONArray("tool_calls");
            if (tc != null) out.toolCalls = tc;
        }
        if (src.has("prompt_tokens")) out.promptTokens = src.optInt("prompt_tokens", out.promptTokens);
        if (src.has("completion_tokens")) out.completionTokens = src.optInt("completion_tokens", out.completionTokens);
        if (src.has("cache_hit_tokens")) out.cacheHitTokens = src.optInt("cache_hit_tokens", out.cacheHitTokens);
        double tps = src.optDouble("tokens_per_second", 0.0);
        if (tps > 0.0) out.tokensPerSecond = tps;
    }

    private static String slurp(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static long retryAfterMs(HttpURLConnection conn, String errorBody) {
        long hint = ProviderRetryPolicy.retryAfterMs(conn.getHeaderField("Retry-After"), System.currentTimeMillis());
        if (hint >= 0) return hint;
        return ProviderRetryPolicy.retryAfterBodyMs(errorBody);
    }

    private static String cut(String s, int max) {
        return cutText(s, max);
    }

    public static String cutText(String s, int max) {
        if (s == null) return "";
        return com.aissistant.core.NativeCore.callString(
                "platform.aiclient", "cutText", s, max);
    }

    public static java.util.List<String> extractEmbeddedToolCallTokens(String text) {
        if (text == null || !text.contains("invoke")) {
            return java.util.Collections.emptyList();
        }
        return com.aissistant.core.NativeCore.callStringList(
                "platform.aiclient", "extractEmbeddedToolCallTokens", text);
    }

    public static JSONArray parseEmbeddedToolCalls(String text) {
        if (text == null || !text.contains("invoke")) {
            return new JSONArray();
        }
        try {
            return new JSONArray(com.aissistant.core.NativeCore.callString(
                    "platform.aiclient", "parseEmbeddedToolCalls", text));
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }
}

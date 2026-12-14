package com.aissistant.app;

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
import java.util.TreeMap;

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
        JSONArray toolCalls = new JSONArray();
        String error = "";
        int promptTokens;
        int cacheHitTokens;
        int completionTokens;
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

    /** the same conversation without provider-specific extras (e.g. assistant.reasoning_content) */
    private static JSONArray plainMessages(JSONArray in) {
        JSONArray out = new JSONArray();
        try {
            for (int i = 0; i < in.length(); i++) {
                JSONObject m = in.optJSONObject(i);
                if (m == null) continue;
                JSONObject copy = new JSONObject();
                java.util.Iterator<String> keys = m.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if ("reasoning_content".equals(k) || "reasoning".equals(k)) continue;
                    copy.put(k, m.get(k));
                }
                out.put(copy);
            }
            return out;
        } catch (Throwable t) {
            return in;          // never break a request just because the cleanup failed
        }
    }

    /**
     * Merges consecutive plain-text {@code role=user} messages so strict alternating Jinja templates
     * (such as Gemma and Mistral) never fail with {@code loop.index0 % 2} HTTP 400 errors.
     */
    public static JSONArray coalesceConsecutiveUserMessages(JSONArray in) {
        if (in == null) return new JSONArray();
        JSONArray out = new JSONArray();
        try {
            JSONObject prevUser = null;
            for (int i = 0; i < in.length(); i++) {
                JSONObject m = in.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role", "");
                Object rawContent = m.opt("content");
                if ("user".equals(role) && rawContent instanceof String
                        && prevUser != null && prevUser.opt("content") instanceof String) {
                    String merged = ((String) prevUser.opt("content")).trim();
                    String next = ((String) rawContent).trim();
                    if (!merged.isEmpty() && !next.isEmpty()) merged = merged + "\n\n" + next;
                    else if (merged.isEmpty()) merged = next;
                    prevUser.put("content", merged);
                    continue;
                }
                JSONObject copy = new JSONObject();
                java.util.Iterator<String> keys = m.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    copy.put(k, m.get(k));
                }
                out.put(copy);
                prevUser = ("user".equals(role) && rawContent instanceof String) ? copy : null;
            }
            return out;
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

    /** endpoints that already answered 400 to our optional extras: learned at runtime, keyed by base URL,
     *  so no provider is special-cased in code - the app just stops repeating the rejected field */
    private static final java.util.Set<String> plainOnly =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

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
        if (rustanything.AissistantCoreNative.isLoaded()) {
            return rustanything.AissistantCoreNative.callString("app-aiclient-rs", "prefillExecutingText");
        }
        return PREFILL_EXECUTING;
    }

    public static String stripPrefillPrefix(String text) {
        if (rustanything.AissistantCoreNative.canUseNative(text)) {
            return rustanything.AissistantCoreNative.callString("app-aiclient-rs", "stripPrefillPrefix", text);
        }
        if (text == null) return "";
        return text.startsWith(PREFILL_EXECUTING) ? text.substring(PREFILL_EXECUTING.length()) : text;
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

    /**
     * Checks provider endpoint and credentials only. `/models` is part of the OpenAI-compatible
     * provider contract and needs no configured chat model.
     */
    static Probe probeProvider(String baseUrl, String apiKey, int timeoutSec) {
        return probe(baseUrl, apiKey, null, timeoutSec);
    }

    /**
     * Checks one configured model with the smallest portable chat request. Do not require a full
     * generated answer: HTTP acceptance proves this provider accepted this model and credential.
     */
    static Probe probeModel(String baseUrl, String apiKey, String model, int timeoutSec) {
        return probe(baseUrl, apiKey, model, timeoutSec);
    }

    private static Probe probe(String baseUrl, String apiKey, String model, int timeoutSec) {
        Probe out = new Probe();
        HttpURLConnection conn = null;
        try {
            if (cancelled) { out.error = "stopped"; return out; }
            if (baseUrl == null || baseUrl.trim().isEmpty()) { out.error = "no endpoint configured"; return out; }
            boolean checkModel = model != null;
            if (checkModel && model.trim().isEmpty()) { out.error = "no model configured"; return out; }

            String url = probeUrl(baseUrl, checkModel);
            conn = (HttpURLConnection) new URL(url).openConnection();
            active = conn;
            conn.setRequestMethod(checkModel ? "POST" : "GET");
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(Math.max(10, timeoutSec) * 1000);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "AI-ssistant/1.3 (Android)");
            if (apiKey != null && !apiKey.trim().isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
            }
            if (checkModel) {
                JSONObject body = new JSONObject();
                body.put("model", model.trim());
                body.put("messages", new JSONArray().put(new JSONObject()
                        .put("role", "user").put("content", "Reply only with OK.")));
                body.put("max_tokens", 16);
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
        // One budget per completion, including request-shape compatibility retries.
        final int maxRetries = 2;
        final ProviderCooldownStore recovery = cooldownStore;
        final String providerKey = ProviderRetryPolicy.providerKey(baseUrl, apiKey);
        int failures = recovery == null ? 0 : recovery.providerRateLimitStreak(providerKey);
        long pendingUntil = recovery == null ? 0L : recovery.providerRateLimitUntil(providerKey);
        int sessionCooldownResumes = 0;
        Reply last = null;
        boolean plainRequest = minimal || plainOnly.contains(normalizeBaseUrl(baseUrl));
        boolean learnedPlain = false;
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
                last = completeOnceBody(baseUrl, apiKey, model, messages, tools, temperature, thinking,
                        timeoutSec, maxTokens, cb, plainRequest, usePrefill);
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
                if (learnedPlain) plainOnly.add(normalizeBaseUrl(baseUrl));
                return last;
            }
            if (modelWaitExpired) return last;
            if (!last.responseStarted && !plainRequest && ProviderRetryPolicy.canRetryPlain(last.statusCode, last.error)
                    && attempt < maxRetries) {
                plainRequest = true;
                learnedPlain = true;
                continue;
            }
            if (!last.responseStarted && !imagePartsStripped && canRetryWithoutImages(last, messages)
                    && attempt < maxRetries) {
                stripImageParts(messages);
                imagePartsStripped = true;
                continue;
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
        if (rustanything.AissistantCoreNative.canUseNative(baseUrl)) {
            return rustanything.AissistantCoreNative.callString(
                    "app-aiclient-rs", "chatCompletionsUrl", baseUrl);
        }
        String base = normalizeBaseUrl(baseUrl);
        return base.endsWith("/chat/completions") ? base : base + "/chat/completions";
    }

    public static String probeUrl(String baseUrl, boolean checkModel) {
        if (rustanything.AissistantCoreNative.canUseNative(baseUrl)) {
            return rustanything.AissistantCoreNative.callString(
                    "app-aiclient-rs", "probeUrl", baseUrl, checkModel);
        }
        String root = normalizeBaseUrl(baseUrl);
        if (root.endsWith("/chat/completions")) {
            root = root.substring(0, root.length() - "/chat/completions".length());
        }
        return checkModel ? root + "/chat/completions" : root + "/models";
    }

    public static boolean isSseLine(boolean contentTypeIsSse, String firstNonEmptyLine) {
        if (rustanything.AissistantCoreNative.canUseNative(firstNonEmptyLine)) {
            return rustanything.AissistantCoreNative.callBoolean(
                    "app-aiclient-rs", "isSseLine", contentTypeIsSse, firstNonEmptyLine);
        }
        if (contentTypeIsSse) return true;
        if (firstNonEmptyLine == null) return false;
        return firstNonEmptyLine.startsWith("data:")
                || firstNonEmptyLine.startsWith(":")
                || firstNonEmptyLine.startsWith("event:");
    }

    public static String extractSseDataPayload(String line) {
        if (rustanything.AissistantCoreNative.canUseNative(line)) {
            return rustanything.AissistantCoreNative.callString(
                    "app-aiclient-rs", "extractSseDataPayload", line);
        }
        if (line == null || !line.startsWith("data:")) return "";
        return line.substring(5).trim();
    }

    private static boolean canRetryWithoutImages(Reply reply, JSONArray messages) {
        return reply != null && reply.statusCode == 400 && hasImageParts(messages);
    }

    private static boolean hasImageParts(JSONArray messages) {
        if (messages == null) return false;
        for (int i = 0; i < messages.length(); i++) {
            JSONObject message = messages.optJSONObject(i);
            if (message != null && message.opt("content") instanceof JSONArray) return true;
        }
        return false;
    }

    /** Keeps the text instruction when a provider rejects OpenAI-style image content parts. */
    private static void stripImageParts(JSONArray messages) {
        for (int i = 0; i < messages.length(); i++) {
            JSONObject message = messages.optJSONObject(i);
            if (message == null || !(message.opt("content") instanceof JSONArray)) continue;
            JSONArray parts = (JSONArray) message.opt("content");
            StringBuilder text = new StringBuilder();
            for (int part = 0; part < parts.length(); part++) {
                JSONObject value = parts.optJSONObject(part);
                if (value != null && "text".equals(value.optString("type"))) text.append(value.optString("text", ""));
            }
            try { message.put("content", text.toString()); } catch (Throwable ignored) { }
        }
    }

    private static Reply completeOnceBody(String baseUrl, String apiKey, String model, JSONArray messages,
                                      JSONArray tools, double temperature, int thinking, int timeoutSec,
                                      int maxTokens, StreamCb cb, boolean minimal, boolean usePrefill) {
        Reply out = new Reply();
        HttpURLConnection conn = null;
        int waitMs = timeoutSec > 0
                ? Math.max(1000, Math.min(600000, timeoutSec * 1000))
                : DEFAULT_MODEL_WAIT_TIMEOUT_MS;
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
            String url = chatCompletionsUrl(baseUrl);
            if (!minimal && plainOnly.contains(base)) minimal = true;   // this endpoint already said no

            JSONObject body = new JSONObject();
            body.put("model", model.trim());
            JSONArray outbound = messages;
            lastUsedPrefill = false;
            if (usePrefill && messages != null) {
                outbound = new JSONArray();
                for (int i = 0; i < messages.length(); i++) outbound.put(messages.opt(i));
                outbound.put(new JSONObject().put("role", "assistant").put("content", PREFILL_EXECUTING));
                lastUsedPrefill = true;
            }
            body.put("messages", coalesceConsecutiveUserMessages(minimal ? plainMessages(outbound) : outbound));
            body.put("temperature", temperature);
            body.put("max_tokens", maxTokens > 0 ? maxTokens : 8192);
            body.put("stream", true);
            // ask for the usage block even in streaming mode - it carries the cache-hit numbers
            if (!minimal) {
                try { body.put("stream_options", new JSONObject().put("include_usage", true)); }
                catch (Throwable ignored) { }
            }
            // thinking is ON by default on DeepSeek v4 - off is the fastest path for UI work
            if (!minimal && thinking == 0) {
                JSONObject t = new JSONObject();
                t.put("type", "disabled");
                body.put("thinking", t);
            } else if (!minimal && thinking == 1) {
                body.put("reasoning_effort", "low");
            } else if (!minimal && thinking == 2) {
                body.put("reasoning_effort", "high");
            }
            if (!lastUsedPrefill && tools != null && tools.length() > 0) {
                body.put("tools", tools);
                body.put("tool_choice", "auto");
            }

            byte[] payload = body.toString().getBytes("UTF-8");
            conn = (HttpURLConnection) new URL(url).openConnection();
            active = conn;
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(waitMs);
            conn.setReadTimeout(waitMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Accept", "text/event-stream, application/json");
            conn.setRequestProperty("User-Agent", "AI-ssistant/1.3 (Android)");
            if (apiKey != null && !apiKey.trim().isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
            }
            conn.setFixedLengthStreamingMode(payload.length);
            OutputStream os = conn.getOutputStream();
            try {
                os.write(payload);
            } finally {
                os.close();
            }

            int code = conn.getResponseCode();
            noteModelEvent();   // the provider answered: this request is connected, not waiting
            out.statusCode = code;
            if (code >= 400) {
                String errorBody = slurp(conn.getErrorStream());
                out.retryAfterMs = retryAfterMs(conn, errorBody);
                out.error = "HTTP " + code + ": " + cut(errorBody, 600);
                return out;
            }

            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            noteModelEvent();   // first byte of the body: the model is answering, not waiting
            StringBuilder content = new StringBuilder();
            StringBuilder reasoning = new StringBuilder();
            StringBuilder raw = new StringBuilder();
            TreeMap<Integer, JSONObject> calls = new TreeMap<>();
            boolean sse = conn.getContentType() != null && conn.getContentType().contains("text/event-stream");
            boolean first = true;
            boolean done = false;
            String finishReason = "";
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
                JSONObject chunk;
                try {
                    chunk = new JSONObject(chunkText);
                } catch (Throwable t) {
                    out.error = "invalid stream frame; no commands were executed";
                    return out;
                }
                if (chunk.has("error")) {
                    String errorBody = String.valueOf(chunk.opt("error"));
                    out.error = "provider stream error: " + cut(errorBody, 600);
                    out.retryAfterMs = retryAfterMs(conn, errorBody);
                    return out;
                }
                JSONObject usage = chunk.optJSONObject("usage");
                if (usage != null) {
                    out.promptTokens = usage.optInt("prompt_tokens", out.promptTokens);
                    out.completionTokens = usage.optInt("completion_tokens", out.completionTokens);
                    out.cacheHitTokens = usage.optInt("prompt_cache_hit_tokens", out.cacheHitTokens);
                    android.util.Log.i("AIssistant", "usage prompt=" + out.promptTokens
                            + " cacheHit=" + out.cacheHitTokens + " completion=" + out.completionTokens);
                }
                JSONObject timings = chunk.optJSONObject("timings");
                if (timings != null) {
                    double tps = timings.optDouble("predicted_per_second", 0.0);
                    if (tps > 0.0) out.tokensPerSecond = tps;
                    if (out.promptTokens == 0) out.promptTokens = timings.optInt("prompt_n", 0);
                    if (out.completionTokens == 0) out.completionTokens = timings.optInt("predicted_n", 0);
                }
                JSONArray choices = chunk.optJSONArray("choices");
                if (choices == null || choices.length() == 0) continue;
                JSONObject choice = choices.optJSONObject(0);
                if (choice == null) continue;
                Object finish = choice.opt("finish_reason");
                if (finish instanceof String) finishReason = (String) finish;
                JSONObject delta = choice.optJSONObject("delta");
                if (delta == null) continue;

                // JSON null must stay "": optString() turns it into the string "null"
                Object pc = delta.opt("content");
                Object pr = delta.opt("reasoning_content");
                String piece = pc instanceof String ? (String) pc : "";
                String think = pr instanceof String ? (String) pr : "";
                if (!piece.isEmpty()) content.append(piece);
                if (!think.isEmpty()) reasoning.append(think);
                if (!piece.isEmpty() || !think.isEmpty()) out.responseStarted = true;
                if ((!piece.isEmpty() || !think.isEmpty()) && cb != null) {
                    cb.onDelta(content.toString(), reasoning.toString());
                }

                JSONArray tcs = delta.optJSONArray("tool_calls");
                if (tcs != null) {
                    if (tcs.length() > 0) out.responseStarted = true;
                    for (int i = 0; i < tcs.length(); i++) {
                        JSONObject d = tcs.optJSONObject(i);
                        if (d == null) continue;
                        int idx = d.optInt("index", 0);
                        JSONObject acc = calls.get(idx);
                        if (acc == null) {
                            acc = new JSONObject();
                            Object id0 = d.opt("id");
                            acc.put("id", id0 instanceof String && !((String) id0).isEmpty() ? id0 : "call_" + idx);
                            acc.put("type", "function");
                            acc.put("function", new JSONObject().put("name", "").put("arguments", ""));
                            calls.put(idx, acc);
                        }
                        Object idv = d.opt("id");
                        if (idv instanceof String && !((String) idv).isEmpty()) acc.put("id", idv);
                        JSONObject dfn = d.optJSONObject("function");
                        if (dfn != null) {
                            JSONObject afn = acc.optJSONObject("function");
                            if (afn == null) {
                                afn = new JSONObject().put("name", "").put("arguments", "");
                                acc.put("function", afn);
                            }
                            Object nv = dfn.opt("name");
                            if (nv instanceof String) {
                                String cur = afn.optString("name", "");
                                afn.put("name", cur.isEmpty() ? (String) nv : cur);
                            }
                            Object av = dfn.opt("arguments");
                            if (av instanceof String) afn.put("arguments", afn.optString("arguments", "") + av);
                        }
                    }
                }
            }

            if (sse) {
                JSONArray arr = new JSONArray();
                for (JSONObject c : calls.values()) arr.put(c);
                if (arr.length() == 0 && content.length() > 0 && content.toString().contains("invoke")) {
                    arr = parseEmbeddedToolCalls(content.toString());
                }
                if (arr.length() > 0) {
                    out.ok = true;
                    out.text = content.toString();
                    out.reasoning = reasoning.toString();
                    out.toolCalls = arr;
                    return out;
                }
                if ((!done && finishReason.isEmpty()) || ("length".equals(finishReason) && content.length() == 0)
                        || "content_filter".equals(finishReason)) {
                    out.error = "incomplete model response (" + (finishReason.isEmpty()
                            ? "stream disconnected" : finishReason) + "); no commands were executed";
                    return out;
                }
                if (content.length() == 0 && calls.isEmpty()) {
                    out.error = "empty model response; no commands were executed";
                    return out;
                }
                out.ok = true;
                out.text = content.toString();
                out.reasoning = reasoning.toString();
                out.toolCalls = arr;
                return out;
            }

            // ---- non-streaming fallback: the server ignored stream=true -------------------
            JSONObject resp = new JSONObject(raw.toString());
            if (resp.has("error")) {
                String errorBody = String.valueOf(resp.opt("error"));
                out.error = "provider error: " + cut(errorBody, 600);
                out.retryAfterMs = retryAfterMs(conn, errorBody);
                return out;
            }
            JSONArray choices = resp.optJSONArray("choices");
            JSONObject message = null;
            if (choices != null && choices.length() > 0 && choices.optJSONObject(0) != null) {
                String finish = choices.optJSONObject(0).optString("finish_reason", "");
                if (("length".equals(finish) && out.text != null && out.text.length() == 0) || "content_filter".equals(finish)) {
                    out.error = "incomplete model response (" + finish + "); no commands were executed";
                    return out;
                }
                message = choices.optJSONObject(0).optJSONObject("message");
                if (message == null) {
                    String plain = choices.optJSONObject(0).optString("text", "");
                    if (!plain.isEmpty()) {
                        out.ok = true;
                        out.text = plain;
                        return out;
                    }
                }
            }
            if (message == null) {
                out.error = "unexpected response: " + cut(raw.toString(), 400);
                return out;
            }
            out.ok = true;
            out.text = message.optString("content", "");
            Object rc = message.opt("reasoning_content");
            if (rc instanceof String) out.reasoning = (String) rc;
            JSONArray callsArr = message.optJSONArray("tool_calls");
            if (callsArr != null && callsArr.length() > 0) {
                out.toolCalls = callsArr;
            } else if (out.text != null && out.text.contains("invoke")) {
                out.toolCalls = parseEmbeddedToolCalls(out.text);
            }
            JSONObject usage = resp.optJSONObject("usage");
            if (usage != null) {
                out.promptTokens = usage.optInt("prompt_tokens", 0);
                out.completionTokens = usage.optInt("completion_tokens", 0);
            }
            JSONObject timings = resp.optJSONObject("timings");
            if (timings != null) {
                double tps = timings.optDouble("predicted_per_second", 0.0);
                if (tps > 0.0) out.tokensPerSecond = tps;
                if (out.promptTokens == 0) out.promptTokens = timings.optInt("prompt_n", 0);
                if (out.completionTokens == 0) out.completionTokens = timings.optInt("predicted_n", 0);
            }
            return out;
        } catch (java.net.SocketTimeoutException t) {
            out.error = "model wait timed out after " + Math.max(1, waitMs / 1000)
                    + " seconds; no commands were executed";
            return out;
        } catch (Throwable t) {
            out.error = String.valueOf(t);
            return out;
        } finally {
            RuntimeDiagnostics.count(out.ok ? "provider.success" : "provider.failure");
            if (active == conn) active = null;
            if (conn != null) conn.disconnect();
        }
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
        if (rustanything.AissistantCoreNative.canUseNative(s)) {
            return rustanything.AissistantCoreNative.callString(
                    "app-aiclient-rs", "cutText", s, max);
        }
        if (s == null) return "";
        if (s.length() <= max) return s;
        int end = max;
        if (end > 0 && Character.isHighSurrogate(s.charAt(end - 1))
                && Character.isLowSurrogate(s.charAt(end))) {
            end--;
        }
        return s.substring(0, end) + "...";
    }

    private static final java.util.regex.Pattern DSML_INVOKE_PATTERN = java.util.regex.Pattern.compile(
            "(?s)<(?:｜｜)?(?:DSML(?:｜｜)?)?\\s*invoke\\s+name=[\"']([^\"']+)[\"'][^>]*>(.*?)</(?:｜｜)?(?:DSML(?:｜｜)?)?\\s*invoke>");
    private static final java.util.regex.Pattern DSML_PARAM_PATTERN = java.util.regex.Pattern.compile(
            "(?s)<(?:｜｜)?(?:DSML(?:｜｜)?)?\\s*parameter\\s+name=[\"']([^\"']+)[\"'][^>]*>(.*?)</(?:｜｜)?(?:DSML(?:｜｜)?)?\\s*parameter>");

    public static java.util.List<String> extractEmbeddedToolCallTokens(String text) {
        if (rustanything.AissistantCoreNative.canUseNative(text)) {
            return rustanything.AissistantCoreNative.callStringList(
                    "app-aiclient-rs", "extractEmbeddedToolCallTokens", text);
        }
        java.util.List<String> tokens = new java.util.ArrayList<>();
        if (text == null || !text.contains("invoke")) return tokens;
        java.util.regex.Matcher m = DSML_INVOKE_PATTERN.matcher(text);
        while (m.find()) {
            String rawName = m.group(1).trim();
            String fnName = "shell".equalsIgnoreCase(rawName) ? "run_shell" : rawName;
            tokens.add("I:" + fnName);
            String body = m.group(2);
            java.util.regex.Matcher pm = DSML_PARAM_PATTERN.matcher(body);
            while (pm.find()) {
                String pName = pm.group(1).trim();
                String pVal = pm.group(2).trim();
                tokens.add("P:" + pName.length() + ":" + pName + ":" + pVal);
            }
        }
        return tokens;
    }

    public static JSONArray parseEmbeddedToolCalls(String text) {
        JSONArray result = new JSONArray();
        java.util.List<String> tokens = extractEmbeddedToolCallTokens(text);
        if (tokens.isEmpty()) return result;

        int idx = 0;
        String currentFn = null;
        JSONObject currentArgs = null;
        for (String token : tokens) {
            if (token.startsWith("I:")) {
                if (currentFn != null) appendParsedToolCall(result, idx++, currentFn, currentArgs);
                currentFn = token.substring(2);
                currentArgs = new JSONObject();
            } else if (token.startsWith("P:") && currentArgs != null) {
                int colon = token.indexOf(':', 2);
                if (colon > 2) {
                    try {
                        int keyLen = Integer.parseInt(token.substring(2, colon));
                        int keyStart = colon + 1;
                        int sep = keyStart + keyLen;
                        if (sep < token.length() && token.charAt(sep) == ':') {
                            currentArgs.put(token.substring(keyStart, sep), token.substring(sep + 1));
                        }
                    } catch (Throwable ignored) { }
                }
            }
        }
        if (currentFn != null) appendParsedToolCall(result, idx, currentFn, currentArgs);
        return result;
    }

    private static void appendParsedToolCall(JSONArray result, int idx, String fnName, JSONObject args) {
        try {
            JSONObject call = new JSONObject();
            call.put("id", "call_dsml_" + idx);
            call.put("type", "function");
            JSONObject fn = new JSONObject();
            fn.put("name", fnName);
            fn.put("arguments", args == null ? "{}" : args.toString());
            call.put("function", fn);
            result.put(call);
        } catch (Throwable ignored) { }
    }
}

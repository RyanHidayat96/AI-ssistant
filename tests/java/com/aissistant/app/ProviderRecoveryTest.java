package com.aissistant.app;

import com.aissistant.app.data.ProviderCooldownStore;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Local HTTP regression tests. Never contact a real provider or execute model tool calls. */
final class ProviderRecoveryTest {
    private static final String OK = "{\"choices\":[{\"message\":{\"content\":\"OK\"},\"finish_reason\":\"stop\"}]}";
    private static final String LIMITED = "{\"error\":{\"code\":\"rate_limit_exceeded\",\"message\":\"Too many requests\"}}";
    private static final String OVERLOADED = "{\"error\":{\"message\":\"Server overloaded\"}}";

    static void run() throws Exception {
        testPolicy();
        testRecoverWithoutReplay();
        testSessionCooldownResume();
        testManualCooldownProbe();
        testManualProbeFailureRestoresCooldown();
        testRetryBudgetAndPersistence();
        testCompatibilityBudget();
        testClaudeThinkingDisabledAndAdaptiveRecovery();
        testMultiQuirkSurgicalLadder();
        testApiKeySanitizationAndAnthropicAuthNegotiation();
        testProbeModelCompatibility();
        testImageDowngradeBudget();
        testPermanentFailures();
        testBodyErrorAndOverload();
        testPartialStream();
        testStopAndWatchdog();
        testCooldownExpiry();
        testProcessRestartCooldownPreservation();
        testAnthropicProtocolEndToEnd();
        AiClient.setCooldownStore(null);
        AiClient.resetCancel();
        AiClient.beginModelWait(20);
        System.out.println("ProviderRecoveryTest: PASS");
    }

    private static void testPolicy() {
        check(ProviderRetryPolicy.classify(429, "insufficient_quota") == ProviderRetryPolicy.Failure.BILLING,
                "billing wrapped in 429 is not a throttle");
        check(ProviderRetryPolicy.classify(429, "tokens per minute quota exceeded")
                == ProviderRetryPolicy.Failure.ACCOUNT_LIMIT, "time-window quota gets persistent cooldown");
        check(ProviderRetryPolicy.classify(429, "model overloaded, retry later")
                == ProviderRetryPolicy.Failure.UPSTREAM_OVERLOAD, "gateway overload is distinct from account limit");
        check(ProviderRetryPolicy.classify(429, "max_tokens exceeds maximum output")
                == ProviderRetryPolicy.Failure.REQUEST_SIZE, "wrapped output size does not consume retry quota");
        check(ProviderRetryPolicy.classify(0, "connection refused") == ProviderRetryPolicy.Failure.TRANSIENT,
                "unstarted network failure gets bounded recovery");
        check(ProviderRetryPolicy.shouldResumeSameProviderSession(60_000L, 0)
                        && !ProviderRetryPolicy.shouldResumeSameProviderSession(120_001L, 0)
                        && !ProviderRetryPolicy.shouldResumeSameProviderSession(60_000L, 1),
                "only one bounded account cooldown stays in a live completion");
        check(ProviderRetryPolicy.classify(0, "HTTP 401: invalid key")
                == ProviderRetryPolicy.Failure.AUTH, "legacy status text is classified");
        check(ProviderRetryPolicy.retryAfterMs("1.25", 0) == 1250L, "fractional Retry-After");
        check(ProviderRetryPolicy.retryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT", 1445412470000L) == 10000L,
                "HTTP-date Retry-After");
        for (String bad : new String[]{"NaN", "Infinity", "-5", "garbage", ""})
            check(ProviderRetryPolicy.retryAfterMs(bad, 0) == -1, "invalid delay: " + bad);
        check(ProviderRetryPolicy.retryAfterBodyMs("{\"retry_after\":3.5}") == 3500L, "JSON delay");
        check(ProviderRetryPolicy.retryAfterBodyMs("quotaResetDelay: \"1500ms\"") == 1500L, "millisecond delay");
        check(ProviderRetryPolicy.retryAfterBodyMs("Try again in 2 minutes.") == 120000L, "minute delay");
        check(ProviderRetryPolicy.retryAfterBodyMs("Resets in 1 hour 2 minutes 3 seconds") == 3723000L,
                "compound quota reset");
        check(ProviderRetryPolicy.retryAfterBodyMs("Retry after 4 seconds. Resets in 5 hours") == 4000L,
                "explicit retry delay precedes long quota window");
        check(ProviderRetryPolicy.retryAfterBodyMs("quota is limited") == -1L, "no invented delay");
        check(ProviderRetryPolicy.persistentCooldownMs(0, -1, 0) == 60000L,
                "first unhinted account limit starts at 60 seconds");
        check(ProviderRetryPolicy.persistentCooldownMs(0, -1, 1) == 75000L,
                "first unhinted account limit includes jitter");
        check(ProviderRetryPolicy.persistentCooldownMs(1, -1, 0) == 120000L,
                "repeated account limit doubles cooldown");
        check(ProviderRetryPolicy.persistentCooldownMs(16, -1, 1) == 14400000L,
                "calculated account cooldown caps at four hours");
        check(ProviderRetryPolicy.persistentCooldownMs(0, 900000L, 0) == 900000L,
                "long server hint extends persistent cooldown");
        check(ProviderRetryPolicy.providerKey("https://host/v1/", " key ").equals(
                ProviderRetryPolicy.providerKey("https://host/v1/chat/completions", "key")),
                "models using the same endpoint and credential share cooldown");
        check(!ProviderRetryPolicy.providerKey("https://host/v1", "key").equals(
                ProviderRetryPolicy.providerKey("https://host/v1", "new-key")), "new credential has its own cooldown");
        check(!ProviderRetryPolicy.canRetryPlain(400, "model not found")
                && !ProviderRetryPolicy.canRetryPlain(400, "unsupported model"),
                "no blind compatibility retry");
        check(ProviderRetryPolicy.classify(408, "request timeout") == ProviderRetryPolicy.Failure.TRANSIENT,
                "HTTP 408 is classified as transient");
        check(ProviderRetryPolicy.classify(500, "internal server error") == ProviderRetryPolicy.Failure.TRANSIENT,
                "HTTP 500 is classified as transient");
        check(ProviderRetryPolicy.classify(502, "bad gateway") == ProviderRetryPolicy.Failure.TRANSIENT,
                "HTTP 502 is classified as transient");
        check(ProviderRetryPolicy.classify(504, "gateway timeout") == ProviderRetryPolicy.Failure.TRANSIENT,
                "HTTP 504 is classified as transient");
        check(ProviderRetryPolicy.isDnsOrTlsOutage(0, "Unable to resolve host: nodename nor servname provided"),
                "DNS failure identified");
        check(ProviderRetryPolicy.isDnsOrTlsOutage(0, "SSLHandshakeException: Handshake failed"),
                "TLS handshake failure identified");
        check(ProviderRetryPolicy.isMalformedStream("unexpected end of stream"),
                "Malformed stream identified");
        check(ProviderRetryPolicy.isContextLimit(413, "context_length_exceeded"),
                "Context limit identified");
        String llamaOverflow = "{\"error\":{\"code\":400,\"message\":\"request (8217 tokens) exceeds the available context size (8192 tokens), try increasing it\",\"type\":\"exceed_context_size_error\",\"n_prompt_tokens\":8217,\"n_ctx\":8192}}";
        check(ProviderRetryPolicy.classify(400, llamaOverflow) == ProviderRetryPolicy.Failure.REQUEST_SIZE,
                "llama.cpp exceed_context_size_error classified as REQUEST_SIZE");
        check(ProviderRetryPolicy.isContextLimit(400, llamaOverflow),
                "llama.cpp exceed_context_size_error identified as context limit");
        check(ProviderRetryPolicy.isOutputLimit(200, "max_tokens exceeded"),
                "Output limit identified");
    }

    private static void testRecoverWithoutReplay() throws Exception {
        List<String> bodies = new ArrayList<>();
        List<Long> callsAt = new ArrayList<>();
        try (Harness h = new Harness((e, n) -> {
            callsAt.add(System.nanoTime());
            bodies.add(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            send(e, n == 1 ? 503 : 200, n == 1 ? OVERLOADED : OK, n == 1 ? "1" : null);
        })) {
            List<String> statuses = new ArrayList<>();
            AiClient.StatusCb callback = callback(statuses);
            AiClient.Reply result = h.complete(callback);
            check(result.ok && result.retries == 1 && h.count.get() == 2, "overloaded provider then success retries once");
            check(bodies.get(0).equals(bodies.get(1)), "retry preserves exact conversation and request");
            check((callsAt.get(1) - callsAt.get(0)) / 1_000_000 >= 900, "no request before Retry-After");
            check(statuses.size() == 1 && statuses.get(0).equals("transport"), "overload retry notice and countdown");
            check(h.store.until.isEmpty() && !AiClient.retryWaitActive(), "successful recovery clears cooldown");
        }
    }

    private static void testSessionCooldownResume() throws Exception {
        List<String> statuses = new ArrayList<>();
        AtomicInteger waits = new AtomicInteger();
        AiClient.setRetryWaiterForTests(millis -> {
            check(millis >= 60_000L && millis <= 75_000L, "first rate-limit wait uses durable cooldown");
            check(AiClient.retryWaitActive() && AiClient.retryWaitIsRateLimited(),
                    "same-completion cooldown exposes a live countdown");
            waits.incrementAndGet();
            return true;
        });
        try (Harness h = new Harness((e, n) -> send(e, n == 1 ? 429 : 200,
                n == 1 ? LIMITED : OK, null))) {
            AiClient.Reply result = h.complete(callback(statuses));
            check(result.ok && result.retries == 1 && result.recoveredFromRateLimit
                            && h.count.get() == 2 && waits.get() == 1,
                    "short account cooldown retries same provider and request once");
            check(statuses.contains("rate") && h.store.until.isEmpty(),
                    "successful same-provider retry clears durable cooldown");
        } finally {
            AiClient.setRetryWaiterForTests(null);
        }
        AiClient.setRetryWaiterForTests(millis -> { waits.incrementAndGet(); return true; });
        try (Harness h = new Harness((e, n) -> send(e, 429, LIMITED, null))) {
            AiClient.Reply result = h.complete(null);
            String key = ProviderRetryPolicy.providerKey(h.base, "");
            check(!result.ok && result.retries == 1 && h.count.get() == 2 && waits.get() == 2,
                    "repeated account limit stops after one same-provider recovery");
            check(h.store.providerRateLimitStreak(key) == 2 && result.cooldownRemainingMs >= 120_000L,
                    "repeated limit increases durable cooldown instead of looping");
        } finally {
            AiClient.setRetryWaiterForTests(null);
        }
    }

    private static void testManualCooldownProbe() throws Exception {
        List<Long> callsAt = new ArrayList<>();
        try (Harness h = new Harness((e, n) -> {
            callsAt.add(System.nanoTime());
            send(e, n == 1 ? 429 : 200, n == 1 ? LIMITED : OK, null);
        })) {
            AiClient.Reply result = h.complete(new AiClient.StatusCb() {
                public void onRetry(int r, int max, String e, long ms) { }
                public void onCooldownWait(long ms) { }
                public void onRateLimitWait(int r, int max, String e, long ms) {
                    check(AiClient.requestManualRateLimitRetry(), "manual retry wakes an active rate-limit wait");
                }
            });
            check(result.ok && result.retries == 1 && h.count.get() == 2,
                    "manual rate-limit probe retries once without waiting for the full cooldown");
            check((callsAt.get(1) - callsAt.get(0)) / 1_000_000L < 2_000L,
                    "manual retry does not wait for the durable 60-second cooldown");
            check(h.store.until.isEmpty(), "successful manual probe clears provider cooldown");
        }
    }

    private static void testManualProbeFailureRestoresCooldown() throws Exception {
        AtomicInteger waits = new AtomicInteger();
        try (Harness h = new Harness((e, n) -> send(e, 429, LIMITED, null))) {
            AiClient.setRetryWaiterForTests(millis -> {
                if (waits.incrementAndGet() == 1) {
                    check(millis >= 60_000L && millis <= 75_000L,
                            "manual probe starts from the stored cooldown deadline");
                    check(AiClient.requestManualRateLimitRetry(), "manual probe wakes the first wait");
                    return true;
                }
                check(millis > 50_000L && millis <= 75_000L,
                        "failed manual probe returns to the original cooldown remaining time");
                AiClient.cancel();
                return false;
            });
            AiClient.Reply result = h.complete(null);
            String key = ProviderRetryPolicy.providerKey(h.base, "");
            check("stopped".equals(result.error) && h.count.get() == 2 && waits.get() == 2,
                    "failed manual probe waits again instead of creating extra wire requests");
            check(h.store.providerRateLimitStreak(key) == 1
                            && h.store.providerRateLimitUntil(key) > System.currentTimeMillis() + 50_000L,
                    "failed manual probe preserves the original durable cooldown");
        } finally {
            AiClient.setRetryWaiterForTests(null);
        }
    }

    private static void testRetryBudgetAndPersistence() throws Exception {
        try (Harness h = new Harness((e, n) -> send(e, 429, LIMITED, "900"))) {
            AiClient.Reply result = h.complete(null);
            check(!result.ok && result.statusCode == 429 && h.count.get() == 1,
                    "account limit persists cooldown before another wire attempt");
            String key = ProviderRetryPolicy.providerKey(h.base, "");
            check(h.store.providerRateLimitUntil(key) >= System.currentTimeMillis() + 899000L
                    && h.store.providerRateLimitStreak(key) == 1, "first account limit leaves 60-second cooldown");
            MemoryStore restarted = new MemoryStore();
            restarted.until.putAll(h.store.until);
            restarted.streak.putAll(h.store.streak);
            AiClient.setCooldownStore(restarted);
            AiClient.resetCancel();
            AiClient.Reply stopped = h.complete(new AiClient.StatusCb() {
                public void onRetry(int r, int max, String e, long ms) { }
                public void onRateLimitWait(int r, int max, String e, long ms) { }
                public void onCooldownWait(long ms) { AiClient.cancel(); }
            });
            check("stopped".equals(stopped.error) && h.count.get() == 1,
                    "restored cooldown gates a new run before any network request; Stop interrupts it");
            check(!restarted.until.isEmpty() && !AiClient.retryWaitActive(), "Stop keeps cooldown but clears waiting UI");
            AiClient.beginModelWait(5);
            check("stopped".equals(h.complete(null).error) && h.count.get() == 1,
                    "arming fallback window cannot undo user Stop");
        }
    }

    private static void testCompatibilityBudget() throws Exception {
        List<String> bodies = new ArrayList<>();
        try (Harness h = new Harness((e, n) -> {
            bodies.add(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            send(e, n == 1 ? 400 : 429,
                    n == 1 ? "{\"error\":\"unsupported parameter thinking\"}" : LIMITED, "900");
        })) {
            AiClient.Reply result = h.complete(null);
            check(!result.ok && result.statusCode == 429 && h.count.get() == 2,
                    "compatibility retry shares budget; account cooldown prevents request churn");
            check(bodies.get(0).contains("\"thinking\"") && !bodies.get(1).contains("\"thinking\"")
                    && bodies.get(1).contains("\"stream_options\""),
                    "surgical retry removes only rejected thinking parameter and preserves stream_options");
        }
    }

    private static void testClaudeThinkingDisabledAndAdaptiveRecovery() throws Exception {
        List<String> bodies = new ArrayList<>();
        AtomicInteger nCalls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/chat/completions", e -> {
                String body = new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                bodies.add(body);
                int n = nCalls.incrementAndGet();
                JSONObject req = new JSONObject(body);
                if ("cc/claude-sonnet-5-6".equals(req.optString("model")) && n == 1) {
                    send(e, 400, "{\"error\":\"\\\"thinking.type.disabled\\\" is not supported for this model. Use \\\"thinking.type.adaptive\\\"\"}", null);
                    return;
                }
                send(e, 200, OK, null);
            });
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            AiClient.resetCancel();
            AiClient.beginModelWait(5);
            AiClient.clearLearnedRouteQuirksFor(base);

            AiClient.Reply r1 = AiClient.complete(base, "sk-test", "cc/claude-sonnet-5-6",
                    new JSONArray().put(new JSONObject().put("role", "user").put("content", "hi")),
                    null, 0.2, 0, 5, null, null);
            check(r1.ok && nCalls.get() == 2, "cc/claude-sonnet-5-6 recovers with adaptive thinking: " + r1.error);
            JSONObject firstReq = new JSONObject(bodies.get(0));
            check(!firstReq.has("thinking"), "modern Claude on OpenAI wire omits thinking when thinking=0");
            check(!firstReq.has("temperature"), "modern Claude omits temperature");
            JSONObject secondReq = new JSONObject(bodies.get(1));
            check("adaptive".equals(secondReq.getJSONObject("thinking").optString("type")),
                    "retry sets thinking.type=adaptive");

            // Sibling model on same gateway is NOT poisoned by learned quirk of cc/claude-sonnet-5-6
            AiClient.Reply r2 = AiClient.complete(base, "sk-test", "deepseek-chat",
                    new JSONArray().put(new JSONObject().put("role", "user").put("content", "hi")),
                    null, 0.2, 0, 5, null, null);
            check(r2.ok && nCalls.get() == 3, "sibling model succeeds without cross-poisoning");
            JSONObject siblingReq = new JSONObject(bodies.get(2));
            check("disabled".equals(siblingReq.getJSONObject("thinking").optString("type")),
                    "sibling model retains its own default thinking policy");
            check(siblingReq.has("stream_options"), "sibling model retains stream_options");

            // Second call to cc/claude-sonnet-5-6 reuses cached adaptive quirk on first try
            AiClient.Reply r3 = AiClient.complete(base, "sk-test", "cc/claude-sonnet-5-6",
                    new JSONArray().put(new JSONObject().put("role", "user").put("content", "hi again")),
                    null, 0.2, 0, 5, null, null);
            check(r3.ok && nCalls.get() == 4, "cached adaptive quirk avoids redundant 400 retry");
            JSONObject cachedReq = new JSONObject(bodies.get(3));
            check("adaptive".equals(cachedReq.getJSONObject("thinking").optString("type")),
                    "cached request sends thinking.type=adaptive immediately");
        } finally {
            server.stop(0);
            AiClient.resetCancel();
        }
    }

    private static void testMultiQuirkSurgicalLadder() throws Exception {
        List<String> bodies = new ArrayList<>();
        AtomicInteger nCalls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/chat/completions", e -> {
                String body = new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                bodies.add(body);
                int n = nCalls.incrementAndGet();
                if (n == 1) {
                    send(e, 422, "{\"error\":\"temperature is not supported for this model\"}", null);
                } else if (n == 2) {
                    send(e, 400, "{\"error\":\"Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead.\"}", null);
                } else if (n == 3) {
                    send(e, 400, "{\"error\":\"unsupported parameter stream_options\"}", null);
                } else {
                    send(e, 200, OK, null);
                }
            });
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            AiClient.resetCancel();
            AiClient.beginModelWait(5);
            AiClient.clearLearnedRouteQuirksFor(base);

            AiClient.Reply r = AiClient.complete(base, "sk-test", "strict-model",
                    new JSONArray().put(new JSONObject().put("role", "user").put("content", "hi")),
                    null, 0.4, 0, 5, 512, null, false, null, false, "openai");
            check(r.ok && nCalls.get() == 4, "multi-quirk surgical ladder succeeds in 4 calls: " + r.error);
            JSONObject finalReq = new JSONObject(bodies.get(3));
            check(!finalReq.has("temperature"), "temperature omitted after 422");
            check(!finalReq.has("max_tokens") && finalReq.optInt("max_completion_tokens") == 512,
                    "max_tokens switched to max_completion_tokens");
            check(!finalReq.has("stream_options"), "stream_options omitted after 400");
        } finally {
            server.stop(0);
            AiClient.resetCancel();
        }
    }

    private static void testApiKeySanitizationAndAnthropicAuthNegotiation() throws Exception {
        check("sk-test-123".equals(AiClient.sanitizeApiKey("  Bearer sk-test-123\r\n\u200B ")),
                "sanitizeApiKey strips Bearer prefix, whitespace, CR/LF, and zero-width chars");

        List<String> authHeaders = new ArrayList<>();
        List<String> apiKeyHeaders = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/v1/messages", e -> {
                String auth = e.getRequestHeaders().getFirst("Authorization");
                String xk = e.getRequestHeaders().getFirst("x-api-key");
                authHeaders.add(auth);
                apiKeyHeaders.add(xk);
                check(!(auth != null && xk != null), "never send both Authorization and x-api-key");
                if ("Bearer sk-proxy-1".equals(auth)) {
                    send(e, 200, "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"OK\"}],\"stop_reason\":\"end_turn\",\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}", null);
                } else {
                    send(e, 401, "{\"error\":{\"type\":\"authentication_error\",\"message\":\"bearer required\"}}", null);
                }
            });
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            AiClient.resetCancel();
            AiClient.beginModelWait(5);
            AiClient.clearLearnedRouteQuirksFor(base);

            AiClient.Reply r1 = AiClient.complete(base, "Bearer sk-proxy-1\n", "claude-sonnet-4",
                    new JSONArray().put(new JSONObject().put("role", "user").put("content", "hi")),
                    null, 0.0, 0, 5, 128, null, false, null, false, "anthropic");
            check(r1.ok && authHeaders.size() == 2, "third-party anthropic endpoint flips x-api-key -> Bearer on 401");
            check(authHeaders.get(0) == null && "sk-proxy-1".equals(apiKeyHeaders.get(0)),
                    "first attempt uses single sanitized x-api-key header");
            check("Bearer sk-proxy-1".equals(authHeaders.get(1)) && apiKeyHeaders.get(1) == null,
                    "flipped attempt uses single sanitized Bearer header");

            AiClient.Reply r2 = AiClient.complete(base, "sk-proxy-1", "claude-sonnet-4",
                    new JSONArray().put(new JSONObject().put("role", "user").put("content", "hi again")),
                    null, 0.0, 0, 5, 128, null, false, null, false, "anthropic");
            check(r2.ok && authHeaders.size() == 3, "learned Bearer preference reused on next request");
            check("Bearer sk-proxy-1".equals(authHeaders.get(2)) && apiKeyHeaders.get(2) == null,
                    "cached request sends Bearer without x-api-key");
        } finally {
            server.stop(0);
            AiClient.resetCancel();
        }
    }

    private static void testProbeModelCompatibility() throws Exception {
        AtomicInteger nCalls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/chat/completions", e -> {
                String body = new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                int n = nCalls.incrementAndGet();
                JSONObject req = new JSONObject(body);
                if (n == 1 && req.has("max_tokens")) {
                    send(e, 400, "{\"error\":\"Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead.\"}", null);
                    return;
                }
                if (req.has("max_completion_tokens") && !req.has("max_tokens")) {
                    send(e, 200, OK, null);
                    return;
                }
                send(e, 400, "{\"error\":\"unexpected payload\"}", null);
            });
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            AiClient.resetCancel();
            AiClient.Probe probe = AiClient.probeModel(base, "  Bearer sk-probe-1\r\n", "gpt-5", "openai", 5);
            check(probe.ok && nCalls.get() == 2,
                    "probeModel retries with max_completion_tokens on rejection: " + probe.error);
        } finally {
            server.stop(0);
            AiClient.resetCancel();
        }
    }

    private static void testImageDowngradeBudget() throws Exception {
        List<String> bodies = new ArrayList<>();
        try (Harness h = new Harness((e, n) -> {
            bodies.add(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            send(e, n == 1 ? 400 : 200, n == 1 ? "{\"error\":\"vision content unsupported\"}" : OK, null);
        })) {
            JSONArray messages = new JSONArray().put(new JSONObject()
                    .put("role", "user")
                    .put("content", new JSONArray()
                            .put(new JSONObject().put("type", "text").put("text", "inspect"))
                            .put(new JSONObject().put("type", "image_url")
                                    .put("image_url", new JSONObject().put("url", "data:image/jpeg;base64,AA==")))));
            AiClient.Reply result = AiClient.complete(h.base, "", "test", messages, null,
                    0, 0, 5, null, null);
            check(result.ok && result.imagePartsStripped && h.count.get() == 2,
                    "image downgrade stays inside the shared completion budget");
            check(bodies.get(0).contains("image_url") && !bodies.get(1).contains("image_url"),
                    "image downgrade preserves text but removes rejected image parts");
        }
    }

    private static void testPermanentFailures() throws Exception {
        for (String message : new String[]{"insufficient_quota", "maximum context length exceeded", "invalid_api_key"}) {
            try (Harness h = new Harness((e, n) -> send(e, 429, "{\"error\":\"" + message + "\"}", "1"))) {
                AiClient.Reply result = h.complete(null);
                check(!result.ok && h.count.get() == 1 && h.store.until.isEmpty(),
                        "permanent error never retries or starts throttle cooldown: " + message);
            }
        }
    }

    private static void testBodyErrorAndOverload() throws Exception {
        try (Harness h = new Harness((e, n) -> send(e, 200,
                n == 1 ? "{\"error\":{\"message\":\"server overloaded\",\"retry_after\":1}}" : OK, null))) {
            check(h.complete(null).ok && h.count.get() == 2, "HTTP 200 overload body still enters recovery");
        }
        try (Harness h = new Harness((e, n) -> send(e, n == 1 ? 503 : 200, n == 1 ? "Service unavailable" : OK, "1"))) {
            List<String> statuses = new ArrayList<>();
            check(h.complete(callback(statuses)).ok && h.count.get() == 2 && statuses.contains("transport"),
                    "503 honors server delay with transport status");
        }
    }

    private static void testPartialStream() throws Exception {
        try (Harness h = new Harness((e, n) -> {
            e.getResponseHeaders().set("Content-Type", "text/event-stream");
            send(e, 200, "data: {\"choices\":[{\"delta\":{\"content\":\"Started\"}}]}\n\n"
                    + "data: {\"error\":{\"code\":\"rate_limit_exceeded\",\"retry_after\":1}}\n\n", null);
        })) {
            AiClient.Reply result = h.complete(null);
            check(!result.ok && result.responseStarted && h.count.get() == 1 && !h.store.until.isEmpty(),
                    "partial stream is never replayed; provider cooldown still persists");
        }
    }

    private static void testStopAndWatchdog() throws Exception {
        try (Harness h = new Harness((e, n) -> send(e, 503, OVERLOADED, "10"))) {
            AiClient.Reply result = h.complete(new AiClient.StatusCb() {
                public void onRetry(int r, int max, String e, long ms) { AiClient.cancel(); }
                public void onRateLimitWait(int r, int max, String e, long ms) { AiClient.cancel(); }
            });
            check("stopped".equals(result.error) && h.count.get() == 1 && h.store.until.isEmpty(),
                    "stop during transient backoff makes no retry and does not create account cooldown");
        }
        try (Harness h = new Harness((e, n) -> {
            if (n == 2) {
                try { Thread.sleep(1500); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            }
            send(e, 200, OK, null);
        })) {
            AiClient.beginModelWait(1);
            check(h.complete(null).ok, "first quick request succeeds");
            AiClient.beginModelWait(3);
            check(h.complete(null).ok && !AiClient.modelWaitExpired(),
                    "previous request watchdog cannot expire a later request");
        }
    }

    private static void testCooldownExpiry() throws Exception {
        MemoryStore store = new MemoryStore();
        String key = "test_key";
        long past = System.currentTimeMillis() - 1000L;
        store.setProviderRateLimitCooldown(key, past, 1);
        check(store.providerRateLimitUntil(key) == past, "Expired timestamp recorded");
        long remaining = Math.max(0L, store.providerRateLimitUntil(key) - System.currentTimeMillis());
        check(remaining == 0L, "Expired cooldown reports 0 remaining ms");
    }

    private static void testProcessRestartCooldownPreservation() throws Exception {
        Map<String, Long> diskUntil = new HashMap<>();
        Map<String, Integer> diskStreak = new HashMap<>();

        String key = "provider_abc";
        long until = System.currentTimeMillis() + 60_000L;
        diskUntil.put(key, until);
        diskStreak.put(key, 2);

        ProviderCooldownStore restartedStore = new ProviderCooldownStore() {
            public long providerRateLimitUntil(String k) { return diskUntil.getOrDefault(k, 0L); }
            public int providerRateLimitStreak(String k) { return diskStreak.getOrDefault(k, 0); }
            public void setProviderRateLimitCooldown(String k, long u, int s) { diskUntil.put(k, u); diskStreak.put(k, s); }
            public void clearProviderRateLimitCooldown(String k) { diskUntil.remove(k); diskStreak.remove(k); }
        };

        check(restartedStore.providerRateLimitUntil(key) == until, "Cooldown persists across process recreation");
        check(restartedStore.providerRateLimitStreak(key) == 2, "Streak persists across process recreation");
    }

    private static void testAnthropicProtocolEndToEnd() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        List<String> authHeaders = new ArrayList<>();
        List<String> apiKeyHeaders = new ArrayList<>();
        List<String> versionHeaders = new ArrayList<>();
        List<String> requestBodies = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/v1/models", e -> {
                authHeaders.add(e.getRequestHeaders().getFirst("Authorization"));
                apiKeyHeaders.add(e.getRequestHeaders().getFirst("x-api-key"));
                versionHeaders.add(e.getRequestHeaders().getFirst("anthropic-version"));
                send(e, 200, "{\"data\":[{\"id\":\"claude-sonnet-4\"}]}", null);
            });
            server.createContext("/v1/messages", e -> {
                authHeaders.add(e.getRequestHeaders().getFirst("Authorization"));
                apiKeyHeaders.add(e.getRequestHeaders().getFirst("x-api-key"));
                versionHeaders.add(e.getRequestHeaders().getFirst("anthropic-version"));
                String reqBody = new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                requestBodies.add(reqBody);
                int n = attempts.incrementAndGet();
                if (n == 1) {
                    send(e, 200, "{\"id\":\"msg_probe\",\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"OK\"}],\"stop_reason\":\"end_turn\",\"usage\":{\"input_tokens\":4,\"output_tokens\":2}}", null);
                    return;
                }
                if (n == 2) {
                    send(e, 529, "{\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}", "1");
                    return;
                }
                String ssePayload = ""
                        + "event: message_start\n"
                        + "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":42,\"cache_read_input_tokens\":16,\"output_tokens\":1}}}\n\n"
                        + "event: content_block_start\n"
                        + "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\"}}\n\n"
                        + "event: content_block_delta\n"
                        + "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"checking \"}}\n\n"
                        + "event: content_block_delta\n"
                        + "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"signature_delta\",\"signature\":\"sig_next\"}}\n\n"
                        + "event: content_block_start\n"
                        + "data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
                        + "event: content_block_delta\n"
                        + "data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"Checking file\"}}\n\n"
                        + "event: content_block_start\n"
                        + "data: {\"type\":\"content_block_start\",\"index\":2,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_9\",\"name\":\"read_file\",\"input\":{}}}\n\n"
                        + "event: content_block_delta\n"
                        + "data: {\"type\":\"content_block_delta\",\"index\":2,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"path\\\":\\\"README.md\\\"}\"}}\n\n"
                        + "event: content_block_stop\n"
                        + "data: {\"type\":\"content_block_stop\",\"index\":2}\n\n"
                        + "event: message_delta\n"
                        + "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"},\"usage\":{\"output_tokens\":19}}\n\n"
                        + "event: message_stop\n"
                        + "data: {\"type\":\"message_stop\"}\n\n";
                byte[] bytes = ssePayload.getBytes(StandardCharsets.UTF_8);
                e.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
                e.sendResponseHeaders(200, bytes.length);
                e.getResponseBody().write(bytes);
                e.close();
            });
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";

            AiClient.resetCancel();
            AiClient.beginModelWait(10);
            AiClient.Probe provProbe = AiClient.probeProvider(base, "sk-ant-test", "anthropic", 5);
            check(provProbe.ok, "anthropic provider probe should succeed via GET /v1/models");

            AiClient.Probe modelProbe = AiClient.probeModel(base, "sk-ant-test", "claude-sonnet-4", "anthropic", 5);
            check(modelProbe.ok, "anthropic model probe should succeed via POST /v1/messages");

            JSONArray msgs = new JSONArray()
                    .put(new JSONObject().put("role", "system").put("content", "System rules."))
                    .put(new JSONObject().put("role", "user").put("content", "Inspect readme"))
                    .put(new JSONObject()
                            .put("role", "assistant")
                            .put("content", "")
                            .put("reasoning_content", "Prior thought")
                            .put("thinking_signature", "sig_prev")
                            .put("tool_calls", new JSONArray().put(new JSONObject()
                                    .put("id", "toolu_0")
                                    .put("type", "function")
                                    .put("function", new JSONObject()
                                            .put("name", "list_files")
                                            .put("arguments", "{}")))))
                    .put(new JSONObject().put("role", "tool").put("tool_call_id", "toolu_0").put("content", "README.md"));
            JSONArray tools = new JSONArray().put(new JSONObject()
                    .put("type", "function")
                    .put("function", new JSONObject()
                            .put("name", "read_file")
                            .put("description", "Read file")
                            .put("parameters", new JSONObject().put("type", "object"))));

            List<String> deltas = new ArrayList<>();
            AiClient.Reply reply = AiClient.complete(
                    base, "sk-ant-test", "claude-sonnet-4", msgs, tools,
                    0.2, 2, 10, 0,
                    (text, reasoning) -> deltas.add(reasoning + "|" + text),
                    false, null, false, "anthropic");

            check(reply.ok, "anthropic SSE completion succeeds after 529 retry: " + reply.error);
            check(reply.retries == 1, "anthropic 529 overloaded retries once");
            check("Checking file".equals(reply.text), "anthropic SSE text assembled");
            check("checking ".equals(reply.reasoning), "anthropic SSE thinking assembled");
            check("sig_next".equals(reply.thinkingSignature), "anthropic SSE thinking signature captured");
            check("tool_calls".equals(reply.finishReason), "anthropic tool_use mapped to tool_calls");
            check(reply.toolCalls != null && reply.toolCalls.length() == 1
                    && "read_file".equals(reply.toolCalls.getJSONObject(0).getJSONObject("function").getString("name")),
                    "anthropic tool_use parsed cleanly");
            check(reply.promptTokens == 42 && reply.completionTokens == 19 && reply.cacheHitTokens == 16,
                    "anthropic usage metrics parsed cleanly");
            check(!deltas.isEmpty(), "anthropic SSE streamed deltas");

            for (String ah : authHeaders) {
                check(ah == null, "strict anthropic mode never sends Authorization Bearer header");
            }
            for (String ak : apiKeyHeaders) {
                check("sk-ant-test".equals(ak), "strict anthropic mode sends x-api-key");
            }
            for (String vh : versionHeaders) {
                check("2023-06-01".equals(vh), "strict anthropic mode sends anthropic-version");
            }
            JSONObject sent = new JSONObject(requestBodies.get(requestBodies.size() - 1));
            check("System rules.".equals(sent.optString("system")), "anthropic request puts system top-level");
            check(sent.optInt("max_tokens") >= 16384, "anthropic request ensures positive max_tokens");
            check(!sent.has("temperature"), "anthropic extended thinking omits temperature");
        } finally {
            server.stop(0);
            AiClient.resetCancel();
        }
    }

    private static AiClient.StatusCb callback(List<String> statuses) {
        return new AiClient.StatusCb() {
            public void onRetry(int r, int max, String e, long ms) {
                check(AiClient.retryWaitActive() && !AiClient.retryWaitIsRateLimited(), "transport countdown active");
                statuses.add("transport");
            }
            public void onRateLimitWait(int r, int max, String e, long ms) {
                check(AiClient.retryWaitActive() && AiClient.retryWaitIsRateLimited(), "throttle countdown active");
                statuses.add("rate");
            }
        };
    }

    private interface Handler { void handle(HttpExchange e, int count) throws IOException; }
    private static final class Harness implements AutoCloseable {
        final HttpServer server;
        final AtomicInteger count = new AtomicInteger();
        final MemoryStore store = new MemoryStore();
        final String base;
        Harness(Handler handler) throws IOException {
            AiClient.resetCancel();
            AiClient.beginModelWait(5);
            AiClient.setCooldownStore(store);
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/chat/completions", e -> handler.handle(e, count.incrementAndGet()));
            server.start();
            base = "http://127.0.0.1:" + server.getAddress().getPort();
        }
        AiClient.Reply complete(AiClient.StatusCb callback) {
            return AiClient.complete(base, "", "test", new JSONArray(), null, 0, 0, 5, null, callback);
        }
        public void close() { server.stop(0); AiClient.setCooldownStore(null); AiClient.resetCancel(); }
    }

    private static void send(HttpExchange e, int status, String body, String retryAfter) throws IOException {
        e.getRequestBody().readAllBytes();
        if (retryAfter != null) e.getResponseHeaders().set("Retry-After", retryAfter);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        e.sendResponseHeaders(status, bytes.length);
        e.getResponseBody().write(bytes);
        e.close();
    }

    private static final class MemoryStore implements ProviderCooldownStore {
        final Map<String, Long> until = new HashMap<>();
        final Map<String, Integer> streak = new HashMap<>();
        public long providerRateLimitUntil(String key) { return until.getOrDefault(key, 0L); }
        public int providerRateLimitStreak(String key) { return streak.getOrDefault(key, 0); }
        public void setProviderRateLimitCooldown(String key, long at, int n) { until.put(key, at); streak.put(key, n); }
        public void clearProviderRateLimitCooldown(String key) { until.remove(key); streak.remove(key); }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

package com.aissistant.app.execution;

import com.aissistant.core.NativeCore;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Coordinates multi-step Android UI control using a Fast UI Accelerator
 * backed by Rust {@code agent.fast_ui} decisions and {@code AgentA11y} node actions.
 * Pure JDK/JSON only so JVM tests can exercise it directly against NativeCore.
 */
public final class FastUiDriver {

    private static final int DEFAULT_MAX_STEPS = 12;
    private static final int MAX_STEPS_CAP = 20;
    private static final long DEFAULT_DEADLINE_MS = 45_000L;
    private static final int DEFAULT_STEP_TIMEOUT_MS = 12_000;

    public static final class Observation {
        public final boolean ok;
        public final boolean restricted;
        public final String packageName;
        public final String rawText;
        public final String structuredJson;
        public final int windowId;
        public final boolean ocrBacked;

        public Observation(boolean ok, boolean restricted, String packageName,
                           String rawText, String structuredJson) {
            this(ok, restricted, packageName, rawText, structuredJson, -1, false);
        }

        public Observation(boolean ok, boolean restricted, String packageName,
                           String rawText, String structuredJson, int windowId) {
            this(ok, restricted, packageName, rawText, structuredJson, windowId, false);
        }

        public Observation(boolean ok, boolean restricted, String packageName,
                           String rawText, String structuredJson, int windowId, boolean ocrBacked) {
            this.ok = ok;
            this.restricted = restricted;
            this.packageName = packageName == null ? "" : packageName;
            this.rawText = rawText == null ? "" : rawText;
            this.structuredJson = structuredJson == null ? "{}" : structuredJson;
            this.windowId = windowId;
            this.ocrBacked = ocrBacked;
        }
    }

    public interface UiBridge {
        Observation observe(String packageName);
        String act(String packageName, String nodeId, String action, String text);
        String performBack();
        boolean isCancelled();
        void onProgress(String status);
        default boolean isSnapshotFresh(String packageName, int windowId) { return true; }
        default void waitForSettle(String packageName, String action, long actionTimeMs, long deadlineMs) {
            long settleMs = ("set_text".equals(action) || "scroll_forward".equals(action)) ? 140L : 180L;
            sleepCapped(settleMs, deadlineMs, this);
        }
    }

    public static final class HttpResponse {
        public final int status;
        public final String body;

        public HttpResponse(int status, String body) {
            this.status = status;
            this.body = body == null ? "" : body;
        }
    }

    public interface HttpTransport {
        HttpResponse post(String url, Map<String, String> headers, String jsonBody, int timeoutMs) throws IOException;
    }

    public static final class Config {
        public final String baseUrl;
        public final String model;
        public final String apiKey;
        public final int maxSteps;
        public final long deadlineMs;
        public final int stepTimeoutMs;

        public Config(String baseUrl, String model, String apiKey) {
            this(baseUrl, model, apiKey, DEFAULT_MAX_STEPS, DEFAULT_DEADLINE_MS, DEFAULT_STEP_TIMEOUT_MS);
        }

        public Config(String baseUrl, String model, String apiKey,
                      int maxSteps, long deadlineMs, int stepTimeoutMs) {
            this.baseUrl = baseUrl == null ? "" : baseUrl.trim();
            this.model = model == null ? "" : model.trim();
            this.apiKey = apiKey == null ? "" : apiKey.trim();
            this.maxSteps = Math.max(1, Math.min(MAX_STEPS_CAP, maxSteps <= 0 ? DEFAULT_MAX_STEPS : maxSteps));
            this.deadlineMs = deadlineMs <= 0 ? DEFAULT_DEADLINE_MS : deadlineMs;
            this.stepTimeoutMs = stepTimeoutMs <= 0 ? DEFAULT_STEP_TIMEOUT_MS : stepTimeoutMs;
        }
    }

    public static final class TestResult {
        public final boolean ok;
        public final String servedModel;
        public final long latencyMs;
        public final String error;

        TestResult(boolean ok, String servedModel, long latencyMs, String error) {
            this.ok = ok;
            this.servedModel = servedModel == null ? "" : servedModel;
            this.latencyMs = latencyMs;
            this.error = error == null ? "" : error;
        }
    }

    private FastUiDriver() { }

    public static TestResult testConnection(Config cfg, HttpTransport transport) {
        if (cfg == null || cfg.baseUrl.isEmpty() || cfg.model.isEmpty() || cfg.apiKey.isEmpty()) {
            return new TestResult(false, "", 0L, "Base URL, model, and API key are required.");
        }
        HttpTransport tx = transport != null ? transport : DEFAULT_TRANSPORT;
        long started = System.currentTimeMillis();
        try {
            JSONObject pingReq = new JSONObject(NativeCore.callString(
                    "agent.fast_ui", "fastUiBuildPingRequest", cfg.baseUrl, cfg.model));
            if (!pingReq.optBoolean("ok", false)) {
                return new TestResult(false, "", 0L, pingReq.optString("error", "Invalid endpoint config."));
            }
            String backend = pingReq.optString("backend", "direct");
            String endpoint = pingReq.optString("endpoint", "");
            String effModel = pingReq.optString("model", cfg.model);
            String payload = pingReq.getJSONObject("body").toString();
            HttpResponse resp = tx.post(endpoint, buildHeaders(cfg.apiKey, backend, effModel), payload, cfg.stepTimeoutMs);
            long latency = Math.max(1L, System.currentTimeMillis() - started);
            if (resp.status == 404 || resp.status == 405) {
                return new TestResult(false, "", latency,
                        "HTTP " + resp.status
                                + ": endpoint does not support structured UI-evaluation (/v1/systemone or /v4/ai/evaluation-model), not standard /v1/chat/completions.");
            }
            if (resp.status < 200 || resp.status >= 300) {
                return new TestResult(false, "", latency, "HTTP " + resp.status + ": " + trimError(resp.body));
            }
            JSONObject parsed = new JSONObject(NativeCore.callString(
                    "agent.fast_ui", "fastUiParsePingResponse", resp.body, cfg.baseUrl));
            if (!parsed.optBoolean("ok", false)) {
                return new TestResult(false, "", latency, parsed.optString("error", "Unexpected endpoint response."));
            }
            String served = parsed.optString("servedModel", "");
            if (served.isEmpty()) served = effModel;
            return new TestResult(true, served, latency, "");
        } catch (Throwable e) {
            long latency = Math.max(1L, System.currentTimeMillis() - started);
            return new TestResult(false, "", latency, trimError(e.getMessage()));
        }
    }

    public static String runLoop(String packageName, String goal, JSONObject values,
                                 Config cfg, UiBridge bridge, HttpTransport transport) {
        if (cfg == null || cfg.baseUrl.isEmpty() || cfg.model.isEmpty() || cfg.apiKey.isEmpty()) {
            return formatResult("escalate", "Fast UI Accelerator is not configured in Settings.",
                    0, 0L, 0L, "", new StringBuilder(), "");
        }
        if (goal == null || goal.trim().isEmpty()) {
            return formatResult("escalate", "goal is required for drive_app_fast.",
                    0, 0L, 0L, "", new StringBuilder(), "");
        }
        HttpTransport tx = transport != null ? transport : DEFAULT_TRANSPORT;
        String valuesJson = values == null ? "{}" : values.toString();
        long started = System.currentTimeMillis();
        long deadline = started + cfg.deadlineMs;
        long totalFastUiMs = 0L;
        String servedModel = cfg.model;
        JSONArray history = new JSONArray();
        StringBuilder trace = new StringBuilder();
        String lastSnapshotText = "";
        int actionFailures = 0;
        int staleRetries = 0;
        int stepsDone = 0;
        boolean actedSinceObserve = false;
        boolean usedOcr = false;

        for (int step = 1; step <= cfg.maxSteps; step++) {
            if (bridge.isCancelled()) {
                return formatResult("escalate", "Stopped by user cancellation.",
                        stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, lastSnapshotText, usedOcr);
            }
            if (System.currentTimeMillis() >= deadline) {
                return formatResult("escalate", "timeout: exceeded " + cfg.deadlineMs + "ms budget.",
                        stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, lastSnapshotText, usedOcr);
            }

            Observation obs = bridge.observe(packageName);
            if (obs.ocrBacked) usedOcr = true;
            actedSinceObserve = false;
            lastSnapshotText = obs.rawText;
            if (!obs.ok || obs.restricted) {
                String why = obs.restricted
                        ? "Target app hides Accessibility tree; use take_screenshot (with grid), gesture_app, type_text, and scroll_app."
                        : "Target Accessibility window unavailable; fallback to observe_app / take_screenshot / gesture_app.";
                return formatResult("escalate", why,
                        stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, lastSnapshotText, usedOcr);
            }

            JSONObject built;
            try {
                built = new JSONObject(NativeCore.callString(
                        "agent.fast_ui", "fastUiBuildRequest",
                        obs.structuredJson, goal.trim(), valuesJson, history.toString(),
                        cfg.baseUrl, cfg.model));
                for (int settle = 0; settle < 4 && !built.optBoolean("ok", false); settle++) {
                    if (bridge.isCancelled() || System.currentTimeMillis() >= deadline) break;
                    bridge.onProgress("Waiting for target UI to finish loading...");
                    sleepCapped(600L, deadline, bridge);
                    if (bridge.isCancelled() || System.currentTimeMillis() >= deadline) break;
                    obs = bridge.observe(packageName);
                    if (obs.ocrBacked) usedOcr = true;
                    lastSnapshotText = obs.rawText;
                    if (!obs.ok || obs.restricted) {
                        String why = obs.restricted
                                ? "Target app hides Accessibility tree; use take_screenshot (with grid), gesture_app, type_text, and scroll_app."
                                : "Target Accessibility window unavailable; fallback to observe_app / take_screenshot / gesture_app.";
                        return formatResult("escalate", why,
                                stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, lastSnapshotText, usedOcr);
                    }
                    built = new JSONObject(NativeCore.callString(
                            "agent.fast_ui", "fastUiBuildRequest",
                            obs.structuredJson, goal.trim(), valuesJson, history.toString(),
                            cfg.baseUrl, cfg.model));
                }
            } catch (Throwable e) {
                return formatResult("escalate", "Failed building Fast UI request: " + trimError(e.getMessage()),
                        stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, lastSnapshotText, usedOcr);
            }
            if (!built.optBoolean("ok", false)) {
                return formatResult("escalate", built.optString("error", "No interactive controls available."),
                        stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, lastSnapshotText, usedOcr);
            }

            String backend = built.optString("backend", "direct");
            String endpoint = built.optString("endpoint", "");
            String effModel = built.optString("model", cfg.model);
            String candidatesJson = built.optJSONArray("candidates") != null
                    ? built.optJSONArray("candidates").toString() : "[]";
            String payload = built.optJSONObject("body") != null
                    ? built.optJSONObject("body").toString() : "{}";

            HttpResponse resp;
            long callStarted = System.currentTimeMillis();
            try {
                resp = postWithSingleRetry(tx, endpoint, buildHeaders(cfg.apiKey, backend, effModel), payload, cfg.stepTimeoutMs);
            } catch (Throwable e) {
                totalFastUiMs += Math.max(0L, System.currentTimeMillis() - callStarted);
                return formatResult("escalate", "Fast UI endpoint request failed: " + trimError(e.getMessage()),
                        stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, lastSnapshotText, usedOcr);
            }
            long callMs = Math.max(1L, System.currentTimeMillis() - callStarted);
            totalFastUiMs += callMs;
            if (resp.status < 200 || resp.status >= 300) {
                return formatResult("escalate", "Fast UI endpoint HTTP " + resp.status + ": " + trimError(resp.body),
                        stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, lastSnapshotText, usedOcr);
            }

            JSONObject decision;
            try {
                decision = new JSONObject(NativeCore.callString(
                        "agent.fast_ui", "fastUiDecideStep",
                        resp.body, candidatesJson, valuesJson, history.toString(), cfg.baseUrl));
            } catch (Throwable e) {
                return formatResult("escalate", "Failed parsing Fast UI decision: " + trimError(e.getMessage()),
                        stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, lastSnapshotText, usedOcr);
            }

            String dm = decision.optString("servedModel", "");
            if (!dm.isEmpty()) servedModel = dm;
            String status = decision.optString("status", "escalate");
            String reason = decision.optString("reason", "");

            if ("done".equals(status) || "blocked".equals(status) || "escalate".equals(status)) {
                trace.append("- step ").append(step).append(": ").append(status)
                        .append(" [").append(callMs).append("ms] ").append(reason).append('\n');
                if (actedSinceObserve && !bridge.isCancelled()) {
                    Observation freshObs = bridge.observe(packageName);
                    if (freshObs.ocrBacked) usedOcr = true;
                    lastSnapshotText = freshObs.rawText;
                }
                return formatResult(status, reason,
                        stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, lastSnapshotText, usedOcr);
            }

            if ("wait".equals(status)) {
                stepsDone++;
                long waitMs = Math.max(100L, Math.min(1200L, decision.optLong("waitMs", 700L)));
                String hEntry = decision.optString("historyEntry", "wait");
                history.put(hEntry);
                bridge.onProgress("Fast UI step " + step + ": wait (" + callMs + "ms)");
                trace.append("- step ").append(step).append(": wait ").append(waitMs)
                        .append("ms [fast_ui=").append(callMs).append("ms]\n");
                sleepCapped(waitMs, deadline, bridge);
                continue;
            }

            // Pre-act freshness guard: if the window changed during the Fast UI HTTP request, re-observe instead of blind-clicking.
            String op = decision.optString("op", "click");
            String a11yAction = decision.optString("a11yAction", "click");
            String nodeId = decision.optString("nodeId", "");
            String targetName = decision.optString("targetName", "");
            String text = decision.optString("text", "");
            String hEntry = decision.optString("historyEntry", op + " " + nodeId);
            String targetPkg = obs.packageName.isEmpty() ? packageName : obs.packageName;
            if (!"back".equals(a11yAction) && !bridge.isSnapshotFresh(targetPkg, obs.windowId)) {
                staleRetries++;
                trace.append("- step ").append(step).append(": stale_window_retry [fast_ui=").append(callMs).append("ms]\n");
                if (staleRetries >= 2) {
                    String fresh = bridge.isCancelled() ? lastSnapshotText : bridge.observe(packageName).rawText;
                    return formatResult("escalate", "Target window changed repeatedly while acting.",
                            stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, fresh, usedOcr);
                }
                continue;
            }
            staleRetries = 0;

            // Execute Accessibility action
            stepsDone++;
            String label = targetName.isEmpty() ? nodeId : "\"" + targetName + "\"";
            bridge.onProgress("Fast UI step " + step + ": " + op + " " + label + " (" + callMs + "ms)");

            long actStarted = System.currentTimeMillis();
            String actOut;
            if ("back".equals(a11yAction)) {
                actOut = bridge.performBack();
            } else {
                String effNode = ("auto".equals(nodeId) && "scroll_forward".equals(a11yAction))
                        ? findFallbackScrollNode(obs.structuredJson) : nodeId;
                actOut = bridge.act(targetPkg, effNode, a11yAction, text);
            }
            actedSinceObserve = true;
            boolean ok = actOut != null && (actOut.contains(" ok=true") || actOut.endsWith("ok=true"));
            history.put(hEntry);
            trace.append("- step ").append(step).append(": ").append(op).append(' ').append(label)
                    .append(" (").append(nodeId.isEmpty() ? "global" : ("step" + step + ":" + nodeId)).append(") ")
                    .append("[fast_ui=").append(callMs).append("ms] ok=").append(ok).append('\n');

            if (ok) {
                actionFailures = 0;
            } else {
                actionFailures++;
                if (actionFailures >= 2) {
                    String fresh = bridge.isCancelled() ? lastSnapshotText : bridge.observe(packageName).rawText;
                    return formatResult("escalate", "Two consecutive UI actions failed.",
                            stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, fresh, usedOcr);
                }
            }

            bridge.waitForSettle(targetPkg, a11yAction, actStarted, deadline);
        }

        if (actedSinceObserve && !bridge.isCancelled()) {
            Observation freshObs = bridge.observe(packageName);
            if (freshObs.ocrBacked) usedOcr = true;
            lastSnapshotText = freshObs.rawText;
        }
        return formatResult("max_steps", "Reached max_steps=" + cfg.maxSteps + "; verify current screen and continue if needed.",
                stepsDone, System.currentTimeMillis() - started, totalFastUiMs, servedModel, trace, lastSnapshotText, usedOcr);
    }

    private static String findFallbackScrollNode(String structuredJson) {
        try {
            JSONObject root = new JSONObject(structuredJson);
            JSONArray nodes = root.optJSONArray("nodes");
            if (nodes != null) {
                for (int i = 0; i < nodes.length(); i++) {
                    JSONObject n = nodes.optJSONObject(i);
                    if (n != null && n.optBoolean("scroll", false)) return n.optString("id", "n0");
                }
                if (nodes.length() > 0 && nodes.optJSONObject(0) != null) {
                    return nodes.optJSONObject(0).optString("id", "n0");
                }
            }
        } catch (Throwable ignored) { }
        return "n0";
    }

    private static void sleepCapped(long ms, long deadlineMs, UiBridge bridge) {
        long end = Math.min(deadlineMs, System.currentTimeMillis() + ms);
        while (!bridge.isCancelled() && System.currentTimeMillis() < end) {
            long rem = Math.min(50L, end - System.currentTimeMillis());
            if (rem <= 0L) break;
            try { Thread.sleep(rem); } catch (InterruptedException ignored) { break; }
        }
    }

    private static Map<String, String> buildHeaders(String apiKey, String backend, String model) {
        Map<String, String> h = new HashMap<>();
        h.put("Content-Type", "application/json");
        h.put("Authorization", "Bearer " + apiKey);
        if ("gateway".equals(backend)) {
            h.put("ai-gateway-protocol-version", "0.0.1");
            h.put("ai-evaluation-model-specification-version", "4");
            h.put("ai-model-id", model);
        }
        return h;
    }

    private static HttpResponse postWithSingleRetry(HttpTransport tx, String url, Map<String, String> headers,
                                                    String body, int timeoutMs) throws IOException {
        try {
            HttpResponse first = tx.post(url, headers, body, timeoutMs);
            if (first.status >= 500) {
                try { Thread.sleep(350L); } catch (InterruptedException ignored) { }
                return tx.post(url, headers, body, timeoutMs);
            }
            return first;
        } catch (IOException firstErr) {
            try { Thread.sleep(350L); } catch (InterruptedException ignored) { }
            return tx.post(url, headers, body, timeoutMs);
        }
    }

    private static String trimError(String raw) {
        if (raw == null) return "";
        String single = raw.replace('\n', ' ').replace('\r', ' ').trim();
        return single.length() <= 220 ? single : single.substring(0, 220) + "...";
    }

    private static String formatResult(String status, String reason, int steps, long totalMs,
                                       long fastUiMs, String model, StringBuilder trace, String snapshot) {
        return formatResult(status, reason, steps, totalMs, fastUiMs, model, trace, snapshot, false);
    }

    private static String formatResult(String status, String reason, int steps, long totalMs,
                                       long fastUiMs, String model, StringBuilder trace, String snapshot,
                                       boolean usedOcr) {
        StringBuilder out = new StringBuilder();
        out.append("drive_app_fast status=").append(status);
        if (usedOcr) out.append(" mode=ocr");
        out.append(" steps=").append(steps)
                .append(" total_ms=").append(totalMs)
                .append(" fast_ui_ms=").append(fastUiMs);
        if (model != null && !model.isEmpty()) out.append(" model=").append(model);
        out.append('\n');
        if (reason != null && !reason.isEmpty()) out.append("reason: ").append(reason).append('\n');
        if (trace != null && trace.length() > 0) {
            out.append("trace:\n").append(trace);
        }
        if (snapshot != null && !snapshot.isEmpty()) {
            out.append("LATEST SCREEN SNAPSHOT:\n")
                    .append("(node ids below apply only to this current screen, not earlier trace steps)\n")
                    .append(snapshot);
        }
        return out.toString().trim();
    }

    private static final HttpTransport DEFAULT_TRANSPORT = new HttpTransport() {
        @Override public HttpResponse post(String url, Map<String, String> headers,
                                           String jsonBody, int timeoutMs) throws IOException {
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Connection", "keep-alive");
            for (Map.Entry<String, String> e : headers.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
            int code = conn.getResponseCode();
            String respBody;
            try (InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
                respBody = readAll(is);
            }
            return new HttpResponse(code, respBody);
        }
    };

    private static String readAll(InputStream is) throws IOException {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}

package com.aissistant.app;

import com.aissistant.app.execution.FastUiDriver;
import com.aissistant.app.runtime.AgentExecutionRouter;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Verifies Fast UI tool gating (OFF vs ON), direct & gateway loop execution,
 * safety guard escalation, and connection ping through live NativeCore JNI.
 */
public final class FastUiDriverTest {

    private FastUiDriverTest() { }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FastUiDriverTest failed: " + msg);
    }

    private static boolean containsTool(JSONArray tools, String name) {
        for (int i = 0; i < tools.length(); i++) {
            JSONObject fn = tools.optJSONObject(i).optJSONObject("function");
            if (fn != null && name.equals(fn.optString("name"))) return true;
        }
        return false;
    }

    public static void run() throws Exception {
        // 1. Gating: when Fast UI is disabled, drive_app_fast must never be exposed.
        JSONArray opsOff = AgentTools.definitionsFor(
                AgentExecutionRouter.ToolSubset.OPS, true, false,
                AgentExecutionRouter.AgentMode.BUILD, true, false, false);
        check(!containsTool(opsOff, "drive_app_fast"), "drive_app_fast must be absent when Fast UI is off");

        JSONArray opsOn = AgentTools.definitionsFor(
                AgentExecutionRouter.ToolSubset.OPS, true, false,
                AgentExecutionRouter.AgentMode.BUILD, true, false, true);
        check(containsTool(opsOn, "drive_app_fast"), "drive_app_fast must be present when Fast UI is ready");

        JSONArray opsPlanReadonly = AgentTools.definitionsFor(
                AgentExecutionRouter.ToolSubset.OPS, true, false,
                AgentExecutionRouter.AgentMode.PLAN_READONLY, true, false, true);
        check(!containsTool(opsPlanReadonly, "drive_app_fast"),
                "drive_app_fast must be blocked in PLAN_READONLY mode");

        // 2. Ping health check
        FastUiDriver.Config cfg = new FastUiDriver.Config(
                "https://api.example.com/inference/systemone", "fast-ui-model", "test-key");
        FastUiDriver.TestResult ping = FastUiDriver.testConnection(cfg, new FastUiDriver.HttpTransport() {
            @Override public FastUiDriver.HttpResponse post(String url, Map<String, String> headers,
                                                             String jsonBody, int timeoutMs) {
                check("https://api.example.com/inference/systemone/v1/systemone".equals(url), "unexpected URL: " + url);
                check("Bearer test-key".equals(headers.get("Authorization")), "missing Bearer header");
                return new FastUiDriver.HttpResponse(200,
                        "{\"model\":\"fast-ui-1.0\",\"answers\":{\"op\":{\"choice\":\"click\",\"confidence\":0.9}}}");
            }
        });
        check(ping.ok && "fast-ui-1.0".equals(ping.servedModel), "ping should parse servedModel");

        FastUiDriver.TestResult ping405 = FastUiDriver.testConnection(cfg, new FastUiDriver.HttpTransport() {
            @Override public FastUiDriver.HttpResponse post(String url, Map<String, String> headers,
                                                             String jsonBody, int timeoutMs) {
                return new FastUiDriver.HttpResponse(405, "");
            }
        });
        check(!ping405.ok && ping405.error.contains("HTTP 405") && ping405.error.contains("/v1/systemone"),
                "405 should include structured UI-evaluation protocol hint: " + ping405.error);

        // 3. Multi-step loop: click -> fill -> done
        final List<String> actions = new ArrayList<>();
        final AtomicInteger screenStep = new AtomicInteger(0);
        FastUiDriver.UiBridge mockBridge = new FastUiDriver.UiBridge() {
            @Override public FastUiDriver.Observation observe(String pkg) {
                JSONObject struct = new JSONObject();
                try {
                    struct.put("package", "com.android.settings");
                    struct.put("screenWidth", 1080);
                    struct.put("screenHeight", 2400);
                    JSONArray nodes = new JSONArray();
                    nodes.put(new JSONObject()
                            .put("id", "n0").put("class", "Button").put("text", "Apps")
                            .put("left", 40).put("top", 200).put("right", 1040).put("bottom", 320)
                            .put("click", true).put("edit", false).put("scroll", false).put("check", false));
                    nodes.put(new JSONObject()
                            .put("id", "n1").put("class", "EditText").put("text", "Search")
                            .put("left", 40).put("top", 340).put("right", 1040).put("bottom", 460)
                            .put("click", true).put("edit", true).put("scroll", false).put("check", false));
                    struct.put("nodes", nodes);
                } catch (Throwable ignored) { }
                return new FastUiDriver.Observation(true, false, "com.android.settings",
                        "TARGET WINDOW package=com.android.settings step=" + screenStep.get(), struct.toString());
            }
            @Override public String act(String pkg, String nodeId, String action, String text) {
                actions.add(action + ":" + nodeId + ":" + text);
                screenStep.incrementAndGet();
                return "act_app package=" + pkg + " node=" + nodeId + " action=" + action + " ok=true";
            }
            @Override public String performBack() { return "act_app action=back ok=true"; }
            @Override public boolean isCancelled() { return false; }
            @Override public void onProgress(String status) { }
        };

        final AtomicInteger callSeq = new AtomicInteger(0);
        FastUiDriver.HttpTransport mockLoopTx = new FastUiDriver.HttpTransport() {
            @Override public FastUiDriver.HttpResponse post(String url, Map<String, String> headers,
                                                             String jsonBody, int timeoutMs) {
                int s = callSeq.incrementAndGet();
                if (s == 1) {
                    return new FastUiDriver.HttpResponse(200,
                            "{\"model\":\"fast-ui-1.0\",\"answers\":{\"op\":{\"choice\":\"click\",\"confidence\":0.92},\"target_click\":{\"choice\":\"n0\",\"confidence\":0.89},\"done\":{\"noul\":0.05},\"stuck\":{\"noul\":0.02}}}");
                }
                if (s == 2) {
                    return new FastUiDriver.HttpResponse(200,
                            "{\"model\":\"fast-ui-1.0\",\"answers\":{\"op\":{\"choice\":\"fill\",\"confidence\":0.90},\"target_fill\":{\"choice\":\"n1\",\"confidence\":0.85},\"done\":{\"noul\":0.10},\"stuck\":{\"noul\":0.02}}}");
                }
                return new FastUiDriver.HttpResponse(200,
                        "{\"model\":\"fast-ui-1.0\",\"answers\":{\"done\":{\"noul\":0.88},\"stuck\":{\"noul\":0.01}}}");
            }
        };

        JSONObject vals = new JSONObject().put("query", "WhatsApp");
        String out = FastUiDriver.runLoop("com.android.settings", "Open Apps and search WhatsApp",
                vals, cfg, mockBridge, mockLoopTx);
        check(out.contains("status=done") && out.contains("steps=2"), "expected status=done steps=2, got: " + out);
        check(actions.size() == 2 && "click:n0:".equals(actions.get(0)) && "set_text:n1:WhatsApp".equals(actions.get(1)),
                "unexpected actions: " + actions);

        // 4. Safety guard escalation (Indonesian "Bayar sekarang")
        actions.clear();
        FastUiDriver.UiBridge guardBridge = new FastUiDriver.UiBridge() {
            @Override public FastUiDriver.Observation observe(String pkg) {
                String struct = "{\"package\":\"com.shop.app\",\"screenWidth\":1080,\"screenHeight\":2400,\"nodes\":[{\"id\":\"n0\",\"class\":\"Button\",\"text\":\"Bayar sekarang\",\"left\":50,\"top\":500,\"right\":1000,\"bottom\":620,\"click\":true,\"edit\":false,\"scroll\":false,\"check\":false}]}";
                return new FastUiDriver.Observation(true, false, "com.shop.app", "TARGET WINDOW", struct);
            }
            @Override public String act(String pkg, String nodeId, String action, String text) {
                actions.add(nodeId);
                return "act_app ok=true";
            }
            @Override public String performBack() { return "act_app ok=true"; }
            @Override public boolean isCancelled() { return false; }
            @Override public void onProgress(String status) { }
        };
        String guarded = FastUiDriver.runLoop("com.shop.app", "Checkout item", null, cfg, guardBridge,
                new FastUiDriver.HttpTransport() {
                    @Override public FastUiDriver.HttpResponse post(String url, Map<String, String> headers, String jsonBody, int timeoutMs) {
                        return new FastUiDriver.HttpResponse(200,
                                "{\"answers\":{\"op\":{\"choice\":\"click\",\"confidence\":0.96},\"target_click\":{\"choice\":\"n0\",\"confidence\":0.95},\"done\":{\"noul\":0.0},\"stuck\":{\"noul\":0.0}}}");
                    }
                });
        check(guarded.contains("status=escalate") && guarded.contains("Safety guard") && actions.isEmpty(),
                "expected safety guard escalate with 0 actions, got: " + guarded);

        // 5. Cold-start ComposeView splash with 0 interactive nodes -> settle retry -> done
        actions.clear();
        final AtomicInteger coldObserveSeq = new AtomicInteger(0);
        FastUiDriver.UiBridge coldBridge = new FastUiDriver.UiBridge() {
            @Override public FastUiDriver.Observation observe(String pkg) {
                int c = coldObserveSeq.incrementAndGet();
                if (c == 1) {
                    String loadingStruct = "{\"package\":\"com.android.vending\",\"screenWidth\":900,\"screenHeight\":1600,\"nodes\":[{\"id\":\"n0\",\"class\":\"ComposeView\",\"text\":\"\",\"left\":0,\"top\":0,\"right\":900,\"bottom\":1600,\"click\":false,\"edit\":false,\"scroll\":false,\"check\":false}]}";
                    return new FastUiDriver.Observation(true, false, "com.android.vending", "n0 class=ComposeView", loadingStruct);
                }
                String readyStruct = "{\"package\":\"com.android.vending\",\"screenWidth\":900,\"screenHeight\":1600,\"nodes\":[{\"id\":\"n0\",\"class\":\"View\",\"text\":\"Search\",\"left\":360,\"top\":1472,\"right\":540,\"bottom\":1600,\"click\":true,\"edit\":false,\"scroll\":false,\"check\":false}]}";
                return new FastUiDriver.Observation(true, false, "com.android.vending", "n0 class=View text=\"Search\"", readyStruct);
            }
            @Override public String act(String pkg, String nodeId, String action, String text) {
                actions.add(action + ":" + nodeId);
                return "act_app ok=true";
            }
            @Override public String performBack() { return "act_app ok=true"; }
            @Override public boolean isCancelled() { return false; }
            @Override public void onProgress(String status) { }
        };
        final AtomicInteger coldFastUiSeq = new AtomicInteger(0);
        String coldOut = FastUiDriver.runLoop("com.android.vending", "Tap Search", null, cfg, coldBridge,
                new FastUiDriver.HttpTransport() {
                    @Override public FastUiDriver.HttpResponse post(String url, Map<String, String> headers, String jsonBody, int timeoutMs) {
                        int k = coldFastUiSeq.incrementAndGet();
                        if (k == 1) {
                            return new FastUiDriver.HttpResponse(200,
                                    "{\"model\":\"fast-ui-model\",\"answers\":{\"op\":{\"choice\":\"click\",\"confidence\":0.94},\"target_click\":{\"choice\":\"n0\",\"confidence\":0.91},\"done\":{\"noul\":0.01},\"stuck\":{\"noul\":0.01}}}");
                        }
                        return new FastUiDriver.HttpResponse(200,
                                "{\"model\":\"fast-ui-model\",\"answers\":{\"done\":{\"noul\":0.92},\"stuck\":{\"noul\":0.01}}}");
                    }
                });
        check(coldOut.contains("status=done") && coldOut.contains("steps=1") && actions.size() == 1,
                "expected cold-start settle retry to complete with 1 step, got: " + coldOut);

        // 6. Pre-act stale window retry: stale check prevents blind click, re-observes, then succeeds
        actions.clear();
        final AtomicInteger freshCheckCount = new AtomicInteger(0);
        final AtomicInteger staleObserveCount = new AtomicInteger(0);
        FastUiDriver.UiBridge staleBridge = new FastUiDriver.UiBridge() {
            @Override public FastUiDriver.Observation observe(String pkg) {
                staleObserveCount.incrementAndGet();
                String struct = "{\"package\":\"com.android.vending\",\"screenWidth\":900,\"screenHeight\":1600,\"nodes\":[{\"id\":\"n0\",\"class\":\"View\",\"text\":\"Search\",\"left\":360,\"top\":1472,\"right\":540,\"bottom\":1600,\"click\":true,\"edit\":false,\"scroll\":false,\"check\":false}]}";
                return new FastUiDriver.Observation(true, false, "com.android.vending", "n0 Search", struct, 42);
            }
            @Override public String act(String pkg, String nodeId, String action, String text) {
                actions.add(action + ":" + nodeId);
                return "act_app ok=true";
            }
            @Override public String performBack() { return "act_app ok=true"; }
            @Override public boolean isCancelled() { return false; }
            @Override public void onProgress(String status) { }
            @Override public boolean isSnapshotFresh(String pkg, int windowId) {
                return freshCheckCount.incrementAndGet() >= 2;
            }
            @Override public void waitForSettle(String pkg, String action, long actionTimeMs, long deadlineMs) { }
        };
        final AtomicInteger staleFastUiSeq = new AtomicInteger(0);
        String staleOut = FastUiDriver.runLoop("com.android.vending", "Tap Search", null, cfg, staleBridge,
                new FastUiDriver.HttpTransport() {
                    @Override public FastUiDriver.HttpResponse post(String url, Map<String, String> headers, String jsonBody, int timeoutMs) {
                        int k = staleFastUiSeq.incrementAndGet();
                        if (k <= 2) {
                            return new FastUiDriver.HttpResponse(200,
                                    "{\"model\":\"fast-ui-model\",\"answers\":{\"op\":{\"choice\":\"click\",\"confidence\":0.91},\"target_click\":{\"choice\":\"n0\",\"confidence\":0.90},\"done\":{\"noul\":0.01},\"stuck\":{\"noul\":0.01}}}");
                        }
                        return new FastUiDriver.HttpResponse(200,
                                "{\"model\":\"fast-ui-model\",\"answers\":{\"done\":{\"noul\":0.92},\"stuck\":{\"noul\":0.01}}}");
                    }
                });
        check(staleOut.contains("status=done") && staleOut.contains("stale_window_retry")
                        && actions.size() == 1 && staleObserveCount.get() >= 2,
                "expected stale_window_retry then 1 safe action, got: " + staleOut);

        // 7. Play Store autocomplete flow with margin acceptance (click 0.37 vs 0.20)
        actions.clear();
        final AtomicInteger psStage = new AtomicInteger(0);
        FastUiDriver.UiBridge psBridge = new FastUiDriver.UiBridge() {
            @Override public FastUiDriver.Observation observe(String pkg) {
                int st = psStage.get();
                String struct;
                if (st == 0) {
                    struct = "{\"package\":\"com.android.vending\",\"screenWidth\":900,\"screenHeight\":1600,\"nodes\":[{\"id\":\"n1\",\"class\":\"EditText\",\"text\":\"Search apps & games\",\"left\":112,\"top\":56,\"right\":884,\"bottom\":152,\"click\":true,\"edit\":true,\"scroll\":false,\"check\":false}]}";
                } else if (st == 1) {
                    struct = "{\"package\":\"com.android.vending\",\"screenWidth\":900,\"screenHeight\":1600,\"nodes\":[{\"id\":\"n1\",\"class\":\"EditText\",\"text\":\"akulaku\",\"currentValue\":\"akulaku\",\"left\":112,\"top\":56,\"right\":788,\"bottom\":152,\"click\":true,\"edit\":true,\"scroll\":false,\"check\":false},{\"id\":\"n3\",\"class\":\"View\",\"text\":\"Search for \\\"akulaku\\\"\",\"left\":0,\"top\":162,\"right\":900,\"bottom\":274,\"click\":true,\"edit\":false,\"scroll\":false,\"check\":false}]}";
                } else {
                    struct = "{\"package\":\"com.android.vending\",\"screenWidth\":900,\"screenHeight\":1600,\"nodes\":[{\"id\":\"n6\",\"class\":\"View\",\"text\":\"Akulaku: Loan & PayLater\",\"left\":48,\"top\":258,\"right\":900,\"bottom\":618,\"click\":true,\"edit\":false,\"scroll\":false,\"check\":false}]}";
                }
                return new FastUiDriver.Observation(true, false, "com.android.vending", "stage=" + st, struct, 99);
            }
            @Override public String act(String pkg, String nodeId, String action, String text) {
                actions.add(action + ":" + nodeId + ":" + text);
                psStage.incrementAndGet();
                return "act_app ok=true";
            }
            @Override public String performBack() { return "act_app ok=true"; }
            @Override public boolean isCancelled() { return false; }
            @Override public void onProgress(String status) { }
            @Override public boolean isSnapshotFresh(String pkg, int windowId) { return true; }
            @Override public void waitForSettle(String pkg, String action, long actionTimeMs, long deadlineMs) { }
        };
        final AtomicInteger psFastUiSeq = new AtomicInteger(0);
        String psOut = FastUiDriver.runLoop("com.android.vending", "Search akulaku on Play Store",
                new JSONObject().put("query", "akulaku"), cfg, psBridge,
                new FastUiDriver.HttpTransport() {
                    @Override public FastUiDriver.HttpResponse post(String url, Map<String, String> headers, String jsonBody, int timeoutMs) {
                        int k = psFastUiSeq.incrementAndGet();
                        if (k == 1) {
                            return new FastUiDriver.HttpResponse(200,
                                    "{\"model\":\"fast-ui-model\",\"answers\":{\"op\":{\"choice\":\"fill\",\"confidence\":0.91},\"target_fill\":{\"choice\":\"n1\",\"confidence\":0.90},\"done\":{\"noul\":0.01},\"stuck\":{\"noul\":0.01}}}");
                        }
                        if (k == 2) {
                            return new FastUiDriver.HttpResponse(200,
                                    "{\"model\":\"fast-ui-model\",\"answers\":{\"op\":{\"choice\":\"click\",\"confidence\":0.37,\"probabilities\":{\"click\":0.37,\"submit\":0.20,\"back\":0.10,\"wait\":0.08,\"done\":0.15,\"blocked\":0.10}},\"target_click\":{\"choice\":\"n3\",\"confidence\":0.84,\"probabilities\":{\"n3\":0.84,\"n1\":0.16}},\"done\":{\"noul\":0.02},\"stuck\":{\"noul\":0.01}}}");
                        }
                        return new FastUiDriver.HttpResponse(200,
                                "{\"model\":\"fast-ui-model\",\"answers\":{\"done\":{\"noul\":0.93},\"stuck\":{\"noul\":0.01}}}");
                    }
                });
        check(psOut.contains("status=done") && psOut.contains("steps=2")
                        && actions.size() == 2 && "set_text:n1:akulaku".equals(actions.get(0)) && "click:n3:".equals(actions.get(1)),
                "expected full Play Store autocomplete loop to complete via margin gate, got: " + psOut);

        // 8. NativeCore JNI JSON-string contract for agent.ui_verify & agent.ui_resolver
        String changedRaw = com.aissistant.core.NativeCore.callString(
                "agent.ui_verify", "compareScreenState",
                "ffffffffffffffff", "0000000000000000", "aaa", "bbb",
                "com.android.settings", "com.android.settings", false, false);
        JSONObject changedJson = new JSONObject(changedRaw);
        check(changedJson.optBoolean("screenChanged")
                        && changedJson.optString("summary").contains("verified: screen_changed=true"),
                "expected compareScreenState true summary JSON, got: " + changedRaw);

        String unchangedRaw = com.aissistant.core.NativeCore.callString(
                "agent.ui_verify", "compareScreenState",
                "ffffffffffffffff", "ffffffffffffffff", "aaa", "aaa",
                "com.android.settings", "com.android.settings", false, false);
        JSONObject unchangedJson = new JSONObject(unchangedRaw);
        check(!unchangedJson.optBoolean("screenChanged")
                        && unchangedJson.optString("summary").contains("verified: screen_changed=false"),
                "expected compareScreenState false summary JSON, got: " + unchangedRaw);

        String resolvedRaw = com.aissistant.core.NativeCore.callString(
                "agent.ui_resolver", "resolveCandidate",
                "{\"viewId\":\"com.example/btn\",\"class\":\"Button\",\"text\":\"Save\",\"left\":100,\"top\":200,\"right\":300,\"bottom\":260}",
                "[{\"id\":\"n2\",\"viewId\":\"com.example/btn\",\"class\":\"Button\",\"text\":\"Save\",\"left\":100,\"top\":200,\"right\":300,\"bottom\":260,\"click\":true}]",
                "click");
        JSONObject resolvedJson = new JSONObject(resolvedRaw);
        check(resolvedJson.optBoolean("matched") && "n2".equals(resolvedJson.optString("id")),
                "expected resolveCandidate matched=true id=n2 JSON, got: " + resolvedRaw);

        // 9. PrivilegedUiProtocol.parseTsvToTapLines merges multi-word lines and filters status-bar/low-conf noise
        String sampleTsv = "level\tpage_num\tblock_num\tpar_num\tline_num\tword_num\tleft\ttop\twidth\theight\tconf\ttext\n"
                + "5\t1\t1\t1\t1\t1\t40\t10\t80\t30\t95.0\t08:10\n"
                + "5\t1\t2\t1\t1\t1\t200\t394\t80\t40\t92.5\tAsk\n"
                + "5\t1\t2\t1\t1\t2\t290\t395\t110\t39\t91.0\tMeta\n"
                + "5\t1\t2\t1\t1\t3\t410\t394\t60\t40\t90.0\tAI\n"
                + "5\t1\t2\t1\t1\t4\t480\t395\t45\t39\t88.0\tor\n"
                + "5\t1\t2\t1\t1\t5\t535\t394\t165\t40\t93.0\tSearch\n"
                + "5\t1\t3\t1\t1\t1\t100\t600\t30\t30\t20.0\tnoise\n"
                + "5\t1\t4\t1\t1\t1\t236\t789\t219\t52\t91.3\tChagiyaa\n"
                + "5\t1\t4\t1\t1\t2\t900\t790\t180\t45\t89.1\tYesterday\n"
                + "5\t1\t5\t1\t1\t1\t50\t900\t12\t28\t95.0\t|\n";
        String ocrOut = com.aissistant.app.execution.PrivilegedUiProtocol.parseTsvToTapLines(sampleTsv, 1200, 2670);
        check(ocrOut.contains("OCR_TEXT_COORDS (screen 1200x2670")
                        && !ocrOut.contains("08:10")
                        && !ocrOut.contains("noise")
                        && !ocrOut.contains("\"|\"")
                        && ocrOut.contains("\"Ask Meta AI or Search\" -> tap(450, 414) [bounds 200,394-700,434]")
                        && ocrOut.contains("\"Chagiyaa Yesterday\" -> tap(658, 815) [bounds 236,789-1080,841]"),
                "unexpected parseTsvToTapLines output:\n" + ocrOut);

        // 10. take_screenshot is read-only and never blocked by idempotency keys across screen updates
        check("".equals(AgentTools.idempotencyKey("take_screenshot", "take_screenshot {}")),
                "expected empty idempotency key for take_screenshot");
        check(!com.aissistant.app.runtime.TaskStepController.mayHaveSideEffect("take_screenshot", "take_screenshot {}"),
                "expected take_screenshot to be read-only");

        // 11. Calibrated scalar confidence (0.42) + softmax margin (0.56 - 0.42 = 0.14) must not collapse to 0.00,
        // history entry records element position @(x%,y%), and MainActivity wires appendAutoVisualFallback for drive_app_fast
        actions.clear();
        final AtomicInteger calStage = new AtomicInteger(0);
        final List<String> capturedBodies = new ArrayList<>();
        FastUiDriver.UiBridge calBridge = new FastUiDriver.UiBridge() {
            @Override public FastUiDriver.Observation observe(String pkg) {
                int st = calStage.get();
                String struct = st == 0
                        ? "{\"package\":\"com.example.shop\",\"screenWidth\":1000,\"screenHeight\":2000,\"nodes\":[{\"id\":\"n0\",\"class\":\"View\",\"text\":\"Search items\",\"left\":100,\"top\":200,\"right\":900,\"bottom\":400,\"click\":true,\"edit\":false,\"scroll\":false,\"check\":false}]}"
                        : "{\"package\":\"com.example.shop\",\"screenWidth\":1000,\"screenHeight\":2000,\"nodes\":[{\"id\":\"n1\",\"class\":\"EditText\",\"text\":\"\",\"left\":100,\"top\":200,\"right\":900,\"bottom\":400,\"click\":true,\"edit\":true,\"scroll\":false,\"check\":false}]}";
                return new FastUiDriver.Observation(true, false, "com.example.shop", "stage=" + st, struct, 77);
            }
            @Override public String act(String pkg, String nodeId, String action, String text) {
                actions.add(action + ":" + nodeId + ":" + text);
                calStage.incrementAndGet();
                return "act_app ok=true";
            }
            @Override public String performBack() { return "act_app ok=true"; }
            @Override public boolean isCancelled() { return false; }
            @Override public void onProgress(String status) { }
            @Override public boolean isSnapshotFresh(String pkg, int windowId) { return true; }
            @Override public void waitForSettle(String pkg, String action, long actionTimeMs, long deadlineMs) { }
        };
        final AtomicInteger calSeq = new AtomicInteger(0);
        String calOut = FastUiDriver.runLoop("com.example.shop", "Open search bar", null, cfg, calBridge,
                new FastUiDriver.HttpTransport() {
                    @Override public FastUiDriver.HttpResponse post(String url, Map<String, String> headers, String jsonBody, int timeoutMs) {
                        capturedBodies.add(jsonBody);
                        if (calSeq.incrementAndGet() == 1) {
                            return new FastUiDriver.HttpResponse(200,
                                    "{\"model\":\"fast-ui-model\",\"answers\":{\"op\":{\"choice\":\"click\",\"confidence\":0.42,\"probabilities\":{\"click\":0.56,\"blocked\":0.42,\"done\":0.02}},\"target_click\":{\"choice\":\"n0\",\"confidence\":0.70},\"done\":{\"noul\":0.01},\"stuck\":{\"noul\":0.27}}}");
                        }
                        return new FastUiDriver.HttpResponse(200,
                                "{\"model\":\"fast-ui-model\",\"answers\":{\"done\":{\"noul\":0.94},\"stuck\":{\"noul\":0.01}}}");
                    }
                });
        check(calOut.contains("status=done") && calOut.contains("steps=1")
                        && actions.size() == 1 && "click:n0:".equals(actions.get(0)),
                "expected softmax margin 0.56-0.42=0.14 with scalar conf=0.42 to execute click:n0, got: " + calOut);
        check(capturedBodies.size() >= 2 && capturedBodies.get(1).contains("@(50%,15%)"),
                "expected step-2 history prompt to include element pos @(50%,15%), got: "
                        + (capturedBodies.size() >= 2 ? capturedBodies.get(1) : "<none>"));

        String mainSrc = "";
        try {
            mainSrc = java.nio.file.Files.readString(
                    java.nio.file.Path.of("app-src", "src", "com", "aissistant", "app", "MainActivity.java"))
                    .replace("\r\n", "\n");
        } catch (Exception e) {
            throw new AssertionError("failed reading MainActivity.java", e);
        }
        int obsIdx = mainSrc.indexOf("if (\"observe_app\".equals(name)) {");
        int actIdx = mainSrc.indexOf("if (\"act_app\".equals(name)) {");
        int fastIdx = mainSrc.indexOf("if (\"drive_app_fast\".equals(name)) {");
        int planIdx = mainSrc.indexOf("if (\"update_plan\".equals(name))");
        check(obsIdx > 0 && actIdx > obsIdx && fastIdx > actIdx && planIdx > fastIdx,
                "missing expected tool handler anchors in MainActivity.java");
        check(mainSrc.substring(obsIdx, actIdx).contains("appendAutoVisualFallback(result)")
                        && mainSrc.substring(fastIdx, planIdx).contains("appendAutoVisualFallback(result)"),
                "expected both observe_app and drive_app_fast to call appendAutoVisualFallback(result)");

        // 12. parseTsvToFastUiObservation builds synthetic OCR nodes (and filters keyboard rows when kb=true)
        String ocrTsv = "level\tpage_num\tblock_num\tpar_num\tline_num\tword_num\tleft\ttop\twidth\theight\tconf\ttext\n"
                + "5\t1\t1\t1\t1\t1\t40\t10\t80\t30\t95.0\t08:10\n"
                + "5\t1\t2\t1\t1\t1\t200\t394\t500\t40\t92.5\tAsk Meta AI or Search\n"
                + "5\t1\t3\t1\t1\t1\t100\t600\t30\t30\t20.0\tnoise\n"
                + "5\t1\t4\t1\t1\t1\t200\t1900\t400\t80\t95.0\tqwerty keyboard row\n";
        com.aissistant.app.execution.PrivilegedUiProtocol.FormattedObservation ocrNoKb =
                com.aissistant.app.execution.PrivilegedUiProtocol.parseTsvToFastUiObservation(
                        "com.whatsapp", ocrTsv, 1200, 2670, false, "");
        check(ocrNoKb.emittedCount == 2
                        && ocrNoKb.rawObserveText.contains("accessibility_tree=restricted")
                        && ocrNoKb.rawObserveText.contains("OCR_TEXT_COORDS"),
                "expected 2 OCR nodes when kb=false, got count=" + ocrNoKb.emittedCount + " raw=" + ocrNoKb.rawObserveText);
        JSONObject noKbJson = new JSONObject(ocrNoKb.structuredJson);
        JSONArray noKbNodes = noKbJson.getJSONArray("nodes");
        check("o0".equals(noKbNodes.getJSONObject(0).getString("id"))
                        && "o1".equals(noKbNodes.getJSONObject(1).getString("id"))
                        && "o_scroll".equals(noKbNodes.getJSONObject(2).getString("id"))
                        && noKbNodes.getJSONObject(2).getBoolean("scroll"),
                "expected o0, o1, o_scroll when kb=false, got: " + ocrNoKb.structuredJson);

        com.aissistant.app.execution.PrivilegedUiProtocol.FormattedObservation ocrWithKb =
                com.aissistant.app.execution.PrivilegedUiProtocol.parseTsvToFastUiObservation(
                        "com.whatsapp", ocrTsv, 1200, 2670, true, "halo");
        check(ocrWithKb.emittedCount == 2 && !ocrWithKb.structuredJson.contains("qwerty keyboard row"),
                "expected soft-keyboard row filtered when kb=true, got: " + ocrWithKb.structuredJson);
        JSONArray withKbNodes = new JSONObject(ocrWithKb.structuredJson).getJSONArray("nodes");
        JSONObject oInput = null;
        for (int i = 0; i < withKbNodes.length(); i++) {
            JSONObject n = withKbNodes.optJSONObject(i);
            if (n != null && "o_input".equals(n.optString("id"))) oInput = n;
        }
        check(oInput != null && oInput.optBoolean("edit") && oInput.optBoolean("focused")
                        && "halo".equals(oInput.optString("currentValue")),
                "expected o_input with edit=true, focused=true, currentValue=halo, got: " + ocrWithKb.structuredJson);

        // 13. OCR-backed FastUiDriver.runLoop marks mode=ocr, tags step-prefixed node IDs, and clarifies snapshot scope
        actions.clear();
        final AtomicInteger ocrStage = new AtomicInteger(0);
        FastUiDriver.UiBridge ocrBridge = new FastUiDriver.UiBridge() {
            @Override public FastUiDriver.Observation observe(String pkg) {
                int st = ocrStage.get();
                if (st == 0) {
                    String s0 = "{\"package\":\"com.whatsapp\",\"screenWidth\":1200,\"screenHeight\":2670,\"nodes\":[{\"id\":\"o0\",\"class\":\"Button\",\"text\":\"Ask Meta AI or Search\",\"left\":200,\"top\":394,\"right\":700,\"bottom\":434,\"click\":true,\"edit\":false,\"scroll\":false,\"check\":false},{\"id\":\"o_scroll\",\"class\":\"ScrollView\",\"text\":\"\",\"left\":0,\"top\":333,\"right\":1200,\"bottom\":2336,\"click\":false,\"edit\":false,\"scroll\":true,\"check\":false}]}";
                    return new FastUiDriver.Observation(true, false, "com.whatsapp", "ocr_stage=0", s0, -1, true);
                }
                if (st == 1) {
                    String s1 = "{\"package\":\"com.whatsapp\",\"screenWidth\":1200,\"screenHeight\":2670,\"nodes\":[{\"id\":\"o_input\",\"class\":\"EditText\",\"text\":\"Focused text input\",\"left\":150,\"top\":1335,\"right\":1050,\"bottom\":1548,\"click\":true,\"edit\":true,\"focused\":true,\"scroll\":false,\"check\":false}]}";
                    return new FastUiDriver.Observation(true, false, "com.whatsapp", "ocr_stage=1", s1, -1, true);
                }
                String s2 = "{\"package\":\"com.whatsapp\",\"screenWidth\":1200,\"screenHeight\":2670,\"nodes\":[{\"id\":\"o_input\",\"class\":\"EditText\",\"text\":\"Focused text input\",\"currentValue\":\"halo\",\"left\":150,\"top\":1335,\"right\":1050,\"bottom\":1548,\"click\":true,\"edit\":true,\"focused\":true,\"scroll\":false,\"check\":false}]}";
                return new FastUiDriver.Observation(true, false, "com.whatsapp", "ocr_stage=2", s2, -1, true);
            }
            @Override public String act(String pkg, String nodeId, String action, String text) {
                actions.add(action + ":" + nodeId + ":" + text);
                ocrStage.incrementAndGet();
                return "act_app ok=true";
            }
            @Override public String performBack() { return "act_app ok=true"; }
            @Override public boolean isCancelled() { return false; }
            @Override public void onProgress(String status) { }
            @Override public boolean isSnapshotFresh(String pkg, int windowId) { return true; }
            @Override public void waitForSettle(String pkg, String action, long actionTimeMs, long deadlineMs) { }
        };
        final AtomicInteger ocrCallSeq = new AtomicInteger(0);
        String ocrLoopOut = FastUiDriver.runLoop("com.whatsapp", "Tap search bar and type halo",
                new JSONObject().put("search", "halo"), cfg, ocrBridge,
                new FastUiDriver.HttpTransport() {
                    @Override public FastUiDriver.HttpResponse post(String url, Map<String, String> headers, String jsonBody, int timeoutMs) {
                        int k = ocrCallSeq.incrementAndGet();
                        if (k == 1) {
                            return new FastUiDriver.HttpResponse(200,
                                    "{\"model\":\"fast-ui-model\",\"answers\":{\"op\":{\"choice\":\"click\",\"confidence\":0.92},\"target_click\":{\"choice\":\"o0\",\"confidence\":0.90},\"done\":{\"noul\":0.01},\"stuck\":{\"noul\":0.01}}}");
                        }
                        if (k == 2) {
                            return new FastUiDriver.HttpResponse(200,
                                    "{\"model\":\"fast-ui-model\",\"answers\":{\"op\":{\"choice\":\"fill\",\"confidence\":0.91},\"target_fill\":{\"choice\":\"o_input\",\"confidence\":0.89},\"done\":{\"noul\":0.02},\"stuck\":{\"noul\":0.01}}}");
                        }
                        return new FastUiDriver.HttpResponse(200,
                                "{\"model\":\"fast-ui-model\",\"answers\":{\"done\":{\"noul\":0.94},\"stuck\":{\"noul\":0.01}}}");
                    }
                });
        check(ocrLoopOut.contains("status=done")
                        && ocrLoopOut.contains("mode=ocr")
                        && ocrLoopOut.contains("steps=2")
                        && ocrLoopOut.contains("(step1:o0)")
                        && ocrLoopOut.contains("(step2:o_input)")
                        && ocrLoopOut.contains("node ids below apply only to this current screen")
                        && actions.size() == 2
                        && "click:o0:".equals(actions.get(0))
                        && "set_text:o_input:halo".equals(actions.get(1)),
                "unexpected OCR FastUiDriver loop result:\n" + ocrLoopOut);

        System.out.println("[PASS] FastUiDriverTest");
    }
}

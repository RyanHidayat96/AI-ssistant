package com.aissistant.app;

import com.aissistant.app.data.run.ToolInvocation;
import com.aissistant.app.inspect.adapter.InspectToolAdapter;
import com.aissistant.app.runtime.PlanCardRenderer;
import com.aissistant.app.runtime.TaskStepController;
import com.aissistant.app.runtime.adapter.DeviceCapabilities;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Unit test suite for Phase 7: Inspection Tool Loop & Mobile UI Integration.
 */
public final class InspectToolLoopIntegrationTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testToolDefinitionInAgentTools();
        testToolValidationAndEffectClass();
        testInspectAdapterToolExecution();
        testPlanCardInspectRendering();
        System.out.println("InspectToolLoopIntegrationTest: PASS");
    }

    private static void testToolDefinitionInAgentTools() {
        try {
            JSONArray tools = AgentTools.definitions();
            boolean found = false;
            for (int i = 0; i < tools.length(); i++) {
                JSONObject fn = tools.getJSONObject(i).getJSONObject("function");
                if ("inspect_dispatch".equals(fn.optString("name"))) {
                    found = true;
                    check(fn.has("parameters"), "inspect_dispatch must define parameters");
                    break;
                }
            }
            check(found, "inspect_dispatch must be registered in AgentTools.definitions()");
        } catch (Exception e) {
            throw new RuntimeException("Tool definitions test failed", e);
        }
    }

    private static void testToolValidationAndEffectClass() {
        try {
            JSONObject call = new JSONObject();
            call.put("type", "function");
            JSONObject fn = new JSONObject();
            fn.put("name", "inspect_dispatch");
            JSONObject args = new JSONObject();
            args.put("tool", "open_binary");
            args.put("target", "/data/app/test.apk");
            fn.put("arguments", args.toString());
            call.put("function", fn);

            JSONObject parsed = AgentTools.arguments(call);
            check("open_binary".equals(parsed.optString("tool")), "Tool argument parsed");
            check("/data/app/test.apk".equals(parsed.optString("target")), "Target argument parsed");

            String readEffect = AgentTools.effectClass("inspect_dispatch", "open_binary");
            check(ToolInvocation.EFFECT_READ_ONLY.equals(readEffect), "open_binary must be READ_ONLY");

            String mutateEffect = AgentTools.effectClass("inspect_dispatch", "install_adb_package");
            check(ToolInvocation.EFFECT_SYSTEM_MUTATION.equals(mutateEffect), "install_adb_package must be SYSTEM_MUTATION");

            check(!TaskStepController.mayHaveSideEffect("inspect_dispatch", "open_binary"),
                    "Read-only inspect operation must not be tracked as an effect");
            check(TaskStepController.mayHaveSideEffect("inspect_dispatch", "install_adb_package"),
                    "Effectful inspect operation must be tracked as an effect");
        } catch (Exception e) {
            throw new RuntimeException("Tool validation test failed", e);
        }
    }

    private static void testInspectAdapterToolExecution() {
        try {
            InspectToolAdapter adapter = new InspectToolAdapter();
            check(adapter.isOperational(), "InspectToolAdapter must be operational");
            check("inspect_dispatch".equals(adapter.name()), "Adapter name must be inspect_dispatch");
            check(InspectToolAdapter.launchesTargetApp("start_adb_activity"),
                    "Inspect target launch is classified for host UI ownership");
            check(InspectToolAdapter.launchesTargetApp("mcp__inspect__start_adb_activity"),
                    "Inspect target launch aliases share host UI ownership");
            check(!InspectToolAdapter.launchesTargetApp("stop_adb_app"),
                    "Stopping an app does not claim target-screen ownership");

            DeviceCapabilities caps = DeviceCapabilities.probe(true, false, false, false);

            // Test dispatch to reconstruction ledger
            JSONObject ledgerArgs = new JSONObject();
            ledgerArgs.put("tool", "build_reconstruction_obligation_ledger");
            ledgerArgs.put("target", "com.test.reversing");
            String ledgerOut = adapter.execute(ledgerArgs, caps);
            check(ledgerOut.contains("obl_manifest"), "Ledger dispatch must contain obl_manifest");

            // Test dispatch to demangler
            JSONObject demangleArgs = new JSONObject();
            demangleArgs.put("tool", "demangle_swift");
            demangleArgs.put("target", "_Z12checkLicensev");
            String demangleOut = adapter.execute(demangleArgs, caps);
            check(demangleOut.contains("checkLicense()"), "Demangler dispatch must contain checkLicense()");

            // Dynamic Frida calls must never pretend an in-memory mock session is live without CAP_FRIDA_RUNTIME.
            JSONObject fridaArgs = new JSONObject();
            fridaArgs.put("tool", "frida_session_status");
            fridaArgs.put("target", "non_existent_sess");
            String fridaOut = adapter.execute(fridaArgs, caps);
            check(fridaOut.contains("UNAVAILABLE"), "Unbound Frida runtime must be unavailable");

            DeviceCapabilities fridaCaps = caps.with(DeviceCapabilities.CAP_FRIDA_RUNTIME);
            InspectToolAdapter fridaReady = new InspectToolAdapter(new com.aissistant.app.inspect.engine.AndroidInspectEngine.CommandExecutor() {
                @Override public String execute(String cmd) {
                    if (cmd.contains("frida-inject")) {
                        if (cmd.contains("[ -x")) return "/data/local/tmp/frida-inject\n";
                        return "HOOK_OK\nexit_code=0\n";
                    }
                    return "";
                }
            });
            JSONObject fridaLive = new JSONObject()
                    .put("tool", "instrument_with_frida")
                    .put("target", "com.example.app")
                    .put("duration_sec", 5);
            String fridaLiveOut = fridaReady.execute(fridaLive, fridaCaps);
            check(fridaLiveOut.contains("\"EXECUTED\"") && fridaLiveOut.contains("HOOK_OK"),
                    "Frida executes bounded frida-inject hook when CAP_FRIDA_RUNTIME is granted: " + fridaLiveOut);

            JSONObject flexCls = new JSONObject()
                    .put("tool", "inspect_android_class")
                    .put("target", "com.example.MissingClass")
                    .put("className", "com.example.MissingClass");
            String flexOut = adapter.execute(flexCls, caps);
            check(flexOut.contains("\"class_name\": \"com.example.MissingClass\"")
                    && flexOut.contains("usage_hint"),
                    "Flexible adapter preserves class_name and emits usage_hint when APK missing: " + flexOut);

            JSONObject traceClsMethod = new JSONObject()
                    .put("tool", "trace_android_references")
                    .put("target", "/tmp/sample.apk")
                    .put("class", "com.example.Paywall")
                    .put("method", "checkVip");
            String traceOut = adapter.execute(traceClsMethod, caps);
            check(traceOut.contains("\"query\": \"com.example.Paywall.checkVip\""),
                    "trace_android_references maps class+method to query instead of APK path: " + traceOut);

            JSONObject catalogOnlyArgs = new JSONObject();
            catalogOnlyArgs.put("tool", "analyze_web_bundle");
            catalogOnlyArgs.put("target", "/tmp/app.js");
            String catalogOnlyOut = adapter.execute(catalogOnlyArgs, caps);
            check(catalogOnlyOut.contains("UNAVAILABLE") && !catalogOnlyOut.contains("\"EXECUTED\""),
                    "Catalog-only tool must not claim execution");

            DeviceCapabilities noRoot = DeviceCapabilities.probe(false, false, false, false);
            JSONObject deviceArgs = new JSONObject();
            deviceArgs.put("tool", "list_adb_packages");
            String deviceOut = adapter.execute(deviceArgs, noRoot);
            check(deviceOut.contains("root_shell"), "Device manager inspect action must require verified root");

            JSONObject directOut = adapter.executeDirect("start_adb_activity", "com.test/.MainActivity", new JSONObject());
            check("UNAVAILABLE".equals(directOut.optString("status")),
                    "Legacy direct dispatch must not bypass capability checks");
        } catch (Exception e) {
            throw new RuntimeException("Adapter tool execution test failed", e);
        }
    }

    private static void testPlanCardInspectRendering() {
        String card = PlanCardRenderer.renderInspectCard("open_binary", "/data/app/base.apk", "Format: ELF64 AArch64");
        check(card.contains("🔬 **Inspect [OPEN_BINARY]**"), "Card contains Inspect header");
        check(card.contains("`/data/app/base.apk`"), "Card contains target code span");
        check(card.contains("> Format: ELF64 AArch64"), "Card contains summary blockquote");
    }
}

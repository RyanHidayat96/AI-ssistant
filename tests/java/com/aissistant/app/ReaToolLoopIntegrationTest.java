package com.aissistant.app;

import com.aissistant.app.data.run.ToolInvocation;
import com.aissistant.app.rea.adapter.ReaToolAdapter;
import com.aissistant.app.runtime.PlanCardRenderer;
import com.aissistant.app.runtime.adapter.DeviceCapabilities;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Unit test suite for Phase 7: REA Tool Loop & Mobile UI Integration.
 */
public final class ReaToolLoopIntegrationTest {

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
        testReaAdapterToolExecution();
        testPlanCardReaRendering();
        System.out.println("ReaToolLoopIntegrationTest: PASS");
    }

    private static void testToolDefinitionInAgentTools() {
        try {
            JSONArray tools = AgentTools.definitions();
            boolean found = false;
            for (int i = 0; i < tools.length(); i++) {
                JSONObject fn = tools.getJSONObject(i).getJSONObject("function");
                if ("rea_dispatch".equals(fn.optString("name"))) {
                    found = true;
                    check(fn.has("parameters"), "rea_dispatch must define parameters");
                    break;
                }
            }
            check(found, "rea_dispatch must be registered in AgentTools.definitions()");
        } catch (Exception e) {
            throw new RuntimeException("Tool definitions test failed", e);
        }
    }

    private static void testToolValidationAndEffectClass() {
        try {
            JSONObject call = new JSONObject();
            call.put("type", "function");
            JSONObject fn = new JSONObject();
            fn.put("name", "rea_dispatch");
            JSONObject args = new JSONObject();
            args.put("tool", "open_binary");
            args.put("target", "/data/app/test.apk");
            fn.put("arguments", args.toString());
            call.put("function", fn);

            JSONObject parsed = AgentTools.arguments(call);
            check("open_binary".equals(parsed.optString("tool")), "Tool argument parsed");
            check("/data/app/test.apk".equals(parsed.optString("target")), "Target argument parsed");

            String readEffect = AgentTools.effectClass("rea_dispatch", "open_binary");
            check(ToolInvocation.EFFECT_READ_ONLY.equals(readEffect), "open_binary must be READ_ONLY");

            String mutateEffect = AgentTools.effectClass("rea_dispatch", "install_adb_package");
            check(ToolInvocation.EFFECT_SYSTEM_MUTATION.equals(mutateEffect), "install_adb_package must be SYSTEM_MUTATION");
        } catch (Exception e) {
            throw new RuntimeException("Tool validation test failed", e);
        }
    }

    private static void testReaAdapterToolExecution() {
        try {
            ReaToolAdapter adapter = new ReaToolAdapter();
            check(adapter.isOperational(), "ReaToolAdapter must be operational");
            check("rea_dispatch".equals(adapter.name()), "Adapter name must be rea_dispatch");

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

            // Test dispatch to frida session status
            JSONObject fridaArgs = new JSONObject();
            fridaArgs.put("tool", "frida_session_status");
            fridaArgs.put("target", "non_existent_sess");
            String fridaOut = adapter.execute(fridaArgs, caps);
            check(fridaOut.contains("NOT_FOUND"), "Frida status dispatch handled");
        } catch (Exception e) {
            throw new RuntimeException("Adapter tool execution test failed", e);
        }
    }

    private static void testPlanCardReaRendering() {
        String card = PlanCardRenderer.renderReaCard("open_binary", "/data/app/base.apk", "Format: ELF64 AArch64");
        check(card.contains("🔬 **REA [OPEN_BINARY]**"), "Card contains REA header");
        check(card.contains("`/data/app/base.apk`"), "Card contains target code span");
        check(card.contains("> Format: ELF64 AArch64"), "Card contains summary blockquote");
    }
}

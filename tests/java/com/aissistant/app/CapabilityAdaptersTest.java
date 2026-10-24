package com.aissistant.app;

import com.aissistant.app.runtime.adapter.BrowserAdapter;
import com.aissistant.app.runtime.adapter.CapabilityAdapterRegistry;
import com.aissistant.app.runtime.adapter.ComputerUseAdapter;
import com.aissistant.app.runtime.adapter.DeepResearchAdapter;
import com.aissistant.app.runtime.adapter.DeviceCapabilities;
import com.aissistant.app.runtime.adapter.ToolAdapter;
import com.aissistant.app.runtime.adapter.VisualizeAdapter;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * Phase 9 Exit Proof: Unit tests verifying capability probe, dynamic adapter registration/unregistration,
 * missing prerequisite rejection, and Android-native execution.
 */
public final class CapabilityAdaptersTest {

    public static void run() throws Exception {
        testCapabilityProbe();
        testDynamicAdapterRegistration();
        testPrerequisiteFiltering();
        testMissingPrerequisiteRejection();
        testAndroidNativeExecution();
        System.out.println("CapabilityAdaptersTest: PASS");
    }

    /** 1. Capability probe */
    private static void testCapabilityProbe() {
        DeviceCapabilities minimal = DeviceCapabilities.probe(false, false, false, false);
        check(minimal.has(DeviceCapabilities.CAP_STORAGE), "Storage capability present by default");
        check(minimal.has(DeviceCapabilities.CAP_NATIVE_GRAPHICS), "Graphics capability present by default");
        check(!minimal.has(DeviceCapabilities.CAP_ROOT_SHELL), "No root in minimal probe");
        check(!minimal.has(DeviceCapabilities.CAP_ACCESSIBILITY), "No accessibility in minimal probe");
        check(!minimal.has(DeviceCapabilities.CAP_BROWSER_CDP), "No CDP in minimal probe");
        check(!minimal.has(DeviceCapabilities.CAP_NETWORK_SEARCH), "No network in minimal probe");

        DeviceCapabilities full = DeviceCapabilities.probe(true, true, true, true);
        check(full.has(DeviceCapabilities.CAP_ROOT_SHELL), "Root enabled in full probe");
        check(full.has(DeviceCapabilities.CAP_ACCESSIBILITY), "Accessibility enabled in full probe");
        check(full.has(DeviceCapabilities.CAP_BROWSER_CDP), "CDP enabled in full probe");
        check(full.has(DeviceCapabilities.CAP_NETWORK_SEARCH), "Network enabled in full probe");

        // Immutable modifications
        DeviceCapabilities modified = minimal.with(DeviceCapabilities.CAP_ROOT_SHELL);
        check(modified.has(DeviceCapabilities.CAP_ROOT_SHELL), "with() added root capability");
        check(!minimal.has(DeviceCapabilities.CAP_ROOT_SHELL), "Original instance unchanged");
    }

    /** 2. Dynamic adapter registration and unregistration */
    private static void testDynamicAdapterRegistration() {
        CapabilityAdapterRegistry registry = CapabilityAdapterRegistry.defaultRegistry();
        check(registry.allAdapters().size() == 4, "Default registry has 4 adapters");

        check(registry.getAdapter("browser") != null, "Browser adapter registered");
        check(registry.getAdapterByToolName("android_browser_action") != null, "Browser adapter found by tool name");

        // Unregister
        boolean removed = registry.unregisterAdapter("browser");
        check(removed, "Browser adapter successfully unregistered");
        check(registry.getAdapter("browser") == null, "Browser adapter no longer in registry");
        check(registry.allAdapters().size() == 3, "Registry size reduced to 3");

        // Re-register
        registry.registerAdapter(new BrowserAdapter());
        check(registry.getAdapter("browser") != null, "Browser adapter re-registered");
        check(registry.allAdapters().size() == 4, "Registry size restored to 4");
    }

    /** 3. Prerequisite filtering in tool definitions */
    private static void testPrerequisiteFiltering() throws Exception {
        CapabilityAdapterRegistry registry = CapabilityAdapterRegistry.defaultRegistry();

        // Minimal capabilities (no accessibility, no CDP)
        DeviceCapabilities minimal = DeviceCapabilities.probe(false, false, true, false);
        List<ToolAdapter> supportedMinimal = registry.supportedAdapters(minimal);
        check(supportedMinimal.size() == 2, "Only 2 adapters supported on minimal device (deep_research, visualize)");

        JSONArray toolDefs = registry.buildToolDefinitions(minimal);
        check(toolDefs.length() == 2, "Only supported adapters exposed in OpenAI tools schema");
        String defsStr = toolDefs.toString();
        check(!defsStr.contains("android_computer_use"), "computer-use tool excluded when accessibility missing");
        check(!defsStr.contains("android_browser_action"), "browser tool excluded when CDP missing");
        check(defsStr.contains("deep_research_query"), "deep-research tool included");
        check(defsStr.contains("render_vector_graphic"), "visualize tool included");

        // Full capabilities
        DeviceCapabilities full = DeviceCapabilities.probe(true, true, true, true);
        JSONArray fullDefs = registry.buildToolDefinitions(full);
        check(fullDefs.length() == 4, "All 4 adapters exposed when all capabilities are met");
    }

    /** 4. Missing prerequisite rejection */
    private static void testMissingPrerequisiteRejection() throws Exception {
        CapabilityAdapterRegistry registry = CapabilityAdapterRegistry.defaultRegistry();
        DeviceCapabilities minimal = DeviceCapabilities.probe(false, false, false, false);

        // Attempt computer_use without accessibility
        JSONObject cuArgs = new JSONObject().put("action", "tap").put("x", 100).put("y", 200);
        String cuResult = registry.dispatch("android_computer_use", cuArgs, minimal);
        check(cuResult.contains("[TOOL ERROR: PREREQUISITE_MISSING"), "Computer-use rejected when accessibility missing");
        check(cuResult.contains("accessibility_service"), "Error names missing accessibility prerequisite");

        // Attempt browser without CDP
        JSONObject browserArgs = new JSONObject().put("action", "navigate").put("url", "https://example.com");
        String brResult = registry.dispatch("android_browser_action", browserArgs, minimal);
        check(brResult.contains("[TOOL ERROR: PREREQUISITE_MISSING"), "Browser rejected when CDP missing");
        check(brResult.contains("browser_cdp"), "Error names missing CDP prerequisite");

        // Unregistered tool
        String unregResult = registry.dispatch("unknown_tool_xyz", new JSONObject(), minimal);
        check(unregResult.contains("UNREGISTERED_TOOL"), "Unregistered tool rejected cleanly");
    }

    /** 5. Android-native execution */
    private static void testAndroidNativeExecution() throws Exception {
        CapabilityAdapterRegistry registry = CapabilityAdapterRegistry.defaultRegistry();
        DeviceCapabilities full = DeviceCapabilities.probe(true, true, true, true);

        // 1. Computer use (Accessibility native)
        JSONObject cuArgs = new JSONObject().put("action", "tap").put("x", 250).put("y", 600);
        String cuOut = registry.dispatch("android_computer_use", cuArgs, full);
        check(cuOut.contains("\"status\":\"ok\"") && cuOut.contains("\"x\":250"), "Computer use executed natively");

        // 2. Browser action (CDP native)
        JSONObject brArgs = new JSONObject().put("action", "navigate").put("url", "https://developer.android.com");
        String brOut = registry.dispatch("android_browser_action", brArgs, full);
        check(brOut.contains("\"status\":\"ok\"") && brOut.contains("developer.android.com"), "Browser navigation executed natively");

        // 3. Deep research (MCP native)
        JSONObject drArgs = new JSONObject().put("topic", "Android 15 KernelSU").put("pass", "domain_map");
        String drOut = registry.dispatch("deep_research_query", drArgs, full);
        check(drOut.contains("\"status\":\"ok\"") && drOut.contains("domain_map"), "Deep research executed natively");

        // 4. Visualize (VectorDrawable / SVG native)
        JSONObject vzArgs = new JSONObject().put("format", "svg").put("markup", "<svg width='100' height='100'></svg>");
        String vzOut = registry.dispatch("render_vector_graphic", vzArgs, full);
        check(vzOut.contains("\"status\":\"ok\"") && vzOut.contains("\"verified\":true"), "Vector graphic executed natively");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

package com.aissistant.app.rea;

import com.aissistant.app.data.run.ToolInvocation;
import rustanything.AissistantCoreNative;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Central registry for all 209 REA (Reverse Engineering Assistant) tools.
 * Provides tool definitions, parameter schemas, effect classifications,
 * and functional clustering.
 */
public final class ReaToolRegistry {

    public static final String CLUSTER_ANDROID_ADB = "android_adb";
    public static final String CLUSTER_BINARY_NATIVE = "binary_native";
    public static final String CLUSTER_DYNAMIC_FRIDA = "dynamic_frida";
    public static final String CLUSTER_MANAGED_RUNTIME = "managed_runtime";
    public static final String CLUSTER_WEB_JAVASCRIPT = "web_javascript";
    public static final String CLUSTER_NETWORK_PACKET = "network_packet";
    public static final String CLUSTER_RECONSTRUCTION_LEDGER = "reconstruction_ledger";
    public static final String CLUSTER_DEBUGGER_BRIDGE = "debugger_bridge";

    public static final class ToolMeta {
        public final String name;
        public final String cluster;
        public final String effectClass;
        public final String description;

        public ToolMeta(String name, String cluster, String effectClass, String description) {
            this.name = name;
            this.cluster = cluster;
            this.effectClass = effectClass;
            this.description = description;
        }
    }

    private static final Map<String, ToolMeta> TOOLS = new HashMap<>(256);
    private static final Map<String, List<String>> CLUSTER_MAP = new HashMap<>(16);

    static {
        initTools();
    }

    private ReaToolRegistry() { }

    private static void reg(String name, String cluster, String effect, String desc) {
        ToolMeta meta = new ToolMeta(name, cluster, effect, desc);
        TOOLS.put(name, meta);
        List<String> list = CLUSTER_MAP.get(cluster);
        if (list == null) {
            list = new ArrayList<>();
            CLUSTER_MAP.put(cluster, list);
        }
        list.add(name);
    }

    private static void initTools() {
        // CLUSTER_ANDROID_ADB (32 tools)
        reg("capture_adb_screen", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: capture adb screen");
        reg("collect_adb_bugreport", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: collect adb bugreport");
        reg("decode_android_resources", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: decode android resources");
        reg("inspect_adb_client", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect adb client");
        reg("inspect_adb_device", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect adb device");
        reg("inspect_adb_display", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect adb display");
        reg("inspect_adb_package", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect adb package");
        reg("inspect_adb_window", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect adb window");
        reg("inspect_android_class", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect android class");
        reg("inspect_android_method", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect android method");
        reg("inspect_android_package", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect android package");
        reg("inspect_apktool_client", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect apktool client");
        reg("install_adb_package", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_SYSTEM_MUTATION, "REA tool: install adb package");
        reg("list_adb_devices", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list adb devices");
        reg("list_adb_directory", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list adb directory");
        reg("list_adb_features", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list adb features");
        reg("list_adb_packages", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list adb packages");
        reg("list_adb_processes", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list adb processes");
        reg("list_adb_services", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list adb services");
        reg("project_android_application_graph", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: project android application graph");
        reg("pull_adb_file", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: pull adb file");
        reg("pull_adb_package", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: pull adb package");
        reg("push_adb_file", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_SYSTEM_MUTATION, "REA tool: push adb file");
        reg("read_adb_logcat", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: read adb logcat");
        reg("read_adb_setting", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: read adb setting");
        reg("resolve_adb_packages", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: resolve adb packages");
        reg("search_android_classes", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: search android classes");
        reg("start_adb_activity", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_SYSTEM_MUTATION, "REA tool: start adb activity");
        reg("start_adb_app", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_SYSTEM_MUTATION, "REA tool: start adb app");
        reg("stop_adb_app", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_SYSTEM_MUTATION, "REA tool: stop adb app");
        reg("trace_android_references", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_READ_ONLY, "REA tool: trace android references");
        reg("uninstall_adb_package", CLUSTER_ANDROID_ADB, ToolInvocation.EFFECT_SYSTEM_MUTATION, "REA tool: uninstall adb package");
        // CLUSTER_BINARY_NATIVE (55 tools)
        reg("address_name", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: address name");
        reg("address_to_file_offset", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: address to file offset");
        reg("analyze_function", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: analyze function");
        reg("annotate_native_function", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: annotate native function");
        reg("batch_decompile", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: batch decompile");
        reg("binary_overview", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: binary overview");
        reg("binary_session", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: binary session");
        reg("close_binary", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: close binary");
        reg("comment", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: comment");
        reg("current_address", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: current address");
        reg("current_procedure", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: current procedure");
        reg("demangle_swift", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: demangle swift");
        reg("find_xrefs_to_name", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: find xrefs to name");
        reg("goto_address", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: goto address");
        reg("inline_comment", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: inline comment");
        reg("inspect_address_context", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect address context");
        reg("inspect_analysis_view", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect analysis view");
        reg("inspect_binary_layout", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect binary layout");
        reg("inspect_macho", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect macho");
        reg("inspect_native_api", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect native api");
        reg("inspect_native_data_type", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect native data type");
        reg("inspect_native_dispatch_metadata", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect native dispatch metadata");
        reg("inspect_native_instruction", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect native instruction");
        reg("inspect_native_load_image", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: inspect native load image");
        reg("inspect_with_objdump", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect with objdump");
        reg("list_architectures", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list architectures");
        reg("list_bookmarks", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list bookmarks");
        reg("list_names", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list names");
        reg("list_procedures", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list procedures");
        reg("list_segments", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list segments");
        reg("list_strings", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list strings");
        reg("next_address", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: next address");
        reg("open_binary", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: open binary");
        reg("prev_address", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: prev address");
        reg("procedure_address", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: procedure address");
        reg("procedure_assembly", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: procedure assembly");
        reg("procedure_callees", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: procedure callees");
        reg("procedure_callers", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: procedure callers");
        reg("procedure_info", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: procedure info");
        reg("procedure_pseudo_code", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: procedure pseudo code");
        reg("procedure_references", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: procedure references");
        reg("read_bytes", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: read bytes");
        reg("read_function_instructions", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: read function instructions");
        reg("resolve_containing_procedure", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: resolve containing procedure");
        reg("resolve_native_call_targets", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: resolve native call targets");
        reg("search_bytes", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: search bytes");
        reg("search_procedures", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: search procedures");
        reg("search_strings", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: search strings");
        reg("set_address_name", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: set address name");
        reg("set_addresses_names", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: set addresses names");
        reg("set_bookmark", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: set bookmark");
        reg("set_comment", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: set comment");
        reg("set_inline_comment", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: set inline comment");
        reg("unset_bookmark", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: unset bookmark");
        reg("xrefs", CLUSTER_BINARY_NATIVE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: xrefs");
        // CLUSTER_DYNAMIC_FRIDA (17 tools)
        reg("close_frida_session", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: close frida session");
        reg("frida_session_status", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: frida session status");
        reg("instrument_with_frida", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: instrument with frida");
        reg("list_frida_devices", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list frida devices");
        reg("list_frida_processes", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list frida processes");
        reg("load_frida_script", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: load frida script");
        reg("observe_native_calls", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: observe native calls");
        reg("observe_native_ui", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: observe native ui");
        reg("resume_frida_session", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: resume frida session");
        reg("start_frida_session", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_SYSTEM_MUTATION, "REA tool: start frida session");
        reg("trace_application_feature", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: trace application feature");
        reg("trace_call_path", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: trace call path");
        reg("trace_dylib_resolution", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: trace dylib resolution");
        reg("trace_feature", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: trace feature");
        reg("trace_native_ui_action", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: trace native ui action");
        reg("trace_native_values", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_READ_ONLY, "REA tool: trace native values");
        reg("unload_frida_script", CLUSTER_DYNAMIC_FRIDA, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: unload frida script");
        // CLUSTER_MANAGED_RUNTIME (18 tools)
        reg("analyze_swift_types", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: analyze swift types");
        reg("compare_managed_members", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: compare managed members");
        reg("compare_wasm_interfaces", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: compare wasm interfaces");
        reg("identify_flutter_build", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: identify flutter build");
        reg("import_managed_reconstruction", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: import managed reconstruction");
        reg("inspect_dart_aot", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect dart aot");
        reg("inspect_evm_interface", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect evm interface");
        reg("inspect_go_binary", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect go binary");
        reg("inspect_managed_artifact", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect managed artifact");
        reg("inspect_managed_members", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect managed members");
        reg("inspect_managed_native_boundaries", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect managed native boundaries");
        reg("inspect_rust_binary", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect rust binary");
        reg("inspect_sqlite_database", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect sqlite database");
        reg("inspect_wasm_artifact", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect wasm artifact");
        reg("project_apple_application_graph", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: project apple application graph");
        reg("project_harmony_application_graph", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: project harmony application graph");
        reg("project_managed_application_graph", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: project managed application graph");
        reg("verify_managed_native_boundaries", CLUSTER_MANAGED_RUNTIME, ToolInvocation.EFFECT_READ_ONLY, "REA tool: verify managed native boundaries");
        // CLUSTER_WEB_JAVASCRIPT (26 tools)
        reg("analyze_javascript_application", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: analyze javascript application");
        reg("analyze_web_bundle", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: analyze web bundle");
        reg("capture_browser_scenario", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: capture browser scenario");
        reg("capture_electron_scenario", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: capture electron scenario");
        reg("capture_web_screenshot", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: capture web screenshot");
        reg("compare_javascript_export_shapes", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: compare javascript export shapes");
        reg("compare_source_to_bundle", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: compare source to bundle");
        reg("compare_web_captures", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: compare web captures");
        reg("compare_web_screenshots", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: compare web screenshots");
        reg("export_web_scripts", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: export web scripts");
        reg("inspect_electron_fuses", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect electron fuses");
        reg("inspect_electron_page", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect electron page");
        reg("inspect_web_event_listeners", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect web event listeners");
        reg("inspect_web_network_capture", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect web network capture");
        reg("inspect_web_page", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect web page");
        reg("list_browser_targets", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list browser targets");
        reg("list_electron_targets", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list electron targets");
        reg("list_javascript_runtime_targets", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list javascript runtime targets");
        reg("observe_javascript_runtime", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: observe javascript runtime");
        reg("observe_web_execution", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: observe web execution");
        reg("observe_web_session", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: observe web session");
        reg("reconcile_javascript_runtime", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: reconcile javascript runtime");
        reg("recover_javascript_sources", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: recover javascript sources");
        reg("trace_javascript_semantics", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: trace javascript semantics");
        reg("trace_web_module_imports", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: trace web module imports");
        reg("trace_web_source_location", CLUSTER_WEB_JAVASCRIPT, ToolInvocation.EFFECT_READ_ONLY, "REA tool: trace web source location");
        // CLUSTER_NETWORK_PACKET (8 tools)
        reg("capture_native_ui_scenario", CLUSTER_NETWORK_PACKET, ToolInvocation.EFFECT_READ_ONLY, "REA tool: capture native ui scenario");
        reg("capture_process_scenario", CLUSTER_NETWORK_PACKET, ToolInvocation.EFFECT_READ_ONLY, "REA tool: capture process scenario");
        reg("decode_signal_recording", CLUSTER_NETWORK_PACKET, ToolInvocation.EFFECT_READ_ONLY, "REA tool: decode signal recording");
        reg("inspect_packet_capture", CLUSTER_NETWORK_PACKET, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect packet capture");
        reg("inspect_packet_fields", CLUSTER_NETWORK_PACKET, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect packet fields");
        reg("inspect_pcap_capture", CLUSTER_NETWORK_PACKET, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect pcap capture");
        reg("inspect_pcap_client", CLUSTER_NETWORK_PACKET, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect pcap client");
        reg("inspect_signal_decoders", CLUSTER_NETWORK_PACKET, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect signal decoders");
        // CLUSTER_RECONSTRUCTION_LEDGER (38 tools)
        reg("build_call_path", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: build call path");
        reg("build_reconstruction_obligation_ledger", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: build reconstruction obligation ledger");
        reg("compare_application_versions", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: compare application versions");
        reg("compare_artifacts", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: compare artifacts");
        reg("compare_bundles", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: compare bundles");
        reg("compare_functions", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: compare functions");
        reg("compare_process_captures", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: compare process captures");
        reg("correlate_static_and_runtime", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: correlate static and runtime");
        reg("current_document", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: current document");
        reg("decode_interface_builder", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: decode interface builder");
        reg("discover_webmcp_tools", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: discover webmcp tools");
        reg("evaluate_reconstruction_coverage", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: evaluate reconstruction coverage");
        reg("export_evidence_bundle", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: export evidence bundle");
        reg("extract_artifact", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: extract artifact");
        reg("extract_firmware", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: extract firmware");
        reg("find_changed_behavior", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: find changed behavior");
        reg("get_call_graph", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: get call graph");
        reg("get_evidence_bundle", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: get evidence bundle");
        reg("get_navigation_context", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: get navigation context");
        reg("get_objc_classes", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: get objc classes");
        reg("get_objc_protocols", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: get objc protocols");
        reg("get_prompt", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: get prompt");
        reg("import_evidence_bundle", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: import evidence bundle");
        reg("inspect_artifact", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect artifact");
        reg("inspect_asset_catalog", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: inspect asset catalog");
        reg("inspect_firmware_regions", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect firmware regions");
        reg("inspect_keyed_archive", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect keyed archive");
        reg("inspect_pe_resources", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect pe resources");
        reg("inspect_plist", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect plist");
        reg("inspect_recorded_crash", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect recorded crash");
        reg("inspect_signature", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect signature");
        reg("list_documents", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list documents");
        reg("list_prompts", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list prompts");
        reg("list_unknowns", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list unknowns");
        reg("record_unknown", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: record unknown");
        reg("update_unknown", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: update unknown");
        reg("verify_reconstruction", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: verify reconstruction");
        reg("verify_unknown_resolution", CLUSTER_RECONSTRUCTION_LEDGER, ToolInvocation.EFFECT_READ_ONLY, "REA tool: verify unknown resolution");
        // CLUSTER_DEBUGGER_BRIDGE (15 tools)
        reg("close_gdb_session", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: close gdb session");
        reg("close_rizin_debug_session", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: close rizin debug session");
        reg("cutter_command", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: cutter command");
        reg("decompile_jeb_item", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: decompile jeb item");
        reg("execute_rizin_command", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_WORKSPACE_MUTATION, "REA tool: execute rizin command");
        reg("gdb_console", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: gdb console");
        reg("gdb_session_status", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: gdb session status");
        reg("inspect_jeb_client", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: inspect jeb client");
        reg("list_cutter_sessions", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list cutter sessions");
        reg("list_jeb_units", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: list jeb units");
        reg("open_jeb_project", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: open jeb project");
        reg("rizin_debug_command", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: rizin debug command");
        reg("rizin_debug_session_status", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_READ_ONLY, "REA tool: rizin debug session status");
        reg("start_gdb_session", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_SYSTEM_MUTATION, "REA tool: start gdb session");
        reg("start_rizin_debug_session", CLUSTER_DEBUGGER_BRIDGE, ToolInvocation.EFFECT_SYSTEM_MUTATION, "REA tool: start rizin debug session");
    }

    public static String normalizeToolName(String name) {
        if (AissistantCoreNative.canUseNative(name)) {
            return AissistantCoreNative.callString("rea-rs", "normalizeToolName", name);
        }
        if (name == null) return "";
        String s = name.trim();
        if (s.startsWith("mcp__rea__")) return s.substring(10);
        if (s.startsWith("rea_")) return s.substring(4);
        return s;
    }

    public static int totalToolCount() {
        if (AissistantCoreNative.isLoaded()) {
            return AissistantCoreNative.callInt("rea-rs", "totalToolCount");
        }
        return TOOLS.size();
    }

    public static boolean hasTool(String name) {
        if (AissistantCoreNative.canUseNative(name)) {
            return AissistantCoreNative.callBoolean("rea-rs", "hasTool", name);
        }
        return TOOLS.containsKey(normalizeToolName(name));
    }

    public static Set<String> allToolNames() {
        return Collections.unmodifiableSet(new HashSet<>(TOOLS.keySet()));
    }

    public static String clusterFor(String name) {
        if (AissistantCoreNative.canUseNative(name)) {
            return AissistantCoreNative.callString("rea-rs", "clusterFor", name);
        }
        ToolMeta meta = TOOLS.get(normalizeToolName(name));
        return meta == null ? "" : meta.cluster;
    }

    public static String effectClassFor(String name) {
        if (AissistantCoreNative.canUseNative(name)) {
            return AissistantCoreNative.callString("rea-rs", "effectClassFor", name);
        }
        ToolMeta meta = TOOLS.get(normalizeToolName(name));
        return meta == null ? ToolInvocation.EFFECT_READ_ONLY : meta.effectClass;
    }

    public static String descriptionFor(String name) {
        if (AissistantCoreNative.canUseNative(name)) {
            return AissistantCoreNative.callString("rea-rs", "descriptionFor", name);
        }
        ToolMeta meta = TOOLS.get(normalizeToolName(name));
        return meta == null ? "" : meta.description;
    }

    public static List<String> toolsForCluster(String cluster) {
        if (AissistantCoreNative.canUseNative(cluster)) {
            return Collections.unmodifiableList(
                    AissistantCoreNative.callStringList("rea-rs", "toolsForCluster", cluster));
        }
        List<String> list = CLUSTER_MAP.get(cluster);
        return list == null ? Collections.<String>emptyList() : Collections.unmodifiableList(list);
    }

    public static JSONObject schemaFor(String name) {
        String norm = normalizeToolName(name);
        ToolMeta meta = TOOLS.get(norm);
        if (meta == null) return null;
        JSONObject def = new JSONObject();
        try {
            def.put("name", "rea_" + norm);
            def.put("description", meta.description);
            JSONObject params = new JSONObject();
            params.put("type", "object");
            JSONObject props = new JSONObject();
            JSONObject target = new JSONObject();
            target.put("type", "string");
            target.put("description", "Target path, symbol, package, or identifier");
            props.put("target", target);
            JSONObject opts = new JSONObject();
            opts.put("type", "object");
            opts.put("description", "Tool-specific option parameters");
            props.put("options", opts);
            params.put("properties", props);
            def.put("parameters", params);
        } catch (JSONException ignored) { }
        return def;
    }
}
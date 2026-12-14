//! REA tool catalog and effect classifications.

use serde_json::Value;

const C_ADB: &str = "android_adb";
const C_BIN: &str = "binary_native";
const C_FRIDA: &str = "dynamic_frida";
const C_MGD: &str = "managed_runtime";
const C_WEB: &str = "web_javascript";
const C_NET: &str = "network_packet";
const C_LEDGER: &str = "reconstruction_ledger";
const C_DBG: &str = "debugger_bridge";

const RO: &str = "READ_ONLY";
const WM: &str = "WORKSPACE_MUTATION";
const SM: &str = "SYSTEM_MUTATION";

const TOOLS: &[(&str, &str, &str)] = &[
    // CLUSTER_ANDROID_ADB (32)
    ("capture_adb_screen", C_ADB, RO),
    ("collect_adb_bugreport", C_ADB, RO),
    ("decode_android_resources", C_ADB, RO),
    ("inspect_adb_client", C_ADB, RO),
    ("inspect_adb_device", C_ADB, RO),
    ("inspect_adb_display", C_ADB, RO),
    ("inspect_adb_package", C_ADB, RO),
    ("inspect_adb_window", C_ADB, RO),
    ("inspect_android_class", C_ADB, RO),
    ("inspect_android_method", C_ADB, RO),
    ("inspect_android_package", C_ADB, RO),
    ("inspect_apktool_client", C_ADB, RO),
    ("install_adb_package", C_ADB, SM),
    ("list_adb_devices", C_ADB, RO),
    ("list_adb_directory", C_ADB, RO),
    ("list_adb_features", C_ADB, RO),
    ("list_adb_packages", C_ADB, RO),
    ("list_adb_processes", C_ADB, RO),
    ("list_adb_services", C_ADB, RO),
    ("project_android_application_graph", C_ADB, RO),
    ("pull_adb_file", C_ADB, RO),
    ("pull_adb_package", C_ADB, RO),
    ("push_adb_file", C_ADB, SM),
    ("read_adb_logcat", C_ADB, RO),
    ("read_adb_setting", C_ADB, RO),
    ("resolve_adb_packages", C_ADB, RO),
    ("search_android_classes", C_ADB, RO),
    ("start_adb_activity", C_ADB, SM),
    ("start_adb_app", C_ADB, SM),
    ("stop_adb_app", C_ADB, SM),
    ("trace_android_references", C_ADB, RO),
    ("uninstall_adb_package", C_ADB, SM),
    // CLUSTER_BINARY_NATIVE (55)
    ("address_name", C_BIN, RO),
    ("address_to_file_offset", C_BIN, RO),
    ("analyze_function", C_BIN, RO),
    ("annotate_native_function", C_BIN, WM),
    ("batch_decompile", C_BIN, RO),
    ("binary_overview", C_BIN, RO),
    ("binary_session", C_BIN, RO),
    ("close_binary", C_BIN, RO),
    ("comment", C_BIN, WM),
    ("current_address", C_BIN, RO),
    ("current_procedure", C_BIN, RO),
    ("demangle_swift", C_BIN, RO),
    ("find_xrefs_to_name", C_BIN, RO),
    ("goto_address", C_BIN, RO),
    ("inline_comment", C_BIN, WM),
    ("inspect_address_context", C_BIN, RO),
    ("inspect_analysis_view", C_BIN, RO),
    ("inspect_binary_layout", C_BIN, RO),
    ("inspect_macho", C_BIN, RO),
    ("inspect_native_api", C_BIN, RO),
    ("inspect_native_data_type", C_BIN, RO),
    ("inspect_native_dispatch_metadata", C_BIN, RO),
    ("inspect_native_instruction", C_BIN, RO),
    ("inspect_native_load_image", C_BIN, WM),
    ("inspect_with_objdump", C_BIN, RO),
    ("list_architectures", C_BIN, RO),
    ("list_bookmarks", C_BIN, RO),
    ("list_names", C_BIN, RO),
    ("list_procedures", C_BIN, RO),
    ("list_segments", C_BIN, RO),
    ("list_strings", C_BIN, RO),
    ("next_address", C_BIN, RO),
    ("open_binary", C_BIN, RO),
    ("prev_address", C_BIN, RO),
    ("procedure_address", C_BIN, RO),
    ("procedure_assembly", C_BIN, RO),
    ("procedure_callees", C_BIN, RO),
    ("procedure_callers", C_BIN, RO),
    ("procedure_info", C_BIN, RO),
    ("procedure_pseudo_code", C_BIN, RO),
    ("procedure_references", C_BIN, RO),
    ("read_bytes", C_BIN, RO),
    ("read_function_instructions", C_BIN, RO),
    ("resolve_containing_procedure", C_BIN, RO),
    ("resolve_native_call_targets", C_BIN, RO),
    ("search_bytes", C_BIN, RO),
    ("search_procedures", C_BIN, RO),
    ("search_strings", C_BIN, RO),
    ("set_address_name", C_BIN, WM),
    ("set_addresses_names", C_BIN, WM),
    ("set_bookmark", C_BIN, WM),
    ("set_comment", C_BIN, WM),
    ("set_inline_comment", C_BIN, WM),
    ("unset_bookmark", C_BIN, WM),
    ("xrefs", C_BIN, RO),
    // CLUSTER_DYNAMIC_FRIDA (17)
    ("close_frida_session", C_FRIDA, RO),
    ("frida_session_status", C_FRIDA, RO),
    ("instrument_with_frida", C_FRIDA, RO),
    ("list_frida_devices", C_FRIDA, RO),
    ("list_frida_processes", C_FRIDA, RO),
    ("load_frida_script", C_FRIDA, WM),
    ("observe_native_calls", C_FRIDA, RO),
    ("observe_native_ui", C_FRIDA, RO),
    ("resume_frida_session", C_FRIDA, RO),
    ("start_frida_session", C_FRIDA, SM),
    ("trace_application_feature", C_FRIDA, RO),
    ("trace_call_path", C_FRIDA, RO),
    ("trace_dylib_resolution", C_FRIDA, RO),
    ("trace_feature", C_FRIDA, RO),
    ("trace_native_ui_action", C_FRIDA, RO),
    ("trace_native_values", C_FRIDA, RO),
    ("unload_frida_script", C_FRIDA, WM),
    // CLUSTER_MANAGED_RUNTIME (18)
    ("analyze_swift_types", C_MGD, RO),
    ("compare_managed_members", C_MGD, RO),
    ("compare_wasm_interfaces", C_MGD, RO),
    ("identify_flutter_build", C_MGD, RO),
    ("import_managed_reconstruction", C_MGD, WM),
    ("inspect_dart_aot", C_MGD, RO),
    ("inspect_evm_interface", C_MGD, RO),
    ("inspect_go_binary", C_MGD, RO),
    ("inspect_managed_artifact", C_MGD, RO),
    ("inspect_managed_members", C_MGD, RO),
    ("inspect_managed_native_boundaries", C_MGD, RO),
    ("inspect_rust_binary", C_MGD, RO),
    ("inspect_sqlite_database", C_MGD, RO),
    ("inspect_wasm_artifact", C_MGD, RO),
    ("project_apple_application_graph", C_MGD, RO),
    ("project_harmony_application_graph", C_MGD, RO),
    ("project_managed_application_graph", C_MGD, RO),
    ("verify_managed_native_boundaries", C_MGD, RO),
    // CLUSTER_WEB_JAVASCRIPT (26)
    ("analyze_javascript_application", C_WEB, RO),
    ("analyze_web_bundle", C_WEB, RO),
    ("capture_browser_scenario", C_WEB, RO),
    ("capture_electron_scenario", C_WEB, RO),
    ("capture_web_screenshot", C_WEB, RO),
    ("compare_javascript_export_shapes", C_WEB, WM),
    ("compare_source_to_bundle", C_WEB, RO),
    ("compare_web_captures", C_WEB, RO),
    ("compare_web_screenshots", C_WEB, RO),
    ("export_web_scripts", C_WEB, WM),
    ("inspect_electron_fuses", C_WEB, RO),
    ("inspect_electron_page", C_WEB, RO),
    ("inspect_web_event_listeners", C_WEB, RO),
    ("inspect_web_network_capture", C_WEB, RO),
    ("inspect_web_page", C_WEB, RO),
    ("list_browser_targets", C_WEB, RO),
    ("list_electron_targets", C_WEB, RO),
    ("list_javascript_runtime_targets", C_WEB, RO),
    ("observe_javascript_runtime", C_WEB, RO),
    ("observe_web_execution", C_WEB, RO),
    ("observe_web_session", C_WEB, RO),
    ("reconcile_javascript_runtime", C_WEB, RO),
    ("recover_javascript_sources", C_WEB, RO),
    ("trace_javascript_semantics", C_WEB, RO),
    ("trace_web_module_imports", C_WEB, RO),
    ("trace_web_source_location", C_WEB, RO),
    // CLUSTER_NETWORK_PACKET (8)
    ("capture_native_ui_scenario", C_NET, RO),
    ("capture_process_scenario", C_NET, RO),
    ("decode_signal_recording", C_NET, RO),
    ("inspect_packet_capture", C_NET, RO),
    ("inspect_packet_fields", C_NET, RO),
    ("inspect_pcap_capture", C_NET, RO),
    ("inspect_pcap_client", C_NET, RO),
    ("inspect_signal_decoders", C_NET, RO),
    // CLUSTER_RECONSTRUCTION_LEDGER (38)
    ("build_call_path", C_LEDGER, RO),
    ("build_reconstruction_obligation_ledger", C_LEDGER, RO),
    ("compare_application_versions", C_LEDGER, RO),
    ("compare_artifacts", C_LEDGER, RO),
    ("compare_bundles", C_LEDGER, RO),
    ("compare_functions", C_LEDGER, RO),
    ("compare_process_captures", C_LEDGER, RO),
    ("correlate_static_and_runtime", C_LEDGER, RO),
    ("current_document", C_LEDGER, RO),
    ("decode_interface_builder", C_LEDGER, RO),
    ("discover_webmcp_tools", C_LEDGER, RO),
    ("evaluate_reconstruction_coverage", C_LEDGER, RO),
    ("export_evidence_bundle", C_LEDGER, WM),
    ("extract_artifact", C_LEDGER, RO),
    ("extract_firmware", C_LEDGER, RO),
    ("find_changed_behavior", C_LEDGER, RO),
    ("get_call_graph", C_LEDGER, RO),
    ("get_evidence_bundle", C_LEDGER, RO),
    ("get_navigation_context", C_LEDGER, RO),
    ("get_objc_classes", C_LEDGER, RO),
    ("get_objc_protocols", C_LEDGER, RO),
    ("get_prompt", C_LEDGER, RO),
    ("import_evidence_bundle", C_LEDGER, WM),
    ("inspect_artifact", C_LEDGER, RO),
    ("inspect_asset_catalog", C_LEDGER, WM),
    ("inspect_firmware_regions", C_LEDGER, RO),
    ("inspect_keyed_archive", C_LEDGER, RO),
    ("inspect_pe_resources", C_LEDGER, RO),
    ("inspect_plist", C_LEDGER, RO),
    ("inspect_recorded_crash", C_LEDGER, RO),
    ("inspect_signature", C_LEDGER, RO),
    ("list_documents", C_LEDGER, RO),
    ("list_prompts", C_LEDGER, RO),
    ("list_unknowns", C_LEDGER, RO),
    ("record_unknown", C_LEDGER, WM),
    ("update_unknown", C_LEDGER, WM),
    ("verify_reconstruction", C_LEDGER, RO),
    ("verify_unknown_resolution", C_LEDGER, RO),
    // CLUSTER_DEBUGGER_BRIDGE (15)
    ("close_gdb_session", C_DBG, RO),
    ("close_rizin_debug_session", C_DBG, RO),
    ("cutter_command", C_DBG, RO),
    ("decompile_jeb_item", C_DBG, RO),
    ("execute_rizin_command", C_DBG, WM),
    ("gdb_console", C_DBG, RO),
    ("gdb_session_status", C_DBG, RO),
    ("inspect_jeb_client", C_DBG, RO),
    ("list_cutter_sessions", C_DBG, RO),
    ("list_jeb_units", C_DBG, RO),
    ("open_jeb_project", C_DBG, RO),
    ("rizin_debug_command", C_DBG, RO),
    ("rizin_debug_session_status", C_DBG, RO),
    ("start_gdb_session", C_DBG, SM),
    ("start_rizin_debug_session", C_DBG, SM),
];

fn normalize(name: Option<&str>) -> String {
    let Some(raw) = name else {
        return String::new();
    };
    let s = raw.trim_matches(|c: char| c <= '\u{0020}');
    if let Some(rest) = s.strip_prefix("mcp__rea__") {
        rest.to_string()
    } else if let Some(rest) = s.strip_prefix("rea_") {
        rest.to_string()
    } else {
        s.to_string()
    }
}

fn find_tool(norm: &str) -> Option<&'static (&'static str, &'static str, &'static str)> {
    TOOLS.iter().find(|&&(n, _, _)| n == norm)
}

/// Port of `normalizeToolName` (`app-src/src/com/aissistant/app/rea/ReaToolRegistry.java:286`).
pub fn normalize_tool_name(name: Option<String>) -> Result<String, String> {
    Ok(normalize(name.as_deref()))
}

/// Port of `totalToolCount` (`app-src/src/com/aissistant/app/rea/ReaToolRegistry.java:294`).
pub fn total_tool_count() -> Result<i64, String> {
    Ok(TOOLS.len() as i64)
}

/// Port of `hasTool` (`app-src/src/com/aissistant/app/rea/ReaToolRegistry.java:298`).
pub fn has_tool(name: Option<String>) -> Result<bool, String> {
    let norm = normalize(name.as_deref());
    Ok(find_tool(&norm).is_some())
}

/// Port of `clusterFor` (`app-src/src/com/aissistant/app/rea/ReaToolRegistry.java:306`).
pub fn cluster_for(name: Option<String>) -> Result<String, String> {
    let norm = normalize(name.as_deref());
    Ok(find_tool(&norm)
        .map(|t| t.1.to_string())
        .unwrap_or_default())
}

/// Port of `effectClassFor` (`app-src/src/com/aissistant/app/rea/ReaToolRegistry.java:311`).
pub fn effect_class_for(name: Option<String>) -> Result<String, String> {
    let norm = normalize(name.as_deref());
    Ok(find_tool(&norm)
        .map(|t| t.2.to_string())
        .unwrap_or_else(|| RO.to_string()))
}

/// Port of `descriptionFor` (`app-src/src/com/aissistant/app/rea/ReaToolRegistry.java:316`).
pub fn description_for(name: Option<String>) -> Result<String, String> {
    let norm = normalize(name.as_deref());
    Ok(find_tool(&norm)
        .map(|t| format!("REA tool: {}", t.0.replace('_', " ")))
        .unwrap_or_default())
}

/// Port of `toolsForCluster` (`app-src/src/com/aissistant/app/rea/ReaToolRegistry.java:321`).
pub fn tools_for_cluster(cluster: Option<String>) -> Result<Vec<String>, String> {
    let Some(c) = cluster else {
        return Ok(Vec::new());
    };
    Ok(TOOLS
        .iter()
        .filter(|&&(_, cl, _)| cl == c)
        .map(|&(n, _, _)| n.to_string())
        .collect())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "normalizeToolName" => {
            let out = normalize_tool_name(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "totalToolCount" => {
            let out = total_tool_count()?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "hasTool" => {
            let out = has_tool(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "clusterFor" => {
            let out = cluster_for(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "effectClassFor" => {
            let out = effect_class_for(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "descriptionFor" => {
            let out = description_for(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "toolsForCluster" => {
            let out = tools_for_cluster(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn registry_counts_and_clusters_match() {
        assert_eq!(total_tool_count().unwrap(), 209);
        assert_eq!(
            tools_for_cluster(Some(C_ADB.to_string())).unwrap().len(),
            32
        );
        assert_eq!(
            tools_for_cluster(Some(C_BIN.to_string())).unwrap().len(),
            55
        );
        assert_eq!(
            tools_for_cluster(Some(C_FRIDA.to_string())).unwrap().len(),
            17
        );
        assert_eq!(
            tools_for_cluster(Some(C_MGD.to_string())).unwrap().len(),
            18
        );
        assert_eq!(
            tools_for_cluster(Some(C_WEB.to_string())).unwrap().len(),
            26
        );
        assert_eq!(tools_for_cluster(Some(C_NET.to_string())).unwrap().len(), 8);
        assert_eq!(
            tools_for_cluster(Some(C_LEDGER.to_string())).unwrap().len(),
            38
        );
        assert_eq!(
            tools_for_cluster(Some(C_DBG.to_string())).unwrap().len(),
            15
        );
    }

    #[test]
    fn normalization_and_lookup() {
        assert_eq!(
            normalize_tool_name(Some("  mcp__rea__inspect_android_package ".to_string())).unwrap(),
            "inspect_android_package"
        );
        assert_eq!(
            normalize_tool_name(Some("rea_instrument_with_frida".to_string())).unwrap(),
            "instrument_with_frida"
        );
        assert!(has_tool(Some("rea_start_frida_session".to_string())).unwrap());
        assert_eq!(
            effect_class_for(Some("rea_start_frida_session".to_string())).unwrap(),
            SM
        );
        assert_eq!(effect_class_for(Some("unknown".to_string())).unwrap(), RO);
        assert_eq!(
            description_for(Some("open_binary".to_string())).unwrap(),
            "REA tool: open binary"
        );
    }
}

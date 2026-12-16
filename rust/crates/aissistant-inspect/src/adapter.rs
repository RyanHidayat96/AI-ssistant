//! Inspection target invocation adapter helpers.

use serde_json::{Value, json};

const LIFT_KEYS: &[&str] = &[
    "class",
    "class_name",
    "className",
    "method",
    "method_name",
    "methodName",
    "query",
    "keyword",
    "keywords",
    "q",
    "symbol",
    "apk",
    "path",
    "package",
    "script",
    "template",
    "duration_sec",
    "spawn",
    "limit",
    "filter",
];

/// Port of `launchesTargetApp` (`app-src/src/com/aissistant/app/inspect/adapter/InspectToolAdapter.java`).
pub fn launches_target_app(raw_tool: Option<String>) -> Result<bool, String> {
    let Some(raw) = raw_tool else {
        return Ok(false);
    };
    let s = raw.trim_matches(|c: char| c <= '\u{0020}');
    let norm = s.strip_prefix("mcp__inspect__").unwrap_or(s);
    Ok(norm == "start_adb_activity")
}

/// Returns the OpenAI function tool schema for `inspect_dispatch`.
pub fn adapter_tool_definition() -> Value {
    json!({
        "type": "function",
        "function": {
            "name": "inspect_dispatch",
            "description": "Execute on-device inspection tools: Android package audit, ELF/DEX disassembly, Frida dynamic hooks, Flutter/Go/WASM analysis, PCAP packet dissection, and reconstruction ledger.",
            "parameters": {
                "type": "object",
                "properties": {
                    "tool": {
                        "type": "string",
                        "description": "Inspection tool name (e.g. inspect_android_package, open_binary, start_frida_session, inspect_wasm_artifact, inspect_pcap_capture, build_reconstruction_obligation_ledger)"
                    },
                    "target": {
                        "type": "string",
                        "description": "Target path, package name, symbol, or identifier"
                    },
                    "options": {
                        "type": "object",
                        "description": "Structured parameters for the tool"
                    }
                },
                "required": ["tool"],
                "additionalProperties": false
            }
        }
    })
}

pub fn adapter_unavailable(tool_name: &str, cluster: &str, reason: &str) -> Value {
    json!({
        "status": "UNAVAILABLE",
        "tool": tool_name,
        "cluster": cluster,
        "reason": reason
    })
}

pub fn adapter_execute_direct(raw_tool: &str, _target: &str) -> Value {
    let norm = crate::registry::normalize_tool_name(Some(raw_tool.to_string())).unwrap_or_default();
    if norm.is_empty() || !crate::registry::has_tool(Some(norm.clone())).unwrap_or(false) {
        return adapter_unavailable(&norm, "", "Tool is not recognized in inspection catalog");
    }
    let cluster = crate::registry::cluster_for(Some(norm.clone())).unwrap_or_default();
    adapter_unavailable(
        &norm,
        &cluster,
        "Use capability-checked inspection dispatch",
    )
}

fn looks_like_file_or_package_target(value: &str) -> bool {
    let v = value.trim();
    if v.is_empty() {
        return false;
    }
    v.starts_with('/')
        || v.ends_with(".apk")
        || v.ends_with(".dex")
        || v.ends_with(".zip")
        || v.ends_with(".so")
}

fn opt_str(obj: &Value, keys: &[&str]) -> String {
    for &k in keys {
        if let Some(s) = obj.get(k).and_then(Value::as_str) {
            let trimmed = s.trim();
            if !trimmed.is_empty() {
                return trimmed.to_string();
            }
        }
    }
    String::new()
}

fn requires_root_shell(tool: &str, target_is_file: bool) -> bool {
    if tool == "inspect_android_package" || tool == "inspect_adb_package" {
        return !target_is_file;
    }
    matches!(
        tool,
        "list_adb_packages"
            | "resolve_adb_packages"
            | "inspect_adb_device"
            | "inspect_adb_display"
            | "inspect_adb_window"
            | "start_adb_activity"
            | "stop_adb_app"
    )
}

fn supported_by_public_android_api(tool: &str) -> bool {
    matches!(
        tool,
        "list_adb_packages"
            | "resolve_adb_packages"
            | "inspect_android_package"
            | "inspect_adb_package"
            | "inspect_adb_device"
            | "inspect_adb_display"
            | "inspect_adb_window"
            | "start_adb_activity"
    )
}

/// Normalizes options, lifts top-level argument keys, enforces `DeviceCapabilities`,
/// and returns either a terminal text/JSON response or a structured dispatch plan.
pub fn adapter_prepare_execution(
    args: Option<&Value>,
    target_is_file: bool,
    has_root: bool,
    has_frida: bool,
) -> Value {
    adapter_prepare_execution_with_public_api(args, target_is_file, has_root, has_frida, false)
}

pub fn adapter_prepare_execution_with_public_api(
    args: Option<&Value>,
    target_is_file: bool,
    has_root: bool,
    has_frida: bool,
    has_public_api: bool,
) -> Value {
    let Some(args) = args.filter(|v| v.is_object()) else {
        return json!({
            "action": "return_text",
            "text": "[INSPECT ERROR: Missing arguments]"
        });
    };

    let raw_tool = opt_str(args, &["tool", "name"]);
    let tool = crate::registry::normalize_tool_name(Some(raw_tool)).unwrap_or_default();
    if tool.is_empty() {
        return json!({
            "action": "return_text",
            "text": "[INSPECT ERROR: Tool name not specified]"
        });
    }
    if !crate::registry::has_tool(Some(tool.clone())).unwrap_or(false) {
        return json!({
            "action": "return_text",
            "text": format!("[INSPECT ERROR: Tool '{tool}' is not recognized in inspection catalog]")
        });
    }

    let target = opt_str(args, &["target"]);
    let mut merged = match args.get("options").and_then(Value::as_object) {
        Some(map) => map.clone(),
        None => serde_json::Map::new(),
    };
    for &k in LIFT_KEYS {
        if !merged.contains_key(k)
            && let Some(val) = args.get(k)
        {
            merged.insert(k.to_string(), val.clone());
        }
    }
    let options = Value::Object(merged);
    let cluster = crate::registry::cluster_for(Some(tool.clone())).unwrap_or_default();

    if cluster == "dynamic_frida" && (!has_root || !has_frida) {
        return json!({
            "action": "return_json",
            "result": adapter_unavailable(
                &tool,
                &cluster,
                "Dynamic Frida runtime unavailable: requires root and frida-inject native binary (install via agent_tool_setup)"
            )
        });
    }

    if requires_root_shell(&tool, target_is_file)
        && !has_root
        && !(has_public_api && supported_by_public_android_api(&tool))
    {
        return json!({
            "action": "return_json",
            "result": adapter_unavailable(
                &tool,
                &cluster,
                "Required capability missing: root_shell"
            )
        });
    }

    let mut class_name = opt_str(&options, &["class", "class_name", "className"]);
    if class_name.is_empty() && !looks_like_file_or_package_target(&target) {
        class_name = target.clone();
    }
    let method_name = opt_str(&options, &["method", "method_name", "methodName", "name"]);

    let mut search_query = opt_str(&options, &["query", "keyword", "q"]);
    if search_query.is_empty()
        && let Some(arr) = options.get("keywords").and_then(Value::as_array)
        && let Some(first) = arr.first().and_then(Value::as_str)
    {
        search_query = first.trim().to_string();
    }
    if search_query.is_empty() && !target.ends_with(".apk") && !target.contains('/') {
        search_query = target.clone();
    }

    let mut trace_query = opt_str(&options, &["query", "symbol", "keyword", "q"]);
    if trace_query.is_empty() {
        let cls_only = opt_str(&options, &["class", "class_name", "className"]);
        if !cls_only.is_empty() && !method_name.is_empty() {
            trace_query = format!("{cls_only}.{method_name}");
        } else if !cls_only.is_empty() {
            trace_query = cls_only;
        } else if !method_name.is_empty() {
            trace_query = method_name.clone();
        } else if !looks_like_file_or_package_target(&target) {
            trace_query = target.clone();
        }
    }

    json!({
        "action": "dispatch",
        "tool": tool,
        "cluster": cluster,
        "target": target,
        "options": options,
        "class_name": class_name,
        "method_name": method_name,
        "search_query": search_query,
        "trace_query": trace_query
    })
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "launchesTargetApp" => {
            let out = launches_target_app(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "adapterToolDefinition" => Ok(Value::String(adapter_tool_definition().to_string())),
        "adapterUnavailable" => {
            let tool: Option<String> = crate::codec::arg(args, 0)?;
            let cluster: Option<String> = crate::codec::arg(args, 1)?;
            let reason: Option<String> = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                adapter_unavailable(
                    tool.as_deref().unwrap_or(""),
                    cluster.as_deref().unwrap_or(""),
                    reason.as_deref().unwrap_or(""),
                )
                .to_string(),
            ))
        }
        "adapterExecuteDirect" => {
            let tool: Option<String> = crate::codec::arg(args, 0)?;
            let target: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                adapter_execute_direct(
                    tool.as_deref().unwrap_or(""),
                    target.as_deref().unwrap_or(""),
                )
                .to_string(),
            ))
        }
        "adapterPrepareExecution" => {
            let args_json: Option<String> = crate::codec::arg(args, 0)?;
            let target_is_file: bool = crate::codec::arg(args, 1)?;
            let has_root: bool = crate::codec::arg(args, 2)?;
            let has_frida: bool = crate::codec::arg(args, 3)?;
            let has_public_api: bool = args.get(4).and_then(Value::as_bool).unwrap_or(false);
            let parsed_args = args_json
                .as_deref()
                .and_then(|s| serde_json::from_str::<Value>(s).ok());
            Ok(Value::String(
                adapter_prepare_execution_with_public_api(
                    parsed_args.as_ref(),
                    target_is_file,
                    has_root,
                    has_frida,
                    has_public_api,
                )
                .to_string(),
            ))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn launches_target_app_variants() {
        assert!(launches_target_app(Some("start_adb_activity".to_string())).unwrap());
        assert!(launches_target_app(Some("mcp__inspect__start_adb_activity".to_string())).unwrap());
        assert!(
            launches_target_app(Some("  mcp__inspect__start_adb_activity ".to_string())).unwrap()
        );
        assert!(!launches_target_app(Some("stop_adb_app".to_string())).unwrap());
        assert!(!launches_target_app(None).unwrap());
    }

    #[test]
    fn prepare_execution_checks_caps_and_aliases() {
        let def = adapter_tool_definition();
        assert_eq!(def["function"]["name"], "inspect_dispatch");
        assert_eq!(def["function"]["parameters"]["additionalProperties"], false);

        let list_pkgs = json!({"tool": "list_adb_packages"});
        let res = adapter_prepare_execution(Some(&list_pkgs), false, false, false);
        assert_eq!(res["action"], "return_json");
        assert!(
            res["result"]["reason"]
                .as_str()
                .unwrap()
                .contains("root_shell")
        );

        let trace = json!({
            "tool": "trace_android_references",
            "target": "/tmp/sample.apk",
            "class": "com.example.Paywall",
            "method": "checkVip"
        });
        let trace_res = adapter_prepare_execution(Some(&trace), false, false, false);
        assert_eq!(trace_res["action"], "dispatch");
        assert_eq!(trace_res["trace_query"], "com.example.Paywall.checkVip");

        let direct = adapter_execute_direct("start_adb_activity", "com.test/.MainActivity");
        assert_eq!(direct["status"], "UNAVAILABLE");
        assert_eq!(
            direct["reason"],
            "Use capability-checked inspection dispatch"
        );

        let public_pkgs =
            adapter_prepare_execution_with_public_api(Some(&list_pkgs), false, false, false, true);
        assert_eq!(public_pkgs["action"], "dispatch");

        let public_stop = adapter_prepare_execution_with_public_api(
            Some(&json!({"tool": "stop_adb_app", "target": "com.example"})),
            false,
            false,
            false,
            true,
        );
        assert_eq!(public_stop["action"], "return_json");
        assert!(
            public_stop["result"]["reason"]
                .as_str()
                .unwrap()
                .contains("root_shell")
        );
    }
}

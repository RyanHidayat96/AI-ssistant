//! Task step side-effect classification.

use serde_json::Value;

use regex::Regex;
use std::sync::OnceLock;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn normalize_policy(text: Option<&str>) -> String {
    match text {
        None => String::new(),
        Some(t) => java_trim(&t.to_lowercase().replace('\u{2019}', "'")).to_string(),
    }
}

fn normalize_rea_tool(name: Option<&str>) -> String {
    let Some(raw) = name else {
        return String::new();
    };
    let s = java_trim(raw);
    if let Some(rest) = s.strip_prefix("mcp__rea__") {
        rest.to_string()
    } else if let Some(rest) = s.strip_prefix("rea_") {
        rest.to_string()
    } else {
        s.to_string()
    }
}

fn is_rea_system_mutation(action: Option<&str>) -> bool {
    let norm = normalize_rea_tool(action);
    matches!(
        norm.as_str(),
        "install_adb_package"
            | "push_adb_file"
            | "start_adb_activity"
            | "start_adb_app"
            | "stop_adb_app"
            | "uninstall_adb_package"
            | "start_frida_session"
            | "start_gdb_session"
            | "start_rizin_debug_session"
    )
}

fn shell_change_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:cp|mv|sed\s+-i|patch|apply|install|uninstall|mkdir|rm|chmod|chown|settings\s+put|setprop)\b").unwrap())
}
fn shell_transform_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:gradle|javac|kotlinc|make|cmake|ninja|apktool|jadx|baksmali|smali|zipalign|apksigner)\b").unwrap())
}
fn shell_verify_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\b(?:test|diff|cmp|sha(?:1|256)?sum|md5sum|file|wc)\b").unwrap()
    })
}
fn shell_operate_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:am\s+start|input|monkey)\b").unwrap())
}
fn shell_toolchain_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:agent_tool_(?:find|list|require|acquire|register)|command -v|which|type)\b").unwrap())
}
fn shell_observe_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:dumpsys|logcat|getprop|uiautomator|screencap|ps|pidof|pm\s+(?:path|dump|list))\b").unwrap())
}
fn shell_inspect_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s-u)\b(?:grep|rg|ag|find|strings|readelf|objdump|dexdump|sed|awk|cat|head|tail)\b",
        )
        .unwrap()
    })
}

fn shell_phase(command: Option<&str>) -> &'static str {
    let low = normalize_policy(command);
    if shell_change_re().is_match(&low) {
        return "change";
    }
    if shell_transform_re().is_match(&low) {
        return "transform";
    }
    if shell_verify_re().is_match(&low) {
        return "verify";
    }
    if shell_operate_re().is_match(&low) {
        return "operate";
    }
    if shell_toolchain_re().is_match(&low) {
        return "toolchain";
    }
    if shell_observe_re().is_match(&low) {
        return "observe";
    }
    if shell_inspect_re().is_match(&low) {
        return "inspect";
    }
    "shell"
}

/// Port of `mayHaveSideEffect` (`app-src/src/com/aissistant/app/runtime/TaskStepController.java:345`).
pub fn may_have_side_effect(
    tool_name: Option<String>,
    action: Option<String>,
) -> Result<bool, String> {
    let name = match tool_name.as_deref().map(java_trim) {
        Some(s) if !s.is_empty() => s,
        _ => "tool",
    };
    if name == "rea_dispatch" {
        return Ok(is_rea_system_mutation(action.as_deref()));
    }
    if name == "run_shell" {
        let phase = shell_phase(action.as_deref());
        return Ok(!matches!(
            phase,
            "observe" | "inspect" | "verify" | "toolchain"
        ));
    }
    Ok(!matches!(
        name,
        "observe_app"
            | "read_file"
            | "glob_files"
            | "grep_files"
            | "delegate_explore"
            | "team_board_read"
            | "team_wait"
            | "list_skills"
            | "list_capabilities"
            | "read_skill"
            | "read_reference"
            | "search_reference"
            | "read_evidence"
            | "list_evidence"
            | "read_learnings"
            | "save_checkpoint"
            | "save_learning"
    ))
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "mayHaveSideEffect" => {
            let out =
                may_have_side_effect(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

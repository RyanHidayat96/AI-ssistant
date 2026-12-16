use regex::Regex;
use serde_json::Value;
use std::sync::OnceLock;

fn valid_name_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[a-z0-9_-]{1,24}$").ok())
        .as_ref()
}

fn mutating_shell_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s).*\b(?:rm|mv|cp|mkdir|rmdir|touch|chmod|chown|chgrp|ln|tee|dd|sed\s+-i|install|uninstall|am\s|pm\s+(?:install|uninstall|clear|disable|enable)|kill|pkill|setenforce|setprop|reboot|su\s+-c)\b.*",
        )
        .ok()
    })
    .as_ref()
}

fn benign_shell_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s)^\s*(?:(?:/system/bin/|/system/xbin/)?(?:uname|arch|id|whoami|pwd|ls|cat|head|tail|find|grep|wc|stat|file|ps|pidof|getprop|getenforce|dumpsys|pm\s+(?:list|path|dump)|df|free|uptime|date|md5sum|sha(?:1|256)?sum|xxd|od|which|command\s+-v|echo))\b.*",
        )
        .ok()
    })
    .as_ref()
}

pub fn normalize_role(role: Option<String>) -> String {
    let low = role.as_deref().unwrap_or("").trim().to_lowercase();
    if low == "explore" || low == "researcher" {
        "explore".to_string()
    } else if low == "verifier" || low == "reviewer" {
        "verifier".to_string()
    } else {
        "worker".to_string()
    }
}

pub fn validate_spawn_args(name: Option<String>, brief: Option<String>) -> String {
    let clean_name = name.as_deref().unwrap_or("").trim().to_lowercase();
    let clean_brief = brief.as_deref().unwrap_or("").trim();
    if clean_name.is_empty() || !valid_name_re().is_some_and(|re| re.is_match(&clean_name)) {
        return "[TEAM_ERROR: teammate name must match [a-z0-9_-]{1,24}]".to_string();
    }
    if clean_name == "coordinator" || clean_name == "lead" || clean_name == "all" {
        return format!("[TEAM_ERROR: teammate name '{clean_name}' is reserved]");
    }
    if clean_brief.is_empty() {
        return "[TEAM_ERROR: brief is required for spawn_teammate]".to_string();
    }
    String::new()
}

pub fn is_benign_read_only_shell(cmd: Option<String>) -> bool {
    let Some(raw) = cmd else {
        return false;
    };
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return false;
    }
    let low = trimmed.to_lowercase();
    if low.contains('>') || low.contains("<<") {
        return false;
    }
    if mutating_shell_re().is_some_and(|re| re.is_match(&low)) {
        return false;
    }
    benign_shell_re().is_some_and(|re| re.is_match(&low))
}

pub fn check_teammate_tool_guard(
    read_only: bool,
    role: Option<String>,
    tool_name: Option<String>,
    args_json: Option<String>,
) -> String {
    let tname = tool_name.as_deref().unwrap_or("").trim();
    if matches!(
        tname,
        "spawn_teammate" | "team_wait" | "team_interrupt" | "delegate_explore"
    ) {
        return format!("[TEAM_GUARD: recursive '{tname}' is disabled inside a teammate]");
    }
    if !read_only {
        return String::new();
    }

    let args: Option<Value> = args_json
        .as_deref()
        .filter(|s| !s.trim().is_empty() && s.trim() != "null")
        .and_then(|s| serde_json::from_str(s).ok());

    let blocked = if tname == "inspect_dispatch" {
        let inspect_op = args
            .as_ref()
            .and_then(|a| {
                a.get("tool")
                    .and_then(Value::as_str)
                    .or_else(|| a.get("op").and_then(Value::as_str))
            })
            .unwrap_or("")
            .to_lowercase();
        inspect_op.contains("install")
            || inspect_op.contains("patch")
            || inspect_op.contains("start_adb")
            || inspect_op.contains("stop_adb")
            || inspect_op.contains("frida")
            || inspect_op.contains("reboot")
            || inspect_op.contains("delete")
            || inspect_op.contains("write")
    } else if matches!(
        tname,
        "edit_file" | "write_file" | "revert_file" | "act_app" | "scroll_app"
    ) {
        true
    } else if tname == "run_shell" {
        let cmd = args
            .as_ref()
            .and_then(|a| a.get("command").and_then(Value::as_str))
            .unwrap_or("")
            .to_string();
        !is_benign_read_only_shell(Some(cmd.clone()))
            && aissistant_runtime::step::may_have_side_effect(
                Some("run_shell".to_string()),
                Some(cmd),
            )
            .unwrap_or(true)
    } else {
        aissistant_runtime::step::may_have_side_effect(
            Some(tname.to_string()),
            Some(tname.to_string()),
        )
        .unwrap_or(true)
    };

    if blocked {
        format!(
            "[TEAM_READONLY: '{tname}' mutation blocked for role={}]",
            role.unwrap_or_default()
        )
    } else {
        String::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn readonly_guard_blocks_mutations_and_permits_safe_inspections() {
        assert!(
            !check_teammate_tool_guard(
                true,
                Some("explore".into()),
                Some("spawn_teammate".into()),
                None
            )
            .is_empty()
        );

        assert!(
            check_teammate_tool_guard(
                true,
                Some("explore".into()),
                Some("run_shell".into()),
                Some(r#"{"command":"uname -m"}"#.into())
            )
            .is_empty()
        );

        assert!(
            check_teammate_tool_guard(
                true,
                Some("explore".into()),
                Some("run_shell".into()),
                Some(r#"{"command":"rm -rf /tmp/x"}"#.into())
            )
            .contains("TEAM_READONLY")
        );

        assert!(
            check_teammate_tool_guard(
                true,
                Some("explore".into()),
                Some("inspect_dispatch".into()),
                Some(r#"{"tool":"inspect_android_class"}"#.into())
            )
            .is_empty()
        );

        assert!(
            check_teammate_tool_guard(
                true,
                Some("explore".into()),
                Some("inspect_dispatch".into()),
                Some(r#"{"tool":"install_adb_package"}"#.into())
            )
            .contains("TEAM_READONLY")
        );
    }
}

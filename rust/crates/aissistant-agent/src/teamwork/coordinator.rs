//! Pure coordination formatting, routing, recursive guard, and snapshot verdict logic
//! for `AgentTeamCoordinator`.

use serde_json::{Value, json};

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn utf16_cut(s: &str, max_u16: usize) -> Option<String> {
    let units: Vec<u16> = s.encode_utf16().collect();
    if units.len() <= max_u16 {
        return None;
    }
    let mut cut = max_u16;
    if cut > 0 && (0xD800..=0xDBFF).contains(&units[cut - 1]) {
        cut -= 1;
    }
    Some(String::from_utf16_lossy(&units[..cut]))
}

pub fn coord_snippet(text: Option<&str>, max_len: i64) -> String {
    let Some(t) = text else {
        return String::new();
    };
    let replaced = t.replace('\n', " ");
    let clean = java_trim(&replaced);
    if max_len >= 0
        && let Some(prefix) = utf16_cut(clean, max_len as usize)
    {
        return format!("{prefix}...");
    }
    clean.to_string()
}

pub fn coord_is_recursive_tool(tool_name: Option<&str>) -> bool {
    matches!(
        tool_name,
        Some("spawn_teammate" | "team_wait" | "team_interrupt" | "delegate_explore")
    )
}

pub fn coord_snapshot_succeeded(
    done: bool,
    state_name: Option<&str>,
    summary: Option<&str>,
) -> bool {
    let st = state_name.unwrap_or("");
    let s = summary.unwrap_or("");
    done && st != "FAILED"
        && st != "INTERRUPTED"
        && !s.starts_with("[TEAMMATE_MAX_TURNS:")
        && !s.starts_with("[MODEL ERROR:")
        && !s.starts_with("[CANCELLED]")
        && !s.starts_with("[INTERRUPTED")
        && !s.starts_with("[FAILED:")
        && !s.starts_with("[STILL_RUNNING:")
}

pub fn coord_render_roster(teammates: &[Value], max_total_turns: i64) -> String {
    let mut sb = String::from("TEAM ROSTER:\n- lead [running] -- coordinator\n");
    for t in teammates {
        let name = t.get("name").and_then(Value::as_str).unwrap_or("");
        let role = t.get("role").and_then(Value::as_str).unwrap_or("");
        let state = t
            .get("state")
            .and_then(Value::as_str)
            .unwrap_or("idle")
            .to_ascii_lowercase();
        let turns = t.get("total_turns").and_then(Value::as_i64).unwrap_or(0);
        let task_id = t.get("task_id").and_then(Value::as_str).unwrap_or("");
        let pending = t.get("pending_inbox").and_then(Value::as_i64).unwrap_or(0);

        sb.push_str(&format!(
            "- {name} ({role}) [{state}, turns={turns}/{max_total_turns}"
        ));
        if !task_id.is_empty() {
            sb.push_str(&format!(", task={task_id}"));
        }
        if pending > 0 {
            sb.push_str(&format!(", pending_inbox={pending}"));
        }
        sb.push_str("]\n");
    }
    java_trim(&sb).to_string()
}

pub fn coord_format_wait_result(
    entries: &[Value],
    roster_summary: &str,
    board_summary: &str,
) -> String {
    let mut out = String::new();
    for e in entries {
        let name = e.get("name").and_then(Value::as_str).unwrap_or("");
        let role = e.get("role").and_then(Value::as_str).unwrap_or("");
        let state = e
            .get("state")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_ascii_lowercase();
        let turns = e.get("turns").and_then(Value::as_i64).unwrap_or(0);
        let outcome = e
            .get("outcome")
            .and_then(Value::as_str)
            .map(java_trim)
            .unwrap_or("(empty)");
        out.push_str(&format!(
            "=== Teammate {name} ({role}, state={state}, turns={turns}) ===\n{outcome}\n\n"
        ));
    }
    out.push_str(roster_summary);
    out.push_str("\n\n");
    out.push_str(board_summary);
    let trimmed = java_trim(&out);
    if let Some(prefix) = utf16_cut(trimmed, 6000) {
        return format!("{prefix}\n...[truncated]");
    }
    trimmed.to_string()
}

pub fn coord_format_turn_outcome(spec: &Value) -> Value {
    let kind = spec.get("kind").and_then(Value::as_str).unwrap_or("");
    let name = spec.get("name").and_then(Value::as_str).unwrap_or("");
    let role = spec.get("role").and_then(Value::as_str).unwrap_or("");
    let text = spec.get("text").and_then(Value::as_str).unwrap_or("");
    let batch_turns = spec.get("batch_turns").and_then(Value::as_i64).unwrap_or(0);
    let total_turns = spec.get("total_turns").and_then(Value::as_i64).unwrap_or(0);
    let max_total = spec.get("max_total").and_then(Value::as_i64).unwrap_or(18);

    match kind {
        "completion" => {
            let trimmed = java_trim(text);
            let ans = if let Some(prefix) = utf16_cut(trimmed, 2400) {
                format!("{prefix}\n[truncated]")
            } else {
                trimmed.to_string()
            };
            let notice = format!(
                "[COMPLETION: teammate {name} ({role}) idle -> {}]",
                coord_snippet(Some(&ans), 220)
            );
            json!({"summary": ans, "notice": notice})
        }
        "model_error" => {
            let err = format!("[MODEL ERROR: {text}]");
            let notice = format!(
                "[FAILED: teammate {name} -> {}]",
                coord_snippet(Some(&err), 180)
            );
            json!({"summary": err, "notice": notice})
        }
        "max_turns" => {
            let msg = format!(
                "[TEAMMATE_MAX_TURNS: reached {batch_turns} turns (total={total_turns}/{max_total}); review board or send team_message to continue]"
            );
            let notice = format!("[MAX_TURNS: teammate {name} paused after {total_turns} turns]");
            json!({"summary": msg, "notice": notice})
        }
        _ => json!({
            "summary": "[INTERRUPTED: current turn stopped; task ownership preserved and resumable via team_message]",
            "notice": ""
        }),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn coordinator_helpers_match_java_contract() {
        assert_eq!(coord_snippet(Some("a\nb\nc"), 3), "a b...");
        assert!(coord_is_recursive_tool(Some("spawn_teammate")));
        assert!(!coord_is_recursive_tool(Some("run_shell")));
        assert!(coord_snapshot_succeeded(true, Some("IDLE"), Some("done")));
        assert!(!coord_snapshot_succeeded(
            true,
            Some("FAILED"),
            Some("done")
        ));
        assert!(!coord_snapshot_succeeded(
            true,
            Some("IDLE"),
            Some("[TEAMMATE_MAX_TURNS: x]")
        ));

        let roster = coord_render_roster(
            &[
                json!({"name": "r1", "role": "explore", "state": "WORKING", "total_turns": 2, "task_id": "t1", "pending_inbox": 1}),
            ],
            18,
        );
        assert!(roster.contains("- lead [running] -- coordinator"));
        assert!(roster.contains("- r1 (explore) [working, turns=2/18, task=t1, pending_inbox=1]"));
    }
}

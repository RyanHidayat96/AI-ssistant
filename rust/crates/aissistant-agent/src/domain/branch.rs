use serde_json::{Map, Value, json};
use std::collections::HashSet;

pub fn branch_before_edited_user(
    bubbles_json: &str,
    edited_index: i32,
    expected_text: Option<&str>,
) -> Value {
    let Ok(Value::Array(bubbles)) = serde_json::from_str::<Value>(bubbles_json) else {
        return json!({ "found": false });
    };
    if edited_index < 0 || (edited_index as usize) >= bubbles.len() {
        return json!({ "found": false });
    }
    let idx = edited_index as usize;
    let Some(edited) = bubbles[idx].as_object() else {
        return json!({ "found": false });
    };
    if edited.get("role").and_then(Value::as_str).unwrap_or("") != "user" {
        return json!({ "found": false });
    }
    let actual = edited.get("text").and_then(Value::as_str).unwrap_or("");
    let same = match expected_text {
        None => actual.is_empty(),
        Some(exp) => exp == actual,
    };
    if !same {
        return json!({ "found": false });
    }
    let branch: Vec<Value> = bubbles[..idx]
        .iter()
        .filter(|item| item.is_object())
        .cloned()
        .collect();
    json!({
        "found": true,
        "bubbles": branch,
    })
}

pub fn branch_record_variant(
    bubble_json: &str,
    new_text: Option<&str>,
    new_reasoning: Option<&str>,
    thinking_ms: i64,
    model_label: Option<&str>,
    now_ms: i64,
) -> Value {
    let Ok(Value::Object(mut bubble)) = serde_json::from_str::<Value>(bubble_json) else {
        return json!({ "ok": false });
    };
    let mut variants = match bubble.get("variants").and_then(Value::as_array) {
        Some(arr) if !arr.is_empty() => arr.clone(),
        _ => {
            let mut v0 = Map::new();
            v0.insert(
                "text".into(),
                Value::String(
                    bubble
                        .get("text")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string(),
                ),
            );
            let r0 = bubble
                .get("reasoning")
                .and_then(Value::as_str)
                .unwrap_or("");
            if !r0.is_empty() {
                v0.insert("reasoning".into(), Value::String(r0.into()));
            }
            let tm0 = bubble
                .get("thinking_ms")
                .and_then(Value::as_i64)
                .unwrap_or(0);
            if tm0 > 0 {
                v0.insert("thinking_ms".into(), Value::from(tm0));
            }
            let m0 = bubble.get("model").and_then(Value::as_str).unwrap_or("");
            if !m0.is_empty() {
                v0.insert("model".into(), Value::String(m0.into()));
            }
            let t0 = bubble.get("t").and_then(Value::as_i64).unwrap_or(now_ms);
            v0.insert("t".into(), Value::from(t0));
            vec![Value::Object(v0)]
        }
    };

    let mut next = Map::new();
    next.insert(
        "text".into(),
        Value::String(new_text.unwrap_or("").to_string()),
    );
    if let Some(r) = new_reasoning.filter(|s| !s.is_empty()) {
        next.insert("reasoning".into(), Value::String(r.to_string()));
    }
    if thinking_ms > 0 {
        next.insert("thinking_ms".into(), Value::from(thinking_ms));
    }
    if let Some(m) = model_label.filter(|s| !s.is_empty()) {
        next.insert("model".into(), Value::String(m.to_string()));
    }
    next.insert("t".into(), Value::from(now_ms));
    variants.push(Value::Object(next));
    let next_idx = (variants.len() - 1) as i32;
    bubble.insert("variants".into(), Value::Array(variants));
    apply_select_variant(&mut bubble, next_idx);
    json!({
        "ok": true,
        "bubble": Value::Object(bubble),
    })
}

pub fn branch_select_variant(bubble_json: &str, index: i32) -> Value {
    let Ok(Value::Object(mut bubble)) = serde_json::from_str::<Value>(bubble_json) else {
        return json!({ "ok": false });
    };
    if !apply_select_variant(&mut bubble, index) {
        return json!({ "ok": false });
    }
    json!({
        "ok": true,
        "bubble": Value::Object(bubble),
    })
}

fn apply_select_variant(bubble: &mut Map<String, Value>, index: i32) -> bool {
    let Some(Value::Array(variants)) = bubble.get("variants").cloned() else {
        return false;
    };
    if index < 0 || (index as usize) >= variants.len() {
        return false;
    }
    let Some(chosen) = variants[index as usize].as_object() else {
        return false;
    };
    bubble.insert("active_variant".into(), Value::from(index));
    bubble.insert(
        "text".into(),
        Value::String(
            chosen
                .get("text")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string(),
        ),
    );
    if let Some(r) = chosen.get("reasoning").and_then(Value::as_str) {
        bubble.insert("reasoning".into(), Value::String(r.to_string()));
    } else {
        bubble.remove("reasoning");
    }
    if let Some(tm) = chosen.get("thinking_ms").and_then(Value::as_i64) {
        bubble.insert("thinking_ms".into(), Value::from(tm));
    } else {
        bubble.remove("thinking_ms");
    }
    if let Some(m) = chosen.get("model").and_then(Value::as_str) {
        bubble.insert("model".into(), Value::String(m.to_string()));
    } else {
        bubble.remove("model");
    }
    let t = chosen.get("t").and_then(Value::as_i64).unwrap_or(0);
    if t > 0 {
        bubble.insert("t".into(), Value::from(t));
    }
    true
}

pub fn branch_variant_count(bubble_json: &str) -> i32 {
    let Ok(Value::Object(bubble)) = serde_json::from_str::<Value>(bubble_json) else {
        return 1;
    };
    match bubble.get("variants").and_then(Value::as_array) {
        Some(arr) if !arr.is_empty() => arr.len() as i32,
        _ => 1,
    }
}

pub fn branch_active_variant_index(bubble_json: &str) -> i32 {
    let Ok(Value::Object(bubble)) = serde_json::from_str::<Value>(bubble_json) else {
        return 0;
    };
    let count = match bubble.get("variants").and_then(Value::as_array) {
        Some(arr) if !arr.is_empty() => arr.len() as i32,
        _ => 1,
    };
    let idx = bubble
        .get("active_variant")
        .and_then(Value::as_i64)
        .unwrap_or(0) as i32;
    idx.clamp(0, count - 1)
}

pub fn branch_fork_prefix(bubbles_json: &str, inclusive_end_index: i32) -> Value {
    if inclusive_end_index < 0 {
        return Value::Array(Vec::new());
    }
    let Ok(Value::Array(bubbles)) = serde_json::from_str::<Value>(bubbles_json) else {
        return Value::Array(Vec::new());
    };
    if bubbles.is_empty() {
        return Value::Array(Vec::new());
    }
    let limit = (inclusive_end_index as usize).min(bubbles.len() - 1);
    let out: Vec<Value> = bubbles[..=limit]
        .iter()
        .filter(|v| v.is_object())
        .cloned()
        .collect();
    Value::Array(out)
}

fn turn_follow_up_role(role: &str) -> bool {
    matches!(
        role,
        "assistant" | "run_activity" | "tool" | "note" | "agent_progress"
    )
}

pub fn branch_user_turn_has_response(bubbles_json: &str, user_index: i32) -> bool {
    let Ok(Value::Array(bubbles)) = serde_json::from_str::<Value>(bubbles_json) else {
        return false;
    };
    if user_index < 0 || (user_index as usize) >= bubbles.len() {
        return false;
    }
    let idx = user_index as usize;
    let role = bubbles[idx]
        .get("role")
        .and_then(Value::as_str)
        .unwrap_or("");
    if role != "user" {
        return false;
    }
    for bubble in bubbles.iter().skip(idx + 1) {
        let next_role = bubble.get("role").and_then(Value::as_str).unwrap_or("");
        if next_role == "user" {
            break;
        }
        if turn_follow_up_role(next_role) {
            return true;
        }
    }
    false
}

fn bubble_used_shell(bubble: &Map<String, Value>) -> bool {
    let role = bubble.get("role").and_then(Value::as_str).unwrap_or("");
    if role == "tool" {
        if bubble.get("tool").and_then(Value::as_str).unwrap_or("") == "run_shell" {
            return true;
        }
        let txt = bubble.get("text").and_then(Value::as_str).unwrap_or("");
        if txt.starts_with("$ ") || txt.starts_with("run_shell") {
            return true;
        }
    }
    if role == "run_activity" {
        if bubble
            .get("command_count")
            .and_then(Value::as_i64)
            .unwrap_or(0)
            > 0
            || bubble
                .get("shell_count")
                .and_then(Value::as_i64)
                .unwrap_or(0)
                > 0
        {
            return true;
        }
        if let Some(recent) = bubble.get("recent_tools").and_then(Value::as_array) {
            for item in recent {
                if item.get("tool").and_then(Value::as_str).unwrap_or("") == "run_shell" {
                    return true;
                }
            }
        }
    }
    false
}

pub fn branch_plan_undo(bubbles_json: &str, target_index: i32) -> Value {
    let Ok(Value::Array(bubbles)) = serde_json::from_str::<Value>(bubbles_json) else {
        return json!({ "ok": false, "error": "Invalid transcript." });
    };
    if target_index < 0 || (target_index as usize) >= bubbles.len() {
        return json!({ "ok": false, "error": "Bubble index out of range." });
    }
    let target = target_index as usize;
    let target_role = bubbles[target]
        .get("role")
        .and_then(Value::as_str)
        .unwrap_or("");

    let turn_user_idx = if target_role == "user" {
        target
    } else {
        let mut found = None;
        for i in (0..=target).rev() {
            if bubbles[i].get("role").and_then(Value::as_str).unwrap_or("") == "user" {
                found = Some(i);
                break;
            }
        }
        let Some(u) = found else {
            return json!({ "ok": false, "error": "No user turn found to undo." });
        };
        u
    };

    if turn_user_idx + 1 >= bubbles.len() {
        return json!({ "ok": false, "error": "Nothing to undo on this turn." });
    }
    let has_follow_up = bubbles[(turn_user_idx + 1)..]
        .iter()
        .any(|b| turn_follow_up_role(b.get("role").and_then(Value::as_str).unwrap_or("")));
    if !has_follow_up {
        return json!({ "ok": false, "error": "Nothing to undo on this turn." });
    }

    let mut removed_turns: usize = 0;
    let mut seen_paths: HashSet<String> = HashSet::new();
    let mut file_snapshots: Vec<Value> = Vec::new();
    let mut had_shell_commands = false;

    for bubble in &bubbles[turn_user_idx..] {
        let Some(obj) = bubble.as_object() else {
            continue;
        };
        if obj.get("role").and_then(Value::as_str).unwrap_or("") == "user" {
            removed_turns += 1;
        }
        if !had_shell_commands && bubble_used_shell(obj) {
            had_shell_commands = true;
        }
        if let Some(snaps) = obj.get("undo_snapshots").and_then(Value::as_array) {
            for snap in snaps {
                let path = snap
                    .get("normalizedPath")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .trim();
                if !path.is_empty() && seen_paths.insert(path.to_string()) {
                    file_snapshots.push(snap.clone());
                }
            }
        }
    }

    let user_obj = bubbles[turn_user_idx].as_object();
    let restored_prompt = user_obj
        .and_then(|o| o.get("text"))
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let restored_attachments = user_obj
        .and_then(|o| o.get("attachments"))
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();

    json!({
        "ok": true,
        "turnUserIndex": turn_user_idx as i32,
        "removedTurns": removed_turns,
        "removedBubbles": bubbles.len() - turn_user_idx,
        "fileSnapshots": file_snapshots,
        "hadShellCommands": had_shell_commands,
        "restoredPromptRaw": restored_prompt,
        "restoredAttachments": restored_attachments
    })
}

pub fn branch_apply_undo(bubbles_json: &str, turn_user_index: i32) -> Value {
    let Ok(Value::Array(bubbles)) = serde_json::from_str::<Value>(bubbles_json) else {
        return json!({ "ok": false });
    };
    if turn_user_index < 0 || (turn_user_index as usize) >= bubbles.len() {
        return json!({ "ok": false });
    }
    let idx = turn_user_index as usize;
    if bubbles[idx]
        .get("role")
        .and_then(Value::as_str)
        .unwrap_or("")
        != "user"
    {
        return json!({ "ok": false });
    }
    let truncated: Vec<Value> = bubbles[..idx]
        .iter()
        .filter(|v| v.is_object())
        .cloned()
        .collect();
    json!({
        "ok": true,
        "bubbles": truncated
    })
}

pub fn branch_clear_undo_snapshots(bubbles_json: &str, turn_user_index: i32) -> Value {
    let Ok(Value::Array(mut bubbles)) = serde_json::from_str::<Value>(bubbles_json) else {
        return json!({ "ok": false });
    };
    if turn_user_index < 0 || (turn_user_index as usize) >= bubbles.len() {
        return json!({ "ok": false });
    }
    let idx = turn_user_index as usize;
    for bubble in bubbles[idx..].iter_mut() {
        if let Some(obj) = bubble.as_object_mut() {
            obj.remove("undo_snapshots");
        }
    }
    json!({
        "ok": true,
        "bubbles": bubbles
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn undo_planner_works_from_user_and_assistant_and_handles_stopped_turns() {
        let bubbles = json!([
            { "role": "user", "text": "t0" },
            { "role": "assistant", "text": "r0" },
            {
                "role": "user",
                "text": "edit foo",
                "attachments": [{ "path": "/sdcard/a.png", "name": "a.png", "isImage": true }]
            },
            {
                "role": "run_activity",
                "text": "",
                "outcome": "stopped",
                "recent_tools": [{ "tool": "run_shell" }],
                "undo_snapshots": [
                    { "normalizedPath": "/sdcard/foo.txt", "existedBefore": true, "snapshotFilePath": "/tmp/s1" }
                ]
            },
            { "role": "user", "text": "follow up" },
            {
                "role": "assistant",
                "text": "done",
                "undo_snapshots": [
                    { "normalizedPath": "/sdcard/foo.txt", "existedBefore": true, "snapshotFilePath": "/tmp/s2" },
                    { "normalizedPath": "/sdcard/bar.txt", "existedBefore": false, "snapshotFilePath": "" }
                ]
            },
            { "role": "user", "text": "unanswered trailing" }
        ]);
        let raw = bubbles.to_string();

        assert!(branch_user_turn_has_response(&raw, 0));
        assert!(branch_user_turn_has_response(&raw, 2)); // stopped turn without assistant
        assert!(!branch_user_turn_has_response(&raw, 6)); // unanswered trailing user bubble

        let from_user = branch_plan_undo(&raw, 4);
        let from_assistant = branch_plan_undo(&raw, 5);
        assert_eq!(from_user["ok"], true);
        assert_eq!(from_user["turnUserIndex"], 4);
        assert_eq!(from_assistant["turnUserIndex"], 4);
        assert_eq!(from_assistant["removedTurns"], 2);
        assert_eq!(from_assistant["restoredPromptRaw"], "follow up");
        assert_eq!(from_assistant["hadShellCommands"], false);

        // Undoing turn 2 spans both turn 2 and turn 4, keeping earliest snapshot /tmp/s1 for foo.txt
        let multi = branch_plan_undo(&raw, 2);
        assert_eq!(multi["ok"], true);
        assert_eq!(multi["turnUserIndex"], 2);
        assert_eq!(multi["removedTurns"], 3);
        assert_eq!(multi["hadShellCommands"], true);
        assert_eq!(multi["restoredAttachments"].as_array().unwrap().len(), 1);
        let snaps = multi["fileSnapshots"].as_array().unwrap();
        assert_eq!(snaps.len(), 2);
        assert_eq!(snaps[0]["snapshotFilePath"], "/tmp/s1");
        assert_eq!(snaps[1]["normalizedPath"], "/sdcard/bar.txt");

        let cleared = branch_clear_undo_snapshots(&raw, 4);
        assert_eq!(cleared["ok"], true);
        let arr = cleared["bubbles"].as_array().unwrap();
        assert!(arr[3].get("undo_snapshots").is_some());
        assert!(arr[5].get("undo_snapshots").is_none());

        let rewound = branch_apply_undo(&raw, 2);
        assert_eq!(rewound["ok"], true);
        assert_eq!(rewound["bubbles"].as_array().unwrap().len(), 2);
    }
}

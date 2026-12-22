use regex::Regex;
use serde_json::{Map, Value, json};
use std::sync::OnceLock;

const MAX_FENCED_CALLS: usize = 8;

const KNOWN_TOOLS: &[&str] = &[
    "run_shell",
    "observe_app",
    "act_app",
    "scroll_app",
    "gesture_app",
    "type_text",
    "take_screenshot",
    "drive_app_fast",
    "update_plan",
    "save_checkpoint",
    "save_learning",
    "read_learnings",
    "read_skill",
    "list_evidence",
    "read_evidence",
    "search_reference",
    "read_reference",
    "list_skills",
    "list_capabilities",
    "inspect_dispatch",
    "read_file",
    "edit_file",
    "write_file",
    "revert_file",
    "glob_files",
    "grep_files",
    "save_memory",
    "load_workspace_context",
    "delegate_explore",
    "spawn_teammate",
    "team_task_create",
    "team_task_update",
    "team_board_read",
    "team_wait",
    "team_message",
    "team_interrupt",
];

fn fenced_block_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?si)```(tool_call|tool_json|tool|json|function_call)\s*\r?\n([\s\S]*?)```")
            .ok()
    })
    .as_ref()
}

fn explicit_tool_intent_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?is)(?:```(?:tool_call|tool_json|tool|function_call)\b|<tool_call>)").ok()
    })
    .as_ref()
}

fn tool_call_tag_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?si)<tool_call>\s*([\s\S]*?)\s*</tool_call>").ok())
        .as_ref()
}

pub fn is_known_tool(name: Option<String>) -> bool {
    let Some(raw) = name else {
        return false;
    };
    let t = raw.trim();
    KNOWN_TOOLS.contains(&t)
}

fn extract_normalized_spec(val: &Value) -> Option<(String, Map<String, Value>)> {
    let obj = val.as_object()?;
    let mut args = Map::new();

    if let Some(tool_val) = obj.get("tool").and_then(Value::as_str) {
        let tool_name = tool_val.trim().to_string();
        if !is_known_tool(Some(tool_name.clone())) {
            return None;
        }
        if let Some(explicit_args) = obj.get("arguments").and_then(Value::as_object) {
            for (k, v) in explicit_args {
                args.insert(k.clone(), v.clone());
            }
        }
        for (k, v) in obj {
            if k == "tool" || k == "arguments" {
                continue;
            }
            args.insert(k.clone(), v.clone());
        }
        return Some((tool_name, args));
    }

    if let Some(name_val) = obj.get("name").and_then(Value::as_str) {
        let tool_name = name_val.trim().to_string();
        if !is_known_tool(Some(tool_name.clone())) {
            return None;
        }
        if let Some(raw_args) = obj.get("arguments") {
            match raw_args {
                Value::Object(map) => {
                    for (k, v) in map {
                        args.insert(k.clone(), v.clone());
                    }
                }
                Value::String(s) => {
                    let trimmed = s.trim();
                    if !trimmed.is_empty() {
                        let parsed: Value = serde_json::from_str(trimmed).ok()?;
                        let map = parsed.as_object()?;
                        for (k, v) in map {
                            args.insert(k.clone(), v.clone());
                        }
                    }
                }
                Value::Null => {}
                _ => return None,
            }
        }
        return Some((tool_name, args));
    }

    // OpenAI wrapper {"function": {"name": ..., "arguments": ...}}
    if let Some(fn_obj) = obj.get("function") {
        return extract_normalized_spec(fn_obj);
    }

    None
}

fn parse_block(raw: &str) -> Vec<(String, Map<String, Value>)> {
    let mut collected = Vec::new();
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return collected;
    }

    if trimmed.starts_with('{')
        && let Ok(val) = serde_json::from_str::<Value>(trimmed)
    {
        if let Some(spec) = extract_normalized_spec(&val) {
            collected.push(spec);
        }
        return collected;
    }

    if trimmed.starts_with('[')
        && let Ok(Value::Array(arr)) = serde_json::from_str::<Value>(trimmed)
    {
        for item in arr {
            if collected.len() >= MAX_FENCED_CALLS {
                break;
            }
            if let Some(spec) = extract_normalized_spec(&item) {
                collected.push(spec);
            }
        }
        return collected;
    }

    for line in trimmed.lines() {
        if collected.len() >= MAX_FENCED_CALLS {
            break;
        }
        let item = line.trim();
        if !item.starts_with('{') || !item.ends_with('}') {
            continue;
        }
        if let Ok(val) = serde_json::from_str::<Value>(item)
            && let Some(spec) = extract_normalized_spec(&val)
        {
            collected.push(spec);
        }
    }

    collected
}

/// Extracts OpenAI-shaped `tool_calls` JSON array string from fenced tool blocks.
pub fn extract_tool_calls(text: Option<String>) -> Result<String, String> {
    let Some(raw) = text else {
        return Ok("[]".to_string());
    };
    if raw.is_empty() {
        return Ok("[]".to_string());
    }
    let mut out = Vec::new();
    let mut idx = 0usize;
    if let Some(re) = fenced_block_re() {
        for caps in re.captures_iter(&raw) {
            if out.len() >= MAX_FENCED_CALLS {
                break;
            }
            let body = caps.get(2).map_or("", |m| m.as_str());
            for (tool_name, args_map) in parse_block(body) {
                if out.len() >= MAX_FENCED_CALLS {
                    break;
                }
                let args_str = Value::Object(args_map).to_string();
                out.push(json!({
                    "id": format!("fenced_{idx}"),
                    "type": "function",
                    "function": {
                        "name": tool_name,
                        "arguments": args_str
                    }
                }));
                idx += 1;
            }
        }
    }
    if out.len() < MAX_FENCED_CALLS
        && (raw.contains("<tool_call>") || raw.contains("<TOOL_CALL>"))
        && let Some(tag_re) = tool_call_tag_re()
    {
        for caps in tag_re.captures_iter(&raw) {
            if out.len() >= MAX_FENCED_CALLS {
                break;
            }
            let body = caps.get(1).map_or("", |m| m.as_str());
            for (tool_name, args_map) in parse_block(body) {
                if out.len() >= MAX_FENCED_CALLS {
                    break;
                }
                let args_str = Value::Object(args_map).to_string();
                out.push(json!({
                    "id": format!("fenced_{idx}"),
                    "type": "function",
                    "function": {
                        "name": tool_name,
                        "arguments": args_str
                    }
                }));
                idx += 1;
            }
        }
    }

    Ok(Value::Array(out).to_string())
}

/// Strips ```` ```tool ```` blocks, `<tool_call>` tags, and valid tool ```` ```json ```` blocks.
pub fn strip_tool_fences(text: Option<String>) -> Result<String, String> {
    let Some(raw) = text else {
        return Ok(String::new());
    };
    if raw.is_empty() {
        return Ok(String::new());
    }
    let stripped_fences = if let Some(re) = fenced_block_re() {
        let mut out = String::with_capacity(raw.len());
        let mut last = 0usize;
        for caps in re.captures_iter(&raw) {
            let Some(full) = caps.get(0) else {
                continue;
            };
            let lang = caps.get(1).map_or("", |m| m.as_str()).trim().to_lowercase();
            let body = caps.get(2).map_or("", |m| m.as_str());
            let is_tool_tag = matches!(lang.as_str(), "tool" | "tool_call" | "function_call");
            let should_strip = is_tool_tag || !parse_block(body).is_empty();
            out.push_str(&raw[last..full.start()]);
            if !should_strip {
                out.push_str(full.as_str());
            }
            last = full.end();
        }
        out.push_str(&raw[last..]);
        out
    } else {
        raw
    };
    let final_out = if (stripped_fences.contains("<tool_call>")
        || stripped_fences.contains("<TOOL_CALL>"))
        && let Some(tag_re) = tool_call_tag_re()
    {
        tag_re.replace_all(&stripped_fences, "").into_owned()
    } else {
        stripped_fences
    };
    Ok(final_out.trim().to_string())
}

/// Returns true when text contains an explicit tool fence/tag that produced zero valid tool calls.
pub fn has_malformed_tool_fence(text: Option<String>) -> Result<bool, String> {
    let Some(raw) = text.as_deref() else {
        return Ok(false);
    };
    if raw.trim().is_empty() {
        return Ok(false);
    }
    let has_intent = explicit_tool_intent_re().is_some_and(|re| re.is_match(raw));
    if !has_intent {
        return Ok(false);
    }
    let extracted = extract_tool_calls(Some(raw.to_string()))?;
    Ok(extracted == "[]")
}

pub(crate) fn dispatch(
    name: &str,
    args: &[serde_json::Value],
) -> Result<serde_json::Value, String> {
    match name {
        "isKnownTool" => Ok(serde_json::Value::Bool(is_known_tool(crate::codec::arg(
            args, 0,
        )?))),
        "extractToolCalls" => Ok(serde_json::Value::String(extract_tool_calls(
            crate::codec::arg(args, 0)?,
        )?)),
        "stripToolFences" => Ok(serde_json::Value::String(strip_tool_fences(
            crate::codec::arg(args, 0)?,
        )?)),
        "hasMalformedToolFence" => Ok(serde_json::Value::Bool(has_malformed_tool_fence(
            crate::codec::arg(args, 0)?,
        )?)),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recognizes_team_interrupt_and_legacy_tools() {
        assert!(is_known_tool(Some("team_interrupt".to_string())));
        assert!(is_known_tool(Some(" observe_app ".to_string())));
        assert!(!is_known_tool(Some("delete_universe".to_string())));
    }

    #[test]
    fn extracts_and_strips_valid_fences_only() {
        let reply = "Saya buka aplikasi.\n```tool\n{\"tool\":\"observe_app\",\"package\":\"com.example.demo\"}\n```";
        let calls: Vec<Value> =
            serde_json::from_str(&extract_tool_calls(Some(reply.to_string())).unwrap()).unwrap();
        assert_eq!(calls.len(), 1);
        assert_eq!(calls[0]["id"], "fenced_0");
        assert_eq!(calls[0]["function"]["name"], "observe_app");
        assert_eq!(
            strip_tool_fences(Some(reply.to_string())).unwrap(),
            "Saya buka aplikasi."
        );

        let mixed = "Json biasa:\n```json\n{\"hello\":\"world\"}\n```\nFake:\n```json\n{\"tool\":\"nope\"}\n```";
        let mixed_calls: Vec<Value> =
            serde_json::from_str(&extract_tool_calls(Some(mixed.to_string())).unwrap()).unwrap();
        assert!(mixed_calls.is_empty());
        let kept = strip_tool_fences(Some(mixed.to_string())).unwrap();
        assert!(kept.contains("\"hello\":\"world\""));
    }

    #[test]
    fn supports_openai_shape_and_array() {
        let reply = "Lanjut:\n```json\n{\"name\":\"act_app\",\"arguments\":{\"node\":\"n1\",\"action\":\"click\"}}\n```";
        let calls: Vec<Value> =
            serde_json::from_str(&extract_tool_calls(Some(reply.to_string())).unwrap()).unwrap();
        assert_eq!(calls.len(), 1);
        assert_eq!(calls[0]["function"]["name"], "act_app");
        assert_eq!(
            strip_tool_fences(Some(reply.to_string())).unwrap(),
            "Lanjut:"
        );

        let arr_reply = "```tool\n[{\"tool\":\"observe_app\"},{\"tool\":\"team_interrupt\",\"name\":\"w1\"}]\n```";
        let arr_calls: Vec<Value> =
            serde_json::from_str(&extract_tool_calls(Some(arr_reply.to_string())).unwrap())
                .unwrap();
        assert_eq!(arr_calls.len(), 2);
        assert_eq!(arr_calls[1]["function"]["name"], "team_interrupt");

        assert!(is_known_tool(Some("take_screenshot".to_string())));
        let tag_reply = "Ambil layar.\n<tool_call>\n{\"name\":\"take_screenshot\",\"arguments\":{}}\n</tool_call>";
        let tag_calls: Vec<Value> =
            serde_json::from_str(&extract_tool_calls(Some(tag_reply.to_string())).unwrap())
                .unwrap();
        assert_eq!(tag_calls.len(), 1);
        assert_eq!(tag_calls[0]["function"]["name"], "take_screenshot");
        assert_eq!(
            strip_tool_fences(Some(tag_reply.to_string())).unwrap(),
            "Ambil layar."
        );
    }

    #[test]
    fn handles_tool_json_strictly_and_flags_malformed_tool_intent() {
        let valid_tool_json =
            "```tool_json\n{\"tool\":\"run_shell\",\"command\":\"logcat -d\"}\n```";
        let valid_calls: Vec<Value> =
            serde_json::from_str(&extract_tool_calls(Some(valid_tool_json.to_string())).unwrap())
                .unwrap();
        assert_eq!(valid_calls.len(), 1);
        assert_eq!(valid_calls[0]["function"]["name"], "run_shell");
        assert!(!has_malformed_tool_fence(Some(valid_tool_json.to_string())).unwrap());

        let doc_tool_json = "Example:\n```tool_json\n{\"hello\":\"world\"}\n```";
        assert_eq!(
            strip_tool_fences(Some(doc_tool_json.to_string())).unwrap(),
            doc_tool_json
        );

        let broken_gemma = "```tool_json\n{\n  \"command\": \"cat /data/user/0/pkg/files/error.log\",\n  \"read_file\": \"/data/user/0/pkg/files/error.log\"\n}\n```";
        let broken_calls: Vec<Value> =
            serde_json::from_str(&extract_tool_calls(Some(broken_gemma.to_string())).unwrap())
                .unwrap();
        assert!(broken_calls.is_empty());
        assert!(has_malformed_tool_fence(Some(broken_gemma.to_string())).unwrap());

        let ordinary_json = "```json\n{\"status\":\"ok\"}\n```";
        assert!(!has_malformed_tool_fence(Some(ordinary_json.to_string())).unwrap());
    }
}

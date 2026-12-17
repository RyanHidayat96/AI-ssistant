use serde::Deserialize;
use serde_json::{Value, json};

fn bound_utf16(value: &str, cap: usize) -> String {
    let utf16_len = value.encode_utf16().count();
    if utf16_len <= cap {
        return value.to_string();
    }
    let keep = cap.saturating_sub(48);
    let mut count = 0usize;
    let mut byte_end = 0usize;
    for (idx, ch) in value.char_indices() {
        let w = ch.len_utf16();
        if count + w > keep {
            break;
        }
        count += w;
        byte_end = idx + ch.len_utf8();
    }
    format!(
        "{}\n[... compacted; original remains in local event/evidence history ...]",
        &value[..byte_end]
    )
}

fn take_utf16_prefix(value: &str, max_units: usize) -> String {
    let mut count = 0usize;
    let mut byte_end = 0usize;
    for (idx, ch) in value.char_indices() {
        let w = ch.len_utf16();
        if count + w > max_units {
            break;
        }
        count += w;
        byte_end = idx + ch.len_utf8();
    }
    value[..byte_end].to_string()
}

fn message_char_len(msg: &Value) -> i64 {
    if msg.is_null() {
        return 0;
    }
    let Some(obj) = msg.as_object() else {
        return msg.to_string().encode_utf16().count() as i64;
    };
    let Some(Value::Array(parts)) = obj.get("content") else {
        return msg.to_string().encode_utf16().count() as i64;
    };
    let mut total: i64 = 32;
    for part in parts {
        if part.get("type").and_then(Value::as_str) == Some("image_url") {
            // Logical context weight for one inline image (avoid counting raw ~100KB base64).
            total += 1200;
        } else {
            total += part.to_string().encode_utf16().count() as i64;
        }
    }
    total
}

pub fn calculate_char_count(messages_json: Option<String>) -> i64 {
    let Some(raw) = messages_json else {
        return 0;
    };
    let Ok(Value::Array(arr)) = serde_json::from_str::<Value>(&raw) else {
        return 0;
    };
    arr.iter()
        .filter(|v| !v.is_null())
        .map(message_char_len)
        .sum()
}

fn is_failed_or_empty_tool_output(content: &str) -> bool {
    let low = content.to_lowercase();
    low.contains("file not found")
        || low.contains("no such file")
        || low.contains("no files matched")
        || low.contains("no matches for")
        || low.starts_with("[tool error:")
        || low.contains("[exit ")
}

fn find_prose_plan_excerpt(messages: &[Value], max_chars: usize) -> String {
    if max_chars < 120 {
        return String::new();
    }
    for m in messages.iter().rev() {
        if m.get("role").and_then(Value::as_str) != Some("assistant") {
            continue;
        }
        let text = m
            .get("content")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim();
        let len = text.encode_utf16().count();
        if len < 300 {
            continue;
        }
        let looks_like_plan = text.contains("PLAN_READY")
            || (text.contains("##") && (text.contains("1.") || text.contains("\n- ")));
        if looks_like_plan {
            return bound_utf16(text, max_chars);
        }
    }
    String::new()
}

pub fn prune_old_tool_outputs(
    messages_json: Option<String>,
    protect_recent_chars: i32,
) -> Result<String, String> {
    let Some(raw) = messages_json else {
        return Ok(json!({"prunedCount": 0, "updates": []}).to_string());
    };
    let arr: Vec<Value> = serde_json::from_str(&raw).map_err(|e| format!("messages json: {e}"))?;
    if arr.len() <= 4 {
        return Ok(json!({"prunedCount": 0, "updates": []}).to_string());
    }

    let keep_budget = protect_recent_chars.max(1500) as usize;
    let mut seen_recent_chars = 0usize;
    let mut updates: Vec<Value> = Vec::new();
    let last_idx = arr.len().saturating_sub(1);

    for idx in (0..arr.len()).rev() {
        let msg = &arr[idx];
        if msg.is_null() {
            continue;
        }
        let role = msg.get("role").and_then(Value::as_str).unwrap_or("");
        let content = msg.get("content").and_then(Value::as_str).unwrap_or("");
        let msg_chars = msg.to_string().encode_utf16().count();

        if role == "system"
            || content == "[CONTEXT COMPACTION CHECKPOINT]"
            || content.starts_with("[CONTEXT COMPACTION CHECKPOINT]")
        {
            continue;
        }

        let is_tool_result =
            role == "tool" || (role == "user" && content.starts_with("TOOL OUTPUT:"));
        if !is_tool_result {
            seen_recent_chars += msg_chars;
            continue;
        }
        let failed_or_empty = is_failed_or_empty_tool_output(content);
        let content_len = content.encode_utf16().count();
        if idx < last_idx && failed_or_empty && content_len > 90 && !content.starts_with("[Old ") {
            let snippet = take_utf16_prefix(content, 80).replace('\n', " ");
            let stub = format!(
                "[Old failed/empty tool output pruned ({content_len} chars): {}...]",
                snippet.trim()
            );
            updates.push(json!({"index": idx, "content": stub}));
            seen_recent_chars += msg_chars;
            continue;
        }
        if seen_recent_chars < keep_budget {
            seen_recent_chars += msg_chars;
            continue;
        }
        if content_len <= 240 || content.starts_with("[Old tool output pruned") {
            continue;
        }

        let snippet = take_utf16_prefix(content, 100).replace('\n', " ");
        let stub = format!(
            "[Old tool output pruned ({content_len} chars); preview: {}...]",
            snippet.trim()
        );
        updates.push(json!({"index": idx, "content": stub}));
    }

    Ok(json!({
        "prunedCount": updates.len(),
        "updates": updates
    })
    .to_string())
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PlanStepInput {
    #[serde(default)]
    id: String,
    #[serde(default)]
    status: String,
    #[serde(default)]
    description: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PlanInput {
    #[serde(default)]
    version: i32,
    #[serde(default)]
    steps: Vec<PlanStepInput>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct EvidenceInput {
    #[serde(default)]
    evidence_id: String,
    #[serde(default)]
    relation: String,
    #[serde(default)]
    source: String,
    #[serde(default)]
    content_snippet: String,
    #[serde(default)]
    verified: bool,
    #[serde(default)]
    expired: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ToolInvocationInput {
    #[serde(default)]
    tool_id: String,
    #[serde(default)]
    effect_class: String,
    #[serde(default)]
    verification_state: String,
    #[serde(default)]
    executed_at_ms: i64,
    #[serde(default)]
    input_schema_ref: String,
    #[serde(default)]
    output_schema_ref: String,
    #[serde(default)]
    evidence_required: bool,
    #[serde(default)]
    remediation: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct CompactInput {
    #[serde(default)]
    messages: Vec<Value>,
    #[serde(default)]
    original_char_count: Option<i64>,
    #[serde(default)]
    budget_chars: i32,
    #[serde(default)]
    active_goal: String,
    #[serde(default)]
    plan: Option<PlanInput>,
    #[serde(default)]
    evidence: Vec<EvidenceInput>,
    #[serde(default)]
    tool_invocations: Vec<ToolInvocationInput>,
    #[serde(default)]
    current_blocker: String,
}

fn recent_protocol_start(messages: &[Value]) -> usize {
    let size = messages.len();
    let fallback = size.saturating_sub(4);
    for i in (0..size).rev() {
        let candidate = &messages[i];
        if candidate.get("role").and_then(Value::as_str) == Some("assistant")
            && candidate.get("tool_calls").is_some_and(Value::is_array)
        {
            let has_following_tool =
                i + 1 < size && messages[i + 1].get("role").and_then(Value::as_str) == Some("tool");
            if has_following_tool {
                return i;
            }
            break;
        }
    }
    fallback
}

pub fn compact_json(payload_json: Option<String>) -> Result<String, String> {
    let Some(raw) = payload_json else {
        return Ok(json!({"compacted": false, "originalCharCount": 0, "firstUserIndex": -1, "suffixIndices": []}).to_string());
    };
    let mut input: CompactInput =
        serde_json::from_str(&raw).map_err(|e| format!("compact payload: {e}"))?;

    let computed_chars: i64 = input
        .messages
        .iter()
        .filter(|v| !v.is_null())
        .map(|v| v.to_string().encode_utf16().count() as i64)
        .sum();
    let original_chars = input.original_char_count.unwrap_or(computed_chars);

    if original_chars <= i64::from(input.budget_chars) || input.messages.len() <= 4 {
        return Ok(json!({
            "compacted": false,
            "originalCharCount": original_chars,
            "firstUserIndex": -1,
            "suffixIndices": []
        })
        .to_string());
    }

    let mut cp = String::from("[CONTEXT COMPACTION CHECKPOINT]\n");
    let trimmed_goal = input.active_goal.trim();
    if !trimmed_goal.is_empty() {
        cp.push_str("ACTIVE GOAL: ");
        cp.push_str(&bound_utf16(trimmed_goal, 900));
        cp.push('\n');
    }
    if let Some(plan) = &input.plan
        && !plan.steps.is_empty()
    {
        cp.push_str(&format!("CURRENT PLAN (version {}):\n", plan.version));
        for s in plan.steps.iter().take(7) {
            cp.push_str(&format!(
                "  - [{}] {}: {}\n",
                s.status,
                s.id,
                bound_utf16(&s.description, 180)
            ));
        }
    } else {
        let plan_cap = ((input.budget_chars.max(1200) as usize) * 35 / 100).clamp(400, 2600);
        let excerpt = find_prose_plan_excerpt(&input.messages, plan_cap);
        if !excerpt.is_empty() {
            cp.push_str("ACTIVE PLAN EXCERPT:\n");
            cp.push_str(&excerpt);
            cp.push('\n');
        }
    }
    if !input.tool_invocations.is_empty() {
        input
            .tool_invocations
            .sort_by_key(|a| std::cmp::Reverse(a.executed_at_ms));
        cp.push_str("CURRENT TOOL CONTRACTS (revalidate availability before reuse):\n");
        for inv in input.tool_invocations.iter().take(4) {
            cp.push_str(&format!(
                "  * {} [{}, {}] input={} output={}{}{}\n",
                bound_utf16(&inv.tool_id, 80),
                inv.effect_class,
                inv.verification_state,
                bound_utf16(&inv.input_schema_ref, 80),
                bound_utf16(&inv.output_schema_ref, 80),
                if inv.evidence_required {
                    " evidence-required"
                } else {
                    ""
                },
                if inv.remediation.is_empty() {
                    String::new()
                } else {
                    format!(" remediation={}", bound_utf16(&inv.remediation, 180))
                }
            ));
        }
    }
    if !input.evidence.is_empty() {
        let valid_ev: Vec<&EvidenceInput> = input
            .evidence
            .iter()
            .filter(|ev| ev.verified && !ev.expired)
            .take(8)
            .collect();
        if !valid_ev.is_empty() || !input.evidence.is_empty() {
            cp.push_str("DECISIVE EVIDENCE HANDLES:\n");
            for ev in valid_ev {
                let detail = if ev.content_snippet.is_empty() {
                    ev.source.clone()
                } else {
                    aissistant_data::evidence::bounded_snippet(
                        Some(ev.content_snippet.clone()),
                        140,
                    )
                    .unwrap_or_else(|_| ev.content_snippet.clone())
                };
                cp.push_str(&format!(
                    "  * {} ({}): {}\n",
                    ev.evidence_id, ev.relation, detail
                ));
            }
        }
    }
    let trimmed_blocker = input.current_blocker.trim();
    if !trimmed_blocker.is_empty() {
        cp.push_str("CURRENT BLOCKER: ");
        cp.push_str(&bound_utf16(trimmed_blocker, 480));
        cp.push('\n');
    }
    cp.push_str("NOTE: Intermediate sub-turn chatter was dropped to stay within context budget. Use saved evidence IDs to retrieve prior details.");

    let cap = (input.budget_chars / 2).clamp(900, 6000) as usize;
    let checkpoint_text = bound_utf16(&cp, cap);

    let mut first_user_index: i32 = -1;
    for (idx, m) in input.messages.iter().enumerate() {
        if !m.is_null()
            && m.get("role").and_then(Value::as_str) == Some("user")
            && !m
                .get("content")
                .and_then(Value::as_str)
                .unwrap_or("")
                .starts_with("[CONTEXT COMPACTION CHECKPOINT]")
        {
            first_user_index = idx as i32;
            break;
        }
    }

    let start_index = recent_protocol_start(&input.messages);
    let mut suffix_indices = Vec::new();
    for (idx, m) in input.messages.iter().enumerate().skip(start_index) {
        if !m.is_null()
            && idx as i32 != first_user_index
            && !m
                .get("content")
                .and_then(Value::as_str)
                .unwrap_or("")
                .starts_with("[CONTEXT COMPACTION CHECKPOINT]")
        {
            suffix_indices.push(idx);
        }
    }

    Ok(json!({
        "compacted": true,
        "originalCharCount": original_chars,
        "checkpointText": checkpoint_text,
        "firstUserIndex": first_user_index,
        "suffixIndices": suffix_indices
    })
    .to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stage1_pruning_and_anti_stacking_work() {
        let big_old = "x".repeat(900);
        let recent = "y".repeat(1800);
        let msgs = json!([
            {"role": "system", "content": "sys"},
            {"role": "user", "content": "inspect files"},
            {"role": "tool", "tool_call_id": "c1", "content": big_old},
            {"role": "assistant", "content": "done reading first"},
            {"role": "user", "content": "now inspect recent output"},
            {"role": "tool", "tool_call_id": "c2", "content": recent}
        ]);
        let pruned_val: Value =
            serde_json::from_str(&prune_old_tool_outputs(Some(msgs.to_string()), 1600).unwrap())
                .unwrap();
        assert_eq!(pruned_val["prunedCount"], 1);
        assert_eq!(pruned_val["updates"][0]["index"], 2);
        assert!(
            pruned_val["updates"][0]["content"]
                .as_str()
                .unwrap()
                .starts_with("[Old tool output pruned")
        );

        let msgs_with_cp = json!([
            {"role": "system", "content": "sys"},
            {"role": "user", "content": "[CONTEXT COMPACTION CHECKPOINT]\nstale"},
            {"role": "user", "content": "inspect files"},
            {"role": "assistant", "content": "a", "tool_calls": [{"id": "c1"}]},
            {"role": "tool", "tool_call_id": "c1", "content": "res"}
        ]);
        let comp_val: Value = serde_json::from_str(
            &compact_json(Some(
                json!({
                    "messages": msgs_with_cp,
                    "budgetChars": 100,
                    "activeGoal": "inspect files"
                })
                .to_string(),
            ))
            .unwrap(),
        )
        .unwrap();
        assert_eq!(comp_val["compacted"], true);
        assert_eq!(comp_val["firstUserIndex"], 2);
        assert_eq!(comp_val["suffixIndices"], json!([3, 4]));
    }

    #[test]
    fn base64_image_url_uses_logical_char_weight() {
        let huge_b64 = "A".repeat(120_000);
        let msgs = json!([
            {"role": "system", "content": "sys"},
            {
                "role": "user",
                "content": [
                    {"type": "text", "text": "ini gambar apa"},
                    {"type": "image_url", "image_url": {"url": format!("data:image/jpeg;base64,{huge_b64}"), "detail": "auto"}}
                ]
            }
        ]);
        let count = calculate_char_count(Some(msgs.to_string()));
        assert!(
            count < 3000,
            "expected logical image weight < 3000, got {count}"
        );
    }

    #[test]
    fn preserves_prose_plan_and_prunes_failed_outputs() {
        let plan_body = format!(
            "## Implementation Plan\n1. Create App.java\n2. Create Rule.java\n{}\nPLAN_READY",
            "Detail step specification. ".repeat(15)
        );
        let err_output = format!(
            "[TOOL ERROR: File not found: /storage/emulated/0/MT2/Foo.java. {}]",
            "Use write_file. ".repeat(10)
        );
        let msgs = json!([
            {"role": "user", "content": "buat code java"},
            {"role": "assistant", "content": plan_body},
            {"role": "user", "content": "kerjakan"},
            {"role": "assistant", "content": "", "tool_calls": [{"id": "c1"}]},
            {"role": "tool", "tool_call_id": "c1", "content": err_output},
            {"role": "assistant", "content": "next"}
        ]);
        let pruned: Value =
            serde_json::from_str(&prune_old_tool_outputs(Some(msgs.to_string()), 4000).unwrap())
                .unwrap();
        assert_eq!(pruned["prunedCount"], 1);
        assert_eq!(pruned["updates"][0]["index"], 4);

        let compacted: Value = serde_json::from_str(
            &compact_json(Some(
                json!({
                    "messages": msgs,
                    "budgetChars": 300,
                    "activeGoal": "buat code java"
                })
                .to_string(),
            ))
            .unwrap(),
        )
        .unwrap();
        assert_eq!(compacted["compacted"], true);
        let cp_txt = compacted["checkpointText"].as_str().unwrap();
        assert!(cp_txt.contains("ACTIVE PLAN EXCERPT:"));
        assert!(cp_txt.contains("Implementation Plan"));
    }
}

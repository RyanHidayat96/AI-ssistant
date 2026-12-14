//! Port of `ChatBranch.java`: edited user turn branching, non-destructive
//! assistant variant recording/selection, and transcript prefix forking.

use serde_json::{Map, Value, json};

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

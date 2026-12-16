use serde_json::{Value, json};

pub fn session_reorder_persist(
    sessions_json: &str,
    current_json: &str,
    title: Option<&str>,
    now_ms: i64,
) -> Value {
    let sessions = match serde_json::from_str::<Value>(sessions_json) {
        Ok(Value::Array(a)) => a,
        _ => Vec::new(),
    };
    let Ok(Value::Object(mut cur)) = serde_json::from_str::<Value>(current_json) else {
        return json!({ "sessions": sessions, "current": Value::Null });
    };
    cur.insert("title".into(), Value::String(title.unwrap_or("").into()));
    cur.insert("updated".into(), Value::from(now_ms));
    let id = cur
        .get("id")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();

    let mut ordered = Vec::with_capacity(sessions.len() + 1);
    ordered.push(Value::Object(cur.clone()));
    for cand in sessions {
        if cand.is_object() && cand.get("id").and_then(Value::as_str) != Some(id.as_str()) {
            ordered.push(cand);
        }
    }

    json!({
        "sessions": ordered,
        "current": Value::Object(cur),
    })
}

pub fn session_delete(
    sessions_json: &str,
    current_id: Option<&str>,
    delete_id: Option<&str>,
    untitled_title: &str,
    fallback_new_id: &str,
    now_ms: i64,
) -> Value {
    let sessions = match serde_json::from_str::<Value>(sessions_json) {
        Ok(Value::Array(a)) => a,
        _ => Vec::new(),
    };
    let del = delete_id.unwrap_or("");
    let was_current = current_id.is_some() && !del.is_empty() && current_id == Some(del);

    let mut remaining: Vec<Value> = sessions
        .into_iter()
        .filter(|c| {
            c.is_object()
                && !(del == c.get("id").and_then(Value::as_str).unwrap_or("") && !del.is_empty())
        })
        .collect();

    let mut created_fresh = false;
    let next_id = if was_current {
        if let Some(first) = remaining.first() {
            first
                .get("id")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string()
        } else {
            created_fresh = true;
            remaining.push(json!({
                "id": fallback_new_id,
                "title": untitled_title,
                "updated": now_ms,
                "bubbles": [],
            }));
            fallback_new_id.to_string()
        }
    } else {
        current_id.unwrap_or("").to_string()
    };

    json!({
        "sessions": remaining,
        "next_id": next_id,
        "created_fresh": created_fresh,
    })
}

pub fn session_delete_many(
    sessions_json: &str,
    current_id: Option<&str>,
    delete_ids_json: &str,
    untitled_title: &str,
    fallback_new_id: &str,
    now_ms: i64,
) -> Value {
    let sessions = match serde_json::from_str::<Value>(sessions_json) {
        Ok(Value::Array(a)) => a,
        _ => Vec::new(),
    };
    let delete_set: std::collections::HashSet<String> =
        match serde_json::from_str::<Value>(delete_ids_json) {
            Ok(Value::Array(a)) => a
                .into_iter()
                .filter_map(|v| v.as_str().map(str::trim).map(str::to_string))
                .filter(|s| !s.is_empty())
                .collect(),
            _ => std::collections::HashSet::new(),
        };
    let was_current = current_id
        .map(|c| !c.is_empty() && delete_set.contains(c))
        .unwrap_or(false);

    let before_count = sessions.iter().filter(|c| c.is_object()).count();
    let mut remaining: Vec<Value> = sessions
        .into_iter()
        .filter(|c| {
            c.is_object() && !delete_set.contains(c.get("id").and_then(Value::as_str).unwrap_or(""))
        })
        .collect();
    let deleted_count = before_count.saturating_sub(remaining.len());

    let mut created_fresh = false;
    let next_id = if was_current || remaining.is_empty() {
        if let Some(first) = remaining.first() {
            first
                .get("id")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string()
        } else {
            created_fresh = true;
            remaining.push(json!({
                "id": fallback_new_id,
                "title": untitled_title,
                "updated": now_ms,
                "bubbles": [],
            }));
            fallback_new_id.to_string()
        }
    } else {
        current_id.unwrap_or("").to_string()
    };

    json!({
        "sessions": remaining,
        "next_id": next_id,
        "created_fresh": created_fresh,
        "deleted_count": deleted_count,
    })
}

pub fn session_fork(
    source_json: &str,
    inclusive_end_index: i32,
    branch_prefix: Option<&str>,
    new_id: &str,
    now_ms: i64,
) -> Value {
    let Ok(Value::Object(source)) = serde_json::from_str::<Value>(source_json) else {
        return json!({ "ok": false });
    };
    let src_title = source
        .get("title")
        .and_then(Value::as_str)
        .map(str::trim)
        .unwrap_or("");
    let prefix = branch_prefix.map(str::trim).unwrap_or("");
    let mut next_title = if src_title.is_empty() {
        if prefix.is_empty() {
            "Branch".to_string()
        } else {
            prefix.to_string()
        }
    } else if prefix.is_empty() {
        src_title.to_string()
    } else {
        format!("{prefix} {src_title}")
    };
    if next_title.encode_utf16().count() > 48 {
        let units: Vec<u16> = next_title.encode_utf16().take(48).collect();
        next_title = String::from_utf16_lossy(&units);
    }

    let src_bubbles = source
        .get("bubbles")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let mut copied = Vec::new();
    if inclusive_end_index >= 0 && !src_bubbles.is_empty() {
        let limit = (inclusive_end_index as usize).min(src_bubbles.len() - 1);
        for row in &src_bubbles[..=limit] {
            if row.is_object() {
                copied.push(row.clone());
            }
        }
    }

    let branched_from = source.get("id").and_then(Value::as_str).unwrap_or("");
    json!({
        "ok": true,
        "title": next_title,
        "session": {
            "id": new_id,
            "title": next_title,
            "updated": now_ms,
            "bubbles": copied,
            "branchedFrom": branched_from,
        }
    })
}

pub fn session_migrate_legacy(
    legacy_json: &str,
    untitled_title: &str,
    legacy_title: Option<&str>,
    new_id: &str,
    now_ms: i64,
) -> Value {
    let Ok(Value::Array(old)) = serde_json::from_str::<Value>(legacy_json) else {
        return json!({ "ok": false });
    };
    let mut bubbles = Vec::with_capacity(old.len());
    for row in old {
        let Some(obj) = row.as_object() else {
            continue;
        };
        bubbles.push(json!({
            "role": obj.get("role").and_then(Value::as_str).unwrap_or("note"),
            "text": obj.get("text").and_then(Value::as_str).unwrap_or(""),
            "t": 0,
        }));
    }
    let title = legacy_title.unwrap_or(untitled_title);
    json!({
        "ok": true,
        "session": {
            "id": new_id,
            "title": title,
            "updated": now_ms,
            "bubbles": bubbles,
        }
    })
}

pub fn session_merge_journal(
    sessions_json: &str,
    id: &str,
    log_json: &str,
    untitled_title: &str,
    recovered_title: &str,
    now_ms: i64,
) -> Value {
    let mut sessions = match serde_json::from_str::<Value>(sessions_json) {
        Ok(Value::Array(a)) => a,
        _ => Vec::new(),
    };
    let Ok(Value::Array(log)) = serde_json::from_str::<Value>(log_json) else {
        return json!({ "sessions": sessions, "changed": false });
    };
    if log.is_empty() {
        return json!({ "sessions": sessions, "changed": false });
    }

    let existing_idx = sessions
        .iter()
        .position(|s| s.get("id").and_then(Value::as_str) == Some(id));

    match existing_idx {
        None => {
            let new_bubbles: Vec<Value> = log.into_iter().filter(|b| b.is_object()).collect();
            let title = derive_title(&new_bubbles, recovered_title);
            sessions.push(json!({
                "id": id,
                "title": title,
                "updated": now_ms,
                "bubbles": new_bubbles,
            }));
            json!({ "sessions": sessions, "changed": true })
        }
        Some(idx) => {
            let mut changed = false;
            if let Some(Value::Object(sess)) = sessions.get_mut(idx) {
                let mut bubbles = sess
                    .get("bubbles")
                    .and_then(Value::as_array)
                    .cloned()
                    .unwrap_or_default();
                let have = bubbles.len();
                if log.len() > have {
                    for row in &log[have..] {
                        if row.is_object() {
                            bubbles.push(row.clone());
                        }
                    }
                    let cur_title = sess.get("title").and_then(Value::as_str).unwrap_or("");
                    if cur_title.is_empty() || cur_title == untitled_title {
                        let next_title = derive_title(&bubbles, untitled_title);
                        sess.insert("title".into(), Value::String(next_title));
                    }
                    sess.insert("updated".into(), Value::from(now_ms));
                    sess.insert("bubbles".into(), Value::Array(bubbles));
                    changed = true;
                }
            }
            json!({ "sessions": sessions, "changed": changed })
        }
    }
}

fn derive_title(bubbles: &[Value], fallback: &str) -> String {
    for b in bubbles {
        let Some(obj) = b.as_object() else {
            continue;
        };
        if obj.get("role").and_then(Value::as_str) != Some("user") {
            continue;
        }
        let text = obj
            .get("text")
            .and_then(Value::as_str)
            .unwrap_or("")
            .replace('\n', " ");
        let trimmed = text.trim();
        if !trimmed.is_empty() {
            return if trimmed.encode_utf16().count() > 40 {
                let units: Vec<u16> = trimmed.encode_utf16().take(40).collect();
                format!("{}\u{2026}", String::from_utf16_lossy(&units))
            } else {
                trimmed.to_string()
            };
        }
    }
    fallback.to_string()
}

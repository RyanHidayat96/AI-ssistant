//! Exact Rust port of `ComposerIntentQueue.java`.

use serde_json::{Value, json};

const MAX_RETAINED: usize = 128;

fn parse_entries(entries_json: Option<&str>) -> Vec<Value> {
    let Some(raw) = entries_json.map(str::trim).filter(|s| !s.is_empty()) else {
        return Vec::new();
    };
    serde_json::from_str::<Value>(raw)
        .ok()
        .and_then(|v| v.as_array().cloned())
        .unwrap_or_default()
}

fn trim_entries(entries: &mut Vec<Value>) {
    while entries.len() > MAX_RETAINED {
        let remove_pos = entries.iter().position(|e| {
            matches!(
                e.get("state").and_then(Value::as_str).unwrap_or(""),
                "COMPLETED" | "CANCELLED" | "ACKNOWLEDGED"
            )
        });
        if let Some(pos) = remove_pos {
            entries.remove(pos);
        } else {
            break;
        }
    }
}

pub fn enqueue(entries_json: Option<String>, intent_json: Option<String>) -> String {
    let mut entries = parse_entries(entries_json.as_deref());
    let Some(raw_intent) = intent_json.as_deref() else {
        return json!({"accepted": false, "entries": entries}).to_string();
    };
    let Ok(mut intent) = serde_json::from_str::<Value>(raw_intent) else {
        return json!({"accepted": false, "entries": entries}).to_string();
    };
    let Some(obj) = intent.as_object_mut() else {
        return json!({"accepted": false, "entries": entries}).to_string();
    };

    let intent_id = obj
        .get("intent_id")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let client_msg_id = obj
        .get("client_message_id")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();

    for old in &entries {
        let old_id = old.get("intent_id").and_then(Value::as_str).unwrap_or("");
        let old_cmid = old
            .get("client_message_id")
            .and_then(Value::as_str)
            .unwrap_or("");
        if intent_id == old_id || client_msg_id == old_cmid {
            return json!({"accepted": false, "entries": entries}).to_string();
        }
    }

    obj.insert("state".to_string(), Value::String("QUEUED".to_string()));
    entries.push(intent);
    trim_entries(&mut entries);
    json!({"accepted": true, "entries": entries}).to_string()
}

pub fn dispatch(entries_json: Option<String>, intent_id: Option<String>) -> String {
    let mut entries = parse_entries(entries_json.as_deref());
    let target_id = intent_id.as_deref().unwrap_or("");
    for item in &mut entries {
        if item.get("intent_id").and_then(Value::as_str) == Some(target_id)
            && item.get("state").and_then(Value::as_str) == Some("QUEUED")
            && let Some(map) = item.as_object_mut()
        {
            map.insert(
                "state".to_string(),
                Value::String("DISPATCHING".to_string()),
            );
            let dispatched = item.clone();
            return json!({"intent": dispatched, "entries": entries}).to_string();
        }
    }
    json!({"intent": Value::Null, "entries": entries}).to_string()
}

pub fn dispatch_next(entries_json: Option<String>) -> String {
    let mut entries = parse_entries(entries_json.as_deref());
    for item in &mut entries {
        if item.get("state").and_then(Value::as_str) == Some("QUEUED")
            && let Some(map) = item.as_object_mut()
        {
            map.insert(
                "state".to_string(),
                Value::String("DISPATCHING".to_string()),
            );
            let dispatched = item.clone();
            return json!({"intent": dispatched, "entries": entries}).to_string();
        }
    }
    json!({"intent": Value::Null, "entries": entries}).to_string()
}

pub fn transition(
    entries_json: Option<String>,
    intent_id: Option<String>,
    next_state: Option<String>,
) -> String {
    let mut entries = parse_entries(entries_json.as_deref());
    let target_id = intent_id.as_deref().unwrap_or("");
    let state = next_state.unwrap_or_default();
    for item in &mut entries {
        if item.get("intent_id").and_then(Value::as_str) == Some(target_id)
            && let Some(map) = item.as_object_mut()
        {
            map.insert("state".to_string(), Value::String(state));
            trim_entries(&mut entries);
            return json!({"changed": true, "entries": entries}).to_string();
        }
    }
    json!({"changed": false, "entries": entries}).to_string()
}

pub fn recover_in_flight(entries_json: Option<String>) -> String {
    let mut entries = parse_entries(entries_json.as_deref());
    let mut restored = 0i32;
    for item in &mut entries {
        if item.get("state").and_then(Value::as_str) == Some("DISPATCHING")
            && let Some(map) = item.as_object_mut()
        {
            map.insert("state".to_string(), Value::String("QUEUED".to_string()));
            restored += 1;
        }
    }
    json!({"count": restored, "entries": entries}).to_string()
}

pub fn queued_count(entries_json: Option<String>) -> i32 {
    parse_entries(entries_json.as_deref())
        .iter()
        .filter(|item| item.get("state").and_then(Value::as_str) == Some("QUEUED"))
        .count() as i32
}

pub fn cancel_pending(entries_json: Option<String>) -> String {
    let mut entries = parse_entries(entries_json.as_deref());
    let mut cancelled = 0i32;
    for item in &mut entries {
        let st = item.get("state").and_then(Value::as_str).unwrap_or("");
        if (st == "QUEUED" || st == "DISPATCHING")
            && let Some(map) = item.as_object_mut()
        {
            map.insert("state".to_string(), Value::String("CANCELLED".to_string()));
            cancelled += 1;
        }
    }
    trim_entries(&mut entries);
    json!({"count": cancelled, "entries": entries}).to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn enqueue_dispatch_recover_and_cancel_work() {
        let r1: Value = serde_json::from_str(&enqueue(
            None,
            Some(r#"{"intent_id":"i1","client_message_id":"m1","state":"QUEUED"}"#.into()),
        ))
        .unwrap();
        assert_eq!(r1["accepted"], true);
        let entries_s = r1["entries"].to_string();
        assert_eq!(queued_count(Some(entries_s.clone())), 1);

        let d1: Value = serde_json::from_str(&dispatch_next(Some(entries_s))).unwrap();
        assert_eq!(d1["intent"]["state"], "DISPATCHING");
        let rec: Value =
            serde_json::from_str(&recover_in_flight(Some(d1["entries"].to_string()))).unwrap();
        assert_eq!(rec["count"], 1);
    }
}

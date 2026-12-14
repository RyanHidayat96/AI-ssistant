//! Exact Rust port of `DoomLoopDetector.java`.

use serde_json::{Value, json};

fn canonical_value(val: &Value) -> String {
    match val {
        Value::Null => "null".to_string(),
        Value::Bool(b) => b.to_string(),
        Value::Number(n) => n.to_string(),
        Value::String(s) => serde_json::to_string(s).unwrap_or_else(|_| "\"\"".to_string()),
        Value::Array(arr) => {
            let mut sb = String::from("[");
            for (i, item) in arr.iter().enumerate() {
                if i > 0 {
                    sb.push(',');
                }
                sb.push_str(&canonical_value(item));
            }
            sb.push(']');
            sb
        }
        Value::Object(map) => {
            let mut keys: Vec<&String> = map.keys().collect();
            keys.sort();
            let mut sb = String::from("{");
            for (i, k) in keys.into_iter().enumerate() {
                if i > 0 {
                    sb.push(',');
                }
                let qk = serde_json::to_string(k).unwrap_or_else(|_| "\"\"".to_string());
                sb.push_str(&qk);
                sb.push(':');
                if let Some(v) = map.get(k) {
                    sb.push_str(&canonical_value(v));
                } else {
                    sb.push_str("null");
                }
            }
            sb.push('}');
            sb
        }
    }
}

pub fn signature(tool_name: Option<String>, args_json: Option<String>) -> String {
    let safe_name = tool_name.as_deref().unwrap_or("").trim().to_string();
    let canonical = match args_json.as_deref().map(str::trim) {
        None | Some("") | Some("null") => "null".to_string(),
        Some(raw) => serde_json::from_str::<Value>(raw)
            .map(|v| canonical_value(&v))
            .unwrap_or_else(|_| "null".to_string()),
    };
    format!("{safe_name}::{canonical}")
}

pub fn record_step(
    threshold: i32,
    last_signature: Option<String>,
    consecutive_count: i32,
    tool_name: Option<String>,
    args_json: Option<String>,
) -> String {
    let safe_threshold = threshold.max(2);
    let prev_sig = last_signature.unwrap_or_default();
    let sig = signature(tool_name.clone(), args_json);
    let streak = if sig == prev_sig {
        consecutive_count + 1
    } else {
        1
    };
    let tripped = streak >= safe_threshold;
    let tname = tool_name.unwrap_or_default();
    let guidance = if tripped {
        format!(
            "DOOM_LOOP_DETECTED: repeated identical call '{tname}' {streak} times in a row. \
             Change parameters, inspect the target with a read/observe tool, or switch approach instead of repeating the same arguments."
        )
    } else {
        String::new()
    };
    json!({
        "tripped": tripped,
        "streak": streak,
        "signature": sig,
        "guidance": guidance
    })
    .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn canonicalizes_key_order_and_trips_after_three_repeats() {
        let s1 = signature(
            Some("read_file".into()),
            Some(r#"{"path":"x.txt","offset":1}"#.into()),
        );
        let s2 = signature(
            Some("read_file".into()),
            Some(r#"{"offset":1,"path":"x.txt"}"#.into()),
        );
        assert_eq!(s1, s2);

        let r1: Value = serde_json::from_str(&record_step(
            3,
            None,
            0,
            Some("read_file".into()),
            Some(r#"{"path":"x.txt"}"#.into()),
        ))
        .unwrap();
        assert_eq!(r1["tripped"], false);
        assert_eq!(r1["streak"], 1);

        let r3: Value = serde_json::from_str(&record_step(
            3,
            Some(r1["signature"].as_str().unwrap().to_string()),
            2,
            Some("read_file".into()),
            Some(r#"{"path":"x.txt"}"#.into()),
        ))
        .unwrap();
        assert_eq!(r3["tripped"], true);
        assert_eq!(r3["streak"], 3);
        assert!(
            r3["guidance"]
                .as_str()
                .unwrap()
                .contains("DOOM_LOOP_DETECTED")
        );
    }
}

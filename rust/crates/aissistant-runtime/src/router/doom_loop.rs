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

pub fn record_history_step(
    threshold: i32,
    history_json: Option<String>,
    tool_name: Option<String>,
    args_json: Option<String>,
    outcome_kind: Option<String>,
) -> String {
    let safe_threshold = threshold.max(2) as usize;
    let sig = signature(tool_name.clone(), args_json);
    let tname = tool_name.unwrap_or_default();
    let okind = outcome_kind.unwrap_or_default().trim().to_lowercase();

    let mut hist: Vec<Value> = history_json
        .as_deref()
        .and_then(|s| serde_json::from_str::<Vec<Value>>(s).ok())
        .unwrap_or_default();
    hist.push(json!({"sig": sig, "tool": tname, "kind": okind}));
    if hist.len() > 8 {
        let drop_n = hist.len() - 8;
        hist.drain(0..drop_n);
    }

    let mut streak = 0usize;
    for item in hist.iter().rev() {
        if item.get("sig").and_then(Value::as_str) == Some(sig.as_str()) {
            streak += 1;
        } else {
            break;
        }
    }

    let mut abab_cycle = false;
    if hist.len() >= 4 {
        let tail = &hist[hist.len() - 4..];
        let s0 = tail[0].get("sig").and_then(Value::as_str).unwrap_or("");
        let s1 = tail[1].get("sig").and_then(Value::as_str).unwrap_or("");
        let s2 = tail[2].get("sig").and_then(Value::as_str).unwrap_or("");
        let s3 = tail[3].get("sig").and_then(Value::as_str).unwrap_or("");
        abab_cycle = !s0.is_empty() && s0 != s1 && s0 == s2 && s1 == s3;
    }

    let missing_reads = hist
        .iter()
        .filter(|item| {
            item.get("tool").and_then(Value::as_str) == Some("read_file")
                && item.get("kind").and_then(Value::as_str) == Some("missing_file")
        })
        .count();
    let empty_probes = hist
        .iter()
        .filter(|item| item.get("kind").and_then(Value::as_str) == Some("empty_probe"))
        .count();

    let (tripped, guidance) = if streak >= safe_threshold {
        (
            true,
            format!(
                "DOOM_LOOP_DETECTED: repeated identical call '{tname}' {streak} times in a row. \
                 Change parameters, inspect the target with a read/observe tool, or switch approach instead of repeating the same arguments."
            ),
        )
    } else if abab_cycle {
        (
            true,
            format!(
                "DOOM_LOOP_DETECTED: alternating A-B-A-B call cycle detected around '{tname}'. \
                 Stop toggling between those calls and take a materially different step."
            ),
        )
    } else if missing_reads >= 2 {
        (
            true,
            "DOOM_LOOP_DETECTED: repeated read_file calls failed because files do not exist yet. \
             Create new files directly with write_file, or run glob_files(\"**/*\") once to inspect existing paths."
                .to_string(),
        )
    } else if empty_probes >= 2 {
        (
            true,
            "DOOM_LOOP_DETECTED: repeated workspace search probes returned no files/matches. \
             Proceed directly to create the needed artifacts with write_file or run a concrete build/action command."
                .to_string(),
        )
    } else {
        (false, String::new())
    };

    json!({
        "tripped": tripped,
        "streak": streak,
        "signature": sig,
        "guidance": guidance,
        "historyJson": Value::Array(hist).to_string()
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

    #[test]
    fn detects_abab_cycle_and_missing_read_loops() {
        let mut hist = String::from("[]");
        for (tool, args, kind) in [
            ("read_file", r#"{"path":"A.java"}"#, "missing_file"),
            ("read_file", r#"{"path":"B.java"}"#, "missing_file"),
        ] {
            let res: Value = serde_json::from_str(&record_history_step(
                3,
                Some(hist),
                Some(tool.into()),
                Some(args.into()),
                Some(kind.into()),
            ))
            .unwrap();
            hist = res["historyJson"].as_str().unwrap().to_string();
            if kind == "missing_file" && tool == "read_file" && hist.contains("B.java") {
                assert_eq!(res["tripped"], true);
                assert!(res["guidance"].as_str().unwrap().contains("write_file"));
            }
        }

        let mut cyc_hist = String::from("[]");
        let calls = [
            ("glob_files", r#"{"pattern":"*.java"}"#),
            ("run_shell", r#"{"command":"ls"}"#),
            ("glob_files", r#"{"pattern":"*.java"}"#),
            ("run_shell", r#"{"command":"ls"}"#),
        ];
        let mut last_tripped = false;
        for (tool, args) in calls {
            let res: Value = serde_json::from_str(&record_history_step(
                3,
                Some(cyc_hist),
                Some(tool.into()),
                Some(args.into()),
                Some("ok".into()),
            ))
            .unwrap();
            cyc_hist = res["historyJson"].as_str().unwrap().to_string();
            last_tripped = res["tripped"].as_bool().unwrap();
        }
        assert!(last_tripped);
    }
}

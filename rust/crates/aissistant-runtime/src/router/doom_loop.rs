use regex::Regex;
use serde_json::{Value, json};
use std::sync::OnceLock;

fn re_ephemeral_capture_num() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)([a-z][a-z0-9_-]*?)[_-]?\d+(\.(?:png|jpe?g|webp|bmp|xml|tsv|csv|log|tmp|out|dump))\b")
            .expect("const")
    })
}

fn re_ui_commit_mut() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)\binput[ \t\n\x0B\x0C\r]+(?:text|keyevent[ \t\n\x0B\x0C\r]+(?:66|keyevent_enter|enter))\b")
            .expect("const")
    })
}

fn normalize_shell_command_for_loop(cmd: &str) -> String {
    let normalized = re_ephemeral_capture_num().replace_all(cmd, "${1}_<N>${2}");
    normalized.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn is_ui_commit_mutation(tool_name: &str, args_json: Option<&str>) -> bool {
    let Some(raw) = args_json.map(str::trim).filter(|s| !s.is_empty()) else {
        return tool_name == "type_text";
    };
    let Ok(Value::Object(map)) = serde_json::from_str::<Value>(raw) else {
        return tool_name == "type_text";
    };
    if tool_name == "type_text" {
        return true;
    }
    if tool_name == "act_app" {
        return map.get("action").and_then(Value::as_str).is_some_and(|a| {
            matches!(
                a.trim().to_ascii_lowercase().as_str(),
                "submit" | "set_text"
            )
        });
    }
    if tool_name == "run_shell" {
        return map
            .get("command")
            .and_then(Value::as_str)
            .is_some_and(|cmd| re_ui_commit_mut().is_match(cmd));
    }
    false
}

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
            .map(|mut v| {
                if safe_name == "run_shell"
                    && let Some(map) = v.as_object_mut()
                    && let Some(cmd) = map
                        .get("command")
                        .and_then(Value::as_str)
                        .map(normalize_shell_command_for_loop)
                {
                    map.insert("command".to_string(), Value::String(cmd));
                }
                canonical_value(&v)
            })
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
    let tname = tool_name.unwrap_or_default();
    let is_commit_mut = is_ui_commit_mutation(&tname, args_json.as_deref());
    let sig = signature(Some(tname.clone()), args_json);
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

    let same_sig_in_window = hist
        .iter()
        .filter(|item| item.get("sig").and_then(Value::as_str) == Some(sig.as_str()))
        .count();

    let (tripped, guidance) = if is_commit_mut && same_sig_in_window >= 2 {
        (
            true,
            "DOOM_LOOP_DETECTED: repeated UI text/submit action would duplicate input or submission. Stop repeating this command; verify the current screen state and either proceed to the next distinct step or report completion."
                .to_string(),
        )
    } else if streak >= safe_threshold {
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

    #[test]
    fn normalizes_ephemeral_capture_names_and_guards_interleaved_ui_commit_loops() {
        let s1 = signature(
            Some("run_shell".into()),
            Some(r#"{"command":"screencap -p shot_1797600617057.png && tesseract shot_1797600617057.png stdout"}"#.into()),
        );
        let s2 = signature(
            Some("run_shell".into()),
            Some(r#"{"command":"screencap -p shot_1797600619999.png && tesseract shot_1797600619999.png stdout"}"#.into()),
        );
        assert_eq!(s1, s2);

        let d1 = signature(
            Some("run_shell".into()),
            Some(r#"{"command":"uiautomator dump dump_1.xml && cat dump_1.xml"}"#.into()),
        );
        let d2 = signature(
            Some("run_shell".into()),
            Some(r#"{"command":"uiautomator dump dump_2.xml && cat dump_2.xml"}"#.into()),
        );
        assert_eq!(d1, d2);

        // Non-capture source files must remain distinct.
        let r1 = signature(
            Some("read_file".into()),
            Some(r#"{"path":"Step1.java"}"#.into()),
        );
        let r2 = signature(
            Some("read_file".into()),
            Some(r#"{"path":"Step2.java"}"#.into()),
        );
        assert_ne!(r1, r2);

        // Interleaved [commit -> OCR -> same commit] trips on 2nd commit call within window.
        let mut hist = String::from("[]");
        let calls = [
            r#"{"command":"input tap 300 2400; input text \"hello%sworld\"; input keyevent 66; screencap -p screen_15.png"}"#,
            r#"{"command":"tesseract screen_15.png stdout tsv"}"#,
            r#"{"command":"input tap 300 2400; input text \"hello%sworld\"; input keyevent 66; screencap -p screen_16.png"}"#,
        ];
        for (i, cmd) in calls.into_iter().enumerate() {
            let res: Value = serde_json::from_str(&record_history_step(
                3,
                Some(hist),
                Some("run_shell".into()),
                Some(cmd.into()),
                Some("ok".into()),
            ))
            .unwrap();
            hist = res["historyJson"].as_str().unwrap().to_string();
            if i < 2 {
                assert_eq!(res["tripped"], false);
            } else {
                assert_eq!(res["tripped"], true);
                assert!(
                    res["guidance"]
                        .as_str()
                        .unwrap()
                        .contains("would duplicate input or submission")
                );
            }
        }
    }

    #[test]
    fn guards_duplicate_type_text_across_interleaved_observations() {
        let mut hist = String::from("[]");
        let calls = [
            (
                "type_text",
                r#"{"package":"com.example.chat","text":"halo dunia","submit":true}"#,
            ),
            ("take_screenshot", r#"{"grid":true}"#),
            (
                "type_text",
                r#"{"package":"com.example.chat","text":"halo dunia","submit":true}"#,
            ),
        ];
        for (i, (tool, args)) in calls.into_iter().enumerate() {
            let res: Value = serde_json::from_str(&record_history_step(
                3,
                Some(hist),
                Some(tool.into()),
                Some(args.into()),
                Some("ok".into()),
            ))
            .unwrap();
            hist = res["historyJson"].as_str().unwrap().to_string();
            if i < 2 {
                assert_eq!(res["tripped"], false);
            } else {
                assert_eq!(res["tripped"], true);
                assert!(
                    res["guidance"]
                        .as_str()
                        .unwrap()
                        .contains("would duplicate input or submission")
                );
            }
        }
    }
}

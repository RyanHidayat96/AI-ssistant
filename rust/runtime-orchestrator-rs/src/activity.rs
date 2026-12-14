//! Exact Rust port of `RunActivitySummary.java`.

use regex::Regex;
use serde_json::{Value, json};
use std::sync::OnceLock;

pub const ROLE_PROGRESS: &str = "agent_progress";
pub const ROLE_TOOL: &str = "tool";

fn ws_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\s+").ok()).as_ref()
}

fn git_status_line_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[MADRCTU?!]{1,2}\s+.+$").ok())
        .as_ref()
}

fn git_status_prefix_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[MADRCTU?!]{1,2}\s+").ok())
        .as_ref()
}

fn diffstat_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^(.+?)\s+\|\s+\d+.*$").ok())
        .as_ref()
}

fn collapse_ws(s: &str) -> String {
    if let Some(re) = ws_re() {
        re.replace_all(s, " ").trim().to_string()
    } else {
        s.trim().to_string()
    }
}

fn compact_utf16(raw: &str, max_chars: usize) -> String {
    let one = collapse_ws(raw);
    if one.encode_utf16().count() <= max_chars {
        return one;
    }
    let keep = max_chars.saturating_sub(1).max(1);
    let mut cnt = 0usize;
    let mut end = 0usize;
    for (idx, ch) in one.char_indices() {
        let w = ch.len_utf16();
        if cnt + w > keep {
            break;
        }
        cnt += w;
        end = idx + ch.len_utf8();
    }
    format!("{}…", one[..end].trim())
}

fn parse_bubbles(bubbles_json: Option<&str>) -> Vec<Value> {
    let Some(raw) = bubbles_json.map(str::trim).filter(|s| !s.is_empty()) else {
        return Vec::new();
    };
    serde_json::from_str::<Value>(raw)
        .ok()
        .and_then(|v| v.as_array().cloned())
        .unwrap_or_default()
}

fn bounds(len: usize, from_inclusive: i32, to_exclusive: i32) -> (usize, usize) {
    let from = from_inclusive.max(0) as usize;
    let to = (to_exclusive.max(0) as usize).min(len).max(from);
    (from.min(len), to.min(len))
}

pub fn count(bubbles_json: Option<String>, from_inclusive: i32, to_exclusive: i32) -> String {
    let bubbles = parse_bubbles(bubbles_json.as_deref());
    let (from, to) = bounds(bubbles.len(), from_inclusive, to_exclusive);
    let mut updates = 0i32;
    let mut commands = 0i32;
    let mut tool_bubbles = 0i32;

    for b in &bubbles[from..to] {
        if b.is_null() {
            continue;
        }
        let role = b.get("role").and_then(Value::as_str).unwrap_or("");
        if role == ROLE_PROGRESS {
            updates += 1;
        }
        if role == ROLE_TOOL {
            tool_bubbles += 1;
            let txt = b.get("text").and_then(Value::as_str).unwrap_or("").trim();
            if txt.starts_with("$ ") {
                commands += 1;
            }
        }
    }
    json!({
        "updates": updates,
        "commands": commands,
        "toolBubbles": tool_bubbles
    })
    .to_string()
}

pub fn recent_progress_texts(
    bubbles_json: Option<String>,
    from_inclusive: i32,
    to_exclusive: i32,
    max: i32,
) -> String {
    let bubbles = parse_bubbles(bubbles_json.as_deref());
    let (from, to) = bounds(bubbles.len(), from_inclusive, to_exclusive);
    let limit = max.max(1) as usize;
    let mut rev = Vec::new();

    for b in bubbles[from..to].iter().rev() {
        if b.is_null() {
            continue;
        }
        if b.get("role").and_then(Value::as_str) != Some(ROLE_PROGRESS) {
            continue;
        }
        let one = collapse_ws(b.get("text").and_then(Value::as_str).unwrap_or(""));
        if one.is_empty() {
            continue;
        }
        let clipped = if one.encode_utf16().count() <= 220 {
            one
        } else {
            let mut cnt = 0usize;
            let mut end = 0usize;
            for (idx, ch) in one.char_indices() {
                let w = ch.len_utf16();
                if cnt + w > 217 {
                    break;
                }
                cnt += w;
                end = idx + ch.len_utf8();
            }
            format!("{}…", one[..end].trim())
        };
        rev.push(clipped);
        if rev.len() >= limit {
            break;
        }
    }
    rev.reverse();
    serde_json::to_string(&rev).unwrap_or_else(|_| "[]".to_string())
}

pub fn recent_distinct_progress_texts(
    bubbles_json: Option<String>,
    from_inclusive: i32,
    to_exclusive: i32,
    max: i32,
) -> String {
    let bubbles = parse_bubbles(bubbles_json.as_deref());
    if bubbles.is_empty() || max <= 0 {
        return "[]".to_string();
    }
    let (from, to) = bounds(bubbles.len(), from_inclusive, to_exclusive);
    let limit = max as usize;
    let mut rev = Vec::new();
    let mut previous = String::new();

    for b in bubbles[from..to].iter().rev() {
        if b.is_null() {
            continue;
        }
        if b.get("role").and_then(Value::as_str) != Some(ROLE_PROGRESS) {
            continue;
        }
        let text = compact_utf16(b.get("text").and_then(Value::as_str).unwrap_or(""), 220);
        if text.is_empty()
            || runtime_policy_rs::port::looks_like_refusal(Some(text.clone())).unwrap_or(false)
            || text == previous
        {
            continue;
        }
        previous = text.clone();
        rev.push(text);
        if rev.len() >= limit {
            break;
        }
    }
    rev.reverse();
    serde_json::to_string(&rev).unwrap_or_else(|_| "[]".to_string())
}

pub fn last_command_text(
    bubbles_json: Option<String>,
    from_inclusive: i32,
    to_exclusive: i32,
) -> String {
    let bubbles = parse_bubbles(bubbles_json.as_deref());
    let (from, to) = bounds(bubbles.len(), from_inclusive, to_exclusive);
    for b in bubbles[from..to].iter().rev() {
        if b.is_null() || b.get("role").and_then(Value::as_str) != Some(ROLE_TOOL) {
            continue;
        }
        let text = b.get("text").and_then(Value::as_str).unwrap_or("").trim();
        if text.starts_with("$ ") {
            return compact_utf16(text, 140);
        }
    }
    String::new()
}

pub fn final_response_index(
    bubbles_json: Option<String>,
    from_inclusive: i32,
    to_exclusive: i32,
) -> i32 {
    let bubbles = parse_bubbles(bubbles_json.as_deref());
    if bubbles.is_empty() {
        return -1;
    }
    let (from, to) = bounds(bubbles.len(), from_inclusive, to_exclusive);
    let mut last_activity: isize = from as isize - 1;
    for (idx, b) in bubbles.iter().enumerate().take(to).skip(from) {
        if !b.is_null() {
            let role = b.get("role").and_then(Value::as_str).unwrap_or("");
            if role == ROLE_PROGRESS || role == ROLE_TOOL {
                last_activity = idx as isize;
            }
        }
    }
    let start_scan = (last_activity + 1).max(0) as usize;
    for (idx, b) in bubbles.iter().enumerate().take(to).skip(start_scan) {
        if !b.is_null() && b.get("role").and_then(Value::as_str) == Some("assistant") {
            return idx as i32;
        }
    }
    -1
}

fn extract_file_tools_path(rest: &str, delimiter: &str) -> String {
    if let Some(idx) = rest.find(delimiter)
        && idx > 0
    {
        return rest[..idx].trim().to_string();
    }
    rest.trim().to_string()
}

fn add_normalized_path(files: &mut Vec<String>, raw_path: &str, max: usize) {
    if files.len() >= max {
        return;
    }
    let path = raw_path.replace('\\', "/").trim().to_string();
    if path.starts_with("/dev/null") || path.starts_with('-') || path.len() > 240 {
        return;
    }
    if !(path.contains('/') || path.contains('.')) {
        return;
    }
    if path
        .chars()
        .any(|c| matches!(c, '[' | ']' | '{' | '}' | '<' | '>' | '|'))
    {
        return;
    }
    if !files.contains(&path) {
        files.push(path);
    }
}

fn add_changed_path(files: &mut Vec<String>, raw: &str, max: usize) {
    if files.len() >= max {
        return;
    }
    let line = raw.trim();
    let path = if let Some(rest) = line.strip_prefix("--- a/") {
        rest.trim().to_string()
    } else if let Some(rest) = line.strip_prefix("+++ b/") {
        rest.trim().to_string()
    } else if let Some(rest) = line.strip_prefix("Edited ") {
        extract_file_tools_path(rest, " [")
    } else if let Some(rest) = line.strip_prefix("Created ") {
        extract_file_tools_path(rest, " (")
    } else if let Some(rest) = line.strip_prefix("Overwrote ") {
        extract_file_tools_path(rest, " (")
    } else if let Some(rest) = line.strip_prefix("Reverted creation (deleted ") {
        if let Some(rp) = rest.find(')')
            && rp > 0
        {
            rest[..rp].trim().to_string()
        } else {
            rest.trim().to_string()
        }
    } else if let Some(rest) = line.strip_prefix("Reverted ") {
        extract_file_tools_path(rest, " (")
    } else if git_status_line_re().is_some_and(|re| re.is_match(line)) {
        git_status_prefix_re()
            .map(|re| re.replace(line, "").into_owned())
            .unwrap_or_default()
    } else if let Some(caps) = diffstat_re().and_then(|re| re.captures(line)) {
        caps.get(1).map_or("", |m| m.as_str()).trim().to_string()
    } else {
        String::new()
    };
    add_normalized_path(files, &path, max);
}

pub fn changed_files(
    bubbles_json: Option<String>,
    from_inclusive: i32,
    to_exclusive: i32,
    max: i32,
) -> String {
    let bubbles = parse_bubbles(bubbles_json.as_deref());
    if bubbles.is_empty() || max <= 0 {
        return "[]".to_string();
    }
    let limit = max as usize;
    let (from, to) = bounds(bubbles.len(), from_inclusive, to_exclusive);
    let mut files = Vec::new();

    for b in &bubbles[from..to] {
        if files.len() >= limit {
            break;
        }
        if b.is_null() || b.get("role").and_then(Value::as_str) != Some(ROLE_TOOL) {
            continue;
        }
        if b.get("tool_kind").and_then(Value::as_str) == Some("edit") {
            let tp = b
                .get("tool_target_path")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim();
            if !tp.is_empty() {
                add_normalized_path(&mut files, tp, limit);
                if files.len() >= limit {
                    break;
                }
            }
        }
        let output = b.get("text").and_then(Value::as_str).unwrap_or("");
        if output.starts_with("$ ") {
            continue;
        }
        for line in output
            .split('\n')
            .map(|l| l.strip_suffix('\r').unwrap_or(l))
        {
            add_changed_path(&mut files, line, limit);
            if files.len() >= limit {
                break;
            }
        }
    }
    serde_json::to_string(&files).unwrap_or_else(|_| "[]".to_string())
}

pub fn tool_group(bubbles_json: Option<String>, from_inclusive: i32, count: i32) -> String {
    let bubbles = parse_bubbles(bubbles_json.as_deref());
    let mut commands = 0i32;
    let mut outputs = 0i32;
    let mut latest_command = String::new();
    let mut latest_output = String::new();
    let mut failed = false;
    let mut first_at_ms = 0i64;
    let mut last_at_ms = 0i64;

    if count > 0 && !bubbles.is_empty() {
        let from = (from_inclusive.max(0) as usize).min(bubbles.len());
        let to = (from + count as usize).min(bubbles.len());
        for b in &bubbles[from..to] {
            if b.is_null() || b.get("role").and_then(Value::as_str) != Some(ROLE_TOOL) {
                continue;
            }
            let ts = b.get("t").and_then(Value::as_i64).unwrap_or(0);
            if ts > 0 && first_at_ms == 0 {
                first_at_ms = ts;
            }
            if ts > 0 {
                last_at_ms = ts;
            }
            let text = b.get("text").and_then(Value::as_str).unwrap_or("").trim();
            if text.starts_with("$ ") {
                commands += 1;
                latest_command = compact_utf16(text, 160);
            } else if !text.is_empty() {
                outputs += 1;
                latest_output = compact_utf16(text, 220);
                if runtime_policy_rs::port::failed(Some(text.to_string())).unwrap_or(false) {
                    failed = true;
                }
            }
        }
    }

    json!({
        "commands": commands,
        "outputs": outputs,
        "latestCommand": latest_command,
        "latestOutput": latest_output,
        "failed": failed,
        "firstAtMs": first_at_ms,
        "lastAtMs": last_at_ms
    })
    .to_string()
}

pub fn warning_count(bubbles_json: Option<String>, from_inclusive: i32, to_exclusive: i32) -> i32 {
    let bubbles = parse_bubbles(bubbles_json.as_deref());
    let (from, to) = bounds(bubbles.len(), from_inclusive, to_exclusive);
    let mut warnings = 0i32;
    for b in &bubbles[from..to] {
        if b.is_null() || b.get("role").and_then(Value::as_str) != Some(ROLE_TOOL) {
            continue;
        }
        let text = b.get("text").and_then(Value::as_str).unwrap_or("");
        if runtime_policy_rs::port::failed(Some(text.to_string())).unwrap_or(false)
            || text.to_lowercase().contains("warning")
        {
            warnings += 1;
        }
    }
    warnings
}

pub fn elapsed_label(started_at_ms: i64, ended_at_ms: i64, now_ms: i64) -> String {
    let end = if ended_at_ms > 0 { ended_at_ms } else { now_ms };
    let seconds = (end - started_at_ms.max(0)).max(0) / 1000;
    let minutes = seconds / 60;
    if minutes > 0 {
        format!("{minutes}m {}s", seconds % 60)
    } else {
        format!("{seconds}s")
    }
}

pub fn is_collapsed_activity_role(role: Option<String>, outcome: Option<String>) -> bool {
    let normalized = outcome.as_deref().unwrap_or("").trim().to_lowercase();
    let terminal = matches!(normalized.as_str(), "completed" | "stopped" | "paused");
    let is_activity = matches!(role.as_deref(), Some(ROLE_PROGRESS) | Some(ROLE_TOOL));
    terminal && is_activity
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn changed_files_and_elapsed_label_match() {
        let bubbles = json!([
            {"role":"tool","tool_kind":"edit","tool_target_path":"/storage/work/Main.java","text":"Edited /storage/work/Main.java\n@@ -1 +1 @@\n-a\n+b"},
            {"role":"tool","text":"Created /storage/work/Helper.java (24 lines)"},
            {"role":"tool","text":"--- a/old/Foo.kt\n+++ b/src/Foo.kt\n@@ -1 +1 @@\n-x\n+y"}
        ]);
        let files: Vec<String> =
            serde_json::from_str(&changed_files(Some(bubbles.to_string()), 0, 3, 10)).unwrap();
        assert!(files.contains(&"/storage/work/Main.java".to_string()));
        assert!(files.contains(&"/storage/work/Helper.java".to_string()));
        assert!(files.contains(&"src/Foo.kt".to_string()));
        assert_eq!(elapsed_label(1000, 66_000, 66_000), "1m 5s");
    }
}

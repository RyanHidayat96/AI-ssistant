use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};
use std::sync::OnceLock;

pub const KIND_FILE: &str = "file";
pub const KIND_EDIT: &str = "edit";
pub const KIND_SHELL: &str = "shell";
pub const KIND_SEARCH: &str = "search";
pub const KIND_UI: &str = "ui";
pub const KIND_INSPECT: &str = "inspect";
pub const KIND_TEAM: &str = "team";
pub const KIND_SUBAGENT: &str = "subagent";
pub const KIND_OTHER: &str = "other";

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EntryDto {
    pub tool_name: String,
    pub verb: String,
    pub target: String,
    pub target_path: String,
    pub detail: String,
    pub kind: String,
    pub ok: bool,
    pub exit_code: i32,
    pub duration_ms: i64,
    pub diff_add: i32,
    pub diff_del: i32,
    pub has_diff: bool,
    pub internal_only: bool,
    pub display_verb: String,
    pub display_target: String,
    pub raw_command: String,
    pub raw_output_preview: String,
}

#[allow(clippy::too_many_arguments)]
fn make_entry(
    tool_name: &str,
    verb: &str,
    target: &str,
    target_path: &str,
    detail: &str,
    kind: &str,
    ok: bool,
    exit_code: i32,
    duration_ms: i64,
    diff_add: i32,
    diff_del: i32,
    has_diff: bool,
    internal_only: bool,
    display_verb: &str,
    display_target: &str,
    raw_command: &str,
    raw_output_preview: &str,
) -> EntryDto {
    let k = if kind.is_empty() { KIND_OTHER } else { kind };
    let dv = if display_verb.is_empty() {
        verb
    } else {
        display_verb
    };
    let dt = if display_target.is_empty() {
        target
    } else {
        display_target
    };
    EntryDto {
        tool_name: tool_name.to_string(),
        verb: verb.to_string(),
        target: target.to_string(),
        target_path: target_path.to_string(),
        detail: detail.to_string(),
        kind: k.to_string(),
        ok,
        exit_code,
        duration_ms: duration_ms.max(0),
        diff_add: diff_add.max(0),
        diff_del: diff_del.max(0),
        has_diff,
        internal_only,
        display_verb: dv.to_string(),
        display_target: dt.to_string(),
        raw_command: raw_command.to_string(),
        raw_output_preview: raw_output_preview.to_string(),
    }
}

fn exit_code_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)(?:\[\s*exit\s*(?:code\s*)?[=:\s]?(-?\d+)(?:\s*;[^\]]*)?\s*\]|\bexit(?:\s+code)?[=:\s]+(-?\d+)\b)",
        )
        .ok()
    })
    .as_ref()
}

fn line_range_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\[(?:EOF|Shown)\s+lines\s+(\d+-\d+)(?:\s+of\s+(\d+))?").ok())
        .as_ref()
}

fn match_count_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)\b(\d+)\s+(?:matches?|files?)\b").ok())
        .as_ref()
}

fn boilerplate_assign_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"^[A-Za-z_][A-Za-z0-9_]*=(?:"[^"]*"|'[^']*'|[^\s]+)$"#).ok())
        .as_ref()
}

fn echo_banner_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"(?i)^echo\s+["']?[-=]{2,}.*"#).ok())
        .as_ref()
}

fn ws_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\s+").ok()).as_ref()
}

fn android_data_app_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"/data/app/~~[^/\s"']+/([^/\s"']+)/"#).ok())
        .as_ref()
}

fn android_work_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"/data/user/\d+/[^/\s"']+/files/agent-work/"#).ok())
        .as_ref()
}

fn android_files_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"/data/user/\d+/[^/\s"']+/files/"#).ok())
        .as_ref()
}

pub fn is_internal_runtime_directive(text: Option<String>) -> bool {
    let Some(raw) = text else {
        return false;
    };
    let t = raw.trim();
    if t.is_empty() {
        return false;
    }
    t.starts_with("[RUNTIME ")
        || t.starts_with("[RUNTIME:")
        || t.starts_with("[deferred:")
        || t.starts_with("[EVIDENCE LOOP STOPPED:")
        || t.starts_with("[RUNAWAY LOOP STOPPED:")
        || t.starts_with("[DUPLICATE COMMAND CACHED:")
        || t.starts_with("[not executed:")
}

pub fn looks_like_unified_diff(text: Option<String>) -> bool {
    let Some(t) = text else {
        return false;
    };
    if t.is_empty() {
        return false;
    }
    let has_hdr = t.contains("\n@@ ")
        || t.starts_with("@@ ")
        || t.contains("\n--- a/")
        || t.contains("\n+++ b/")
        || t.starts_with("--- a/");
    has_hdr && (t.contains("\n+") || t.contains("\n-"))
}

pub fn count_diff_lines_vec(text: Option<&str>) -> [i32; 2] {
    let Some(t) = text else {
        return [0, 0];
    };
    if t.is_empty() {
        return [0, 0];
    }
    let mut add = 0i32;
    let mut del = 0i32;
    for line in t.split('\n').map(|l| l.strip_suffix('\r').unwrap_or(l)) {
        if line.starts_with("+++") || line.starts_with("---") {
            continue;
        }
        if line.starts_with('+') {
            add += 1;
        } else if line.starts_with('-') {
            del += 1;
        }
    }
    [add, del]
}

pub fn count_diff_lines_json(text: Option<String>) -> String {
    let counts = count_diff_lines_vec(text.as_deref());
    json!([counts[0], counts[1]]).to_string()
}

pub fn extract_diff_body(text: Option<String>) -> String {
    let Some(t) = text else {
        return String::new();
    };
    if let Some(pos) = t.find("\n@@ ") {
        return t[pos + 1..].to_string();
    }
    if let Some(pos) = t.find("\n--- a/") {
        return t[pos + 1..].to_string();
    }
    t
}

pub fn basename_of_str(path: &str) -> String {
    let norm = path.replace('\\', "/");
    let trimmed = norm.trim();
    if let Some(slash) = trimmed.rfind('/')
        && slash + 1 < trimmed.len()
    {
        return trimmed[slash + 1..].to_string();
    }
    trimmed.to_string()
}

pub fn basename_of(path: Option<String>) -> String {
    path.as_deref().map_or_else(String::new, basename_of_str)
}

fn parse_exit_code(result: &str) -> i32 {
    if result.is_empty() {
        return -1;
    }
    if let Some(re) = exit_code_re()
        && let Some(caps) = re.captures(result)
        && let Some(m) = caps.get(1).or_else(|| caps.get(2))
        && let Ok(v) = m.as_str().parse::<i32>()
    {
        return v;
    }
    -1
}

fn parse_args_map(args_json: Option<&str>) -> Map<String, Value> {
    let Some(raw) = args_json else {
        return Map::new();
    };
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Map::new();
    }
    serde_json::from_str::<Value>(trimmed)
        .ok()
        .and_then(|v| v.as_object().cloned())
        .unwrap_or_default()
}

fn opt_str(map: &Map<String, Value>, key: &str) -> String {
    match map.get(key) {
        Some(Value::String(s)) => s.clone(),
        Some(Value::Number(n)) => n.to_string(),
        Some(Value::Bool(b)) => b.to_string(),
        _ => String::new(),
    }
}

fn opt_i64(map: &Map<String, Value>, key: &str, default: i64) -> i64 {
    map.get(key).and_then(Value::as_i64).unwrap_or(default)
}

fn opt_bool(map: &Map<String, Value>, key: &str, default: bool) -> bool {
    map.get(key).and_then(Value::as_bool).unwrap_or(default)
}

fn parse_line_range_detail(result: &str, args: &Map<String, Value>) -> String {
    if !result.is_empty()
        && let Some(re) = line_range_re()
        && let Some(caps) = re.captures(result)
        && let Some(m) = caps.get(1)
    {
        return format!("L{}", m.as_str());
    }
    if args.contains_key("offset") {
        let off = opt_i64(args, "offset", 1).max(1);
        let lim = opt_i64(args, "limit", 200).max(1);
        return format!("L{}-{}", off, off + lim - 1);
    }
    String::new()
}

fn extract_count_detail(result: &str) -> String {
    if result.is_empty() {
        return String::new();
    }
    if let Some(re) = match_count_re()
        && let Some(m) = re.find(result)
    {
        return m.as_str().to_string();
    }
    String::new()
}

fn extract_edited_path_from_result(result: &str) -> String {
    let first = result
        .split('\n')
        .next()
        .unwrap_or("")
        .strip_suffix('\r')
        .unwrap_or(result.split('\n').next().unwrap_or(""))
        .trim();
    if let Some(rest) = first.strip_prefix("Edited ") {
        if let Some(br) = rest.find(" [") {
            return rest[..br].trim().to_string();
        }
        return rest.trim().to_string();
    }
    if (first.starts_with("Created ")
        || first.starts_with("Overwrote ")
        || first.starts_with("Reverted "))
        && let Some(sp) = first.find(' ')
    {
        let after = &first[sp + 1..];
        if let Some(pr) = after.find(" (") {
            return after[..pr].trim().to_string();
        }
        return after.trim().to_string();
    }
    String::new()
}

fn is_boilerplate_segment(seg: &str) -> bool {
    let low = seg.to_lowercase();
    if low.starts_with("export ") || low.starts_with("unset ") || low.starts_with("set -") {
        return true;
    }
    if low.starts_with("mkdir -p ") || low == "cd" || low.starts_with("cd ") {
        return true;
    }
    if let Some(re) = echo_banner_re()
        && re.is_match(seg)
    {
        return true;
    }
    boilerplate_assign_re().is_some_and(|re| re.is_match(seg))
}

fn strip_shell_boilerplate(cmd: &str) -> String {
    let owned = cmd.replace('\r', "\n");
    let normalized = owned.trim();
    if normalized.is_empty() {
        return String::new();
    }
    let bytes = normalized.as_bytes();
    let len = bytes.len();
    let mut in_sq = false;
    let mut in_dq = false;
    let mut esc = false;
    let mut seg_start = 0usize;
    let mut i = 0usize;

    while i <= len {
        let at_end = i == len;
        let ch = if at_end { 0u8 } else { bytes[i] };
        if !at_end && esc {
            esc = false;
            i += 1;
            continue;
        }
        if !at_end && ch == b'\\' && !in_sq {
            esc = true;
            i += 1;
            continue;
        }
        if !at_end && ch == b'\'' && !in_dq {
            in_sq = !in_sq;
            i += 1;
            continue;
        }
        if !at_end && ch == b'"' && !in_sq {
            in_dq = !in_dq;
            i += 1;
            continue;
        }
        let is_amp =
            !at_end && !in_sq && !in_dq && ch == b'&' && i + 1 < len && bytes[i + 1] == b'&';
        let is_sep = at_end || (!in_sq && !in_dq && (ch == b';' || ch == b'\n' || is_amp));
        if is_sep {
            let seg = normalized[seg_start..i].trim();
            let next_start = if at_end {
                len
            } else if is_amp {
                i + 2
            } else {
                i + 1
            };
            let is_echo_prefix = !at_end
                && (seg.eq_ignore_ascii_case("echo") || seg.to_lowercase().starts_with("echo "))
                && !normalized[next_start..].trim().is_empty();
            if seg.is_empty() || is_boilerplate_segment(seg) || is_echo_prefix {
                seg_start = next_start;
                i = if is_amp { i + 2 } else { i + 1 };
                continue;
            }
            return normalized[seg_start..].trim().to_string();
        }
        i += 1;
    }
    normalized.to_string()
}

fn compact(s: &str, max: usize) -> String {
    let one = if let Some(re) = ws_re() {
        re.replace_all(s, " ")
    } else {
        std::borrow::Cow::Borrowed(s)
    };
    let trimmed = one.trim();
    if trimmed.chars().count() <= max {
        trimmed.to_string()
    } else {
        let take_n = max.saturating_sub(1).max(1);
        let prefix: String = trimmed.chars().take(take_n).collect();
        format!("{}…", prefix.trim())
    }
}

fn compact_command(cmd: &str, max: usize) -> String {
    let stripped = strip_shell_boilerplate(cmd);
    let source = if stripped.is_empty() { cmd } else { &stripped };
    let owned = source.replace(['\r', '\n'], " ");
    compact(&owned, max)
}

fn cap_preview(text: &str, max_chars: usize) -> String {
    if text.is_empty() {
        return String::new();
    }
    if text.chars().count() <= max_chars {
        return text.to_string();
    }
    let prefix: String = text.chars().take(max_chars).collect();
    format!("{prefix}\n… [truncated]")
}

pub fn shorten_android_paths(text: Option<String>) -> String {
    let Some(t) = text else {
        return String::new();
    };
    if t.is_empty() {
        return String::new();
    }
    let mut out = t;
    if let Some(re) = android_data_app_re() {
        out = re.replace_all(&out, "$1/").into_owned();
    }
    if let Some(re) = android_work_re() {
        out = re.replace_all(&out, "<work>/").into_owned();
    }
    if let Some(re) = android_files_re() {
        out = re.replace_all(&out, "<app>/").into_owned();
    }
    out.replace("/data/local/tmp/", "<tmp>/")
}

fn split_shell_tokens(cmd: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut cur = String::new();
    let mut in_sq = false;
    let mut in_dq = false;
    let mut esc = false;
    let chars: Vec<char> = cmd.chars().collect();
    let n = chars.len();
    let mut i = 0usize;

    while i < n {
        let ch = chars[i];
        if esc {
            cur.push(ch);
            esc = false;
            i += 1;
            continue;
        }
        if ch == '\\' && !in_sq {
            esc = true;
            i += 1;
            continue;
        }
        if ch == '\'' && !in_dq {
            in_sq = !in_sq;
            i += 1;
            continue;
        }
        if ch == '"' && !in_sq {
            in_dq = !in_dq;
            i += 1;
            continue;
        }
        if !in_sq && !in_dq {
            if ch.is_whitespace() {
                if !cur.is_empty() {
                    out.push(std::mem::take(&mut cur));
                }
                i += 1;
                continue;
            }
            if ch == ';' || ch == '|' || ch == '&' {
                if !cur.is_empty() {
                    out.push(std::mem::take(&mut cur));
                }
                if (ch == '&' || ch == '|') && i + 1 < n && chars[i + 1] == ch {
                    out.push(if ch == '&' {
                        "&&".to_string()
                    } else {
                        "||".to_string()
                    });
                    i += 2;
                } else {
                    out.push(ch.to_string());
                    i += 1;
                }
                continue;
            }
        }
        cur.push(ch);
        i += 1;
    }
    if !cur.is_empty() {
        out.push(cur);
    }
    out
}

pub fn summarize_shell_arr(cmd: &str) -> [String; 3] {
    let stripped = strip_shell_boilerplate(cmd);
    let clean = if stripped.is_empty() {
        cmd.trim().to_string()
    } else {
        stripped
    };
    if clean.is_empty() {
        return ["Run".to_string(), String::new(), "Running".to_string()];
    }
    let tokens = split_shell_tokens(&clean);
    if tokens.is_empty() {
        return [
            "Run".to_string(),
            shorten_android_paths(Some(compact(&clean, 48))),
            "Running".to_string(),
        ];
    }
    let bin = basename_of_str(&tokens[0]).to_lowercase();

    if bin == "cp" || bin == "mv" {
        let is_move = bin == "mv";
        let mut paths = Vec::new();
        for tok in tokens.iter().skip(1) {
            if tok == "&&" || tok == ";" || tok == "|" {
                break;
            }
            if tok.starts_with('-') {
                continue;
            }
            paths.push(tok.as_str());
        }
        let chosen = if paths.len() >= 2 {
            let dst = paths[paths.len() - 1];
            let src = paths[paths.len() - 2];
            let dst_base = basename_of_str(dst);
            let src_base = basename_of_str(src);
            let dst_is_file = !dst.ends_with('/') && dst_base.contains('.');
            if dst_is_file {
                dst_base
            } else if !src_base.is_empty() {
                src_base
            } else {
                dst_base
            }
        } else if !paths.is_empty() {
            basename_of_str(paths[0])
        } else {
            String::new()
        };
        return [
            if is_move { "Move" } else { "Copy" }.to_string(),
            compact(&shorten_android_paths(Some(chosen)), 44),
            if is_move { "Moving" } else { "Copying" }.to_string(),
        ];
    }

    if bin == "pm" && tokens.len() >= 2 {
        let sub = tokens[1].to_lowercase();
        if sub == "path" {
            let pkg = tokens.get(2).map(String::as_str).unwrap_or("");
            return [
                "Locate APK".to_string(),
                compact(pkg, 42),
                "Locating APK".to_string(),
            ];
        }
        if sub == "list" {
            let arg = if tokens.len() >= 4 {
                tokens[tokens.len() - 1].as_str()
            } else {
                ""
            };
            return [
                "List packages".to_string(),
                if arg.starts_with('-') {
                    String::new()
                } else {
                    compact(arg, 36)
                },
                "Listing packages".to_string(),
            ];
        }
        if sub == "install" {
            let arg = tokens.last().map(String::as_str).unwrap_or("");
            return [
                "Install APK".to_string(),
                basename_of_str(arg),
                "Installing APK".to_string(),
            ];
        }
    }

    if bin == "unzip" {
        let mut archive = String::new();
        let mut i = 1usize;
        while i < tokens.len() {
            let tok = &tokens[i];
            if tok.starts_with('-') {
                if tok == "-d" && i + 1 < tokens.len() {
                    i += 2;
                    continue;
                }
                i += 1;
                continue;
            }
            if tok.ends_with(".apk")
                || tok.ends_with(".zip")
                || tok.ends_with(".apkm")
                || tok.ends_with(".jar")
            {
                archive = basename_of_str(tok);
                break;
            }
            i += 1;
        }
        return [
            "Extract".to_string(),
            compact(&archive, 42),
            "Extracting".to_string(),
        ];
    }

    if bin == "dumpsys" {
        let svc = tokens
            .get(1)
            .filter(|t| !t.starts_with('-'))
            .map(String::as_str)
            .unwrap_or("system");
        return [
            "Inspect system".to_string(),
            compact(svc, 36),
            "Inspecting".to_string(),
        ];
    }

    if bin == "am" && tokens.len() >= 2 {
        let sub = tokens[1].to_lowercase();
        if sub == "start" || sub == "force-stop" {
            let mut target = String::new();
            let mut i = 2usize;
            while i < tokens.len() {
                if tokens[i] == "-n" && i + 1 < tokens.len() {
                    target = tokens[i + 1].clone();
                    break;
                }
                if !tokens[i].starts_with('-') {
                    target = tokens[i].clone();
                }
                i += 1;
            }
            let stop = sub == "force-stop";
            return [
                if stop { "Stop app" } else { "Launch app" }.to_string(),
                compact(&target, 40),
                if stop {
                    "Stopping app"
                } else {
                    "Launching app"
                }
                .to_string(),
            ];
        }
    }

    if bin == "ls" || bin == "find" {
        let mut path_arg = "";
        for t in tokens.iter().skip(1) {
            if t == "|" || t == ";" || t == "&&" || t == "||" {
                break;
            }
            if t.contains('>') || t.contains('<') {
                continue;
            }
            if !t.starts_with('-') && !t.starts_with('!') {
                path_arg = t.as_str();
                break;
            }
        }
        return [
            "Browse".to_string(),
            compact(&shorten_android_paths(Some(path_arg.to_string())), 42),
            "Browsing".to_string(),
        ];
    }

    if bin == "grep" || bin == "rg" {
        let pat = tokens
            .iter()
            .skip(1)
            .find(|t| !t.starts_with('-'))
            .map(String::as_str)
            .unwrap_or("");
        return [
            "Search".to_string(),
            compact(pat, 38),
            "Searching".to_string(),
        ];
    }

    if bin == "rm" {
        let path_arg = tokens
            .iter()
            .skip(1)
            .find(|t| !t.starts_with('-'))
            .map(|t| basename_of_str(t))
            .unwrap_or_default();
        return [
            "Remove".to_string(),
            compact(&path_arg, 38),
            "Removing".to_string(),
        ];
    }

    [
        "Run".to_string(),
        shorten_android_paths(Some(compact_command(&clean, 52))),
        "Running".to_string(),
    ]
}

pub fn summarize_shell_json(cmd: Option<String>) -> String {
    let arr = summarize_shell_arr(cmd.as_deref().unwrap_or(""));
    json!([arr[0], arr[1], arr[2]]).to_string()
}

pub fn humanize_inspect_op(op: Option<String>, progressive: bool) -> String {
    let key = op.unwrap_or_default().trim().to_lowercase();
    match key.as_str() {
        "inspect_android_package" | "inspect_adb_package" | "android_inspect" => if progressive {
            "Inspecting APK"
        } else {
            "Inspect APK"
        }
        .to_string(),
        "search_android_classes" => if progressive {
            "Searching classes"
        } else {
            "Search classes"
        }
        .to_string(),
        "inspect_android_class" => if progressive {
            "Inspecting class"
        } else {
            "Inspect class"
        }
        .to_string(),
        "inspect_android_method" => if progressive {
            "Disassembling method"
        } else {
            "Disassemble method"
        }
        .to_string(),
        "trace_android_references" => if progressive {
            "Tracing references"
        } else {
            "Trace refs"
        }
        .to_string(),
        "project_android_application_graph" => if progressive {
            "Mapping app graph"
        } else {
            "Map app graph"
        }
        .to_string(),
        "decode_android_resources" => if progressive {
            "Decoding resources"
        } else {
            "Decode resources"
        }
        .to_string(),
        "instrument_with_frida" => if progressive {
            "Running Frida hook"
        } else {
            "Frida hook"
        }
        .to_string(),
        "open_binary" | "inspect_elf_sections" => if progressive {
            "Analyzing binary"
        } else {
            "Analyze binary"
        }
        .to_string(),
        "disassemble_binary_function" => if progressive {
            "Disassembling binary"
        } else {
            "Disassemble binary"
        }
        .to_string(),
        "patch_binary_bytes" => if progressive {
            "Patching binary"
        } else {
            "Patch binary"
        }
        .to_string(),
        _ => humanize_snake_case(&key, progressive),
    }
}

fn pick_non_empty(
    opts: Option<&Map<String, Value>>,
    top: &Map<String, Value>,
    keys: &[&str],
) -> String {
    for &k in keys {
        if let Some(o) = opts {
            let v = opt_str(o, k);
            let trimmed = v.trim();
            if !trimmed.is_empty() {
                return trimmed.to_string();
            }
        }
        let v = opt_str(top, k);
        let trimmed = v.trim();
        if !trimmed.is_empty() {
            return trimmed.to_string();
        }
    }
    String::new()
}

fn short_class_name(cls: &str) -> String {
    let mut c = cls.trim().to_string();
    if c.starts_with('L') && c.ends_with(';') && c.len() >= 2 {
        c = c[1..c.len() - 1].replace('/', ".");
    }
    if let Some(dot) = c.rfind('.')
        && dot + 1 < c.len()
    {
        return c[dot + 1..].to_string();
    }
    c
}

fn compact_inspect_target(target: &str) -> String {
    let t = target.trim();
    if t.is_empty() {
        return String::new();
    }
    if t.contains('/') || t.contains('\\') {
        if t.starts_with('L')
            && t.ends_with(';')
            && t.contains('/')
            && let Some(slash) = t.rfind('/')
        {
            return compact(&t[slash + 1..t.len() - 1], 40);
        }
        return compact(&basename_of_str(t), 40);
    }
    compact(t, 40)
}

fn semantic_inspect_target(args: &Map<String, Value>, fallback_target: &str) -> String {
    let opts = args.get("options").and_then(Value::as_object);
    let cls = pick_non_empty(opts, args, &["class", "class_name", "className"]);
    let method = pick_non_empty(
        opts,
        args,
        &["method", "method_name", "methodName", "symbol"],
    );
    let query = pick_non_empty(opts, args, &["query", "keyword", "q"]);
    if !cls.is_empty() && !method.is_empty() {
        return compact(&format!("{}.{method}", short_class_name(&cls)), 42);
    }
    if !cls.is_empty() {
        return compact(&short_class_name(&cls), 42);
    }
    if !query.is_empty() {
        return format!("\"{}\"", compact(&query, 32));
    }
    if !method.is_empty() {
        return compact(&method, 40);
    }
    compact_inspect_target(fallback_target)
}

fn humanize_snake_case(s: &str, progressive: bool) -> String {
    let trimmed = s.trim();
    let clean = trimmed.strip_prefix("mcp__inspect__").unwrap_or(trimmed);
    if clean.is_empty() {
        return if progressive { "Working" } else { "Action" }.to_string();
    }
    let mut sb = String::new();
    for (idx, p) in clean
        .split(['_', '-'])
        .map(str::trim)
        .filter(|p| !p.is_empty())
        .enumerate()
    {
        if !sb.is_empty() {
            sb.push(' ');
        }
        if idx == 0 {
            let mut chars = p.chars();
            if let Some(first) = chars.next() {
                for up in first.to_uppercase() {
                    sb.push(up);
                }
                sb.push_str(chars.as_str());
            }
        } else {
            sb.push_str(p);
        }
    }
    if sb.is_empty() {
        if progressive { "Working" } else { "Action" }.to_string()
    } else {
        sb
    }
}

fn first_non_empty_opt(map: &Map<String, Value>, keys: &[&str]) -> String {
    for &k in keys {
        if map.contains_key(k) {
            let v = opt_str(map, k);
            if !v.is_empty() {
                return v;
            }
        }
    }
    String::new()
}

pub fn from_tool_call_json(
    tool_name: Option<String>,
    args_json: Option<String>,
    raw_result: Option<String>,
    duration_ms: i64,
) -> Result<String, String> {
    let name = tool_name.unwrap_or_default().trim().to_string();
    let result = raw_result.unwrap_or_default();
    let args = parse_args_map(args_json.as_deref());
    let has_args = args_json
        .as_deref()
        .is_some_and(|s| !s.trim().is_empty() && s.trim() != "null");

    let internal_only = is_internal_runtime_directive(Some(result.clone()));
    let exit_code = parse_exit_code(&result);
    let rtrim = result.trim();
    let policy_failed = crate::policy::failed(Some(result.clone())).unwrap_or(false);
    let failed = policy_failed
        || rtrim.starts_with("[TOOL ERROR:")
        || rtrim.starts_with("[TEAM_ERROR:")
        || rtrim.starts_with("[EXPLORE_SUBAGENT ERROR:")
        || exit_code > 0;
    let ok = !failed;

    let entry = match name.as_str() {
        "read_file" => {
            let path = opt_str(&args, "path");
            let range = parse_line_range_detail(&result, &args);
            let cmd_str = if path.is_empty() {
                String::new()
            } else if range.is_empty() {
                path.clone()
            } else {
                format!("{path} ({range})")
            };
            let base = basename_of_str(&path);
            make_entry(
                &name,
                "Read",
                &base,
                &path,
                &range,
                KIND_FILE,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                "Read",
                &base,
                &cmd_str,
                &cap_preview(&result, 4000),
            )
        }
        "edit_file" => {
            let path = if has_args {
                opt_str(&args, "path")
            } else {
                extract_edited_path_from_result(&result)
            };
            let counts = count_diff_lines_vec(Some(&result));
            let has_diff =
                looks_like_unified_diff(Some(result.clone())) || counts[0] > 0 || counts[1] > 0;
            let det = if has_diff {
                format!("+{} -{}", counts[0], counts[1])
            } else {
                String::new()
            };
            let base = basename_of_str(&path);
            make_entry(
                &name,
                "Edited",
                &base,
                &path,
                &det,
                KIND_EDIT,
                ok,
                exit_code,
                duration_ms,
                counts[0],
                counts[1],
                has_diff,
                internal_only,
                "Edited",
                &base,
                &path,
                &cap_preview(&result, 4000),
            )
        }
        "write_file" => {
            let path = opt_str(&args, "path");
            let verb = if result.starts_with("Overwrote ") {
                "Overwrote"
            } else {
                "Created"
            };
            let mut det = String::new();
            if let Some(paren) = result.find('(')
                && let Some(rel_close) = result[paren + 1..].find(')')
            {
                det = result[paren + 1..paren + 1 + rel_close].to_string();
            }
            let base = basename_of_str(&path);
            make_entry(
                &name,
                verb,
                &base,
                &path,
                &det,
                KIND_EDIT,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                verb,
                &base,
                &path,
                &cap_preview(&result, 4000),
            )
        }
        "revert_file" => {
            let mut path = opt_str(&args, "path");
            if path.is_empty() {
                path = extract_edited_path_from_result(&result);
            }
            let base = basename_of_str(&path);
            make_entry(
                &name,
                "Reverted",
                &base,
                &path,
                "",
                KIND_EDIT,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                "Reverted",
                &base,
                &path,
                &cap_preview(&result, 4000),
            )
        }
        "grep_files" => {
            let pat = opt_str(&args, "pattern");
            let target = if pat.is_empty() {
                String::new()
            } else {
                format!("\"{}\"", compact(&pat, 36))
            };
            make_entry(
                &name,
                "Search",
                &target,
                "",
                &extract_count_detail(&result),
                KIND_SEARCH,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                "Search",
                &target,
                &pat,
                &cap_preview(&result, 4000),
            )
        }
        "glob_files" => {
            let pat = opt_str(&args, "pattern");
            let comp = compact(&pat, 44);
            make_entry(
                &name,
                "Find",
                &comp,
                "",
                &extract_count_detail(&result),
                KIND_SEARCH,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                "Find",
                &comp,
                &pat,
                &cap_preview(&result, 4000),
            )
        }
        "run_shell" => {
            let cmd = opt_str(&args, "command");
            let det = if exit_code > 0 {
                format!("exit {exit_code}")
            } else if ok {
                String::new()
            } else {
                "failed".to_string()
            };
            let shell_summary = summarize_shell_arr(&cmd);
            make_entry(
                &name,
                "Run",
                &compact_command(&cmd, 64),
                "",
                &det,
                KIND_SHELL,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                &shell_summary[0],
                &shell_summary[1],
                &strip_shell_boilerplate(&cmd),
                &cap_preview(&result, 4000),
            )
        }
        "observe_app" => {
            let pkg = opt_str(&args, "package");
            let t_full = if pkg.is_empty() {
                "active window".to_string()
            } else {
                compact(&pkg, 42)
            };
            let t_disp = if pkg.is_empty() {
                "active window".to_string()
            } else {
                compact(&pkg, 36)
            };
            make_entry(
                &name,
                "Observe UI",
                &t_full,
                "",
                "",
                KIND_UI,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                "Observe UI",
                &t_disp,
                "",
                &cap_preview(&result, 4000),
            )
        }
        "act_app" => {
            let action = {
                let a = opt_str(&args, "action");
                if a.is_empty() { "act".to_string() } else { a }
            };
            let node = opt_str(&args, "node");
            let target = if node.is_empty() {
                action.clone()
            } else {
                format!("{action} · {}", compact(&node, 32))
            };
            make_entry(
                &name,
                "UI",
                &target,
                "",
                "",
                KIND_UI,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                &format!("UI {}", compact(&action, 18)),
                &compact(&node, 36),
                "",
                &cap_preview(&result, 2000),
            )
        }
        "gesture_app" => {
            let action = {
                let a = opt_str(&args, "action");
                if a.is_empty() {
                    "gesture".to_string()
                } else {
                    a
                }
            };
            let x = opt_i64(&args, "x", -1);
            let y = opt_i64(&args, "y", -1);
            let target = if x >= 0 && y >= 0 {
                format!("{action} ({x}, {y})")
            } else {
                action.clone()
            };
            make_entry(
                &name,
                "Gesture UI",
                &target,
                "",
                "",
                KIND_UI,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                &format!("Gesture · {}", compact(&action, 16)),
                &target,
                "",
                &cap_preview(&result, 2000),
            )
        }
        "type_text" => {
            let txt = opt_str(&args, "text");
            let submit = args.get("submit").and_then(Value::as_bool).unwrap_or(false);
            let summary_target = if submit {
                format!("{} (submit)", compact(&txt, 30))
            } else {
                compact(&txt, 36)
            };
            make_entry(
                &name,
                "Type Text",
                &summary_target,
                "",
                "",
                KIND_UI,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                if submit { "Type & Submit" } else { "Type Text" },
                &summary_target,
                "",
                &cap_preview(&result, 2000),
            )
        }
        "scroll_app" => {
            let dir = {
                let d = opt_str(&args, "direction");
                if d.is_empty() {
                    "forward".to_string()
                } else {
                    d
                }
            };
            let dur = opt_i64(&args, "duration_ms", 0);
            let target = if dur > 0 {
                format!("{dir} · {dur}ms")
            } else {
                dir
            };
            make_entry(
                &name,
                "Scroll UI",
                &target,
                "",
                "",
                KIND_UI,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                "Scroll UI",
                &target,
                "",
                &cap_preview(&result, 2000),
            )
        }
        "drive_app_fast" => {
            let pkg = opt_str(&args, "package");
            let goal = opt_str(&args, "goal");
            let target = if !pkg.is_empty() {
                compact(&pkg, 42)
            } else {
                compact(&goal, 42)
            };
            make_entry(
                &name,
                "Fast UI",
                &target,
                "",
                "",
                KIND_UI,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                "Fast UI",
                &target,
                "",
                &cap_preview(&result, 2000),
            )
        }
        _ if name == "inspect_dispatch" || name.starts_with("mcp__inspect__") => {
            let op = {
                let o = first_non_empty_opt(&args, &["op", "tool"]);
                if o.is_empty() { name.clone() } else { o }
            };
            let target = first_non_empty_opt(
                &args,
                &[
                    "target",
                    "path",
                    "package",
                    "className",
                    "class_name",
                    "method",
                ],
            );
            let label = if target.is_empty() {
                op.clone()
            } else {
                format!("{op} · {}", basename_of_str(&target))
            };
            let clean_verb = humanize_inspect_op(Some(op.clone()), false);
            let clean_target = semantic_inspect_target(&args, &target);
            let raw_cmd = if clean_target.is_empty() {
                op
            } else {
                format!("{op} {clean_target}")
            };
            make_entry(
                &name,
                "Inspect",
                &compact(&label, 52),
                &target,
                "",
                KIND_INSPECT,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                &clean_verb,
                &clean_target,
                &raw_cmd,
                &cap_preview(&result, 4000),
            )
        }
        "delegate_explore" => {
            let focus = first_non_empty_opt(&args, &["focus", "prompt"]);
            make_entry(
                &name,
                "Explore",
                &compact(&focus, 48),
                "",
                "",
                KIND_SUBAGENT,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                "Explore",
                &compact(&focus, 44),
                &focus,
                &cap_preview(&result, 4000),
            )
        }
        "spawn_teammate" => {
            let tm_name = opt_str(&args, "name");
            let role = opt_str(&args, "role");
            let fork = opt_bool(&args, "inherit_context", false);
            let mut target = if role.is_empty() {
                tm_name
            } else {
                format!("{tm_name} ({role})")
            };
            if fork {
                target.push_str(" · fork");
            }
            let brief = opt_str(&args, "brief");
            make_entry(
                &name,
                "Teammate",
                &compact(&target, 48),
                "",
                "",
                KIND_TEAM,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                "Teammate",
                &compact(&target, 44),
                &brief,
                &cap_preview(&result, 4000),
            )
        }
        _ if name.starts_with("team_") => {
            let verb = match name.as_str() {
                "team_wait" => "Team Wait",
                "team_board_read" => "Team Board",
                "team_message" => "Team Msg",
                "team_interrupt" => "Interrupt",
                _ => "Team Task",
            };
            let act = opt_str(&args, "action").trim().to_string();
            let raw_target = first_non_empty_opt(&args, &["title", "task_id", "name", "to"]);
            let target = if !act.is_empty() && !raw_target.is_empty() {
                format!("{act} {raw_target}")
            } else {
                raw_target
            };
            let comp = compact(&target, 44);
            make_entry(
                &name,
                verb,
                &comp,
                "",
                "",
                KIND_TEAM,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                verb,
                &comp,
                &target,
                &cap_preview(&result, 4000),
            )
        }
        "update_plan" => make_entry(
            &name,
            "Plan",
            "updated steps",
            "",
            "",
            KIND_OTHER,
            ok,
            exit_code,
            duration_ms,
            0,
            0,
            false,
            internal_only,
            "Plan",
            "updated steps",
            "",
            &cap_preview(&result, 2000),
        ),
        "save_checkpoint" | "save_learning" => {
            let sum = opt_str(&args, "summary");
            let comp = compact(&sum, 44);
            make_entry(
                &name,
                "Checkpoint",
                &comp,
                "",
                "",
                KIND_OTHER,
                ok,
                exit_code,
                duration_ms,
                0,
                0,
                false,
                internal_only,
                "Checkpoint",
                &comp,
                &sum,
                &cap_preview(&result, 2000),
            )
        }
        _ => {
            let diff_counts = if looks_like_unified_diff(Some(result.clone())) {
                count_diff_lines_vec(Some(&result))
            } else {
                [0, 0]
            };
            let has_diff = diff_counts[0] > 0 || diff_counts[1] > 0;
            let verb = if name.is_empty() {
                "Tool".to_string()
            } else {
                name.clone()
            };
            let args_raw = if has_args {
                Value::Object(args).to_string()
            } else {
                String::new()
            };
            make_entry(
                &name,
                &verb,
                "",
                "",
                "",
                KIND_OTHER,
                ok,
                exit_code,
                duration_ms,
                diff_counts[0],
                diff_counts[1],
                has_diff,
                internal_only,
                &humanize_snake_case(&verb, false),
                "",
                &args_raw,
                &cap_preview(&result, 4000),
            )
        }
    };

    serde_json::to_string(&entry).map_err(|e| e.to_string())
}

pub fn from_bubble_json(bubble_json: Option<String>) -> Result<String, String> {
    let Some(raw) = bubble_json else {
        let entry = make_entry(
            "", "Output", "", "", "", KIND_OTHER, true, -1, 0, 0, 0, false, false, "Output", "",
            "", "",
        );
        return serde_json::to_string(&entry).map_err(|e| e.to_string());
    };
    let trimmed_json = raw.trim();
    if trimmed_json.is_empty() || trimmed_json == "null" {
        let entry = make_entry(
            "", "Output", "", "", "", KIND_OTHER, true, -1, 0, 0, 0, false, false, "Output", "",
            "", "",
        );
        return serde_json::to_string(&entry).map_err(|e| e.to_string());
    }

    let obj = parse_args_map(Some(trimmed_json));
    let text = opt_str(&obj, "text");
    let tool_name = opt_str(&obj, "tool_name");
    let tool_verb = opt_str(&obj, "tool_verb");

    if !tool_name.is_empty() || !tool_verb.is_empty() {
        let internal_only = opt_bool(&obj, "internal_only", false)
            || is_internal_runtime_directive(Some(text.clone()));
        let tv = if tool_verb.is_empty() {
            tool_name.clone()
        } else {
            tool_verb
        };
        let tt = opt_str(&obj, "tool_target");
        let default_ok = !crate::policy::failed(Some(text.clone())).unwrap_or(false);
        let dv = {
            let s = opt_str(&obj, "display_verb");
            if s.is_empty() { tv.clone() } else { s }
        };
        let dt = {
            let s = opt_str(&obj, "display_target");
            if s.is_empty() { tt.clone() } else { s }
        };
        let entry = make_entry(
            &tool_name,
            &tv,
            &tt,
            &opt_str(&obj, "tool_target_path"),
            &opt_str(&obj, "tool_detail"),
            &{
                let k = opt_str(&obj, "tool_kind");
                if k.is_empty() {
                    KIND_OTHER.to_string()
                } else {
                    k
                }
            },
            opt_bool(&obj, "tool_ok", default_ok),
            opt_i64(&obj, "tool_exit_code", -1) as i32,
            opt_i64(&obj, "tool_duration_ms", 0),
            opt_i64(&obj, "diff_add", 0) as i32,
            opt_i64(&obj, "diff_del", 0) as i32,
            opt_bool(&obj, "has_diff", false),
            internal_only,
            &dv,
            &dt,
            "",
            &cap_preview(&text, 4000),
        );
        return serde_json::to_string(&entry).map_err(|e| e.to_string());
    }

    let trimmed = text.trim();
    let internal_only = is_internal_runtime_directive(Some(trimmed.to_string()));
    let entry = if let Some(cmd_rest) = trimmed.strip_prefix("$ ") {
        let c = compact_command(cmd_rest, 64);
        make_entry(
            "run_shell",
            "Command",
            &c,
            "",
            "",
            KIND_SHELL,
            true,
            0,
            0,
            0,
            0,
            false,
            false,
            "Command",
            &c,
            "",
            "",
        )
    } else if trimmed.starts_with("Edited ") || looks_like_unified_diff(Some(trimmed.to_string())) {
        let c = count_diff_lines_vec(Some(trimmed));
        let path = if trimmed.starts_with("Edited ") {
            extract_edited_path_from_result(trimmed)
        } else {
            String::new()
        };
        let base = basename_of_str(&path);
        let det = format!("+{} -{}", c[0], c[1]);
        make_entry(
            "edit_file",
            "Edited",
            &base,
            &path,
            &det,
            KIND_EDIT,
            true,
            0,
            0,
            c[0],
            c[1],
            true,
            internal_only,
            "Edited",
            &base,
            "",
            "",
        )
    } else {
        let exit = parse_exit_code(trimmed);
        let ok = !crate::policy::failed(Some(trimmed.to_string())).unwrap_or(false) && exit <= 0;
        let detail = if exit > 0 {
            format!("exit {exit}")
        } else {
            String::new()
        };
        make_entry(
            "",
            "Output",
            "",
            "",
            &detail,
            KIND_SHELL,
            ok,
            exit,
            0,
            0,
            0,
            false,
            internal_only,
            "Output",
            "",
            "",
            "",
        )
    };
    serde_json::to_string(&entry).map_err(|e| e.to_string())
}

pub fn in_flight_label(tool_name: Option<String>, args_json: Option<String>) -> String {
    let name = tool_name.unwrap_or_default().trim().to_string();
    let args = parse_args_map(args_json.as_deref());
    match name.as_str() {
        "read_file" => {
            let base = basename_of_str(&opt_str(&args, "path"));
            if base.is_empty() {
                "Reading file…".to_string()
            } else {
                format!("Reading {base}")
            }
        }
        "edit_file" => {
            let base = basename_of_str(&opt_str(&args, "path"));
            if base.is_empty() {
                "Editing file…".to_string()
            } else {
                format!("Editing {base}")
            }
        }
        "write_file" => {
            let base = basename_of_str(&opt_str(&args, "path"));
            if base.is_empty() {
                "Writing file…".to_string()
            } else {
                format!("Writing {base}")
            }
        }
        "grep_files" => {
            let pat = opt_str(&args, "pattern");
            if pat.is_empty() {
                "Searching codebase…".to_string()
            } else {
                format!("Searching \"{}\"", compact(&pat, 28))
            }
        }
        "glob_files" => {
            let pat = opt_str(&args, "pattern");
            if pat.is_empty() {
                "Finding files…".to_string()
            } else {
                format!("Finding {}", compact(&pat, 30))
            }
        }
        "observe_app" => {
            let pkg = opt_str(&args, "package");
            if pkg.is_empty() {
                "Observing screen…".to_string()
            } else {
                format!("Observing {}", compact(&pkg, 32))
            }
        }
        "act_app" => {
            let action = opt_str(&args, "action");
            if action.is_empty() {
                "Interacting with UI…".to_string()
            } else {
                format!("Interacting · {}", compact(&action, 24))
            }
        }
        "scroll_app" => "Scrolling screen…".to_string(),
        "gesture_app" => {
            let action = opt_str(&args, "action");
            let x = opt_i64(&args, "x", -1);
            let y = opt_i64(&args, "y", -1);
            if x >= 0 && y >= 0 {
                format!("{} ({x}, {y})…", compact(&action, 16))
            } else if !action.is_empty() {
                format!("Gesture · {}…", compact(&action, 16))
            } else {
                "Performing gesture…".to_string()
            }
        }
        "type_text" => {
            if args.get("submit").and_then(Value::as_bool).unwrap_or(false) {
                "Typing & submitting text…".to_string()
            } else {
                "Typing text…".to_string()
            }
        }
        "drive_app_fast" => {
            let pkg = opt_str(&args, "package");
            if pkg.is_empty() {
                "Fast UI driving…".to_string()
            } else {
                format!("Fast UI · {}", compact(&pkg, 28))
            }
        }
        _ if name == "inspect_dispatch" || name.starts_with("mcp__inspect__") => {
            let op = {
                let o = first_non_empty_opt(&args, &["op", "tool"]);
                if o.is_empty() { name.clone() } else { o }
            };
            let target = first_non_empty_opt(
                &args,
                &[
                    "target",
                    "path",
                    "package",
                    "className",
                    "class_name",
                    "method",
                ],
            );
            let verb = humanize_inspect_op(Some(op), true);
            let clean_target = semantic_inspect_target(&args, &target);
            if clean_target.is_empty() {
                format!("{verb}…")
            } else {
                format!("{verb} · {clean_target}")
            }
        }
        "run_shell" => {
            let cmd = opt_str(&args, "command");
            let summary = summarize_shell_arr(&cmd);
            if summary[1].is_empty() {
                format!("{}…", summary[2])
            } else {
                format!("{} {}", summary[2], compact(&summary[1], 36))
            }
        }
        "delegate_explore" => {
            let focus = first_non_empty_opt(&args, &["focus", "prompt"]);
            if focus.is_empty() {
                "Exploring…".to_string()
            } else {
                format!("Exploring · {}", compact(&focus, 32))
            }
        }
        "spawn_teammate" => "Coordinating team…".to_string(),
        _ if name.starts_with("team_") => "Coordinating team…".to_string(),
        "" => "Working…".to_string(),
        _ => format!("{}…", humanize_snake_case(&name, true)),
    }
}

pub fn format_duration_label(duration_ms: i64) -> String {
    if duration_ms <= 0 {
        return String::new();
    }
    if duration_ms < 1000 {
        return format!("{duration_ms}ms");
    }
    let sec = duration_ms as f64 / 1000.0;
    if sec < 10.0 {
        let tenths = (sec * 10.0 + 0.5).floor() / 10.0;
        return format!("{tenths:.1}s");
    }
    let whole = (sec + 0.5).floor() as i64;
    if whole < 60 {
        return format!("{whole}s");
    }
    format!("{}m {}s", whole / 60, whole % 60)
}

pub fn inline_output_snippet(
    raw_output_preview: Option<String>,
    max_lines: i32,
    max_chars: i32,
) -> String {
    let raw = raw_output_preview.unwrap_or_default();
    let src = raw.trim();
    if src.is_empty() {
        return String::new();
    }
    let lines: Vec<&str> = src
        .split('\n')
        .map(|l| l.strip_suffix('\r').unwrap_or(l))
        .collect();
    let limit_lines = max_lines.max(1) as usize;
    let limit_chars = max_chars.max(40) as usize;
    let mut sb = String::new();
    let mut shown = 0usize;

    for line in lines.iter().take(limit_lines) {
        if !sb.is_empty() {
            sb.push('\n');
        }
        let cur_chars = sb.chars().count();
        if cur_chars >= limit_chars {
            break;
        }
        let remain = limit_chars - cur_chars;
        if line.chars().count() > remain {
            let prefix: String = line.chars().take(remain).collect();
            sb.push_str(&prefix);
            sb.push('…');
            shown += 1;
            break;
        }
        sb.push_str(line);
        shown += 1;
    }

    if lines.len() > shown && sb.chars().count() + 4 < limit_chars && !sb.ends_with('…') {
        sb.push_str(&format!("\n… (+{} lines)", lines.len() - shown));
    }
    sb
}

pub fn inspect_body_from_entry(entry_json: Option<String>) -> Result<String, String> {
    let raw = entry_json.unwrap_or_default();
    let e: EntryDto = serde_json::from_str(&raw).map_err(|err| format!("entry json: {err}"))?;
    let v = if e.display_verb.is_empty() {
        &e.verb
    } else {
        &e.display_verb
    };
    let t = if e.display_target.is_empty() {
        &e.target
    } else {
        &e.display_target
    };
    let headline = if t.is_empty() {
        v.to_string()
    } else if v.is_empty() {
        t.to_string()
    } else {
        format!("{v} · {t}")
    };

    let mut md = String::new();
    md.push_str("## ");
    md.push_str(&headline);
    md.push_str("\n\n- Status: **");
    md.push_str(if e.ok { "Completed" } else { "Failed" });
    md.push_str("**");
    if e.exit_code >= 0 {
        md.push_str(&format!(" (exit `{}`)", e.exit_code));
    }
    let dur = format_duration_label(e.duration_ms);
    if !dur.is_empty() {
        md.push_str(&format!(" · Duration: `{dur}`"));
    }
    if e.has_diff && (e.diff_add > 0 || e.diff_del > 0) {
        md.push_str(&format!(" · Diff: `+{} -{}`", e.diff_add, e.diff_del));
    }
    if !e.detail.is_empty() && !e.has_diff {
        md.push_str(&format!(" · {}", e.detail));
    }
    md.push('\n');
    if !e.raw_command.is_empty() {
        md.push_str("\n### Command / Target\n```sh\n");
        md.push_str(e.raw_command.trim());
        md.push_str("\n```\n");
    }
    if !e.raw_output_preview.is_empty() {
        md.push_str("\n### Output\n```\n");
        md.push_str(e.raw_output_preview.trim());
        md.push_str("\n```\n");
    }
    Ok(md)
}

pub fn compact_row_label_from_entry(entry_json: Option<String>) -> Result<String, String> {
    let raw = entry_json.unwrap_or_default();
    let e: EntryDto = serde_json::from_str(&raw).map_err(|err| format!("entry json: {err}"))?;
    let headline = if e.target.is_empty() {
        e.verb.clone()
    } else if e.verb.is_empty() {
        e.target.clone()
    } else {
        format!("{} {}", e.verb, e.target)
    };
    let mut sb = String::new();
    sb.push_str(if e.ok { "✓ " } else { "✕ " });
    sb.push_str(&headline);
    if e.has_diff && (e.diff_add > 0 || e.diff_del > 0) {
        sb.push_str(&format!(" (+{} -{})", e.diff_add, e.diff_del));
    } else if !e.detail.is_empty() {
        sb.push_str(&format!(" · {}", e.detail));
    }
    let dur = format_duration_label(e.duration_ms);
    if !dur.is_empty() {
        sb.push_str(&format!(" · {dur}"));
    }
    Ok(sb)
}

pub(crate) fn dispatch(
    name: &str,
    args: &[serde_json::Value],
) -> Result<serde_json::Value, String> {
    match name {
        "isInternalRuntimeDirective" => Ok(serde_json::Value::Bool(is_internal_runtime_directive(
            crate::codec::arg(args, 0)?,
        ))),
        "looksLikeUnifiedDiff" => Ok(serde_json::Value::Bool(looks_like_unified_diff(
            crate::codec::arg(args, 0)?,
        ))),
        "countDiffLines" => Ok(serde_json::Value::String(count_diff_lines_json(
            crate::codec::arg(args, 0)?,
        ))),
        "extractDiffBody" => Ok(serde_json::Value::String(extract_diff_body(
            crate::codec::arg(args, 0)?,
        ))),
        "basenameOf" => Ok(serde_json::Value::String(basename_of(crate::codec::arg(
            args, 0,
        )?))),
        "shortenAndroidPaths" => Ok(serde_json::Value::String(shorten_android_paths(
            crate::codec::arg(args, 0)?,
        ))),
        "summarizeShell" => Ok(serde_json::Value::String(summarize_shell_json(
            crate::codec::arg(args, 0)?,
        ))),
        "humanizeInspectOp" => Ok(serde_json::Value::String(humanize_inspect_op(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        ))),
        "inFlightLabel" => Ok(serde_json::Value::String(in_flight_label(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        ))),
        "fromToolCall" => Ok(serde_json::Value::String(from_tool_call_json(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
        )?)),
        "fromBubbleJson" => Ok(serde_json::Value::String(from_bubble_json(
            crate::codec::arg(args, 0)?,
        )?)),
        "durationLabel" => Ok(serde_json::Value::String(format_duration_label(
            crate::codec::arg(args, 0)?,
        ))),
        "inlineOutputSnippet" => Ok(serde_json::Value::String(inline_output_snippet(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        ))),
        "inspectBody" => Ok(serde_json::Value::String(inspect_body_from_entry(
            crate::codec::arg(args, 0)?,
        )?)),
        "compactRowLabel" => Ok(serde_json::Value::String(compact_row_label_from_entry(
            crate::codec::arg(args, 0)?,
        )?)),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn shell_boilerplate_cp_echo_and_inspect_summaries_match() {
        let json_str = from_tool_call_json(
            Some("run_shell".to_string()),
            Some(r#"{"command":"export PATH=/system/bin; unset LD_LIBRARY_PATH; WD=/data/local/tmp/w; mkdir -p $WD; cd $WD; unzip -o -q base.apk 'classes*.dex'"}"#.to_string()),
            Some("OK".to_string()),
            120,
        )
        .unwrap();
        let entry: EntryDto = serde_json::from_str(&json_str).unwrap();
        assert_eq!(entry.verb, "Run");
        assert_eq!(entry.target, "unzip -o -q base.apk 'classes*.dex'");
        assert_eq!(entry.display_verb, "Extract");
        assert_eq!(entry.display_target, "base.apk");

        let echo_ls: EntryDto = serde_json::from_str(
            &from_tool_call_json(
                Some("run_shell".to_string()),
                Some(r#"{"command":"echo \"== .tools ==\"; ls -la .tools"}"#.to_string()),
                Some("total 0".to_string()),
                50,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(echo_ls.display_verb, "Browse");
        assert_eq!(echo_ls.display_target, ".tools");

        let inspect_m: EntryDto = serde_json::from_str(
            &from_tool_call_json(
                Some("inspect_dispatch".to_string()),
                Some(r#"{"tool":"inspect_android_method","target":"/tmp/base.apk","options":{"class":"com.example.vip.VipManager","method":"k"}}"#.to_string()),
                Some("found=true".to_string()),
                80,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(inspect_m.display_verb, "Disassemble method");
        assert_eq!(inspect_m.display_target, "VipManager.k");

        assert_eq!(format_duration_label(1350), "1.4s");
    }

    #[test]
    fn internal_directives_and_errors_behave_cleanly() {
        let int1: EntryDto = serde_json::from_str(
            &from_tool_call_json(
                Some("run_shell".to_string()),
                None,
                Some("[RUNTIME NOT_EXECUTED: TARGET_UI_BASELINE_REQUIRED]".to_string()),
                5,
            )
            .unwrap(),
        )
        .unwrap();
        assert!(int1.internal_only);

        let err1: EntryDto = serde_json::from_str(
            &from_tool_call_json(
                Some("edit_file".to_string()),
                None,
                Some("[TOOL ERROR: old_string not found]".to_string()),
                5,
            )
            .unwrap(),
        )
        .unwrap();
        assert!(!err1.internal_only);
        assert!(!err1.ok);

        let diff_out =
            "Edited /data/local/tmp/src/Foo.java [strategy=exact]\n@@ -2 +2 @@\n-old\n+a\n+b";
        let edit: EntryDto = serde_json::from_str(
            &from_tool_call_json(
                Some("edit_file".to_string()),
                Some(r#"{"path":"src/Foo.java"}"#.to_string()),
                Some(diff_out.to_string()),
                420,
            )
            .unwrap(),
        )
        .unwrap();
        assert!(edit.has_diff);
        assert_eq!(edit.diff_add, 2);
        assert_eq!(edit.diff_del, 1);

        let nonroot_fail: EntryDto = serde_json::from_str(
            &from_tool_call_json(
                Some("run_shell".to_string()),
                Some(r#"{"command":"ls /missing"}"#.to_string()),
                Some(
                    "ls: /missing: No such file or directory\n[exit 2; non-root shell]".to_string(),
                ),
                35,
            )
            .unwrap(),
        )
        .unwrap();
        assert!(!nonroot_fail.ok);
        assert_eq!(nonroot_fail.exit_code, 2);
    }
}

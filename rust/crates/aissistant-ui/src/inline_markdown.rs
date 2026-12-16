//! Inline markdown spans and session drawer time grouping.

use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::collections::BTreeMap;

pub const GROUP_TODAY: &str = "Hari Ini";
pub const GROUP_YESTERDAY: &str = "Kemarin";
pub const GROUP_PREVIOUS_7_DAYS: &str = "7 Hari Terakhir";
pub const GROUP_OLDER: &str = "Lebih Lama";

const ONE_DAY_MS: i64 = 86_400_000;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct SegmentJson {
    pub text: String,
    pub style: String,
    pub url: String,
}

fn is_markdown_punct(ch: char) -> bool {
    matches!(ch, '*' | '_' | '`' | '~' | '[' | ']')
}

fn is_word_boundary_before(chars: &[char], idx: usize) -> bool {
    if idx == 0 {
        return true;
    }
    let prev = chars[idx - 1];
    !prev.is_alphanumeric() && prev != '_'
}

fn is_word_boundary_after(chars: &[char], idx: usize) -> bool {
    if idx + 1 >= chars.len() {
        return true;
    }
    let next = chars[idx + 1];
    !next.is_alphanumeric() && next != '_'
}

fn find_char(chars: &[char], target: char, start: usize) -> Option<usize> {
    (start..chars.len()).find(|&idx| chars[idx] == target)
}

fn find_pair(chars: &[char], target: char, start: usize) -> Option<usize> {
    if start + 1 >= chars.len() {
        return None;
    }
    (start..chars.len() - 1).find(|&idx| chars[idx] == target && chars[idx + 1] == target)
}

fn find_matching_paren(chars: &[char], start: usize) -> Option<usize> {
    let mut depth = 1usize;
    for (offset, &ch) in chars[start..].iter().enumerate() {
        if ch == '(' {
            depth += 1;
        } else if ch == ')' {
            depth -= 1;
            if depth == 0 {
                return Some(start + offset);
            }
        } else if ch.is_whitespace() {
            return None;
        }
    }
    None
}

fn find_closing_single(chars: &[char], start: usize, delim: char) -> Option<usize> {
    let mut idx = start;
    while idx < chars.len() {
        if chars[idx] == delim && chars[idx - 1] != '\\' {
            if idx + 1 < chars.len() && chars[idx + 1] == delim {
                idx += 2;
                continue;
            }
            return Some(idx);
        }
        idx += 1;
    }
    None
}

fn find_closing_single_boundary(chars: &[char], start: usize, delim: char) -> Option<usize> {
    (start..chars.len()).find(|&idx| {
        chars[idx] == delim && chars[idx - 1] != '\\' && is_word_boundary_after(chars, idx)
    })
}

fn find_inline_math_end(chars: &[char], start: usize) -> Option<usize> {
    if start >= chars.len() || chars[start].is_whitespace() {
        return None;
    }
    let mut idx = start;
    while idx < chars.len() {
        let ch = chars[idx];
        if ch == '\n' {
            return None;
        }
        if ch == '$' && idx > start && chars[idx - 1] != '\\' {
            if chars[idx - 1].is_whitespace() {
                return None;
            }
            if idx + 1 < chars.len() && chars[idx + 1].is_ascii_digit() {
                return None;
            }
            let inner: String = chars[start..idx].iter().collect();
            let first = inner.chars().next().unwrap_or(' ');
            // Reject currency ranges like "$100 and $200" unless unambiguous math expression
            if first.is_ascii_digit()
                && !inner.contains('\\')
                && !inner.contains('^')
                && !inner.contains('_')
                && !inner.contains('=')
            {
                return None;
            }
            return Some(idx);
        }
        idx += 1;
    }
    None
}

fn find_inline_paren_math_end(chars: &[char], start: usize) -> Option<usize> {
    let mut idx = start;
    while idx + 1 < chars.len() {
        if chars[idx] == '\n' {
            return None;
        }
        if chars[idx] == '\\' && chars[idx + 1] == ')' {
            return Some(idx);
        }
        idx += 1;
    }
    None
}

fn flush_plain(out: &mut Vec<SegmentJson>, plain: &mut String) {
    if !plain.is_empty() {
        out.push(SegmentJson {
            text: std::mem::take(plain),
            style: "TEXT".to_string(),
            url: String::new(),
        });
    }
}

/// Tokenizes one inline Markdown line into `{text, style, url}` segments.
pub fn parse_inline_markdown(line: Option<String>) -> Result<String, String> {
    let Some(raw) = line else {
        return Ok("[]".to_string());
    };
    if raw.is_empty() {
        return Ok("[]".to_string());
    }

    let chars: Vec<char> = raw.chars().collect();
    let n = chars.len();
    let mut out: Vec<SegmentJson> = Vec::new();
    let mut plain = String::new();
    let mut i = 0usize;

    while i < n {
        let c = chars[i];

        // 1. Escaped delimiter \* \_ \` \~ \[ \] \$
        if c == '\\' && i + 1 < n && (is_markdown_punct(chars[i + 1]) || chars[i + 1] == '$') {
            plain.push(chars[i + 1]);
            i += 2;
            continue;
        }

        // 1b. Inline math \(...\)
        if c == '\\'
            && i + 1 < n
            && chars[i + 1] == '('
            && let Some(end) = find_inline_paren_math_end(&chars, i + 2)
            && end > i + 2
        {
            flush_plain(&mut out, &mut plain);
            let inner: String = chars[i + 2..end].iter().collect();
            out.push(SegmentJson {
                text: inner,
                style: "MATH".to_string(),
                url: String::new(),
            });
            i = end + 2;
            continue;
        }

        // 1c. Inline math $...$ (ignoring $$ display delimiters and currency amounts like $100)
        if c == '$'
            && (i + 1 >= n || chars[i + 1] != '$')
            && (i == 0 || !chars[i - 1].is_ascii_digit())
            && let Some(end) = find_inline_math_end(&chars, i + 1)
            && end > i + 1
        {
            flush_plain(&mut out, &mut plain);
            let inner: String = chars[i + 1..end].iter().collect();
            out.push(SegmentJson {
                text: inner,
                style: "MATH".to_string(),
                url: String::new(),
            });
            i = end + 1;
            continue;
        }

        // 2. Inline code `...`
        if c == '`'
            && let Some(end) = find_char(&chars, '`', i + 1)
            && end > i + 1
        {
            flush_plain(&mut out, &mut plain);
            let inner: String = chars[i + 1..end].iter().collect();
            out.push(SegmentJson {
                text: inner,
                style: "CODE".to_string(),
                url: String::new(),
            });
            i = end + 1;
            continue;
        }

        // 3. Link [label](url)
        if c == '['
            && let Some(close_bracket) = find_char(&chars, ']', i + 1)
            && close_bracket > i + 1
            && close_bracket + 1 < n
            && chars[close_bracket + 1] == '('
            && let Some(close_paren) = find_matching_paren(&chars, close_bracket + 2)
            && close_paren > close_bracket + 2
        {
            let label: String = chars[i + 1..close_bracket].iter().collect();
            let url_raw: String = chars[close_bracket + 2..close_paren].iter().collect();
            let url = url_raw.trim().to_string();
            if !label.is_empty() && !url.is_empty() && !url.contains(' ') {
                flush_plain(&mut out, &mut plain);
                out.push(SegmentJson {
                    text: label,
                    style: "LINK".to_string(),
                    url,
                });
                i = close_paren + 1;
                continue;
            }
        }

        // 4. Bold **...**
        if c == '*'
            && i + 1 < n
            && chars[i + 1] == '*'
            && let Some(end) = find_pair(&chars, '*', i + 2)
            && end > i + 2
        {
            flush_plain(&mut out, &mut plain);
            let inner: String = chars[i + 2..end].iter().collect();
            out.push(SegmentJson {
                text: inner,
                style: "BOLD".to_string(),
                url: String::new(),
            });
            i = end + 2;
            continue;
        }

        // 5. Strikethrough ~~...~~
        if c == '~'
            && i + 1 < n
            && chars[i + 1] == '~'
            && let Some(end) = find_pair(&chars, '~', i + 2)
            && end > i + 2
        {
            flush_plain(&mut out, &mut plain);
            let inner: String = chars[i + 2..end].iter().collect();
            out.push(SegmentJson {
                text: inner,
                style: "STRIKE".to_string(),
                url: String::new(),
            });
            i = end + 2;
            continue;
        }

        // 6. Italic *...* (single asterisk, non-space after opening & before closing)
        if c == '*'
            && (i + 1 >= n || chars[i + 1] != '*')
            && i + 1 < n
            && !chars[i + 1].is_whitespace()
            && let Some(end) = find_closing_single(&chars, i + 1, '*')
            && end > i + 1
            && !chars[end - 1].is_whitespace()
        {
            flush_plain(&mut out, &mut plain);
            let inner: String = chars[i + 1..end].iter().collect();
            out.push(SegmentJson {
                text: inner,
                style: "ITALIC".to_string(),
                url: String::new(),
            });
            i = end + 1;
            continue;
        }

        // 7. Italic _..._ ONLY at word boundary (snake_case_names stay literal)
        if c == '_'
            && is_word_boundary_before(&chars, i)
            && i + 1 < n
            && chars[i + 1] != '_'
            && !chars[i + 1].is_whitespace()
            && let Some(end) = find_closing_single_boundary(&chars, i + 1, '_')
            && end > i + 1
            && !chars[end - 1].is_whitespace()
        {
            flush_plain(&mut out, &mut plain);
            let inner: String = chars[i + 1..end].iter().collect();
            out.push(SegmentJson {
                text: inner,
                style: "ITALIC".to_string(),
                url: String::new(),
            });
            i = end + 1;
            continue;
        }

        plain.push(c);
        i += 1;
    }

    flush_plain(&mut out, &mut plain);
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

fn bucket_for_days(age_days: i64) -> &'static str {
    if age_days <= 0 {
        GROUP_TODAY
    } else if age_days == 1 {
        GROUP_YESTERDAY
    } else if age_days < 7 {
        GROUP_PREVIOUS_7_DAYS
    } else {
        GROUP_OLDER
    }
}

/// Categorizes a session timestamp into calendar day buckets using explicit UTC offsets.
pub fn categorize_with_offsets(
    session_updated_at_ms: i64,
    session_offset_sec: i32,
    reference_now_ms: i64,
    ref_offset_sec: i32,
) -> Result<String, String> {
    let clamped_session = session_updated_at_ms.max(0);
    let clamped_ref = reference_now_ms.max(0);
    let session_day =
        (clamped_session + i64::from(session_offset_sec) * 1000).div_euclid(ONE_DAY_MS);
    let ref_day = (clamped_ref + i64::from(ref_offset_sec) * 1000).div_euclid(ONE_DAY_MS);
    Ok(bucket_for_days(ref_day - session_day).to_string())
}

#[derive(Deserialize)]
struct GroupEntryInput {
    index: usize,
    #[serde(rename = "updatedAtMs")]
    updated_at_ms: i64,
    #[serde(rename = "offsetSec")]
    offset_sec: i32,
}

#[derive(Serialize)]
struct GroupBucketOutput<'a> {
    group: &'a str,
    indices: Vec<usize>,
}

/// Groups session descriptors `{index, updatedAtMs, offsetSec}` into canonical non-empty buckets.
pub fn group_sessions_json(
    sessions_json: Option<String>,
    reference_now_ms: i64,
    ref_offset_sec: i32,
) -> Result<String, String> {
    let raw = sessions_json.unwrap_or_else(|| "[]".to_string());
    if raw.trim().is_empty() {
        return Ok("[]".to_string());
    }
    let items: Vec<GroupEntryInput> =
        serde_json::from_str(&raw).map_err(|e| format!("invalid sessions json: {e}"))?;
    let clamped_ref = reference_now_ms.max(0);
    let ref_day = (clamped_ref + i64::from(ref_offset_sec) * 1000).div_euclid(ONE_DAY_MS);

    let order = [
        GROUP_TODAY,
        GROUP_YESTERDAY,
        GROUP_PREVIOUS_7_DAYS,
        GROUP_OLDER,
    ];
    let mut buckets: BTreeMap<&str, Vec<usize>> = BTreeMap::new();
    for &b in &order {
        buckets.insert(b, Vec::new());
    }

    for item in items {
        let clamped_s = item.updated_at_ms.max(0);
        let session_day = (clamped_s + i64::from(item.offset_sec) * 1000).div_euclid(ONE_DAY_MS);
        let bucket = bucket_for_days(ref_day - session_day);
        if let Some(list) = buckets.get_mut(bucket) {
            list.push(item.index);
        }
    }

    let mut out = Vec::new();
    for &b in &order {
        if let Some(indices) = buckets.remove(b)
            && !indices.is_empty()
        {
            out.push(GroupBucketOutput { group: b, indices });
        }
    }
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

#[derive(Deserialize)]
struct FilterEntryInput {
    index: usize,
    #[serde(default)]
    title: String,
    #[serde(default)]
    preview: String,
    #[serde(default, alias = "workspaceLabel")]
    workspace_label: String,
    #[serde(default, alias = "workspacePath")]
    workspace_path: String,
}

fn normalize_ws_path(raw: &str) -> String {
    let trimmed = raw.trim().replace('\\', "/");
    if trimmed.is_empty() || !trimmed.starts_with('/') {
        return String::new();
    }
    let parts: Vec<&str> = trimmed
        .split('/')
        .filter(|s| !s.is_empty() && *s != ".")
        .collect();
    let mut collapsed = if parts.is_empty() {
        "/".to_string()
    } else {
        format!("/{}", parts.join("/"))
    };
    if collapsed == "/sdcard" {
        collapsed = "/storage/emulated/0".to_string();
    } else if let Some(rest) = collapsed.strip_prefix("/sdcard/") {
        collapsed = format!("/storage/emulated/0/{rest}");
    } else if collapsed == "/storage/self/primary" {
        collapsed = "/storage/emulated/0".to_string();
    } else if let Some(rest) = collapsed.strip_prefix("/storage/self/primary/") {
        collapsed = format!("/storage/emulated/0/{rest}");
    }
    collapsed
}

fn ws_display_name(norm_path: &str) -> String {
    if norm_path.is_empty() {
        return String::new();
    }
    if norm_path == "/storage/emulated/0" {
        return "Internal Storage".to_string();
    }
    if norm_path == "/" {
        return "/".to_string();
    }
    norm_path
        .rsplit('/')
        .next()
        .filter(|s| !s.is_empty())
        .unwrap_or(norm_path)
        .to_string()
}

/// Filters `{index, title, preview, workspaceLabel, workspacePath}` descriptors by case-insensitive substring query.
pub fn filter_sessions_json(
    sessions_json: Option<String>,
    query: Option<String>,
) -> Result<String, String> {
    let raw = sessions_json.unwrap_or_else(|| "[]".to_string());
    if raw.trim().is_empty() {
        return Ok("[]".to_string());
    }
    let items: Vec<FilterEntryInput> =
        serde_json::from_str(&raw).map_err(|e| format!("invalid filter json: {e}"))?;
    let q = query.unwrap_or_default().trim().to_lowercase();
    let indices: Vec<usize> = if q.is_empty() {
        items.into_iter().map(|i| i.index).collect()
    } else {
        items
            .into_iter()
            .filter(|i| {
                i.title.to_lowercase().contains(&q)
                    || i.preview.to_lowercase().contains(&q)
                    || i.workspace_label.to_lowercase().contains(&q)
                    || i.workspace_path.to_lowercase().contains(&q)
            })
            .map(|i| i.index)
            .collect()
    };
    serde_json::to_string(&indices).map_err(|e| e.to_string())
}

fn cap_preview_chars(text: &str, max_chars: usize) -> String {
    let flat = text.replace('\n', " ");
    let trimmed = flat.trim();
    if trimmed.chars().count() <= max_chars {
        trimmed.to_string()
    } else {
        let prefix: String = trimmed.chars().take(max_chars).collect();
        format!("{prefix}...")
    }
}

fn strip_attachment_headers(raw: &str) -> String {
    let mut s = raw.trim().to_string();
    loop {
        let trimmed = s.trim_start();
        if let Some(after_prefix) = trimmed.strip_prefix("[attached file on device:") {
            if let Some(close_idx) = after_prefix.find(']') {
                s = after_prefix[close_idx + 1..].to_string();
                continue;
            }
            // Truncated legacy title like "[attached file on device: /storage/emula…"
            return String::new();
        }
        break;
    }
    let mut out_lines = Vec::new();
    let mut skipping_leading = true;
    for line in s.lines() {
        let lt = line.trim();
        if lt.starts_with("[attached file on device:") && lt.ends_with(']') {
            continue;
        }
        if skipping_leading && lt.is_empty() {
            continue;
        }
        skipping_leading = false;
        out_lines.push(line);
    }
    out_lines.join("\n").trim().to_string()
}

fn clean_session_text_or_attachment(
    raw: &str,
    bubble: Option<&serde_json::Map<String, Value>>,
) -> String {
    let cleaned = strip_attachment_headers(raw);
    if !cleaned.is_empty() {
        return cleaned;
    }
    if let Some(b) = bubble {
        if let Some(arr) = b.get("attachments").and_then(Value::as_array)
            && let Some(first) = arr.first()
        {
            let name = first
                .get("name")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string)
                .or_else(|| {
                    first
                        .get("path")
                        .and_then(Value::as_str)
                        .and_then(|p| p.rsplit(['/', '\\']).next())
                        .map(ToString::to_string)
                });
            if let Some(n) = name {
                return if arr.len() > 1 {
                    format!("{n} +{}", arr.len() - 1)
                } else {
                    n
                };
            }
        }
        if let Some(name) = b
            .get("turn_snapshot")
            .and_then(Value::as_object)
            .and_then(|s| s.get("attachment_name"))
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
        {
            return name.to_string();
        }
    }
    String::new()
}

/// Normalizes a session JSON object string into `SessionItem` display fields.
pub fn parse_session_item_json(
    session_json: Option<String>,
    current_active_id: Option<String>,
) -> Result<String, String> {
    let active_id = current_active_id.unwrap_or_default();
    let Some(raw) = session_json else {
        return Ok(json!({
            "id": "",
            "title": "New Chat",
            "updatedAtMs": 0i64,
            "modelLabel": "",
            "previewSnippet": "",
            "bubbleCount": 0usize,
            "isActive": false,
            "isPinned": false,
            "status": "",
            "tags": "",
            "workspacePath": "",
            "workspaceLabel": ""
        })
        .to_string());
    };
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(json!({
            "id": "",
            "title": "New Chat",
            "updatedAtMs": 0i64,
            "modelLabel": "",
            "previewSnippet": "",
            "bubbleCount": 0usize,
            "isActive": false,
            "isPinned": false,
            "status": "",
            "tags": "",
            "workspacePath": "",
            "workspaceLabel": ""
        })
        .to_string());
    }

    let obj: Value =
        serde_json::from_str(trimmed).map_err(|e| format!("invalid session json: {e}"))?;
    let sid = obj
        .get("id")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let is_active = sid == active_id;

    let bubbles = obj.get("bubbles").and_then(Value::as_array);
    let bubble_count = bubbles.map_or(0usize, Vec::len);

    let preview_snippet = bubbles
        .and_then(|arr| arr.last())
        .and_then(|last| {
            let text = last.get("text").and_then(Value::as_str).unwrap_or("");
            let cleaned = clean_session_text_or_attachment(text, last.as_object());
            if cleaned.is_empty() {
                None
            } else {
                Some(cap_preview_chars(&cleaned, 80))
            }
        })
        .unwrap_or_default();

    let meta = obj.get("session_meta").and_then(Value::as_object);
    let is_pinned = meta
        .and_then(|m| m.get("pinned"))
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let tags = meta
        .and_then(|m| m.get("tags"))
        .and_then(Value::as_array)
        .map(|arr| Value::Array(arr.clone()).to_string())
        .unwrap_or_default();

    let explicit_status = meta
        .and_then(|m| m.get("status"))
        .and_then(Value::as_str)
        .map(str::trim)
        .unwrap_or("");
    let status = if !explicit_status.is_empty() {
        explicit_status.to_string()
    } else if let Some(arr) = bubbles {
        arr.iter()
            .rev()
            .filter_map(Value::as_object)
            .filter(|row| row.get("role").and_then(Value::as_str) == Some("run_activity"))
            .filter_map(|row| row.get("outcome").and_then(Value::as_str))
            .map(str::trim)
            .find(|o| !o.is_empty())
            .unwrap_or("")
            .to_string()
    } else {
        String::new()
    };

    let raw_title = obj
        .get("title")
        .and_then(Value::as_str)
        .unwrap_or("New Chat");
    let title = {
        let cleaned = strip_attachment_headers(raw_title);
        if !cleaned.is_empty() {
            cleaned
        } else if let Some(first_user) = bubbles.and_then(|arr| {
            arr.iter()
                .filter_map(Value::as_object)
                .find(|row| row.get("role").and_then(Value::as_str) == Some("user"))
        }) {
            let txt = first_user.get("text").and_then(Value::as_str).unwrap_or("");
            let derived = clean_session_text_or_attachment(txt, Some(first_user));
            if derived.is_empty() {
                "New Chat".to_string()
            } else {
                cap_preview_chars(&derived, 40)
            }
        } else {
            "New Chat".to_string()
        }
    };
    let updated_at_ms = obj
        .get("updated")
        .and_then(Value::as_i64)
        .or_else(|| obj.get("t").and_then(Value::as_i64))
        .unwrap_or(0i64);
    let model_label = obj
        .get("model")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let raw_ws_path = meta
        .and_then(|m| m.get("workspace_path"))
        .and_then(Value::as_str)
        .unwrap_or("");
    let workspace_path = normalize_ws_path(raw_ws_path);
    let explicit_ws_label = meta
        .and_then(|m| m.get("workspace_label"))
        .and_then(Value::as_str)
        .map(str::trim)
        .unwrap_or("");
    let workspace_label = if workspace_path.is_empty() {
        String::new()
    } else if !explicit_ws_label.is_empty() {
        explicit_ws_label.to_string()
    } else {
        ws_display_name(&workspace_path)
    };

    Ok(json!({
        "id": sid,
        "title": title,
        "updatedAtMs": updated_at_ms,
        "modelLabel": model_label,
        "previewSnippet": preview_snippet,
        "bubbleCount": bubble_count,
        "isActive": is_active,
        "isPinned": is_pinned,
        "status": status,
        "tags": tags,
        "workspacePath": workspace_path,
        "workspaceLabel": workspace_label
    })
    .to_string())
}

#[derive(Deserialize)]
struct DrawerSectionItemInput {
    index: usize,
    #[serde(default, alias = "updatedAtMs")]
    updated_at_ms: i64,
    #[serde(default, alias = "isActive")]
    is_active: bool,
    #[serde(default, alias = "isPinned")]
    is_pinned: bool,
    #[serde(default)]
    status: String,
    #[serde(default, alias = "workspacePath")]
    workspace_path: String,
    #[serde(default, alias = "workspaceLabel")]
    workspace_label: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DrawerRowOutput {
    index: usize,
    show_dot: bool,
    age_label: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProjectGroupOutput {
    workspace_path: String,
    workspace_label: String,
    latest_updated_at_ms: i64,
    items: Vec<DrawerRowOutput>,
}

#[derive(Serialize)]
struct DrawerSectionsOutput {
    projects: Vec<ProjectGroupOutput>,
    conversations: Vec<DrawerRowOutput>,
}

fn format_compact_age_and_dot(
    updated_at_ms: i64,
    now_ms: i64,
    is_active: bool,
    status: &str,
) -> (bool, String) {
    let running = status.eq_ignore_ascii_case("running");
    let diff_ms = (now_ms - updated_at_ms).max(0);
    if is_active || running || updated_at_ms <= 0 || diff_ms < ONE_DAY_MS {
        return (true, String::new());
    }
    let days = diff_ms / ONE_DAY_MS;
    if days < 30 {
        (false, format!("{days}d"))
    } else if days < 365 {
        (false, format!("{}mo", (days / 30).max(1)))
    } else {
        (false, format!("{}y", (days / 365).max(1)))
    }
}

/// Groups session descriptors into workspace-grouped `projects` and standalone `conversations`
/// with compact age labels (`●` dot for `<24h`/active/running, `1d`/`7d`/`1mo` otherwise).
pub fn group_drawer_sections_json(
    items_json: Option<String>,
    now_ms: i64,
) -> Result<String, String> {
    let raw = items_json.unwrap_or_else(|| "[]".to_string());
    if raw.trim().is_empty() {
        return serde_json::to_string(&DrawerSectionsOutput {
            projects: Vec::new(),
            conversations: Vec::new(),
        })
        .map_err(|e| e.to_string());
    }
    let items: Vec<DrawerSectionItemInput> =
        serde_json::from_str(&raw).map_err(|e| format!("invalid drawer items json: {e}"))?;

    let mut project_buckets: std::collections::BTreeMap<
        String,
        (String, i64, Vec<DrawerSectionItemInput>),
    > = std::collections::BTreeMap::new();
    let mut standalone: Vec<DrawerSectionItemInput> = Vec::new();

    for mut item in items {
        let norm_ws = normalize_ws_path(&item.workspace_path);
        if norm_ws.is_empty() {
            standalone.push(item);
        } else {
            let lbl = {
                let t = item.workspace_label.trim();
                if t.is_empty() {
                    ws_display_name(&norm_ws)
                } else {
                    t.to_string()
                }
            };
            item.workspace_path = norm_ws.clone();
            item.workspace_label = lbl.clone();
            let entry = project_buckets
                .entry(norm_ws)
                .or_insert_with(|| (lbl, i64::MIN, Vec::new()));
            if item.updated_at_ms > entry.1 {
                entry.1 = item.updated_at_ms;
            }
            entry.2.push(item);
        }
    }

    let sort_items = |rows: &mut Vec<DrawerSectionItemInput>| {
        rows.sort_by(|a, b| {
            b.is_pinned
                .cmp(&a.is_pinned)
                .then_with(|| b.updated_at_ms.cmp(&a.updated_at_ms))
        });
    };
    let to_row = |it: DrawerSectionItemInput| -> DrawerRowOutput {
        let (show_dot, age_label) =
            format_compact_age_and_dot(it.updated_at_ms, now_ms, it.is_active, &it.status);
        DrawerRowOutput {
            index: it.index,
            show_dot,
            age_label,
        }
    };

    let mut projects: Vec<ProjectGroupOutput> = project_buckets
        .into_iter()
        .map(|(ws_path, (ws_label, latest_ms, mut rows))| {
            sort_items(&mut rows);
            ProjectGroupOutput {
                workspace_path: ws_path,
                workspace_label: ws_label,
                latest_updated_at_ms: latest_ms.max(0),
                items: rows.into_iter().map(to_row).collect(),
            }
        })
        .collect();
    projects.sort_by(|a, b| {
        b.latest_updated_at_ms
            .cmp(&a.latest_updated_at_ms)
            .then_with(|| a.workspace_label.cmp(&b.workspace_label))
    });

    sort_items(&mut standalone);
    let conversations: Vec<DrawerRowOutput> = standalone.into_iter().map(to_row).collect();

    serde_json::to_string(&DrawerSectionsOutput {
        projects,
        conversations,
    })
    .map_err(|e| e.to_string())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "parseInline" => {
            let line: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(parse_inline_markdown(line)?))
        }
        "categorizeWithOffsets" => {
            let session_ms: i64 = crate::codec::arg(args, 0)?;
            let session_off: i32 = crate::codec::arg(args, 1)?;
            let ref_ms: i64 = crate::codec::arg(args, 2)?;
            let ref_off: i32 = crate::codec::arg(args, 3)?;
            Ok(Value::String(categorize_with_offsets(
                session_ms,
                session_off,
                ref_ms,
                ref_off,
            )?))
        }
        "groupSessions" => {
            let sessions_json: Option<String> = crate::codec::arg(args, 0)?;
            let ref_ms: i64 = crate::codec::arg(args, 1)?;
            let ref_off: i32 = crate::codec::arg(args, 2)?;
            Ok(Value::String(group_sessions_json(
                sessions_json,
                ref_ms,
                ref_off,
            )?))
        }
        "filterSessions" => {
            let sessions_json: Option<String> = crate::codec::arg(args, 0)?;
            let query: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(filter_sessions_json(sessions_json, query)?))
        }
        "parseSessionItem" => {
            let session_json: Option<String> = crate::codec::arg(args, 0)?;
            let active_id: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(parse_session_item_json(
                session_json,
                active_id,
            )?))
        }
        "groupDrawerSections" => {
            let items_json: Option<String> = crate::codec::arg(args, 0)?;
            let now_ms: i64 = crate::codec::arg(args, 1)?;
            Ok(Value::String(group_drawer_sections_json(
                items_json, now_ms,
            )?))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn inline_markdown_matches_all_styles_and_keeps_snake_case() {
        let json_str = parse_inline_markdown(Some(
            "See **bold** and *italic* and _emph_ plus ~~old~~ `cmd` foo_bar_baz [docs](https://example.org/a(1))"
                .to_string(),
        ))
        .expect("parse");
        let segs: Vec<SegmentJson> = serde_json::from_str(&json_str).expect("json");
        assert!(segs.iter().any(|s| s.style == "BOLD" && s.text == "bold"));
        assert!(
            segs.iter()
                .any(|s| s.style == "ITALIC" && s.text == "italic")
        );
        assert!(segs.iter().any(|s| s.style == "ITALIC" && s.text == "emph"));
        assert!(segs.iter().any(|s| s.style == "STRIKE" && s.text == "old"));
        assert!(segs.iter().any(|s| s.style == "CODE" && s.text == "cmd"));
        assert!(
            segs.iter().any(|s| s.style == "LINK"
                && s.text == "docs"
                && s.url == "https://example.org/a(1)")
        );
        assert!(
            segs.iter()
                .any(|s| s.style == "TEXT" && s.text.contains("foo_bar_baz"))
        );
    }

    #[test]
    fn inline_markdown_escaped_delimiters_stay_literal() {
        let json_str =
            parse_inline_markdown(Some(r"\*lit\* \_under\_ \`code\`".to_string())).expect("parse");
        let segs: Vec<SegmentJson> = serde_json::from_str(&json_str).expect("json");
        assert_eq!(segs.len(), 1);
        assert_eq!(segs[0].style, "TEXT");
        assert_eq!(segs[0].text, "*lit* _under_ `code`");
    }

    #[test]
    fn inline_markdown_parses_math_and_preserves_currency() {
        let math_json = parse_inline_markdown(Some(
            r"Rumus $E=mc^2$ dan \(F = G \frac{m_1 m_2}{r^2}\)".to_string(),
        ))
        .unwrap();
        let segs: Vec<SegmentJson> = serde_json::from_str(&math_json).unwrap();
        assert!(segs.iter().any(|s| s.style == "MATH" && s.text == "E=mc^2"));
        assert!(
            segs.iter()
                .any(|s| s.style == "MATH" && s.text.contains(r"\frac{m_1 m_2}{r^2}"))
        );

        let cur_json =
            parse_inline_markdown(Some("Harga $100 sampai $200 saja.".to_string())).unwrap();
        let cur_segs: Vec<SegmentJson> = serde_json::from_str(&cur_json).unwrap();
        assert!(cur_segs.iter().all(|s| s.style == "TEXT"));
    }

    #[test]
    fn session_time_grouper_calendar_boundaries() {
        // 2026-10-24T00:30:00Z = 1792801800000
        let now = 1_792_801_800_000i64;
        // 2026-10-24T00:01:00Z
        let today = now - 29 * 60 * 1000;
        // 2026-10-23T23:59:00Z
        let yesterday = now - 31 * 60 * 1000;
        let five_days = now - 5 * ONE_DAY_MS;
        let ten_days = now - 10 * ONE_DAY_MS;

        assert_eq!(
            categorize_with_offsets(today, 0, now, 0).unwrap(),
            GROUP_TODAY
        );
        assert_eq!(
            categorize_with_offsets(yesterday, 0, now, 0).unwrap(),
            GROUP_YESTERDAY
        );
        assert_eq!(
            categorize_with_offsets(five_days, 0, now, 0).unwrap(),
            GROUP_PREVIOUS_7_DAYS
        );
        assert_eq!(
            categorize_with_offsets(ten_days, 0, now, 0).unwrap(),
            GROUP_OLDER
        );
        // UTC+7: 2026-10-23T20:00Z is 2026-10-24T03:00+07, ref 2026-10-24T00:30Z is 07:30+07 -> Today!
        assert_eq!(
            categorize_with_offsets(yesterday, 7 * 3600, now, 7 * 3600).unwrap(),
            GROUP_TODAY
        );
    }

    #[test]
    fn group_and_filter_sessions() {
        let items = r#"[
            {"index":0,"updatedAtMs":1792801000000,"offsetSec":0},
            {"index":1,"updatedAtMs":1792790000000,"offsetSec":0}
        ]"#;
        let grouped = group_sessions_json(Some(items.to_string()), 1_792_801_800_000, 0).unwrap();
        let val: Value = serde_json::from_str(&grouped).unwrap();
        let arr = val.as_array().unwrap();
        assert_eq!(arr.len(), 2);
        assert_eq!(arr[0]["group"], GROUP_TODAY);
        assert_eq!(arr[1]["group"], GROUP_YESTERDAY);

        let filt_in = r#"[{"index":0,"title":"Target Security","preview":"smali"},{"index":1,"title":"Net","preview":"packet"}]"#;
        let filtered =
            filter_sessions_json(Some(filt_in.to_string()), Some("PACKET".to_string())).unwrap();
        assert_eq!(filtered, "[1]");
    }

    #[test]
    fn parse_session_item_extracts_preview_and_status() {
        let long_text = "a".repeat(95);
        let sess = json!({
            "id": "sess_1",
            "title": "Audit APK",
            "updated": 1700000000i64,
            "bubbles": [
                {"role": "run_activity", "outcome": "Completed"},
                {"role": "assistant", "text": format!("line1\n{long_text}")}
            ],
            "session_meta": {"pinned": true, "tags": ["apk", "dex"]}
        });
        let out =
            parse_session_item_json(Some(sess.to_string()), Some("sess_1".to_string())).unwrap();
        let v: Value = serde_json::from_str(&out).unwrap();
        assert_eq!(v["id"], "sess_1");
        assert_eq!(v["isActive"], true);
        assert_eq!(v["isPinned"], true);
        assert_eq!(v["status"], "Completed");
        assert_eq!(v["bubbleCount"], 2);
        assert!(v["previewSnippet"].as_str().unwrap().ends_with("..."));
    }

    #[test]
    fn groups_projects_and_conversations_with_compact_age() {
        let sess = json!({
            "id": "p1",
            "title": "Fix API",
            "updated": 1000i64,
            "bubbles": [{"role": "user", "text": "hi"}],
            "session_meta": {"workspace_path": "/sdcard/Projects/nextDanSpring"}
        });
        let parsed: Value =
            serde_json::from_str(&parse_session_item_json(Some(sess.to_string()), None).unwrap())
                .unwrap();
        assert_eq!(
            parsed["workspacePath"],
            "/storage/emulated/0/Projects/nextDanSpring"
        );
        assert_eq!(parsed["workspaceLabel"], "nextDanSpring");

        let now = 1_800_000_000_000i64;
        let items = json!([
            {"index": 0, "updatedAtMs": now - 3_600_000, "isActive": false, "isPinned": false, "status": "", "workspacePath": "/storage/emulated/0/nextDanSpring", "workspaceLabel": "nextDanSpring"},
            {"index": 1, "updatedAtMs": now - 9 * ONE_DAY_MS, "isActive": false, "isPinned": false, "status": "", "workspacePath": "", "workspaceLabel": ""},
            {"index": 2, "updatedAtMs": now - 7 * ONE_DAY_MS, "isActive": false, "isPinned": true, "status": "", "workspacePath": "", "workspaceLabel": ""}
        ]);
        let grouped: Value = serde_json::from_str(
            &group_drawer_sections_json(Some(items.to_string()), now).unwrap(),
        )
        .unwrap();
        assert_eq!(grouped["projects"].as_array().unwrap().len(), 1);
        assert_eq!(grouped["projects"][0]["workspaceLabel"], "nextDanSpring");
        assert_eq!(grouped["projects"][0]["items"][0]["showDot"], true);
        let conv = grouped["conversations"].as_array().unwrap();
        assert_eq!(conv.len(), 2);
        assert_eq!(conv[0]["index"], 2); // pinned first
        assert_eq!(conv[0]["ageLabel"], "7d");
        assert_eq!(conv[1]["ageLabel"], "9d");

        let filt_in =
            r#"[{"index":0,"title":"Test App","preview":"","workspaceLabel":"nextDanSpring"}]"#;
        assert_eq!(
            filter_sessions_json(Some(filt_in.to_string()), Some("danspring".to_string())).unwrap(),
            "[0]"
        );
    }

    #[test]
    fn cleans_attachment_prefix_from_session_title_and_preview() {
        let sess = json!({
            "id": "att_1",
            "title": "[attached file on device: /storage/emulated/0/1797319833337_shot.jpg] ini gambar apa",
            "updated": 1700000000i64,
            "bubbles": [
                {
                    "role": "user",
                    "text": "[attached file on device: /storage/emulated/0/1797319833337_shot.jpg]\n\nini gambar apa"
                }
            ]
        });
        let parsed: Value =
            serde_json::from_str(&parse_session_item_json(Some(sess.to_string()), None).unwrap())
                .unwrap();
        assert_eq!(parsed["title"], "ini gambar apa");
        assert_eq!(parsed["previewSnippet"], "ini gambar apa");

        let truncated_sess = json!({
            "id": "att_2",
            "title": "[attached file on device: /storage/emula…",
            "updated": 1700000000i64,
            "bubbles": [
                {
                    "role": "user",
                    "text": "[attached file on device: /storage/emulated/0/1797319833337_shot.jpg]\n\nini gambar apa"
                }
            ]
        });
        let parsed2: Value = serde_json::from_str(
            &parse_session_item_json(Some(truncated_sess.to_string()), None).unwrap(),
        )
        .unwrap();
        assert_eq!(parsed2["title"], "ini gambar apa");
    }
}

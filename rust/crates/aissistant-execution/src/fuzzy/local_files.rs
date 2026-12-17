use super::replacer as fuzzy;
use super::snapshots::{self, PopOutcome};
use regex::Regex;
use serde_json::json;
use std::fs;
use std::io::{BufRead, BufReader};
use std::path::{Path, PathBuf};
use std::time::SystemTime;

const DEFAULT_READ_LIMIT: i32 = 200;
const MAX_READ_LINE_CHARS: usize = 500;
const MAX_READ_TOTAL_CHARS: usize = 12_000;
const MAX_GLOB_RESULTS: usize = 100;
const MAX_GREP_MATCHES: i32 = 80;
const MAX_WALK_VISITS: usize = 5000;
const MAX_GREP_FILE_BYTES: u64 = 2 * 1024 * 1024;

fn canon_storage_prefix(raw: &str) -> String {
    let s = raw.trim().replace('\\', "/");
    for prefix in ["/sdcard", "/storage/self/primary"] {
        if s == prefix {
            return "/storage/emulated/0".to_string();
        }
        if let Some(rest) = s.strip_prefix(&format!("{prefix}/")) {
            return format!("/storage/emulated/0/{rest}");
        }
    }
    s
}

fn is_permission_denied(err: &std::io::Error, path: &Path) -> bool {
    if err.kind() == std::io::ErrorKind::PermissionDenied {
        return true;
    }
    if err.kind() != std::io::ErrorKind::NotFound {
        return false;
    }
    let mut cur = path.parent();
    while let Some(dir) = cur {
        match fs::metadata(dir) {
            Ok(_) => return false,
            Err(e) if e.kind() == std::io::ErrorKind::PermissionDenied => return true,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => cur = dir.parent(),
            Err(_) => return false,
        }
    }
    false
}

pub fn resolve_path_buf(raw_path: Option<&str>, work_dir: Option<&str>) -> PathBuf {
    let base = work_dir
        .map(canon_storage_prefix)
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("."));
    let Some(raw_trimmed) = raw_path.map(str::trim).filter(|s| !s.is_empty()) else {
        return base;
    };
    let norm_raw = canon_storage_prefix(raw_trimmed);
    let raw = norm_raw.as_str();
    if raw == "~" {
        return base;
    }
    if let Some(rest) = raw.strip_prefix("~/") {
        return base.join(rest);
    }
    let cand = Path::new(raw);
    if cand.is_absolute() || raw.starts_with('/') {
        cand.to_path_buf()
    } else {
        let mut rel = raw;
        if let Some(ws_name) = base
            .file_name()
            .and_then(|s| s.to_str())
            .filter(|s| !s.is_empty())
            && !base.join(ws_name).exists()
        {
            if rel == ws_name {
                return base;
            }
            if let Some(stripped) = rel.strip_prefix(ws_name).and_then(|s| s.strip_prefix('/'))
                && !stripped.is_empty()
            {
                rel = stripped;
            }
        }
        base.join(rel)
    }
}

fn abs_path_string(p: &Path) -> String {
    let abs = if p.is_absolute() || p.to_string_lossy().starts_with('/') {
        p.to_path_buf()
    } else {
        std::env::current_dir().map_or_else(|_| p.to_path_buf(), |cwd| cwd.join(p))
    };
    // Lexical normalization without requiring the path to exist on disk.
    let mut parts = Vec::new();
    for comp in abs.components() {
        use std::path::Component;
        match comp {
            Component::CurDir => {}
            Component::ParentDir => {
                if matches!(parts.last(), Some(Component::Normal(_))) {
                    parts.pop();
                }
            }
            c => parts.push(c),
        }
    }
    let mut out = PathBuf::new();
    for c in parts {
        out.push(c.as_os_str());
    }
    out.to_string_lossy().to_string()
}

pub fn resolve_path_str(raw_path: Option<String>, work_dir: Option<String>) -> String {
    abs_path_string(&resolve_path_buf(raw_path.as_deref(), work_dir.as_deref()))
}

pub fn is_likely_binary_bytes(bytes: &[u8]) -> bool {
    bytes.iter().take(4096).any(|&b| b == 0)
}

pub fn is_likely_binary_b64(b64: Option<String>) -> bool {
    let Some(raw) = b64 else {
        return false;
    };
    snapshots::base64_decode(&raw).is_ok_and(|bytes| is_likely_binary_bytes(&bytes))
}

fn count_lines_java(s: &str) -> usize {
    if s.is_empty() {
        return 0;
    }
    s.bytes().filter(|&b| b == b'\n').count() + 1
}

fn glob_to_regex(pattern: &str) -> Option<Regex> {
    let chars: Vec<char> = pattern.chars().collect();
    let n = chars.len();
    let mut i = 0usize;
    let mut rx = String::from("^");
    let mut brace_depth = 0usize;
    while i < n {
        let ch = chars[i];
        match ch {
            '*' => {
                if i + 1 < n && chars[i + 1] == '*' {
                    if i + 2 < n && chars[i + 2] == '/' {
                        rx.push_str("(?:.*/)?");
                        i += 3;
                    } else {
                        rx.push_str(".*");
                        i += 2;
                    }
                } else {
                    rx.push_str("[^/]*");
                    i += 1;
                }
            }
            '?' => {
                rx.push_str("[^/]");
                i += 1;
            }
            '{' => {
                brace_depth += 1;
                rx.push_str("(?:");
                i += 1;
            }
            '}' => {
                if brace_depth > 0 {
                    brace_depth -= 1;
                    rx.push(')');
                } else {
                    rx.push_str(r"\}");
                }
                i += 1;
            }
            ',' if brace_depth > 0 => {
                rx.push('|');
                i += 1;
            }
            '.' | '+' | '(' | ')' | '|' | '^' | '$' | '\\' => {
                rx.push('\\');
                rx.push(ch);
                i += 1;
            }
            _ => {
                rx.push(ch);
                i += 1;
            }
        }
    }
    rx.push('$');
    Regex::new(&rx).ok()
}

fn format_clipped_line(line: &str, max_chars: usize, suffix: &str) -> String {
    if line.encode_utf16().count() <= max_chars {
        return line.to_string();
    }
    let mut cnt = 0usize;
    let mut end = 0usize;
    for (bidx, ch) in line.char_indices() {
        let w = ch.len_utf16();
        if cnt + w > max_chars {
            break;
        }
        cnt += w;
        end = bidx + ch.len_utf8();
    }
    format!("{}{}", &line[..end], suffix)
}

fn paginate_extracted_lines(
    header: &str,
    abs_str: &str,
    lines: &[String],
    start_line: usize,
    max_lines: usize,
) -> String {
    let total_lines = lines.len();
    let mut out = header.to_string();
    if total_lines == 0 {
        out.push_str("(empty file)\n");
        return json!({
            "status": "ok",
            "resolvedPath": abs_str,
            "output": out.trim()
        })
        .to_string();
    }
    if start_line > total_lines {
        out.push_str(&format!(
            "(offset {start_line} past EOF; total lines: {total_lines})\n"
        ));
        return json!({
            "status": "ok",
            "resolvedPath": abs_str,
            "output": out.trim()
        })
        .to_string();
    }

    let mut last_shown = start_line - 1;
    let mut truncated_by_chars = false;
    for (idx, line) in lines
        .iter()
        .enumerate()
        .skip(start_line - 1)
        .take(max_lines)
    {
        let line_no = idx + 1;
        let safe_line = format_clipped_line(line, MAX_READ_LINE_CHARS, "... [truncated line]");
        let formatted = format!("{line_no}: {safe_line}\n");
        if out.encode_utf16().count() + formatted.encode_utf16().count() > MAX_READ_TOTAL_CHARS {
            truncated_by_chars = true;
            break;
        }
        out.push_str(&formatted);
        last_shown = line_no;
    }

    if last_shown < total_lines || truncated_by_chars {
        out.push_str(&format!(
            "[Shown lines {start_line}-{last_shown} of {total_lines}. Call read_file with offset={} to continue]",
            last_shown + 1
        ));
    } else {
        out.push_str(&format!(
            "[EOF lines {start_line}-{last_shown} of {total_lines}]"
        ));
    }

    json!({
        "status": "ok",
        "resolvedPath": abs_str,
        "output": out.trim()
    })
    .to_string()
}

pub fn read_file_direct(
    raw_path: Option<String>,
    offset: i32,
    limit: i32,
    work_dir: Option<String>,
) -> String {
    let Some(raw) = raw_path.as_deref().map(str::trim).filter(|s| !s.is_empty()) else {
        return json!({"status": "illegal_arg", "error": "path is required."}).to_string();
    };
    let start_line = if offset <= 0 { 1usize } else { offset as usize };
    let max_lines = if limit <= 0 {
        DEFAULT_READ_LIMIT as usize
    } else {
        limit.min(500) as usize
    };
    let target = resolve_path_buf(Some(raw), work_dir.as_deref());
    let abs_str = abs_path_string(&target);

    if target.exists() && target.is_dir() {
        return json!({
            "status": "illegal_arg",
            "resolvedPath": abs_str,
            "error": format!("Path is a directory: {abs_str}")
        })
        .to_string();
    }

    if aissistant_data::documents::is_structured_document_path(&abs_str) {
        return match aissistant_data::documents::extract_document_lines(&target) {
            Ok(doc) => {
                if doc.lines.is_empty() && doc.needs_visual_fallback {
                    return json!({
                        "status": "ok",
                        "resolvedPath": abs_str,
                        "output": format!(
                            "FILE: {abs_str} [{}, {}]\n(No extractable text layer; this PDF appears scanned or image-only. Attach it with a Vision-capable model or render pages with PdfRenderer.)",
                            doc.format, doc.summary_label
                        )
                    })
                    .to_string();
                }
                let header = format!("FILE: {abs_str} [{}, {}]\n", doc.format, doc.summary_label);
                paginate_extracted_lines(&header, &abs_str, &doc.lines, start_line, max_lines)
            }
            Err(err) => json!({
                "status": "io_error",
                "resolvedPath": abs_str,
                "error": err
            })
            .to_string(),
        };
    }

    let raw_bytes = match fs::read(&target) {
        Ok(b) => b,
        Err(err) => {
            if is_permission_denied(&err, &target) {
                return json!({
                    "status": "needs_root",
                    "resolvedPath": abs_str,
                    "existed": target.exists(),
                    "error": format!("Permission denied reading file: {abs_str} ({err})")
                })
                .to_string();
            }
            let wd_label = work_dir.as_deref().unwrap_or(".");
            return json!({
                "status": "io_error",
                "resolvedPath": abs_str,
                "error": format!(
                    "File not found: {abs_str} (workspace: {wd_label}). Use write_file to create a new file or glob_files to list existing files."
                )
            })
            .to_string();
        }
    };

    let has_text_bom = raw_bytes.starts_with(&[0xFF, 0xFE])
        || raw_bytes.starts_with(&[0xFE, 0xFF])
        || raw_bytes.starts_with(&[0xEF, 0xBB, 0xBF]);
    if has_text_bom && let Some(decoded) = aissistant_data::documents::decode_text_bytes(&raw_bytes)
    {
        let lines: Vec<String> = decoded
            .lines()
            .map(|l| l.trim_end_matches('\r').to_string())
            .collect();
        let header = format!("FILE: {abs_str}\n");
        return paginate_extracted_lines(&header, &abs_str, &lines, start_line, max_lines);
    }

    if is_likely_binary_bytes(&raw_bytes) {
        return json!({
            "status": "io_error",
            "resolvedPath": abs_str,
            "error": format!("Binary file cannot be read as text ({} bytes): {abs_str}", raw_bytes.len())
        })
        .to_string();
    }

    let mut out = format!("FILE: {abs_str}\n");
    let mut total_lines = 0usize;
    let mut shown = 0usize;
    let mut last_shown = start_line - 1;
    let mut truncated_by_chars = false;

    let mut reader = BufReader::new(raw_bytes.as_slice());
    let mut line_bytes = Vec::new();
    while let Ok(nread) = reader.read_until(b'\n', &mut line_bytes) {
        if nread == 0 {
            break;
        }
        let decoded = String::from_utf8_lossy(&line_bytes);
        let line = decoded
            .strip_suffix('\n')
            .unwrap_or(&decoded)
            .strip_suffix('\r')
            .unwrap_or(decoded.strip_suffix('\n').unwrap_or(&decoded));
        total_lines += 1;
        if total_lines >= start_line && shown < max_lines {
            let safe_line = if line.encode_utf16().count() > MAX_READ_LINE_CHARS {
                let mut cnt = 0usize;
                let mut end = 0usize;
                for (bidx, ch) in line.char_indices() {
                    let w = ch.len_utf16();
                    if cnt + w > MAX_READ_LINE_CHARS {
                        break;
                    }
                    cnt += w;
                    end = bidx + ch.len_utf8();
                }
                format!("{}... [truncated line]", &line[..end])
            } else {
                line.to_string()
            };
            let formatted = format!("{total_lines}: {safe_line}\n");
            if out.encode_utf16().count() + formatted.encode_utf16().count() > MAX_READ_TOTAL_CHARS
            {
                truncated_by_chars = true;
                line_bytes.clear();
                break;
            }
            out.push_str(&formatted);
            shown += 1;
            last_shown = total_lines;
        }
        line_bytes.clear();
    }

    if total_lines == 0 {
        out.push_str("(empty file)\n");
        return json!({
            "status": "ok",
            "resolvedPath": abs_str,
            "output": out.trim()
        })
        .to_string();
    }
    if start_line > total_lines {
        out.push_str(&format!(
            "(offset {start_line} past EOF; total lines: {total_lines})\n"
        ));
        return json!({
            "status": "ok",
            "resolvedPath": abs_str,
            "output": out.trim()
        })
        .to_string();
    }
    if last_shown < total_lines || truncated_by_chars {
        out.push_str(&format!(
            "[Shown lines {start_line}-{last_shown} of {total_lines}. Call read_file with offset={} to continue]",
            last_shown + 1
        ));
    } else {
        out.push_str(&format!(
            "[EOF lines {start_line}-{last_shown} of {total_lines}]"
        ));
    }

    json!({
        "status": "ok",
        "resolvedPath": abs_str,
        "output": out.trim()
    })
    .to_string()
}

pub fn write_file_direct(
    raw_path: Option<String>,
    content: Option<String>,
    work_dir: Option<String>,
    snap_handle: i64,
) -> String {
    let Some(raw) = raw_path.as_deref().map(str::trim).filter(|s| !s.is_empty()) else {
        return json!({"status": "illegal_arg", "error": "path is required."}).to_string();
    };
    let text = content.unwrap_or_default();
    let target = resolve_path_buf(Some(raw), work_dir.as_deref());
    let norm_path = abs_path_string(&target);
    let new_bytes = text.as_bytes();

    let mut existed = false;
    let mut prior_bytes = None;
    if target.exists() && target.is_file() {
        existed = true;
        prior_bytes = fs::read(&target).ok();
    }

    let snap_id = if snap_handle > 0 && (!existed || prior_bytes.is_some()) {
        snapshots::with_store_mut(snap_handle, |s| {
            s.capture_before_write(&norm_path, existed, prior_bytes.as_deref())
        })
        .unwrap_or_default()
    } else {
        String::new()
    };

    if let Some(parent) = target.parent()
        && !parent.exists()
        && let Err(err) = fs::create_dir_all(parent)
    {
        if is_permission_denied(&err, parent) {
            return json!({
                "status": "needs_root",
                "resolvedPath": norm_path,
                "existed": existed,
                "snapId": snap_id,
                "error": err.to_string()
            })
            .to_string();
        }
        return json!({
            "status": "io_error",
            "resolvedPath": norm_path,
            "error": format!("Failed to create parent directory for {norm_path}: {err}")
        })
        .to_string();
    }
    if let Err(err) = fs::write(&target, new_bytes) {
        return json!({
            "status": if is_permission_denied(&err, &target) { "needs_root" } else { "io_error" },
            "resolvedPath": norm_path,
            "existed": existed,
            "snapId": snap_id,
            "error": err.to_string()
        })
        .to_string();
    }

    let lines = count_lines_java(&text);
    let mut out = format!(
        "{}{} ({} lines, {} bytes)",
        if existed { "Overwrote " } else { "Created " },
        norm_path,
        lines,
        new_bytes.len()
    );
    if !snap_id.is_empty() {
        out.push_str(&format!(" [snapshot={snap_id}]"));
    }

    json!({
        "status": "ok",
        "resolvedPath": norm_path,
        "output": out
    })
    .to_string()
}

pub fn edit_file_direct(
    raw_path: Option<String>,
    old_string: Option<String>,
    new_string: Option<String>,
    replace_all: bool,
    work_dir: Option<String>,
    snap_handle: i64,
) -> String {
    let Some(raw) = raw_path.as_deref().map(str::trim).filter(|s| !s.is_empty()) else {
        return json!({"status": "illegal_arg", "error": "path is required."}).to_string();
    };
    let target = resolve_path_buf(Some(raw), work_dir.as_deref());
    let norm_path = abs_path_string(&target);

    if target.exists() && target.is_dir() {
        return json!({
            "status": "io_error",
            "resolvedPath": norm_path,
            "error": format!("Path is a directory: {norm_path}")
        })
        .to_string();
    }

    let raw_bytes = match fs::read(&target) {
        Ok(b) => b,
        Err(err) => {
            if is_permission_denied(&err, &target) {
                return json!({
                    "status": "needs_root",
                    "resolvedPath": norm_path,
                    "existed": target.exists(),
                    "error": format!("Permission denied reading file: {norm_path} ({err})")
                })
                .to_string();
            }
            return json!({
                "status": "io_error",
                "resolvedPath": norm_path,
                "error": format!("File not found: {norm_path}. Use write_file to create a new file instead of edit_file.")
            })
            .to_string();
        }
    };

    if is_likely_binary_bytes(&raw_bytes) {
        return json!({
            "status": "io_error",
            "resolvedPath": norm_path,
            "error": format!("Cannot edit binary file: {norm_path}")
        })
        .to_string();
    }

    let current = String::from_utf8_lossy(&raw_bytes).into_owned();
    let res = fuzzy::replace_inner(
        Some(&current),
        old_string.as_deref(),
        new_string.as_deref(),
        replace_all,
    );
    if !res.ok {
        return json!({
            "status": "illegal_arg",
            "resolvedPath": norm_path,
            "error": format!("edit_file failed on {norm_path}: {}", res.error)
        })
        .to_string();
    }

    let snap_id = if snap_handle > 0 {
        snapshots::with_store_mut(snap_handle, |s| {
            s.capture_before_write(&norm_path, true, Some(&raw_bytes))
        })
        .unwrap_or_default()
    } else {
        String::new()
    };

    let updated = res.updated_content.unwrap_or_default();
    if let Err(err) = fs::write(&target, updated.as_bytes()) {
        return json!({
            "status": "needs_root",
            "resolvedPath": norm_path,
            "snapId": snap_id,
            "strategy": res.strategy,
            "matchLine": res.match_line,
            "diffPreview": res.diff_preview,
            "updatedB64": snapshots::base64_encode(updated.as_bytes()),
            "error": err.to_string()
        })
        .to_string();
    }

    let mut out = format!(
        "Edited {} [strategy={}, line={}",
        norm_path, res.strategy, res.match_line
    );
    if !snap_id.is_empty() {
        out.push_str(&format!(", snapshot={snap_id}"));
    }
    out.push_str("]\n");
    out.push_str(&res.diff_preview);

    json!({
        "status": "ok",
        "resolvedPath": norm_path,
        "output": out.trim()
    })
    .to_string()
}

pub fn revert_file_direct(
    raw_path: Option<String>,
    work_dir: Option<String>,
    snap_handle: i64,
) -> String {
    if snap_handle <= 0 {
        return json!({"status": "illegal_state", "error": "Snapshot store unavailable."})
            .to_string();
    }
    let opt_path = raw_path
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|p| abs_path_string(&resolve_path_buf(Some(p), work_dir.as_deref())))
        .unwrap_or_default();

    let Some(outcome) = snapshots::with_store_mut(snap_handle, |s| s.pop_latest(Some(&opt_path)))
    else {
        return json!({"status": "illegal_state", "error": "Snapshot store unavailable."})
            .to_string();
    };

    match outcome {
        PopOutcome::Miss(err) => json!({"status": "illegal_arg", "error": err}).to_string(),
        PopOutcome::Hit(entry, prior_bytes) => {
            let target = PathBuf::from(&entry.normalized_path);
            if !entry.existed_before {
                if !target.exists() || fs::remove_file(&target).is_ok() {
                    return json!({
                        "status": "ok",
                        "output": format!("Reverted creation (deleted {}) [snapshot={}]", entry.normalized_path, entry.id)
                    })
                    .to_string();
                }
                return json!({
                    "status": "needs_root",
                    "resolvedPath": entry.normalized_path,
                    "existedBefore": false,
                    "snapId": entry.id
                })
                .to_string();
            }
            let bytes = prior_bytes.unwrap_or_default();
            if let Some(parent) = target.parent()
                && !parent.exists()
            {
                let _ = fs::create_dir_all(parent);
            }
            if let Err(err) = fs::write(&target, &bytes) {
                return json!({
                    "status": "needs_root",
                    "resolvedPath": entry.normalized_path,
                    "existedBefore": true,
                    "snapId": entry.id,
                    "priorB64": snapshots::base64_encode(&bytes),
                    "error": err.to_string()
                })
                .to_string();
            }
            json!({
                "status": "ok",
                "output": format!("Reverted {} ({} bytes restored) [snapshot={}]", entry.normalized_path, bytes.len(), entry.id)
            })
            .to_string()
        }
    }
}

fn is_skipped_dir(name: &str) -> bool {
    matches!(name, ".git" | ".snapshots" | ".gradle")
}

fn walk_files(
    dir: &Path,
    root: &Path,
    depth: usize,
    visits: &mut usize,
    cap: Option<usize>,
    out: &mut Vec<PathBuf>,
) {
    if depth > 16 || *visits > MAX_WALK_VISITS {
        return;
    }
    if let Some(limit) = cap
        && out.len() >= limit
    {
        return;
    }
    let Ok(rd) = fs::read_dir(dir) else {
        return;
    };
    for ent in rd.flatten() {
        if *visits > MAX_WALK_VISITS {
            break;
        }
        if let Some(limit) = cap
            && out.len() >= limit
        {
            break;
        }
        let path = ent.path();
        let Ok(ft) = ent.file_type() else {
            continue;
        };
        if ft.is_dir() {
            let name = ent.file_name().to_string_lossy().to_string();
            if path != root && is_skipped_dir(&name) {
                continue;
            }
            *visits += 1;
            walk_files(&path, root, depth + 1, visits, cap, out);
        } else if ft.is_file() {
            *visits += 1;
            out.push(path);
        }
    }
}

pub fn glob_files_direct(
    pattern: Option<String>,
    search_path: Option<String>,
    work_dir: Option<String>,
) -> String {
    let Some(raw_pat) = pattern.as_deref().map(str::trim).filter(|s| !s.is_empty()) else {
        return json!({"status": "illegal_arg", "error": "pattern is required."}).to_string();
    };
    let root_dir = resolve_path_buf(search_path.as_deref(), work_dir.as_deref());
    let abs_root = abs_path_string(&root_dir);
    if !root_dir.exists() {
        let probe_err = fs::metadata(&root_dir).err();
        if probe_err
            .as_ref()
            .is_some_and(|e| is_permission_denied(e, &root_dir))
        {
            return json!({
                "status": "needs_root",
                "resolvedPath": abs_root,
                "error": format!("Permission denied searching path: {abs_root}")
            })
            .to_string();
        }
        return json!({
            "status": "io_error",
            "resolvedPath": abs_root,
            "error": format!("Search path not found: {abs_root} (workspace: {}).", work_dir.as_deref().unwrap_or("."))
        })
        .to_string();
    }

    let mut norm_pat = raw_pat.replace('\\', "/");
    while let Some(rest) = norm_pat.strip_prefix("./") {
        norm_pat = rest.to_string();
    }
    let Some(rel_re) = glob_to_regex(&norm_pat) else {
        return json!({"status": "illegal_arg", "error": format!("invalid glob pattern: {raw_pat}")}).to_string();
    };
    let name_re = if norm_pat.contains('/') {
        None
    } else {
        glob_to_regex(&norm_pat)
    };

    let mut all_files = Vec::new();
    let mut visits = 0usize;
    walk_files(&root_dir, &root_dir, 0, &mut visits, None, &mut all_files);

    let mut matched: Vec<(SystemTime, String)> = Vec::new();
    for file in all_files {
        let rel = file
            .strip_prefix(&root_dir)
            .map(|p| p.to_string_lossy().replace('\\', "/"))
            .unwrap_or_else(|_| file.to_string_lossy().replace('\\', "/"));
        let fname = file.file_name().and_then(|s| s.to_str()).unwrap_or("");
        let is_match =
            rel_re.is_match(&rel) || name_re.as_ref().is_some_and(|re| re.is_match(fname));
        if is_match {
            let mtime = fs::metadata(&file)
                .and_then(|m| m.modified())
                .unwrap_or(SystemTime::UNIX_EPOCH);
            matched.push((mtime, rel));
        }
    }

    if matched.is_empty() && fs::read_dir(&root_dir).is_err() {
        return json!({
            "status": "needs_root",
            "resolvedPath": abs_root,
            "error": "Permission denied reading directory"
        })
        .to_string();
    }

    matched.sort_by_key(|item| std::cmp::Reverse(item.0));
    if matched.is_empty() {
        return json!({
            "status": "ok",
            "output": format!("(no files matched pattern \"{raw_pat}\" in {abs_root})")
        })
        .to_string();
    }

    let limit = matched.len().min(MAX_GLOB_RESULTS);
    let mut out = String::new();
    for (i, (_, rel)) in matched.iter().take(limit).enumerate() {
        if i > 0 {
            out.push('\n');
        }
        out.push_str(rel);
    }
    if matched.len() > limit {
        out.push_str(&format!("\n[Shown {limit} of {} matches]", matched.len()));
    }

    json!({"status": "ok", "output": out}).to_string()
}

pub fn grep_files_direct(
    pattern_str: Option<String>,
    search_path: Option<String>,
    include_glob: Option<String>,
    max_matches: i32,
    work_dir: Option<String>,
) -> String {
    let Some(raw_pat) = pattern_str.as_deref().filter(|s| !s.is_empty()) else {
        return json!({"status": "illegal_arg", "error": "pattern is required."}).to_string();
    };
    let cap = if max_matches <= 0 {
        MAX_GREP_MATCHES as usize
    } else {
        max_matches.min(120) as usize
    };
    let target_root = resolve_path_buf(search_path.as_deref(), work_dir.as_deref());
    let abs_root = abs_path_string(&target_root);
    if !target_root.exists() {
        let probe_err = fs::metadata(&target_root).err();
        if probe_err
            .as_ref()
            .is_some_and(|e| is_permission_denied(e, &target_root))
        {
            return json!({
                "status": "needs_root",
                "resolvedPath": abs_root,
                "error": format!("Permission denied searching path: {abs_root}")
            })
            .to_string();
        }
        return json!({
            "status": "io_error",
            "resolvedPath": abs_root,
            "error": format!("Search path not found: {abs_root} (workspace: {}).", work_dir.as_deref().unwrap_or("."))
        })
        .to_string();
    }

    let regex = Regex::new(raw_pat)
        .or_else(|_| Regex::new(&regex::escape(raw_pat)))
        .ok();
    let Some(re) = regex else {
        return json!({"status": "ok", "output": format!("(no matches for \"{raw_pat}\")")})
            .to_string();
    };
    let include_re = include_glob
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .and_then(|g| glob_to_regex(&g.replace('\\', "/")));

    let files = if target_root.is_file() {
        vec![target_root.clone()]
    } else {
        let mut collected = Vec::new();
        let mut visits = 0usize;
        walk_files(
            &target_root,
            &target_root,
            0,
            &mut visits,
            None,
            &mut collected,
        );
        if collected.is_empty() && fs::read_dir(&target_root).is_err() {
            return json!({
                "status": "needs_root",
                "resolvedPath": abs_root,
                "error": "Permission denied reading directory"
            })
            .to_string();
        }
        collected
    };

    let mut hits: Vec<String> = Vec::new();
    for file in files {
        if hits.len() >= cap {
            break;
        }
        let file_str = abs_path_string(&file);
        let is_structured_doc = aissistant_data::documents::is_structured_document_path(&file_str);
        let max_bytes = if is_structured_doc && target_root.is_file() {
            aissistant_data::documents::MAX_DOC_EXTRACT_BYTES
        } else {
            MAX_GREP_FILE_BYTES
        };
        if let Ok(meta) = fs::metadata(&file)
            && meta.len() > max_bytes
        {
            continue;
        }
        let rel_label = if file == target_root {
            file.file_name()
                .and_then(|s| s.to_str())
                .map(str::to_string)
                .unwrap_or_else(|| abs_path_string(&file))
        } else {
            file.strip_prefix(&target_root)
                .map(|p| p.to_string_lossy().replace('\\', "/"))
                .unwrap_or_else(|_| file.to_string_lossy().replace('\\', "/"))
        };
        if let Some(ref inc) = include_re {
            let fname = file.file_name().and_then(|s| s.to_str()).unwrap_or("");
            if !inc.is_match(&rel_label) && !inc.is_match(fname) {
                continue;
            }
        }
        if is_structured_doc {
            if let Ok(doc) = aissistant_data::documents::extract_document_lines(&file) {
                for (idx, line) in doc.lines.iter().enumerate() {
                    if hits.len() >= cap {
                        break;
                    }
                    if re.is_match(line) {
                        let clipped = format_clipped_line(line, 240, "...");
                        hits.push(format!("{rel_label}:{}: {clipped}", idx + 1));
                    }
                }
            }
            continue;
        }
        let Ok(bytes) = fs::read(&file) else {
            continue;
        };
        let has_bom = bytes.starts_with(&[0xFF, 0xFE])
            || bytes.starts_with(&[0xFE, 0xFF])
            || bytes.starts_with(&[0xEF, 0xBB, 0xBF]);
        if has_bom && let Some(decoded) = aissistant_data::documents::decode_text_bytes(&bytes) {
            for (idx, raw_line) in decoded.lines().enumerate() {
                if hits.len() >= cap {
                    break;
                }
                let line = raw_line.trim_end_matches('\r');
                if re.is_match(line) {
                    let clipped = format_clipped_line(line, 240, "...");
                    hits.push(format!("{rel_label}:{}: {clipped}", idx + 1));
                }
            }
            continue;
        }
        if is_likely_binary_bytes(&bytes) {
            continue;
        }
        let mut reader = BufReader::new(bytes.as_slice());
        let mut line_bytes = Vec::new();
        let mut line_no = 0usize;
        while hits.len() < cap {
            line_bytes.clear();
            let Ok(nread) = reader.read_until(b'\n', &mut line_bytes) else {
                break;
            };
            if nread == 0 {
                break;
            }
            line_no += 1;
            let decoded = String::from_utf8_lossy(&line_bytes);
            let line = decoded
                .strip_suffix('\n')
                .unwrap_or(&decoded)
                .strip_suffix('\r')
                .unwrap_or(decoded.strip_suffix('\n').unwrap_or(&decoded));
            if re.is_match(line) {
                let clipped = if line.encode_utf16().count() > 240 {
                    let mut cnt = 0usize;
                    let mut end = 0usize;
                    for (bidx, ch) in line.char_indices() {
                        let w = ch.len_utf16();
                        if cnt + w > 240 {
                            break;
                        }
                        cnt += w;
                        end = bidx + ch.len_utf8();
                    }
                    format!("{}...", &line[..end])
                } else {
                    line.to_string()
                };
                hits.push(format!("{rel_label}:{line_no}: {clipped}"));
            }
        }
    }

    if hits.is_empty() {
        return json!({
            "status": "ok",
            "output": format!("(no matches for \"{raw_pat}\")")
        })
        .to_string();
    }
    let mut out = hits.join("\n");
    if hits.len() >= cap {
        out.push_str(&format!(
            "\n[Reached max_matches={cap}; narrow path or pattern]"
        ));
    }
    json!({"status": "ok", "output": out}).to_string()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    #[test]
    fn write_read_edit_glob_grep_revert_work() {
        let work_dir =
            std::env::temp_dir().join(format!("local_files_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&work_dir);
        let _ = fs::create_dir_all(&work_dir);
        let wd = Some(work_dir.to_string_lossy().to_string());
        let snaps = snapshots::store_new(wd.clone());

        let w: Value = serde_json::from_str(&write_file_direct(
            Some("src/Hello.txt".into()),
            Some("alpha\nbeta\ngamma\ndelta\n".into()),
            wd.clone(),
            snaps,
        ))
        .unwrap();
        assert_eq!(w["status"], "ok");
        assert!(w["output"].as_str().unwrap().contains("Created "));

        let r: Value = serde_json::from_str(&read_file_direct(
            Some("src/Hello.txt".into()),
            2,
            2,
            wd.clone(),
        ))
        .unwrap();
        assert_eq!(r["status"], "ok");
        let ro = r["output"].as_str().unwrap();
        assert!(ro.contains("2: beta") && ro.contains("3: gamma"));

        let e: Value = serde_json::from_str(&edit_file_direct(
            Some("src/Hello.txt".into()),
            Some("beta\ngamma".into()),
            Some("BETA\nGAMMA".into()),
            false,
            wd.clone(),
            snaps,
        ))
        .unwrap();
        assert_eq!(e["status"], "ok");

        let g: Value = serde_json::from_str(&glob_files_direct(
            Some("**/*.txt".into()),
            None,
            wd.clone(),
        ))
        .unwrap();
        assert!(g["output"].as_str().unwrap().contains("src/Hello.txt"));

        let gr: Value = serde_json::from_str(&grep_files_direct(
            Some("GAMMA".into()),
            None,
            Some("*.txt".into()),
            10,
            wd.clone(),
        ))
        .unwrap();
        assert!(
            gr["output"]
                .as_str()
                .unwrap()
                .contains("src/Hello.txt:3: GAMMA")
        );

        let rev1: Value = serde_json::from_str(&revert_file_direct(
            Some("src/Hello.txt".into()),
            wd.clone(),
            snaps,
        ))
        .unwrap();
        assert_eq!(rev1["status"], "ok");

        let rev2: Value =
            serde_json::from_str(&revert_file_direct(Some("src/Hello.txt".into()), wd, snaps))
                .unwrap();
        assert!(rev2["output"].as_str().unwrap().contains("deleted"));

        // Verify read_file_direct & grep_files_direct on UTF-16LE text
        let utf16_path = work_dir.join("utf16.txt");
        let mut utf16 = vec![0xFFu8, 0xFEu8];
        for unit in "Satu\nDuaTarget\nTiga".encode_utf16() {
            utf16.extend_from_slice(&unit.to_le_bytes());
        }
        fs::write(&utf16_path, &utf16).unwrap();
        let u16_read: Value = serde_json::from_str(&read_file_direct(
            Some("utf16.txt".into()),
            1,
            50,
            Some(work_dir.to_string_lossy().to_string()),
        ))
        .unwrap();
        assert_eq!(u16_read["status"], "ok");
        assert!(u16_read["output"].as_str().unwrap().contains("DuaTarget"));

        let u16_grep: Value = serde_json::from_str(&grep_files_direct(
            Some("DuaTarget".into()),
            Some("utf16.txt".into()),
            None,
            10,
            Some(work_dir.to_string_lossy().to_string()),
        ))
        .unwrap();
        assert_eq!(u16_grep["status"], "ok");
        assert!(
            u16_grep["output"]
                .as_str()
                .unwrap()
                .contains("utf16.txt:2: DuaTarget")
        );

        let _ = fs::remove_dir_all(&work_dir);
    }

    #[test]
    fn path_dedup_missing_errors_and_non_utf8_reads() {
        let base = std::env::temp_dir().join(format!("local_files_guard_{}", std::process::id()));
        let ws = base.join("MT2");
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(&ws).unwrap();
        let ws_str = ws.to_string_lossy().to_string();

        // Duplicate workspace prefix should strip when nested MT2 dir does not exist
        let dedup = resolve_path_buf(Some("MT2/fizzbuzz/App.java"), Some(&ws_str));
        assert_eq!(dedup, ws.join("fizzbuzz").join("App.java"));

        // Storage prefix normalization
        assert_eq!(
            resolve_path_buf(Some("/sdcard/Download/a.txt"), Some(&ws_str)),
            PathBuf::from("/storage/emulated/0/Download/a.txt")
        );

        // Missing file inside readable workspace returns io_error (not needs_root)
        let missing: Value = serde_json::from_str(&read_file_direct(
            Some("Missing.java".into()),
            1,
            20,
            Some(ws_str.clone()),
        ))
        .unwrap();
        assert_eq!(missing["status"], "io_error");
        assert!(
            missing["error"]
                .as_str()
                .unwrap()
                .contains("Use write_file")
        );

        // Non-UTF-8 byte must not truncate subsequent lines
        fs::write(
            ws.join("latin.txt"),
            b"first line\n\xFFinvalid\nTARGET_AFTER\n",
        )
        .unwrap();
        let latin_read: Value = serde_json::from_str(&read_file_direct(
            Some("latin.txt".into()),
            1,
            20,
            Some(ws_str.clone()),
        ))
        .unwrap();
        assert_eq!(latin_read["status"], "ok");
        assert!(
            latin_read["output"]
                .as_str()
                .unwrap()
                .contains("TARGET_AFTER")
        );

        let latin_grep: Value = serde_json::from_str(&grep_files_direct(
            Some("TARGET_AFTER".into()),
            None,
            None,
            10,
            Some(ws_str),
        ))
        .unwrap();
        assert!(
            latin_grep["output"]
                .as_str()
                .unwrap()
                .contains("TARGET_AFTER")
        );

        let _ = fs::remove_dir_all(&base);
    }
}

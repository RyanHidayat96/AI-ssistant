//! Port of `DynamicWorkspaceLoader.java`: bounded AGENTS.md/CLAUDE.md workspace
//! instruction collection and custom SKILL.md discovery/frontmatter parsing.

use regex::Regex;
use serde_json::{Value, json};
use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

const MAX_INSTRUCTIONS_CHARS: usize = 2500;
const MAX_SKILL_FILES: usize = 32;
const MAX_SINGLE_SKILL_BYTES: usize = 16384;

fn sanitize_strip_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[^a-z0-9-]").unwrap())
}

fn valid_skill_id_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[a-z][a-z0-9-]*$").unwrap())
}

fn utf16_len(s: &str) -> usize {
    s.encode_utf16().count()
}

fn utf16_prefix(s: &str, max_u16: usize) -> String {
    let units: Vec<u16> = s.encode_utf16().take(max_u16).collect();
    String::from_utf16_lossy(&units)
}

pub fn workspace_load_instructions(
    work_dir: Option<&str>,
    extra_config_dir: Option<&str>,
) -> String {
    let mut dirs_to_check = Vec::<PathBuf>::new();
    if let Some(wd) = work_dir.map(str::trim).filter(|s| !s.is_empty()) {
        collect_candidate_dirs(Path::new(wd), 2, &mut dirs_to_check);
    }
    if let Some(extra) = extra_config_dir.map(str::trim).filter(|s| !s.is_empty()) {
        let p = Path::new(extra).to_path_buf();
        if p.is_dir() && !dirs_to_check.contains(&p) {
            dirs_to_check.push(p);
        }
    }

    let mut out = String::new();
    for dir in dirs_to_check {
        let out_len = utf16_len(&out);
        if out_len >= MAX_INSTRUCTIONS_CHARS {
            break;
        }
        let mut chosen = dir.join("AGENTS.md");
        if !chosen.is_file() {
            chosen = dir.join("CLAUDE.md");
        }
        if !chosen.is_file() {
            continue;
        }
        let text = read_bounded_utf8(&chosen, MAX_INSTRUCTIONS_CHARS);
        if text.trim().is_empty() {
            continue;
        }
        let prefix = if out.is_empty() { "" } else { "\n\n" };
        let header = format!(
            "{prefix}[WORKSPACE INSTRUCTIONS: {}]\n",
            chosen.to_string_lossy()
        );
        let remaining = MAX_INSTRUCTIONS_CHARS - out_len;
        let header_len = utf16_len(&header);
        if remaining <= header_len + 32 {
            break;
        }
        out.push_str(&header);
        let body_cap = remaining - header_len;
        if utf16_len(&text) > body_cap {
            out.push_str(&utf16_prefix(&text, body_cap.saturating_sub(34)));
            out.push_str("\n... [instructions truncated]");
            break;
        }
        out.push_str(text.trim());
    }
    out
}

pub fn workspace_discover_custom_skills(root_dirs_json: &str) -> Value {
    let Ok(Value::Array(roots)) = serde_json::from_str::<Value>(root_dirs_json) else {
        return Value::Array(Vec::new());
    };
    let mut result = Vec::new();
    let mut seen_ids = HashSet::new();

    for root_val in roots {
        let Some(root_str) = root_val.as_str() else {
            continue;
        };
        let root = Path::new(root_str);
        if !root.is_dir() {
            continue;
        }
        let Ok(entries) = fs::read_dir(root) else {
            continue;
        };
        let mut children: Vec<PathBuf> = entries.flatten().map(|e| e.path()).collect();
        children.sort();
        for sub in children {
            if result.len() >= MAX_SKILL_FILES {
                return Value::Array(result);
            }
            if !sub.is_dir() {
                continue;
            }
            let skill_md = sub.join("SKILL.md");
            if !skill_md.is_file() {
                continue;
            }
            let folder_name = sub
                .file_name()
                .map(|s| s.to_string_lossy().into_owned())
                .unwrap_or_default();
            let parsed = workspace_parse_skill_file(&folder_name, &skill_md.to_string_lossy());
            if let Some(id) = parsed.get("id").and_then(Value::as_str)
                && seen_ids.insert(id.to_string())
            {
                result.push(parsed);
            }
        }
    }

    Value::Array(result)
}

pub fn workspace_parse_skill_file(folder_name: &str, file_path: &str) -> Value {
    let path = Path::new(file_path);
    let raw = read_bounded_utf8(path, MAX_SINGLE_SKILL_BYTES);
    if raw.trim().is_empty() {
        return Value::Null;
    }
    let norm = raw.replace("\r\n", "\n");
    let mut id = sanitize_skill_id(folder_name);
    let mut description = String::new();
    let mut keywords = String::new();
    let mut body: &str = &norm;

    if let Some(after_start) = norm.strip_prefix("---\n")
        && let Some(end_idx) = after_start.find("\n---")
    {
        let fm = &after_start[..end_idx];
        body = after_start[end_idx + 4..].trim();
        for line in fm.split('\n') {
            let Some(colon) = line.find(':') else {
                continue;
            };
            let key = line[..colon].trim().to_lowercase();
            let val = strip_quotes(line[colon + 1..].trim());
            if key == "name" && !val.is_empty() {
                let candidate = sanitize_skill_id(&val);
                if !candidate.is_empty() {
                    id = candidate;
                }
            } else if key == "description" {
                description = val;
            } else if key == "keywords" {
                keywords = val.replace(',', "|");
            }
        }
    }

    if id.is_empty() {
        return Value::Null;
    }
    if description.is_empty() {
        description = first_non_empty_line(body);
    }
    if description.is_empty() {
        description = format!("Custom skill: {id}");
    }
    if keywords.is_empty() {
        keywords = derive_keywords(&id, &description);
    }

    json!({
        "id": id,
        "description": description,
        "keywords": keywords,
        "source_file": file_path,
        "content": norm,
    })
}

fn collect_candidate_dirs(start: &Path, up_levels: usize, out: &mut Vec<PathBuf>) {
    let mut cur_opt = Some(start.to_path_buf());
    for _ in 0..=up_levels {
        let Some(cur) = cur_opt else {
            break;
        };
        if cur.is_dir() {
            let abs = cur.to_string_lossy();
            if abs == "/" || abs == "/storage" || abs == "/storage/emulated" {
                break;
            }
            if !out.contains(&cur) {
                out.push(cur.clone());
            }
        }
        cur_opt = cur.parent().map(Path::to_path_buf);
    }
}

fn read_bounded_utf8(path: &Path, max_chars: usize) -> String {
    let Ok(all) = fs::read(path) else {
        return String::new();
    };
    if all.is_empty() {
        return String::new();
    }
    let safe_len = all.len().min(max_chars * 4);
    let s = String::from_utf8_lossy(&all[..safe_len]).into_owned();
    if utf16_len(&s) > max_chars {
        utf16_prefix(&s, max_chars)
    } else {
        s
    }
}

fn sanitize_skill_id(raw: &str) -> String {
    let lowered = raw.trim().to_lowercase().replace(['_', ' '], "-");
    let stripped = sanitize_strip_re().replace_all(&lowered, "");
    let trimmed = stripped.trim_start_matches('-');
    if valid_skill_id_re().is_match(trimmed) {
        trimmed.to_string()
    } else {
        String::new()
    }
}

fn strip_quotes(s: &str) -> String {
    if s.len() >= 2
        && ((s.starts_with('"') && s.ends_with('"')) || (s.starts_with('\'') && s.ends_with('\'')))
    {
        return s[1..s.len() - 1].trim().to_string();
    }
    s.to_string()
}

fn first_non_empty_line(body: &str) -> String {
    for line in body.split('\n') {
        let t = line.trim_start_matches('#').trim();
        if !t.is_empty() {
            return if utf16_len(t) > 140 {
                utf16_prefix(t, 140)
            } else {
                t.to_string()
            };
        }
    }
    String::new()
}

fn derive_keywords(id: &str, desc: &str) -> String {
    let mut tokens = Vec::<String>::new();
    for part in id.split('-') {
        if part.encode_utf16().count() >= 3 && !tokens.contains(&part.to_string()) {
            tokens.push(part.to_string());
        }
    }
    let mut cur = String::new();
    for ch in desc.to_lowercase().chars() {
        if ch.is_ascii_lowercase() || ch.is_ascii_digit() {
            cur.push(ch);
        } else if !cur.is_empty() {
            if cur.len() >= 4 && tokens.len() < 10 && !tokens.contains(&cur) {
                tokens.push(cur.clone());
            }
            cur.clear();
        }
    }
    if cur.len() >= 4 && tokens.len() < 10 && !tokens.contains(&cur) {
        tokens.push(cur);
    }
    if tokens.is_empty() {
        id.to_string()
    } else {
        tokens.join("|")
    }
}

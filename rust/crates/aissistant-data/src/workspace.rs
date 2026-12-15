//! Canonical workspace path resolution, SAF document ID translation, scratch-vs-project
//! isolation guards, session auto-resume lookup, and recent workspace history.

use serde_json::{Map, Value, json};

const MAX_RECENT_WORKSPACES: usize = 12;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

/// Normalizes a Unix/Android folder path and canonicalizes common `/sdcard` symlinks.
pub fn normalize_path(raw: Option<&str>) -> String {
    let Some(r) = raw else {
        return String::new();
    };
    let trimmed = java_trim(r).replace('\\', "/");
    if trimmed.is_empty() || !trimmed.starts_with('/') {
        return String::new();
    }
    let mut parts: Vec<&str> = Vec::new();
    for seg in trimmed.split('/') {
        if seg.is_empty() || seg == "." {
            continue;
        }
        parts.push(seg);
    }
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

/// Translates an Android Storage Access Framework tree document ID (`primary:Docs/App`,
/// `home:Proj`, `raw:/abs/path`, `<uuid>:Folder`) into a canonical filesystem path.
pub fn resolve_saf_tree_document_id(doc_id: Option<&str>) -> String {
    let Some(raw) = doc_id else {
        return String::new();
    };
    let trimmed = java_trim(raw);
    if trimmed.is_empty() {
        return String::new();
    }
    if trimmed == "primary" {
        return "/storage/emulated/0".to_string();
    }
    if trimmed == "home" {
        return "/storage/emulated/0/Documents".to_string();
    }
    if let Some((vol, rel)) = trimmed.split_once(':') {
        let vol_trim = vol.trim();
        let rel_trim = rel.trim_start_matches(['/', '\\']);
        return match vol_trim {
            "primary" => {
                if rel_trim.is_empty() {
                    "/storage/emulated/0".to_string()
                } else {
                    normalize_path(Some(&format!("/storage/emulated/0/{rel_trim}")))
                }
            }
            "home" => {
                if rel_trim.is_empty() {
                    "/storage/emulated/0/Documents".to_string()
                } else {
                    normalize_path(Some(&format!("/storage/emulated/0/Documents/{rel_trim}")))
                }
            }
            "raw" => normalize_path(Some(rel)),
            other if !other.is_empty() && !other.contains('/') => {
                if rel_trim.is_empty() {
                    normalize_path(Some(&format!("/storage/{other}")))
                } else {
                    normalize_path(Some(&format!("/storage/{other}/{rel_trim}")))
                }
            }
            _ => String::new(),
        };
    }
    if trimmed.starts_with('/') {
        return normalize_path(Some(trimmed));
    }
    String::new()
}

/// Converts a canonical external-storage workspace path back into an Android SAF document ID
/// (e.g. `/storage/emulated/0/Download/Demo` -> `primary:Download/Demo`), or `""` for non-shared paths.
pub fn to_saf_document_id(raw_path: Option<&str>) -> String {
    let norm = normalize_path(raw_path);
    if norm.is_empty() {
        return String::new();
    }
    if norm == "/storage/emulated/0" {
        return "primary:".to_string();
    }
    if let Some(rel) = norm.strip_prefix("/storage/emulated/0/") {
        return format!("primary:{rel}");
    }
    if let Some(rest) = norm.strip_prefix("/storage/") {
        let mut parts = rest.splitn(2, '/');
        let vol = parts.next().unwrap_or("");
        let rel = parts.next().unwrap_or("");
        if !vol.is_empty() && vol != "emulated" && vol != "self" {
            return if rel.is_empty() {
                format!("{vol}:")
            } else {
                format!("{vol}:{rel}")
            };
        }
    }
    String::new()
}

/// Human-friendly folder label derived from a canonical workspace path.
pub fn display_name(raw_path: Option<&str>) -> String {
    let norm = normalize_path(raw_path);
    if norm.is_empty() {
        return String::new();
    }
    if norm == "/storage/emulated/0" {
        return "Internal Storage".to_string();
    }
    if norm == "/" {
        return "/".to_string();
    }
    norm.rsplit('/')
        .next()
        .filter(|s| !s.is_empty())
        .unwrap_or(&norm)
        .to_string()
}

/// Strict safety guard: returns `true` ONLY for app-owned internal session scratch paths,
/// never for user project directories.
pub fn is_managed_scratch_dir(path: Option<&str>, app_files_dir: Option<&str>) -> bool {
    let norm = normalize_path(path);
    if norm.is_empty() {
        return false;
    }
    if let Some(child) = norm.strip_prefix("/data/local/tmp/ai-ssistant/") {
        return !child.is_empty();
    }
    let files = normalize_path(app_files_dir);
    if !files.is_empty() {
        let prefix = format!("{files}/agent-work/");
        if let Some(child) = norm.strip_prefix(&prefix) {
            return !child.is_empty();
        }
    }
    false
}

fn session_recency_ms(session: &Map<String, Value>) -> i64 {
    let updated_snake = session
        .get("updated_at_ms")
        .and_then(Value::as_i64)
        .unwrap_or(0);
    let updated_camel = session
        .get("updatedAtMs")
        .and_then(Value::as_i64)
        .unwrap_or(0);
    let created = session
        .get("created_at_ms")
        .and_then(Value::as_i64)
        .unwrap_or(0);
    let ts = session.get("t").and_then(Value::as_i64).unwrap_or(0);
    let opened = session
        .get("session_meta")
        .and_then(Value::as_object)
        .and_then(|m| m.get("last_opened_at_ms"))
        .and_then(Value::as_i64)
        .unwrap_or(0);
    let mut best = updated_snake
        .max(updated_camel)
        .max(created)
        .max(ts)
        .max(opened);
    if let Some(bubbles) = session.get("bubbles").and_then(Value::as_array) {
        for b in bubbles {
            if let Some(bt) = b
                .as_object()
                .and_then(|o| o.get("t"))
                .and_then(Value::as_i64)
                && bt > best
            {
                best = bt;
            }
        }
    }
    best
}

/// Finds the latest session ID bound to `workspace_path`, preferring non-empty sessions first.
pub fn find_latest_session_for_workspace(
    sessions_json: Option<&str>,
    workspace_path: Option<&str>,
) -> String {
    let target = normalize_path(workspace_path);
    if target.is_empty() {
        return String::new();
    }
    let Ok(Value::Array(sessions)) = serde_json::from_str::<Value>(sessions_json.unwrap_or("[]"))
    else {
        return String::new();
    };

    let mut best_id = String::new();
    let mut best_non_empty = false;
    let mut best_ts = i64::MIN;

    for s in sessions {
        let Some(obj) = s.as_object() else {
            continue;
        };
        let id = obj.get("id").and_then(Value::as_str).unwrap_or("").trim();
        if id.is_empty() {
            continue;
        }
        let ws = obj
            .get("session_meta")
            .and_then(Value::as_object)
            .and_then(|m| m.get("workspace_path"))
            .and_then(Value::as_str);
        if normalize_path(ws) != target {
            continue;
        }
        let non_empty = obj
            .get("bubbles")
            .and_then(Value::as_array)
            .is_some_and(|b| !b.is_empty());
        let ts = session_recency_ms(obj);
        let better = if non_empty != best_non_empty {
            non_empty
        } else {
            ts > best_ts
        };
        if best_id.is_empty() || better {
            best_id = id.to_string();
            best_non_empty = non_empty;
            best_ts = ts;
        }
    }
    best_id
}

/// Inserts or promotes a workspace path to index 0, deduplicated by canonical path and capped at 12.
pub fn upsert_recent_workspaces(
    recent_json: Option<&str>,
    path: Option<&str>,
    label: Option<&str>,
    now_ms: i64,
) -> String {
    let canonical = normalize_path(path);
    let existing: Vec<Value> = serde_json::from_str::<Value>(recent_json.unwrap_or("[]"))
        .ok()
        .and_then(|v| v.as_array().cloned())
        .unwrap_or_default();
    if canonical.is_empty() {
        return Value::Array(existing).to_string();
    }
    let effective_label = label
        .map(java_trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| display_name(Some(&canonical)));

    let mut out = Vec::with_capacity(MAX_RECENT_WORKSPACES);
    out.push(json!({
        "path": canonical,
        "label": effective_label,
        "last_opened_ms": now_ms.max(0)
    }));

    for item in existing {
        if out.len() >= MAX_RECENT_WORKSPACES {
            break;
        }
        let Some(obj) = item.as_object() else {
            continue;
        };
        let p = normalize_path(obj.get("path").and_then(Value::as_str));
        if p.is_empty() || p == canonical {
            continue;
        }
        let lbl = obj
            .get("label")
            .and_then(Value::as_str)
            .map(java_trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .unwrap_or_else(|| display_name(Some(&p)));
        let opened = obj
            .get("last_opened_ms")
            .and_then(Value::as_i64)
            .unwrap_or(0);
        out.push(json!({
            "path": p,
            "label": lbl,
            "last_opened_ms": opened
        }));
    }
    Value::Array(out).to_string()
}

pub fn remove_recent_workspace(recent_json: Option<&str>, path: Option<&str>) -> String {
    let canonical = normalize_path(path);
    let existing: Vec<Value> = serde_json::from_str::<Value>(recent_json.unwrap_or("[]"))
        .ok()
        .and_then(|v| v.as_array().cloned())
        .unwrap_or_default();
    let mut out = Vec::with_capacity(existing.len());
    for item in existing {
        let Some(obj) = item.as_object() else {
            continue;
        };
        let p = normalize_path(obj.get("path").and_then(Value::as_str));
        if p.is_empty() || p == canonical {
            continue;
        }
        out.push(Value::Object(obj.clone()));
    }
    Value::Array(out).to_string()
}

pub(crate) fn dispatch(fn_name: &str, args: &[Value]) -> Result<Value, String> {
    match fn_name {
        "normalizePath" => {
            let raw: Option<String> = super::codec::arg(args, 0)?;
            Ok(Value::String(normalize_path(raw.as_deref())))
        }
        "resolveSafTreeDocumentId" => {
            let raw: Option<String> = super::codec::arg(args, 0)?;
            Ok(Value::String(resolve_saf_tree_document_id(raw.as_deref())))
        }
        "toSafDocumentId" => {
            let raw: Option<String> = super::codec::arg(args, 0)?;
            Ok(Value::String(to_saf_document_id(raw.as_deref())))
        }
        "displayName" => {
            let raw: Option<String> = super::codec::arg(args, 0)?;
            Ok(Value::String(display_name(raw.as_deref())))
        }
        "isManagedScratchDir" => {
            let p: Option<String> = super::codec::arg(args, 0)?;
            let f: Option<String> = super::codec::arg(args, 1)?;
            Ok(Value::Bool(is_managed_scratch_dir(
                p.as_deref(),
                f.as_deref(),
            )))
        }
        "findLatestSessionForWorkspace" => {
            let s: Option<String> = super::codec::arg(args, 0)?;
            let w: Option<String> = super::codec::arg(args, 1)?;
            Ok(Value::String(find_latest_session_for_workspace(
                s.as_deref(),
                w.as_deref(),
            )))
        }
        "upsertRecentWorkspaces" => {
            let r: Option<String> = super::codec::arg(args, 0)?;
            let p: Option<String> = super::codec::arg(args, 1)?;
            let l: Option<String> = super::codec::arg(args, 2)?;
            let t: i64 = super::codec::arg(args, 3)?;
            Ok(Value::String(upsert_recent_workspaces(
                r.as_deref(),
                p.as_deref(),
                l.as_deref(),
                t,
            )))
        }
        "removeRecentWorkspace" => {
            let r: Option<String> = super::codec::arg(args, 0)?;
            let p: Option<String> = super::codec::arg(args, 1)?;
            Ok(Value::String(remove_recent_workspace(
                r.as_deref(),
                p.as_deref(),
            )))
        }
        _ => Err(format!("unknown workspace fn: {fn_name}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_paths_and_saf_tree_ids() {
        assert_eq!(
            normalize_path(Some("/sdcard/Documents/MyApp/")),
            "/storage/emulated/0/Documents/MyApp"
        );
        assert_eq!(
            normalize_path(Some("/storage/self/primary//Code/demo/")),
            "/storage/emulated/0/Code/demo"
        );
        assert_eq!(normalize_path(Some("/sdcard")), "/storage/emulated/0");
        assert_eq!(normalize_path(Some("relative/path")), "");

        assert_eq!(
            resolve_saf_tree_document_id(Some("primary:Projects/Demo")),
            "/storage/emulated/0/Projects/Demo"
        );
        assert_eq!(
            resolve_saf_tree_document_id(Some("home:Notes")),
            "/storage/emulated/0/Documents/Notes"
        );
        assert_eq!(
            resolve_saf_tree_document_id(Some("raw:/data/local/tmp/repo/")),
            "/data/local/tmp/repo"
        );
        assert_eq!(
            resolve_saf_tree_document_id(Some("1A2B-3C4D:Work")),
            "/storage/1A2B-3C4D/Work"
        );
        assert_eq!(
            display_name(Some("/storage/emulated/0/")),
            "Internal Storage"
        );
        assert_eq!(display_name(Some("/sdcard/MyProject/")), "MyProject");
        assert_eq!(
            to_saf_document_id(Some("/sdcard/Download/Google_AI_Ultra_ID/")),
            "primary:Download/Google_AI_Ultra_ID"
        );
        assert_eq!(to_saf_document_id(Some("/storage/emulated/0")), "primary:");
        assert_eq!(
            to_saf_document_id(Some("/storage/1A2B-3C4D/Work")),
            "1A2B-3C4D:Work"
        );
        assert_eq!(to_saf_document_id(Some("/data/local/tmp/x")), "");
    }

    #[test]
    fn guards_user_projects_from_scratch_cleanup() {
        let app_files = "/data/user/0/com.aissistant.app/files";
        assert!(is_managed_scratch_dir(
            Some("/data/local/tmp/ai-ssistant/179730"),
            Some(app_files)
        ));
        assert!(is_managed_scratch_dir(
            Some("/data/user/0/com.aissistant.app/files/agent-work/s1"),
            Some(app_files)
        ));
        assert!(!is_managed_scratch_dir(
            Some("/storage/emulated/0/Projects/Demo"),
            Some(app_files)
        ));
        assert!(!is_managed_scratch_dir(
            Some("/data/local/tmp/ai-ssistant"),
            Some(app_files)
        ));
        assert!(!is_managed_scratch_dir(
            Some("/data/local/tmp/my_user_repo"),
            Some(app_files)
        ));
    }

    #[test]
    fn finds_latest_non_empty_session_for_workspace_and_manages_recent_lru() {
        let sessions = json!([
            {
                "id": "s_old",
                "updated_at_ms": 1000,
                "bubbles": [{"role": "user", "text": "hi", "t": 1000}],
                "session_meta": {"workspace_path": "/sdcard/Projects/App"}
            },
            {
                "id": "s_empty_newer",
                "updated_at_ms": 5000,
                "bubbles": [],
                "session_meta": {"workspace_path": "/storage/emulated/0/Projects/App"}
            },
            {
                "id": "s_latest",
                "updated_at_ms": 2000,
                "bubbles": [{"role": "user", "text": "resume", "t": 2000}],
                "session_meta": {"workspace_path": "/storage/emulated/0/Projects/App/"}
            },
            {
                "id": "s_other",
                "updated_at_ms": 9999,
                "bubbles": [{"role": "user", "text": "other", "t": 9999}],
                "session_meta": {"workspace_path": "/storage/emulated/0/Projects/Other"}
            }
        ])
        .to_string();
        assert_eq!(
            find_latest_session_for_workspace(
                Some(&sessions),
                Some("/storage/emulated/0/Projects/App")
            ),
            "s_latest"
        );
        assert_eq!(
            find_latest_session_for_workspace(Some(&sessions), Some("/storage/emulated/0/None")),
            ""
        );

        let mut recent = "[]".to_string();
        for i in 0..14 {
            let p = format!("/storage/emulated/0/P{i}");
            recent = upsert_recent_workspaces(Some(&recent), Some(&p), None, i as i64 * 10);
        }
        recent = upsert_recent_workspaces(Some(&recent), Some("/sdcard/P3/"), None, 999);
        let arr: Vec<Value> = serde_json::from_str(&recent).unwrap();
        assert_eq!(arr.len(), 12);
        assert_eq!(arr[0]["path"], "/storage/emulated/0/P3");
        let removed = remove_recent_workspace(Some(&recent), Some("/storage/emulated/0/P3"));
        let rem_arr: Vec<Value> = serde_json::from_str(&removed).unwrap();
        assert_eq!(rem_arr.len(), 11);
    }
}

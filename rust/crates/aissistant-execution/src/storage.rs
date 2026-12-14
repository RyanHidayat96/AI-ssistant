//! Domain module `storage`.

use serde_json::Value;

use regex::Regex;
use std::fs;
use std::path::Path;
use std::sync::OnceLock;

fn safe_segment_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[^A-Za-z0-9_.-]").expect("valid segment regex"))
}

fn safe_segment(value: Option<&str>) -> String {
    let Some(raw) = value else {
        return "default".to_string();
    };
    let safe = safe_segment_re().replace_all(raw, "_").into_owned();
    if safe.is_empty() || safe == "." || safe == ".." {
        "default".to_string()
    } else {
        safe
    }
}

fn size_of_path(path: &Path) -> i64 {
    let Ok(meta) = fs::symlink_metadata(path) else {
        return 0;
    };
    if meta.is_file() {
        return i64::try_from(meta.len()).unwrap_or(i64::MAX);
    }
    if meta.is_dir() {
        let mut total: i64 = 0;
        if let Ok(entries) = fs::read_dir(path) {
            for entry in entries.flatten() {
                total = total.saturating_add(size_of_path(&entry.path()));
            }
        }
        return total;
    }
    0
}

fn delete_tree_path(path: &Path) -> i64 {
    if !path.exists() {
        return 0;
    }
    let removed = size_of_path(path);
    if path.is_dir() {
        let _ = fs::remove_dir_all(path);
    } else {
        let _ = fs::remove_file(path);
    }
    removed
}

pub fn size_of(path_str: Option<String>) -> Result<i64, String> {
    let Some(raw) = path_str else {
        return Ok(0);
    };
    if raw.is_empty() {
        return Ok(0);
    }
    Ok(size_of_path(Path::new(&raw)))
}

pub fn managed_bytes(files_dir: Option<String>) -> Result<i64, String> {
    let Some(raw) = files_dir else {
        return Ok(0);
    };
    if raw.is_empty() {
        return Ok(0);
    }
    let base = Path::new(&raw);
    let evidence = size_of_path(&base.join("agent-memory"));
    let cache = size_of_path(&base.join("agent-cache"));
    let exports = size_of_path(&base.join("agent-exports"));
    let attachments = size_of_path(&base.join("attachments"));
    Ok(evidence
        .saturating_add(cache)
        .saturating_add(exports)
        .saturating_add(attachments))
}

pub fn clear_historical_evidence(
    files_dir: Option<String>,
    active_session_id: Option<String>,
) -> Result<i64, String> {
    let Some(raw) = files_dir else {
        return Ok(0);
    };
    if raw.is_empty() {
        return Ok(0);
    }
    let root = Path::new(&raw).join("agent-memory");
    let Ok(children) = fs::read_dir(&root) else {
        return Ok(0);
    };
    let active = safe_segment(active_session_id.as_deref());
    let mut removed: i64 = 0;
    for child in children.flatten() {
        let path = child.path();
        if !path.is_dir() {
            continue;
        }
        let name = child.file_name().to_string_lossy().into_owned();
        if name == active {
            continue;
        }
        removed = removed.saturating_add(delete_tree_path(&path));
    }
    Ok(removed)
}

pub fn clear_cache(files_dir: Option<String>) -> Result<i64, String> {
    let Some(raw) = files_dir else {
        return Ok(0);
    };
    if raw.is_empty() {
        return Ok(0);
    }
    Ok(delete_tree_path(&Path::new(&raw).join("agent-cache")))
}

pub fn clear_session_exports(files_dir: Option<String>) -> Result<i64, String> {
    let Some(raw) = files_dir else {
        return Ok(0);
    };
    if raw.is_empty() {
        return Ok(0);
    }
    Ok(delete_tree_path(&Path::new(&raw).join("agent-exports")))
}

pub fn human_bytes(bytes: i64) -> Result<String, String> {
    if bytes < 1024 {
        Ok(format!("{bytes} B"))
    } else if bytes < 1024 * 1024 {
        Ok(format!("{} KB", bytes / 1024))
    } else {
        Ok(format!("{:.1} MB", bytes as f64 / (1024.0 * 1024.0)))
    }
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "sizeOf" => crate::codec::to_json(size_of(crate::codec::arg(args, 0)?)),
        "managedBytes" => crate::codec::to_json(managed_bytes(crate::codec::arg(args, 0)?)),
        "clearHistoricalEvidence" => crate::codec::to_json(clear_historical_evidence(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "clearCache" => crate::codec::to_json(clear_cache(crate::codec::arg(args, 0)?)),
        "clearSessionExports" => {
            crate::codec::to_json(clear_session_exports(crate::codec::arg(args, 0)?))
        }
        "humanBytes" => crate::codec::to_json(human_bytes(crate::codec::arg(args, 0)?)),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn formats_human_bytes() {
        assert_eq!(human_bytes(2048).unwrap(), "2 KB");
    }
}

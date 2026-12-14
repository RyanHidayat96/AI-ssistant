//! Durable per-session JSONL journal storage and backup handling.

use serde_json::Value;
use std::fs::{self, File, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

const MAX_FIELD: usize = 300_000;
static TMP_SEQ: AtomicU64 = AtomicU64::new(1);

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

/// Port of `safe` (`SessionLog.java`).
pub fn safe(id: Option<String>) -> Result<String, String> {
    let Some(raw) = id else {
        return Ok("default".to_string());
    };
    if raw.is_empty() {
        return Ok("default".to_string());
    }
    Ok(raw
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || matches!(c, '_' | '.' | '-') {
                c
            } else {
                '_'
            }
        })
        .collect())
}

fn file_of(dir_path: &str, sid: Option<String>) -> PathBuf {
    let safe_id = safe(sid).unwrap_or_else(|_| "default".into());
    Path::new(dir_path).join(format!("{safe_id}.jsonl"))
}

fn write_atomic(target: &Path, body: &str) -> bool {
    if let Some(parent) = target.parent()
        && !parent.as_os_str().is_empty()
    {
        let _ = fs::create_dir_all(parent);
    }
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp = PathBuf::from(format!(
        "{}.{}.{}.tmp",
        target.to_string_lossy(),
        std::process::id(),
        seq
    ));
    let res = (|| -> std::io::Result<()> {
        let mut f = File::create(&tmp)?;
        f.write_all(body.as_bytes())?;
        f.flush()?;
        let _ = f.sync_all();
        drop(f);
        if target.exists() {
            let _ = fs::remove_file(target);
        }
        fs::rename(&tmp, target)?;
        Ok(())
    })();
    if res.is_err() {
        let _ = fs::remove_file(&tmp);
        return false;
    }
    true
}

/// Truncates oversized top-level string fields (>300k UTF-16 units) before logging.
pub fn shrink(row_json: Option<String>) -> Result<String, String> {
    let Some(raw) = row_json else {
        return Ok(String::new());
    };
    if raw.is_empty() {
        return Ok(String::new());
    }
    let Ok(Value::Object(mut map)) = serde_json::from_str::<Value>(&raw) else {
        return Ok(String::new());
    };
    if raw.encode_utf16().count() < MAX_FIELD {
        return Ok(serde_json::to_string(&Value::Object(map)).unwrap_or_default());
    }
    let big_keys: Vec<String> = map
        .iter()
        .filter_map(|(k, v)| match v {
            Value::String(s) if s.encode_utf16().count() > MAX_FIELD => Some(k.clone()),
            _ => None,
        })
        .collect();
    for k in big_keys {
        map.insert(k, Value::String("\u{2026}[too large to log]".into()));
    }
    Ok(serde_json::to_string(&Value::Object(map)).unwrap_or_default())
}

/// Appends one shrunk bubble JSON row to `<dir_path>/<safe(sid)>.jsonl` and flushes immediately.
pub fn append(
    dir_path: String,
    sid: Option<String>,
    row_json: Option<String>,
) -> Result<bool, String> {
    if dir_path.is_empty() {
        return Ok(false);
    }
    let line = shrink(row_json)?;
    if line.is_empty() {
        return Ok(false);
    }
    let _ = fs::create_dir_all(&dir_path);
    let path = file_of(&dir_path, sid);
    let Ok(mut f) = OpenOptions::new().create(true).append(true).open(&path) else {
        return Ok(false);
    };
    if f.write_all(line.as_bytes()).is_err() || f.write_all(b"\n").is_err() || f.flush().is_err() {
        return Ok(false);
    }
    let _ = f.sync_data();
    Ok(true)
}

/// Reads all valid JSON object rows from `<dir_path>/<safe(sid)>.jsonl` as a JSON array string.
pub fn read(dir_path: String, sid: Option<String>) -> Result<String, String> {
    if dir_path.is_empty() {
        return Ok("[]".into());
    }
    let path = file_of(&dir_path, sid);
    let Ok(meta) = fs::metadata(&path) else {
        return Ok("[]".into());
    };
    if meta.len() == 0 {
        return Ok("[]".into());
    }
    let Ok(content) = fs::read_to_string(&path) else {
        return Ok("[]".into());
    };
    let mut out = Vec::new();
    for raw_line in content.split('\n') {
        let line = java_trim(raw_line.strip_suffix('\r').unwrap_or(raw_line));
        if line.is_empty() {
            continue;
        }
        if let Ok(Value::Object(m)) = serde_json::from_str::<Value>(line) {
            out.push(Value::Object(m));
        }
    }
    serde_json::to_string(&Value::Array(out)).map_err(|e| e.to_string())
}

/// Lists session IDs having a non-empty `.jsonl` file in `dir_path` as a JSON array string.
pub fn ids(dir_path: String) -> Result<String, String> {
    if dir_path.is_empty() {
        return Ok("[]".into());
    }
    let Ok(entries) = fs::read_dir(&dir_path) else {
        return Ok("[]".into());
    };
    let mut out = Vec::new();
    for entry in entries.flatten() {
        let path = entry.path();
        let Some(name) = path.file_name().and_then(|n| n.to_str()) else {
            continue;
        };
        let Some(stem) = name.strip_suffix(".jsonl") else {
            continue;
        };
        if fs::metadata(&path).is_ok_and(|m| m.len() > 2) {
            out.push(Value::String(stem.to_string()));
        }
    }
    serde_json::to_string(&Value::Array(out)).map_err(|e| e.to_string())
}

/// Mirrors the saved session bubble array atomically onto disk when counts differ.
pub fn sync(
    dir_path: String,
    sid: Option<String>,
    bubbles_json: Option<String>,
) -> Result<bool, String> {
    let Some(id) = sid.filter(|s| !s.is_empty()) else {
        return Ok(false);
    };
    if dir_path.is_empty() {
        return Ok(false);
    }
    let bubbles: Vec<Value> = match bubbles_json
        .as_deref()
        .filter(|s| !s.is_empty())
        .and_then(|s| serde_json::from_str::<Value>(s).ok())
    {
        Some(Value::Array(arr)) => arr,
        _ => Vec::new(),
    };
    let mem = bubbles.len();
    let existing_raw = read(dir_path.clone(), Some(id.clone()))?;
    let existing_len = serde_json::from_str::<Value>(&existing_raw)
        .ok()
        .and_then(|v| v.as_array().map(Vec::len))
        .unwrap_or(0);
    if existing_len == mem {
        return Ok(false);
    }
    let mut body = String::new();
    for item in bubbles {
        if let Value::Object(m) = item {
            let line = shrink(Some(
                serde_json::to_string(&Value::Object(m)).unwrap_or_default(),
            ))?;
            if !line.is_empty() {
                body.push_str(&line);
                body.push('\n');
            }
        }
    }
    Ok(write_atomic(&file_of(&dir_path, Some(id)), &body))
}

/// Deletes the `.jsonl` log for a session ID if present.
pub fn delete(dir_path: String, sid: Option<String>) -> Result<bool, String> {
    let Some(id) = sid.filter(|s| !s.is_empty()) else {
        return Ok(false);
    };
    if dir_path.is_empty() {
        return Ok(false);
    }
    let path = file_of(&dir_path, Some(id));
    if path.exists() {
        Ok(fs::remove_file(path).is_ok())
    } else {
        Ok(true)
    }
}

/// Atomically writes a rolling backup copy of the sessions blob.
pub fn backup(bak_path: String, raw: Option<String>) -> Result<bool, String> {
    let Some(body) = raw.filter(|s| !s.is_empty()) else {
        return Ok(false);
    };
    if bak_path.is_empty() {
        return Ok(false);
    }
    Ok(write_atomic(Path::new(&bak_path), &body))
}

/// Reads the rolling sessions backup blob, stripping line breaks identically to Java `readLine`.
pub fn read_backup(bak_path: String) -> Result<String, String> {
    if bak_path.is_empty() {
        return Ok(String::new());
    }
    let path = Path::new(&bak_path);
    let Ok(meta) = fs::metadata(path) else {
        return Ok(String::new());
    };
    if meta.len() <= 2 {
        return Ok(String::new());
    }
    let Ok(content) = fs::read_to_string(path) else {
        return Ok(String::new());
    };
    let mut out = String::with_capacity(content.len());
    for ch in content.chars() {
        if ch != '\r' && ch != '\n' {
            out.push(ch);
        }
    }
    Ok(out)
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "safe" => crate::codec::to_json(safe(crate::codec::arg(args, 0)?)),
        "shrink" => crate::codec::to_json(shrink(crate::codec::arg(args, 0)?)),
        "append" => crate::codec::to_json(append(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        )),
        "read" => crate::codec::to_json(read(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "ids" => crate::codec::to_json(ids(crate::codec::arg(args, 0)?)),
        "sync" => crate::codec::to_json(sync(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        )),
        "delete" => crate::codec::to_json(delete(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "backup" => crate::codec::to_json(backup(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "readBackup" => crate::codec::to_json(read_backup(crate::codec::arg(args, 0)?)),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn sanitizes_session_ids() {
        assert_eq!(safe(None).unwrap(), "default");
        assert_eq!(safe(Some("".into())).unwrap(), "default");
        assert_eq!(safe(Some("abc-1.2_3".into())).unwrap(), "abc-1.2_3");
        assert_eq!(safe(Some("a/b c:😀".into())).unwrap(), "a_b_c__");
    }

    #[test]
    fn appends_reads_syncs_and_backs_up_session_logs() {
        let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
        let dir =
            std::env::temp_dir().join(format!("aissistant-slog-test-{}-{seq}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let dir_str = dir.to_string_lossy().into_owned();

        assert!(
            append(
                dir_str.clone(),
                Some("s/1".into()),
                Some(r#"{"role":"user","text":"hi"}"#.into())
            )
            .unwrap()
        );
        let rows: Value =
            serde_json::from_str(&read(dir_str.clone(), Some("s/1".into())).unwrap()).unwrap();
        assert_eq!(rows.as_array().unwrap().len(), 1);

        let ids_val: Value = serde_json::from_str(&ids(dir_str.clone()).unwrap()).unwrap();
        assert_eq!(ids_val, json!(["s_1"]));

        // Shrink truncates huge field.
        let huge = json!({"role": "tool", "text": "x".repeat(300_050)}).to_string();
        let shrunk = shrink(Some(huge)).unwrap();
        assert!(shrunk.contains("[too large to log]"));

        // Sync rewrites when length differs.
        let two =
            json!([{"role": "user", "text": "1"}, {"role": "assistant", "text": "2"}]).to_string();
        assert!(sync(dir_str.clone(), Some("s_1".into()), Some(two)).unwrap());
        let rows2: Value =
            serde_json::from_str(&read(dir_str.clone(), Some("s_1".into())).unwrap()).unwrap();
        assert_eq!(rows2.as_array().unwrap().len(), 2);

        let bak_path = dir.join("sessions.bak.json").to_string_lossy().into_owned();
        assert!(backup(bak_path.clone(), Some("{\"a\":1}\n{\"b\":2}".into())).unwrap());
        assert_eq!(read_backup(bak_path).unwrap(), "{\"a\":1}{\"b\":2}");

        assert!(delete(dir_str.clone(), Some("s_1".into())).unwrap());
        let _ = fs::remove_dir_all(&dir);
    }
}

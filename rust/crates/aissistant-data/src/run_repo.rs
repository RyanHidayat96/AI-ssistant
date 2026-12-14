//! Durable run ID validation, atomic persistence, backup recovery, legacy migration, and pruning.

use crate::session_export::redact_sensitive_data;
use serde_json::{Map, Value};
use std::fs::{self, File, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

static TEMP_SEQ: AtomicU64 = AtomicU64::new(1);

fn temp_file_in(dir: &Path, prefix: &str, suffix: &str) -> Result<PathBuf, std::io::Error> {
    let pid = std::process::id();
    for _ in 0..32 {
        let seq = TEMP_SEQ.fetch_add(1, Ordering::Relaxed);
        let candidate = dir.join(format!("{prefix}{pid}-{seq}{suffix}"));
        match OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&candidate)
        {
            Ok(file) => {
                drop(file);
                return Ok(candidate);
            }
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
            Err(e) => return Err(e),
        }
    }
    Err(std::io::Error::new(
        std::io::ErrorKind::AlreadyExists,
        "failed to create temp file",
    ))
}

fn write_and_sync(dest: &Path, bytes: &[u8]) -> Result<(), std::io::Error> {
    let mut file = File::create(dest)?;
    file.write_all(bytes)?;
    file.flush()?;
    file.sync_all()?;
    Ok(())
}

fn copy_and_sync(src: &Path, dst: &Path) -> Result<(), std::io::Error> {
    let bytes = fs::read(src)?;
    write_and_sync(dst, &bytes)
}

fn move_replacing(src: &Path, dst: &Path) -> Result<(), std::io::Error> {
    match fs::rename(src, dst) {
        Ok(()) => Ok(()),
        Err(err) => {
            // On Windows, if destination exists and rename returned PermissionDenied/AlreadyExists,
            // only remove when target already exists and source rename didn't succeed directly.
            if dst.exists() {
                let _ = fs::remove_file(dst);
                fs::rename(src, dst)
            } else {
                Err(err)
            }
        }
    }
}

fn dirs_for(base_dir: &str) -> Option<(PathBuf, PathBuf)> {
    if base_dir.is_empty() {
        return None;
    }
    let base = Path::new(base_dir);
    let runs = base.join("runs");
    let backup = base.join("runs_backup");
    if (!runs.exists() && fs::create_dir_all(&runs).is_err())
        || (!backup.exists() && fs::create_dir_all(&backup).is_err())
    {
        return None;
    }
    Some((runs, backup))
}

fn read_valid_record(path: &Path) -> Option<String> {
    let meta = fs::metadata(path).ok()?;
    if !meta.is_file() || meta.len() == 0 {
        return None;
    }
    let raw = fs::read_to_string(path).ok()?;
    let val: Value = serde_json::from_str(&raw).ok()?;
    if !val.is_object() {
        return None;
    }
    Some(raw)
}

fn mtime_nanos(path: &Path) -> u128 {
    fs::metadata(path)
        .and_then(|m| m.modified())
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_nanos())
        .unwrap_or(0)
}

fn list_run_json_files(runs_dir: &Path) -> Vec<(PathBuf, u128)> {
    let Ok(entries) = fs::read_dir(runs_dir) else {
        return Vec::new();
    };
    let mut files = Vec::new();
    for entry in entries.flatten() {
        let path = entry.path();
        if path
            .file_name()
            .and_then(|n| n.to_str())
            .is_some_and(|n| n.ends_with(".json"))
        {
            let mtime = mtime_nanos(&path);
            files.push((path, mtime));
        }
    }
    files
}

fn backup_existing(backup_dir: &Path, src: &Path, backup: &Path) -> bool {
    let Ok(temp) = temp_file_in(backup_dir, "backup-", ".tmp") else {
        return false;
    };
    let res = copy_and_sync(src, &temp).and_then(|()| move_replacing(&temp, backup));
    if res.is_err() {
        let _ = fs::remove_file(&temp);
        return false;
    }
    true
}

fn restore_backup(runs_dir: &Path, backup: &Path, target: &Path) {
    let Ok(temp) = temp_file_in(runs_dir, "restore-", ".tmp") else {
        return;
    };
    if copy_and_sync(backup, &temp)
        .and_then(|()| move_replacing(&temp, target))
        .is_err()
    {
        let _ = fs::remove_file(&temp);
    }
}

/// Port of `validRunId` (`DurableRunRepository.java`).
pub fn valid_run_id(run_id: Option<String>) -> Result<bool, String> {
    let Some(id) = run_id else {
        return Ok(false);
    };
    let bytes = id.as_bytes();
    if bytes.is_empty() || bytes.len() > 128 {
        return Ok(false);
    }
    if !bytes[0].is_ascii_alphanumeric() {
        return Ok(false);
    }
    Ok(bytes[1..]
        .iter()
        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'.' | b'-')))
}

/// Atomically persists a `RunRecord` JSON with backup of any existing record and bounded retention.
pub fn save(
    base_dir: String,
    max_retained_runs: i64,
    run_id: String,
    record_json: String,
) -> Result<bool, String> {
    if !valid_run_id(Some(run_id.clone()))? || record_json.trim().is_empty() {
        return Ok(false);
    }
    let Ok(val) = serde_json::from_str::<Value>(&record_json) else {
        return Ok(false);
    };
    if !val.is_object() {
        return Ok(false);
    }
    let Some((runs_dir, backup_dir)) = dirs_for(&base_dir) else {
        return Ok(false);
    };
    let target = runs_dir.join(format!("{run_id}.json"));
    let backup = backup_dir.join(format!("{run_id}.bak"));

    let Ok(pretty) = serde_json::to_string_pretty(&val) else {
        return Ok(false);
    };
    let Ok(temp) = temp_file_in(&runs_dir, &format!("run-{run_id}-"), ".tmp") else {
        return Ok(false);
    };

    if write_and_sync(&temp, pretty.as_bytes()).is_err() {
        let _ = fs::remove_file(&temp);
        return Ok(false);
    }

    // A failed backup must leave the existing primary untouched.
    if target.exists()
        && fs::metadata(&target).is_ok_and(|m| m.len() > 0)
        && !backup_existing(&backup_dir, &target, &backup)
    {
        let _ = fs::remove_file(&temp);
        return Ok(false);
    }

    if move_replacing(&temp, &target).is_err() {
        let _ = fs::remove_file(&temp);
        return Ok(false);
    }

    let _ = prune_old_runs(base_dir, max_retained_runs);
    Ok(true)
}

/// Loads a `RunRecord` JSON by run ID, recovering and restoring from `.bak` if corrupt.
pub fn load(base_dir: String, run_id: String) -> Result<String, String> {
    if !valid_run_id(Some(run_id.clone()))? {
        return Ok(String::new());
    }
    let Some((runs_dir, backup_dir)) = dirs_for(&base_dir) else {
        return Ok(String::new());
    };
    let target = runs_dir.join(format!("{run_id}.json"));
    let backup = backup_dir.join(format!("{run_id}.bak"));

    if let Some(raw) = read_valid_record(&target) {
        return Ok(raw);
    }
    if backup.exists()
        && let Some(raw) = read_valid_record(&backup)
    {
        restore_backup(&runs_dir, &backup, &target);
        return Ok(raw);
    }
    Ok(String::new())
}

/// Returns the newest unfinished `RunRecord` JSON for a session, or empty string if none.
pub fn load_active_for_session(
    base_dir: String,
    session_id: Option<String>,
) -> Result<String, String> {
    let Some(sid) = session_id else {
        return Ok(String::new());
    };
    if sid.trim().is_empty() {
        return Ok(String::new());
    }
    let runs_dir = Path::new(&base_dir).join("runs");
    let mut files = list_run_json_files(&runs_dir);
    files.sort_by_key(|a| std::cmp::Reverse(a.1));
    for (path, _) in files {
        let Some(raw) = read_valid_record(&path) else {
            continue;
        };
        let Ok(val) = serde_json::from_str::<Value>(&raw) else {
            continue;
        };
        let Some(task_run) = val.get("task_run").and_then(|v| v.as_object()) else {
            continue;
        };
        let outcome = task_run
            .get("outcome")
            .and_then(|v| v.as_str())
            .unwrap_or("RUNNING");
        let rec_sid = task_run
            .get("session_id")
            .and_then(|v| v.as_str())
            .unwrap_or("");
        if outcome == "RUNNING" && rec_sid == sid {
            return Ok(raw);
        }
    }
    Ok(String::new())
}

/// Returns a JSON array string of all retained `RunRecord` objects for `session_id` (oldest first).
pub fn load_for_session(base_dir: String, session_id: Option<String>) -> Result<String, String> {
    let Some(sid) = session_id else {
        return Ok("[]".into());
    };
    if sid.trim().is_empty() {
        return Ok("[]".into());
    }
    let runs_dir = Path::new(&base_dir).join("runs");
    let mut files = list_run_json_files(&runs_dir);
    files.sort_by_key(|a| a.1);
    let mut out = Vec::new();
    for (path, _) in files {
        let Some(raw) = read_valid_record(&path) else {
            continue;
        };
        let Ok(val) = serde_json::from_str::<Value>(&raw) else {
            continue;
        };
        let rec_sid = val
            .get("task_run")
            .and_then(|v| v.as_object())
            .and_then(|tr| tr.get("session_id"))
            .and_then(|v| v.as_str())
            .unwrap_or("");
        if rec_sid == sid {
            out.push(val);
        }
    }
    serde_json::to_string(&Value::Array(out)).map_err(|e| e.to_string())
}

fn java_hash_code(s: &str) -> i32 {
    let mut h: i32 = 0;
    for u in s.encode_utf16() {
        h = h.wrapping_mul(31).wrapping_add(i32::from(u));
    }
    h
}

fn make_legacy_event(seq: i64, t: i64, ev_type: &str, src: &str, summary: &str) -> Value {
    let mut m = Map::new();
    m.insert(
        "event_id".into(),
        Value::String(format!("legacy:{}:{}:{}", seq.max(0), t.max(0), ev_type)),
    );
    m.insert("run_id".into(), Value::String(String::new()));
    m.insert("turn_id".into(), Value::String(String::new()));
    m.insert("epoch".into(), Value::from(0));
    m.insert("sequence".into(), Value::from(seq));
    m.insert("timestamp_ms".into(), Value::from(t));
    m.insert("event_type".into(), Value::String(ev_type.into()));
    m.insert("payload_version".into(), Value::from(1));
    m.insert("visibility".into(), Value::String("VISIBLE".into()));
    m.insert("effect_class".into(), Value::String("NONE".into()));
    m.insert("source".into(), Value::String(src.into()));
    m.insert("payload_summary".into(), Value::String(summary.into()));
    m.insert("redaction_status".into(), Value::String("CLEAN".into()));
    Value::Object(m)
}

fn opt_str<'a>(map: &'a Map<String, Value>, key: &str, default: &'a str) -> &'a str {
    match map.get(key) {
        Some(Value::String(s)) => s.as_str(),
        _ => default,
    }
}

fn opt_i64(map: &Map<String, Value>, key: &str, default: i64) -> i64 {
    match map.get(key) {
        Some(Value::Number(n)) => n
            .as_i64()
            .or_else(|| n.as_f64().map(|f| f as i64))
            .unwrap_or(default),
        Some(Value::String(s)) => s.parse::<i64>().unwrap_or(default),
        _ => default,
    }
}

/// Migrates legacy session bubbles into a structured `RunRecord` and atomically persists it.
pub fn migrate_from_legacy_session(
    base_dir: String,
    max_retained_runs: i64,
    session_id: Option<String>,
    parent_message: Option<String>,
    legacy_bubbles_json: Option<String>,
    now_ms: i64,
) -> Result<String, String> {
    let Some(sid) = session_id else {
        return Ok(String::new());
    };
    if sid.is_empty() {
        return Ok(String::new());
    }
    let run_id = format!("migrated_{sid}");
    let fallback_now = if now_ms > 0 {
        now_ms
    } else {
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .ok()
            .and_then(|d| i64::try_from(d.as_millis()).ok())
            .unwrap_or(1)
            .max(1)
    };
    let mut started_at = fallback_now;
    let mut ended_at = 0i64;
    let mut seq = 1i64;
    let mut events = Vec::new();
    let mut tools = Vec::new();
    let mut plan_steps = Vec::new();

    let bubbles: Vec<Value> = match legacy_bubbles_json
        .as_deref()
        .filter(|s| !s.is_empty())
        .and_then(|s| serde_json::from_str::<Value>(s).ok())
    {
        Some(Value::Array(arr)) => arr,
        _ => Vec::new(),
    };

    for (i, b) in bubbles.iter().enumerate() {
        let Some(bmap) = b.as_object() else {
            continue;
        };
        let role = opt_str(bmap, "role", "");
        let raw_text = opt_str(bmap, "text", "");
        let redacted_text = redact_sensitive_data(Some(raw_text.into()))?;
        let t = opt_i64(bmap, "t", started_at);
        if i == 0 && t > 0 {
            started_at = t;
        }
        ended_at = ended_at.max(t);

        match role {
            "user" => {
                events.push(make_legacy_event(
                    seq,
                    t,
                    "RUN_STARTED",
                    "user",
                    &redacted_text,
                ));
                seq += 1;
            }
            "agent_progress" => {
                events.push(make_legacy_event(
                    seq,
                    t,
                    "STEP_STARTED",
                    "agent",
                    &redacted_text,
                ));
                seq += 1;
                let mut step = Map::new();
                step.insert("id".into(), Value::String(format!("step_{seq}")));
                step.insert(
                    "description".into(),
                    Value::String(redacted_text.trim_matches(|c: char| c <= '\u{0020}').into()),
                );
                step.insert("status".into(), Value::String("completed".into()));
                step.insert("started_at_ms".into(), Value::from(t));
                step.insert("completed_at_ms".into(), Value::from(t));
                step.insert(
                    "verification_evidence_id".into(),
                    Value::String(String::new()),
                );
                step.insert("success_predicate".into(), Value::String(String::new()));
                step.insert("effect_class".into(), Value::String("NONE".into()));
                step.insert("fallback_boundary".into(), Value::String(String::new()));
                plan_steps.push(Value::Object(step));
            }
            "tool" => {
                events.push(make_legacy_event(
                    seq,
                    t,
                    "TOOL_RESULT",
                    "tool",
                    &redacted_text,
                ));
                seq += 1;
                let mut tool = Map::new();
                tool.insert("invocation_id".into(), Value::String(format!("tool_{seq}")));
                tool.insert("tool_id".into(), Value::String("shell_legacy".into()));
                tool.insert(
                    "effect_class".into(),
                    Value::String("SYSTEM_MUTATION".into()),
                );
                let hash = java_hash_code(raw_text);
                tool.insert(
                    "idempotency_key".into(),
                    Value::String(format!("idemp_{hash}")),
                );
                tool.insert(
                    "inputs_summary".into(),
                    Value::String(redacted_text.clone()),
                );
                tool.insert("result_summary".into(), Value::String(redacted_text));
                tool.insert(
                    "verification_state".into(),
                    Value::String("VERIFIED".into()),
                );
                tool.insert("executed_at_ms".into(), Value::from(t));
                tool.insert("duration_ms".into(), Value::from(0));
                tools.push(Value::Object(tool));
            }
            "assistant" => {
                events.push(make_legacy_event(
                    seq,
                    t,
                    "RUN_COMPLETED",
                    "assistant",
                    &redacted_text,
                ));
                seq += 1;
            }
            _ => {}
        }
    }

    let mut task_run = Map::new();
    task_run.insert("run_id".into(), Value::String(run_id.clone()));
    task_run.insert("session_id".into(), Value::String(sid));
    task_run.insert(
        "parent_message".into(),
        Value::String(redact_sensitive_data(parent_message)?),
    );
    task_run.insert("task_mode".into(), Value::String("REPAIR".into()));
    task_run.insert("started_at_ms".into(), Value::from(started_at));
    task_run.insert("ended_at_ms".into(), Value::from(ended_at));
    task_run.insert("outcome".into(), Value::String("COMPLETED".into()));

    let mut plan = Map::new();
    plan.insert("version".into(), Value::from(1));
    plan.insert(
        "updated_at_ms".into(),
        Value::from(if ended_at > 0 { ended_at } else { fallback_now }),
    );
    plan.insert("steps".into(), Value::Array(plan_steps));

    let mut rec = Map::new();
    rec.insert("schema_version".into(), Value::from(3));
    rec.insert("task_run".into(), Value::Object(task_run));
    rec.insert("plan".into(), Value::Object(plan));
    rec.insert("events".into(), Value::Array(events));
    rec.insert("tool_invocations".into(), Value::Array(tools));
    rec.insert("evidence".into(), Value::Array(Vec::new()));

    let json = serde_json::to_string(&Value::Object(rec)).map_err(|e| e.to_string())?;
    if save(base_dir, max_retained_runs, run_id, json.clone())? {
        Ok(json)
    } else {
        Ok(String::new())
    }
}

/// Enforces bounded retention by deleting oldest excess run files and their `.bak` copies.
pub fn prune_old_runs(base_dir: String, max_retained_runs: i64) -> Result<bool, String> {
    let cap = usize::try_from(max_retained_runs.max(1)).unwrap_or(1);
    let runs_dir = Path::new(&base_dir).join("runs");
    let backup_dir = Path::new(&base_dir).join("runs_backup");
    let mut files = list_run_json_files(&runs_dir);
    if files.len() <= cap {
        return Ok(true);
    }
    files.sort_by_key(|a| a.1);
    let excess = files.len() - cap;
    for (path, _) in files.into_iter().take(excess) {
        let name = path
            .file_name()
            .and_then(|n| n.to_str())
            .map(ToString::to_string);
        let _ = fs::remove_file(&path);
        if let Some(file_name) = name
            && let Some(stem) = file_name.strip_suffix(".json")
        {
            let bak = backup_dir.join(format!("{stem}.bak"));
            if bak.exists() {
                let _ = fs::remove_file(bak);
            }
        }
    }
    Ok(true)
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "validRunId" => crate::codec::to_json(valid_run_id(crate::codec::arg(args, 0)?)),
        "save" => crate::codec::to_json(save(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
        )),
        "load" => crate::codec::to_json(load(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "loadActiveForSession" => crate::codec::to_json(load_active_for_session(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "loadForSession" => crate::codec::to_json(load_for_session(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "migrateFromLegacySession" => crate::codec::to_json(migrate_from_legacy_session(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
            crate::codec::arg(args, 4)?,
            crate::codec::arg(args, 5)?,
        )),
        "pruneOldRuns" => crate::codec::to_json(prune_old_runs(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn validates_run_ids_strictly() {
        assert!(valid_run_id(Some("run_2026-11.1".into())).unwrap());
        assert!(!valid_run_id(None).unwrap());
        assert!(!valid_run_id(Some("".into())).unwrap());
        assert!(!valid_run_id(Some("../escape".into())).unwrap());
        assert!(!valid_run_id(Some("-lead".into())).unwrap());
        assert!(!valid_run_id(Some("a".repeat(129))).unwrap());
    }

    #[test]
    fn saves_recovers_backup_and_migrates_legacy() {
        let seq = TEMP_SEQ.fetch_add(1, Ordering::Relaxed);
        let base = std::env::temp_dir().join(format!(
            "aissistant-run-repo-test-{}-{seq}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&base);
        let base_str = base.to_string_lossy().into_owned();

        let rec = json!({
            "schema_version": 3,
            "task_run": {"run_id": "run_101", "session_id": "s1", "outcome": "RUNNING"}
        });
        assert!(save(base_str.clone(), 5, "run_101".into(), rec.to_string()).unwrap());
        assert!(!save(base_str.clone(), 5, "../bad".into(), rec.to_string()).unwrap());

        // Second save creates .bak.
        let rec_done = json!({
            "schema_version": 3,
            "task_run": {"run_id": "run_101", "session_id": "s1", "outcome": "COMPLETED"}
        });
        assert!(save(base_str.clone(), 5, "run_101".into(), rec_done.to_string()).unwrap());
        assert!(base.join("runs_backup").join("run_101.bak").exists());

        // Corrupt primary, verify load recovers and heals primary.
        let primary = base.join("runs").join("run_101.json");
        fs::write(&primary, "CORRUPT{{{").unwrap();
        let loaded = load(base_str.clone(), "run_101".into()).unwrap();
        assert!(loaded.contains("run_101"));
        assert!(!fs::read_to_string(&primary).unwrap().contains("CORRUPT"));

        // Migrate legacy bubbles.
        let bubbles = json!([
            {"role": "user", "text": "Fix crash", "t": 100},
            {"role": "agent_progress", "text": "Check log", "t": 110},
            {"role": "tool", "text": "log output", "t": 120},
            {"role": "assistant", "text": "Fixed", "t": 130}
        ]);
        let migrated = migrate_from_legacy_session(
            base_str,
            5,
            Some("sess_leg".into()),
            Some("Fix crash".into()),
            Some(bubbles.to_string()),
            1000,
        )
        .unwrap();
        let mval: Value = serde_json::from_str(&migrated).unwrap();
        assert_eq!(mval["task_run"]["run_id"], "migrated_sess_leg");
        assert_eq!(mval["events"].as_array().unwrap().len(), 4);

        let _ = fs::remove_dir_all(&base);
    }
}

use serde_json::{Value, json};
use std::collections::{HashMap, HashSet, VecDeque};
use std::fs;
use std::io::ErrorKind;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

pub const MAX_SNAPSHOTS: usize = 32;
const MAX_SNAPSHOT_BYTES: usize = 2 * 1024 * 1024;
const MAX_STORES: usize = 64;

const B64_ALPHA: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

pub fn base64_encode(data: &[u8]) -> String {
    let mut out = String::with_capacity(data.len().div_ceil(3) * 4);
    for chunk in data.chunks(3) {
        let b0 = u32::from(chunk[0]);
        let b1 = if chunk.len() > 1 {
            u32::from(chunk[1])
        } else {
            0
        };
        let b2 = if chunk.len() > 2 {
            u32::from(chunk[2])
        } else {
            0
        };
        let triple = (b0 << 16) | (b1 << 8) | b2;
        out.push(B64_ALPHA[((triple >> 18) & 0x3f) as usize] as char);
        out.push(B64_ALPHA[((triple >> 12) & 0x3f) as usize] as char);
        out.push(if chunk.len() > 1 {
            B64_ALPHA[((triple >> 6) & 0x3f) as usize] as char
        } else {
            '='
        });
        out.push(if chunk.len() > 2 {
            B64_ALPHA[(triple & 0x3f) as usize] as char
        } else {
            '='
        });
    }
    out
}

pub fn base64_decode(s: &str) -> Result<Vec<u8>, String> {
    let clean: Vec<u8> = s.bytes().filter(|b| !b.is_ascii_whitespace()).collect();
    if !clean.len().is_multiple_of(4) {
        return Err("invalid base64 length".to_string());
    }
    let val = |b: u8| -> Result<u8, String> {
        match b {
            b'A'..=b'Z' => Ok(b - b'A'),
            b'a'..=b'z' => Ok(b - b'a' + 26),
            b'0'..=b'9' => Ok(b - b'0' + 52),
            b'+' => Ok(62),
            b'/' => Ok(63),
            _ => Err(format!("invalid base64 byte: {b}")),
        }
    };
    let mut out = Vec::with_capacity((clean.len() / 4) * 3);
    for quad in clean.as_chunks::<4>().0 {
        let c0 = val(quad[0])?;
        let c1 = val(quad[1])?;
        out.push((c0 << 2) | (c1 >> 4));
        if quad[2] != b'=' {
            let c2 = val(quad[2])?;
            out.push((c1 << 4) | (c2 >> 2));
            if quad[3] != b'=' {
                let c3 = val(quad[3])?;
                out.push((c2 << 6) | c3);
            }
        }
    }
    Ok(out)
}

#[derive(Clone)]
pub struct SnapshotRecord {
    pub id: String,
    pub normalized_path: String,
    pub existed_before: bool,
    pub snapshot_file: Option<PathBuf>,
    pub byte_count: usize,
    pub timestamp_ms: i64,
}

pub struct SnapshotStoreState {
    snapshot_dir: PathBuf,
    entries: VecDeque<SnapshotRecord>,
    turn_baselines: HashMap<String, SnapshotRecord>,
    seq: u32,
}

impl SnapshotStoreState {
    fn new(work_dir: Option<&str>) -> Self {
        let base = work_dir
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(PathBuf::from)
            .unwrap_or_else(|| PathBuf::from("."));
        Self {
            snapshot_dir: base.join(".snapshots"),
            entries: VecDeque::new(),
            turn_baselines: HashMap::new(),
            seq: 0,
        }
    }

    fn is_pinned_baseline_file(&self, normalized_path: &str, candidate: &Path) -> bool {
        self.turn_baselines
            .get(normalized_path)
            .and_then(|rec| rec.snapshot_file.as_ref())
            .is_some_and(|p| p == candidate)
    }

    fn safe_base(normalized_path: &str) -> String {
        let name = Path::new(normalized_path)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("file");
        name.chars()
            .map(|c| {
                if c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-') {
                    c
                } else {
                    '_'
                }
            })
            .collect()
    }

    pub fn capture_before_write(
        &mut self,
        normalized_path: &str,
        existed_before: bool,
        prior_bytes: Option<&[u8]>,
    ) -> String {
        if normalized_path.trim().is_empty() {
            return String::new();
        }
        if existed_before
            && let Some(bytes) = prior_bytes
            && bytes.len() > MAX_SNAPSHOT_BYTES
        {
            return String::new();
        }
        if !self.snapshot_dir.exists() && fs::create_dir_all(&self.snapshot_dir).is_err() {
            return String::new();
        }
        self.seq += 1;
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_or(0i64, |d| d.as_millis() as i64);
        let id = format!("snap_{}_{}", self.seq, now % 100_000);
        let bytes_len = prior_bytes.map_or(0usize, |b| b.len());

        let snap_file = if existed_before && let Some(bytes) = prior_bytes {
            let safe = Self::safe_base(normalized_path);
            let path = self.snapshot_dir.join(format!("{id}_{safe}"));
            if fs::write(&path, bytes).is_err() {
                return String::new();
            }
            Some(path)
        } else {
            None
        };

        let rec = SnapshotRecord {
            id: id.clone(),
            normalized_path: normalized_path.to_string(),
            existed_before,
            snapshot_file: snap_file,
            byte_count: bytes_len,
            timestamp_ms: now,
        };
        if !self.turn_baselines.contains_key(normalized_path) {
            self.turn_baselines
                .insert(normalized_path.to_string(), rec.clone());
        }
        self.entries.push_back(rec);
        while self.entries.len() > MAX_SNAPSHOTS {
            if let Some(evicted) = self.entries.pop_front()
                && let Some(f) = evicted.snapshot_file
                && !self.is_pinned_baseline_file(&evicted.normalized_path, &f)
            {
                let _ = fs::remove_file(f);
            }
        }
        id
    }

    pub fn pop_latest(&mut self, optional_normalized_path: Option<&str>) -> PopOutcome {
        if self.entries.is_empty() {
            return PopOutcome::Miss("No snapshots recorded in this session.".to_string());
        }
        let filter = optional_normalized_path
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let match_pos = if let Some(target_path) = filter {
            self.entries
                .iter()
                .rposition(|cand| cand.normalized_path == target_path)
        } else {
            Some(self.entries.len() - 1)
        };
        let Some(pos) = match_pos else {
            return PopOutcome::Miss(format!(
                "No snapshot found for path: {}",
                optional_normalized_path.unwrap_or("")
            ));
        };
        let rec = &self.entries[pos];
        let prior_bytes = if rec.existed_before {
            let Some(ref snap_file) = rec.snapshot_file else {
                return PopOutcome::Miss(format!(
                    "Snapshot file missing on disk for {}",
                    rec.normalized_path
                ));
            };
            if !snap_file.exists() {
                return PopOutcome::Miss(format!(
                    "Snapshot file missing on disk for {}",
                    rec.normalized_path
                ));
            }
            match fs::read(snap_file) {
                Ok(b) => Some(b),
                Err(err) => {
                    return PopOutcome::Miss(format!("Failed to read snapshot: {err}"));
                }
            }
        } else {
            None
        };

        let removed = self.entries.remove(pos).expect("valid index");
        if let Some(base) = self.turn_baselines.get(&removed.normalized_path)
            && base.id == removed.id
        {
            self.turn_baselines.remove(&removed.normalized_path);
        }
        if let Some(ref f) = removed.snapshot_file
            && !self.is_pinned_baseline_file(&removed.normalized_path, f)
        {
            let _ = fs::remove_file(f);
        }
        PopOutcome::Hit(removed, prior_bytes)
    }
}

pub enum PopOutcome {
    Hit(SnapshotRecord, Option<Vec<u8>>),
    Miss(String),
}

struct SnapshotTable {
    next_id: i64,
    order: VecDeque<i64>,
    map: HashMap<i64, SnapshotStoreState>,
}

impl Default for SnapshotTable {
    fn default() -> Self {
        Self {
            next_id: 1,
            order: VecDeque::new(),
            map: HashMap::new(),
        }
    }
}

fn table() -> &'static Mutex<SnapshotTable> {
    static LOCK: OnceLock<Mutex<SnapshotTable>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(SnapshotTable::default()))
}

pub fn store_new(work_dir: Option<String>) -> i64 {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    let id = t.next_id;
    t.next_id += 1;
    t.order.push_back(id);
    t.map
        .insert(id, SnapshotStoreState::new(work_dir.as_deref()));
    while t.order.len() > MAX_STORES {
        if let Some(evict) = t.order.pop_front() {
            t.map.remove(&evict);
        }
    }
    id
}

pub fn with_store_mut<R>(handle: i64, f: impl FnOnce(&mut SnapshotStoreState) -> R) -> Option<R> {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map.get_mut(&handle).map(f)
}

pub fn capture_b64(
    handle: i64,
    normalized_path: Option<String>,
    existed_before: bool,
    prior_b64: Option<String>,
) -> String {
    let prior_bytes = prior_b64.and_then(|b| base64_decode(&b).ok());
    let path = normalized_path.unwrap_or_default();
    with_store_mut(handle, |s| {
        s.capture_before_write(&path, existed_before, prior_bytes.as_deref())
    })
    .unwrap_or_default()
}

pub fn pop_latest_json(handle: i64, optional_path: Option<String>) -> String {
    let outcome = with_store_mut(handle, |s| s.pop_latest(optional_path.as_deref()))
        .unwrap_or_else(|| PopOutcome::Miss("Snapshot store unavailable.".to_string()));
    match outcome {
        PopOutcome::Miss(err) => json!({
            "found": false,
            "error": err
        })
        .to_string(),
        PopOutcome::Hit(rec, prior_bytes) => json!({
            "found": true,
            "error": "",
            "entry": {
                "id": rec.id,
                "normalizedPath": rec.normalized_path,
                "existedBefore": rec.existed_before,
                "snapshotFilePath": rec.snapshot_file.map(|p| p.to_string_lossy().to_string()).unwrap_or_default(),
                "byteCount": rec.byte_count as i64,
                "timestampMs": rec.timestamp_ms
            },
            "priorB64": prior_bytes.as_deref().map(base64_encode)
        })
        .to_string(),
    }
}

pub fn list_json(handle: i64) -> String {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    let arr: Vec<_> = t
        .map
        .get(&handle)
        .map(|s| {
            s.entries
                .iter()
                .map(|rec| {
                    json!({
                        "id": rec.id,
                        "normalizedPath": rec.normalized_path,
                        "existedBefore": rec.existed_before,
                        "snapshotFilePath": rec.snapshot_file.as_ref().map(|p| p.to_string_lossy().to_string()).unwrap_or_default(),
                        "byteCount": rec.byte_count as i64,
                        "timestampMs": rec.timestamp_ms
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    serde_json::Value::Array(arr).to_string()
}

pub fn size(handle: i64) -> i32 {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map.get(&handle).map_or(0, |s| s.entries.len() as i32)
}

fn record_to_json(rec: &SnapshotRecord) -> Value {
    json!({
        "id": rec.id,
        "normalizedPath": rec.normalized_path,
        "existedBefore": rec.existed_before,
        "snapshotFilePath": rec
            .snapshot_file
            .as_ref()
            .map(|p| p.to_string_lossy().to_string())
            .unwrap_or_default(),
        "byteCount": rec.byte_count as i64,
        "timestampMs": rec.timestamp_ms
    })
}

pub fn collect_turn_baseline_json(handle: i64) -> String {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    let mut recs: Vec<&SnapshotRecord> = t
        .map
        .get(&handle)
        .map(|s| s.turn_baselines.values().collect())
        .unwrap_or_default();
    recs.sort_by(|a, b| {
        a.timestamp_ms
            .cmp(&b.timestamp_ms)
            .then_with(|| a.id.cmp(&b.id))
    });
    let arr: Vec<Value> = recs.into_iter().map(record_to_json).collect();
    Value::Array(arr).to_string()
}

pub fn restore_batch_json(snapshots_json: Option<String>) -> String {
    let items: Vec<Value> = snapshots_json
        .as_deref()
        .and_then(|s| serde_json::from_str::<Value>(s).ok())
        .and_then(|v| v.as_array().cloned())
        .unwrap_or_default();

    let mut seen: HashSet<String> = HashSet::new();
    let mut restored_files: Vec<String> = Vec::new();
    let mut deleted_files: Vec<String> = Vec::new();
    let mut needs_root: Vec<Value> = Vec::new();
    let mut errors: Vec<String> = Vec::new();

    for item in items {
        let Some(obj) = item.as_object() else {
            continue;
        };
        let path = obj
            .get("normalizedPath")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();
        if path.is_empty() || !seen.insert(path.clone()) {
            continue;
        }
        let existed_before = obj
            .get("existedBefore")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        let snap_path = obj
            .get("snapshotFilePath")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();

        if !existed_before {
            let target = Path::new(&path);
            if !target.exists() {
                continue;
            }
            match fs::remove_file(target) {
                Ok(()) => deleted_files.push(path),
                Err(err) if err.kind() == ErrorKind::PermissionDenied => {
                    needs_root.push(json!({
                        "normalizedPath": path,
                        "existedBefore": false,
                        "snapshotFilePath": ""
                    }));
                }
                Err(err) => errors.push(format!("Delete failed for {path}: {err}")),
            }
            continue;
        }

        if snap_path.is_empty() {
            errors.push(format!("Missing baseline snapshot path for {path}"));
            continue;
        }
        let bytes = match fs::read(&snap_path) {
            Ok(b) => b,
            Err(err) => {
                errors.push(format!("Baseline snapshot unreadable for {path}: {err}"));
                continue;
            }
        };
        let target = Path::new(&path);
        if let Some(parent) = target.parent()
            && !parent.as_os_str().is_empty()
            && !parent.exists()
        {
            let _ = fs::create_dir_all(parent);
        }
        match fs::write(target, &bytes) {
            Ok(()) => restored_files.push(path),
            Err(err) if err.kind() == ErrorKind::PermissionDenied => {
                needs_root.push(json!({
                    "normalizedPath": path,
                    "existedBefore": true,
                    "snapshotFilePath": snap_path
                }));
            }
            Err(err) => errors.push(format!("Restore failed for {path}: {err}")),
        }
    }

    json!({
        "ok": errors.is_empty(),
        "restoredCount": restored_files.len(),
        "deletedCount": deleted_files.len(),
        "restoredFiles": restored_files,
        "deletedFiles": deleted_files,
        "needsRoot": needs_root,
        "errors": errors
    })
    .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base64_and_snapshot_capture_pop_work() {
        let encoded = base64_encode(b"hello world");
        assert_eq!(base64_decode(&encoded).unwrap(), b"hello world");

        let dir = std::env::temp_dir().join(format!("snap_test_{}", std::process::id()));
        let _ = fs::create_dir_all(&dir);
        let h = store_new(Some(dir.to_string_lossy().to_string()));
        let id = capture_b64(
            h,
            Some("/tmp/demo.txt".to_string()),
            true,
            Some(base64_encode(b"before")),
        );
        assert!(!id.is_empty());
        assert_eq!(size(h), 1);

        let popped: serde_json::Value =
            serde_json::from_str(&pop_latest_json(h, Some("/tmp/demo.txt".to_string()))).unwrap();
        assert_eq!(popped["found"], true);
        assert_eq!(
            base64_decode(popped["priorB64"].as_str().unwrap()).unwrap(),
            b"before"
        );
        assert_eq!(size(h), 0);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn turn_baseline_survives_eviction_and_batch_restore_handles_mixed_changes() {
        let dir = std::env::temp_dir().join(format!("snap_batch_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let existing_file = dir.join("existing.txt");
        let created_file = dir.join("created.txt");
        fs::write(&existing_file, b"v0-original").unwrap();

        let h = store_new(Some(dir.to_string_lossy().to_string()));
        let existing_path = existing_file.to_string_lossy().to_string();
        let created_path = created_file.to_string_lossy().to_string();

        capture_b64(
            h,
            Some(existing_path.clone()),
            true,
            Some(base64_encode(b"v0-original")),
        );
        // Simulate > MAX_SNAPSHOTS edits so deque evicts earlier entries.
        for i in 1..=(MAX_SNAPSHOTS + 4) {
            let content = format!("v{i}");
            capture_b64(
                h,
                Some(existing_path.clone()),
                true,
                Some(base64_encode(content.as_bytes())),
            );
        }
        capture_b64(h, Some(created_path.clone()), false, None);
        fs::write(&existing_file, b"v99-dirty").unwrap();
        fs::write(&created_file, b"brand-new").unwrap();

        let baseline_raw = collect_turn_baseline_json(h);
        let baseline: Value = serde_json::from_str(&baseline_raw).unwrap();
        let arr = baseline.as_array().unwrap();
        assert_eq!(arr.len(), 2);

        // Append a stale duplicate snapshot for existing_path to verify earliest-wins dedup.
        let mut with_dup = arr.clone();
        with_dup.push(json!({
            "normalizedPath": existing_path,
            "existedBefore": false,
            "snapshotFilePath": ""
        }));

        let res_raw = restore_batch_json(Some(Value::Array(with_dup).to_string()));
        let res: Value = serde_json::from_str(&res_raw).unwrap();
        assert_eq!(res["ok"], true);
        assert_eq!(res["restoredCount"], 1);
        assert_eq!(res["deletedCount"], 1);
        assert_eq!(fs::read(&existing_file).unwrap(), b"v0-original");
        assert!(!created_file.exists());
        let _ = fs::remove_dir_all(&dir);
    }
}

//! Port of `ReconstructionLedger.java`, `EvidenceBundle.java`, and `ReaLedgerEngine.java`:
//! handle-backed obligation/unknown tracking, call graph assembly, and atomic JSON
//! evidence bundle export/import.

use serde_json::{Map, Value, json};
use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::Write;
use std::path::Path;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Mutex, OnceLock};

#[derive(Default, Clone)]
struct LedgerState {
    target: String,
    obligations: HashMap<String, String>,
    resolved_obligations: HashSet<String>,
    unknowns: HashMap<String, Value>,
    call_paths: Vec<Vec<String>>,
}

#[derive(Default, Clone)]
struct BundleState {
    bundle_id: String,
    target: String,
    created_at_ms: i64,
    provenance: String,
    observations: Vec<Value>,
    artifacts: Vec<Value>,
}

static NEXT_LEDGER_HANDLE: AtomicI64 = AtomicI64::new(1);
static NEXT_BUNDLE_HANDLE: AtomicI64 = AtomicI64::new(1);
static LEDGERS: OnceLock<Mutex<HashMap<i64, LedgerState>>> = OnceLock::new();
static BUNDLES: OnceLock<Mutex<HashMap<i64, BundleState>>> = OnceLock::new();

fn ledgers_map() -> &'static Mutex<HashMap<i64, LedgerState>> {
    LEDGERS.get_or_init(|| Mutex::new(HashMap::new()))
}

fn bundles_map() -> &'static Mutex<HashMap<i64, BundleState>> {
    BUNDLES.get_or_init(|| Mutex::new(HashMap::new()))
}

fn compute_coverage(l: &LedgerState) -> f64 {
    let total = l.obligations.len() + l.unknowns.len();
    if total == 0 {
        return 100.0;
    }
    let resolved_unknowns = l
        .unknowns
        .values()
        .filter(|u| u.get("status").and_then(Value::as_str) == Some("RESOLVED"))
        .count();
    let resolved = l.resolved_obligations.len() + resolved_unknowns;
    ((resolved as f64 / total as f64) * 1000.0).round() / 10.0
}

fn ledger_to_value(l: &LedgerState) -> Value {
    let mut obs = Map::new();
    for (k, v) in &l.obligations {
        obs.insert(k.clone(), Value::String(v.clone()));
    }
    let res_obs: Vec<Value> = l
        .resolved_obligations
        .iter()
        .cloned()
        .map(Value::String)
        .collect();
    let unks: Vec<Value> = l.unknowns.values().cloned().collect();
    let paths: Vec<Value> = l
        .call_paths
        .iter()
        .map(|p| Value::Array(p.iter().cloned().map(Value::String).collect()))
        .collect();

    json!({
        "target": l.target,
        "coverage_percentage": compute_coverage(l),
        "obligations": obs,
        "resolved_obligations": res_obs,
        "unknowns": unks,
        "call_paths": paths,
    })
}

fn parse_ledger_from_value(o: &Value) -> LedgerState {
    let mut state = LedgerState {
        target: o
            .get("target")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string(),
        ..Default::default()
    };
    if let Some(Value::Object(obs)) = o.get("obligations") {
        for (k, v) in obs {
            let trimmed = k.trim();
            if !trimmed.is_empty() {
                state.obligations.insert(
                    trimmed.to_string(),
                    v.as_str().unwrap_or("").trim().to_string(),
                );
            }
        }
    }
    if let Some(Value::Array(res_obs)) = o.get("resolved_obligations") {
        for item in res_obs {
            if let Some(id) = item.as_str() {
                let t = id.trim();
                if state.obligations.contains_key(t) {
                    state.resolved_obligations.insert(t.to_string());
                }
            }
        }
    }
    if let Some(Value::Array(unks)) = o.get("unknowns") {
        for u in unks {
            let Some(id) = u.get("id").and_then(Value::as_str) else {
                continue;
            };
            let tid = id.trim();
            if tid.is_empty() {
                continue;
            }
            let desc = u
                .get("description")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim();
            let hyp = u
                .get("hypothesis")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim();
            let status = u
                .get("status")
                .and_then(Value::as_str)
                .unwrap_or("UNRESOLVED");
            let mut obj = json!({
                "id": tid,
                "description": desc,
                "hypothesis": hyp,
                "status": if status == "RESOLVED" { "RESOLVED" } else { "UNRESOLVED" },
                "recorded_at_ms": u.get("recorded_at_ms").and_then(Value::as_i64).unwrap_or(0),
            });
            if status == "RESOLVED"
                && let Some(map) = obj.as_object_mut()
            {
                map.insert(
                    "resolution_evidence".into(),
                    Value::String(
                        u.get("resolution_evidence")
                            .and_then(Value::as_str)
                            .unwrap_or("")
                            .trim()
                            .to_string(),
                    ),
                );
                if let Some(ms) = u.get("resolved_at_ms").and_then(Value::as_i64) {
                    map.insert("resolved_at_ms".into(), Value::from(ms));
                }
            }
            state.unknowns.insert(tid.to_string(), obj);
        }
    }
    if let Some(Value::Array(cp_arr)) = o.get("call_paths") {
        for p in cp_arr {
            if let Some(arr) = p.as_array()
                && !arr.is_empty()
            {
                let vec: Vec<String> = arr
                    .iter()
                    .map(|x| x.as_str().unwrap_or("").to_string())
                    .collect();
                state.call_paths.push(vec);
            }
        }
    }
    state
}

fn bundle_to_value(b: &BundleState) -> Value {
    json!({
        "bundle_id": b.bundle_id,
        "target": b.target,
        "created_at_ms": b.created_at_ms,
        "provenance": b.provenance,
        "observations": b.observations,
        "artifacts": b.artifacts,
    })
}

fn parse_bundle_from_value(o: &Value, now_ms: i64) -> BundleState {
    let raw_id = o
        .get("bundle_id")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim();
    let bundle_id = if raw_id.is_empty() {
        format!("bundle_{now_ms}")
    } else {
        raw_id.to_string()
    };
    let target = o
        .get("target")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim()
        .to_string();
    let created = o.get("created_at_ms").and_then(Value::as_i64).unwrap_or(0);
    let created_at_ms = if created <= 0 { now_ms } else { created };
    let provenance = o
        .get("provenance")
        .and_then(Value::as_str)
        .unwrap_or("AI-ssistant REA Engine")
        .trim()
        .to_string();

    let mut observations = Vec::new();
    if let Some(Value::Array(obs)) = o.get("observations") {
        for item in obs {
            if item.is_object() {
                observations.push(json!({
                    "source_action": item.get("source_action").and_then(Value::as_str).unwrap_or(""),
                    "observation": item.get("observation").and_then(Value::as_str).unwrap_or(""),
                    "limitation": item.get("limitation").and_then(Value::as_str).unwrap_or(""),
                    "timestamp": item.get("timestamp").and_then(Value::as_i64).unwrap_or(now_ms),
                }));
            }
        }
    }

    let mut artifacts = Vec::new();
    if let Some(Value::Array(arts)) = o.get("artifacts") {
        for item in arts {
            if item.is_object() {
                artifacts.push(json!({
                    "path": item.get("path").and_then(Value::as_str).unwrap_or(""),
                    "sha256": item.get("sha256").and_then(Value::as_str).unwrap_or(""),
                    "type": item.get("type").and_then(Value::as_str).unwrap_or("binary"),
                    "timestamp": item.get("timestamp").and_then(Value::as_i64).unwrap_or(now_ms),
                }));
            }
        }
    }

    BundleState {
        bundle_id,
        target,
        created_at_ms,
        provenance,
        observations,
        artifacts,
    }
}

pub fn ledger_new(target: &str) -> i64 {
    let handle = NEXT_LEDGER_HANDLE.fetch_add(1, Ordering::Relaxed);
    let state = LedgerState {
        target: target.to_string(),
        ..Default::default()
    };
    ledgers_map().lock().unwrap().insert(handle, state);
    handle
}

pub fn ledger_from_json(json_str: &str) -> i64 {
    let state = serde_json::from_str::<Value>(json_str)
        .map(|v| parse_ledger_from_value(&v))
        .unwrap_or_default();
    let handle = NEXT_LEDGER_HANDLE.fetch_add(1, Ordering::Relaxed);
    ledgers_map().lock().unwrap().insert(handle, state);
    handle
}

pub fn ledger_target(handle: i64) -> String {
    ledgers_map()
        .lock()
        .unwrap()
        .get(&handle)
        .map(|l| l.target.clone())
        .unwrap_or_default()
}

pub fn ledger_add_obligation(handle: i64, id: &str, desc: &str) {
    let tid = id.trim();
    if tid.is_empty() {
        return;
    }
    if let Some(l) = ledgers_map().lock().unwrap().get_mut(&handle) {
        l.obligations
            .insert(tid.to_string(), desc.trim().to_string());
    }
}

pub fn ledger_resolve_obligation(handle: i64, id: &str) -> bool {
    let tid = id.trim();
    if tid.is_empty() {
        return false;
    }
    if let Some(l) = ledgers_map().lock().unwrap().get_mut(&handle)
        && l.obligations.contains_key(tid)
    {
        return l.resolved_obligations.insert(tid.to_string());
    }
    false
}

pub fn ledger_record_unknown(handle: i64, id: &str, desc: &str, hypothesis: &str, now_ms: i64) {
    let tid = id.trim();
    if tid.is_empty() {
        return;
    }
    if let Some(l) = ledgers_map().lock().unwrap().get_mut(&handle) {
        l.unknowns.insert(
            tid.to_string(),
            json!({
                "id": tid,
                "description": desc.trim(),
                "hypothesis": hypothesis.trim(),
                "status": "UNRESOLVED",
                "recorded_at_ms": now_ms,
            }),
        );
    }
}

pub fn ledger_resolve_unknown(handle: i64, id: &str, evidence: &str, now_ms: i64) -> bool {
    let tid = id.trim();
    if tid.is_empty() {
        return false;
    }
    if let Some(l) = ledgers_map().lock().unwrap().get_mut(&handle)
        && let Some(Value::Object(obj)) = l.unknowns.get_mut(tid)
    {
        obj.insert("status".into(), Value::String("RESOLVED".to_string()));
        obj.insert(
            "resolution_evidence".into(),
            Value::String(evidence.trim().to_string()),
        );
        obj.insert("resolved_at_ms".into(), Value::from(now_ms));
        return true;
    }
    false
}

pub fn ledger_add_call_path(handle: i64, path_json: &str) {
    let Ok(Value::Array(arr)) = serde_json::from_str::<Value>(path_json) else {
        return;
    };
    if arr.is_empty() {
        return;
    }
    let path: Vec<String> = arr
        .iter()
        .map(|v| v.as_str().unwrap_or("").to_string())
        .collect();
    if let Some(l) = ledgers_map().lock().unwrap().get_mut(&handle) {
        l.call_paths.push(path);
    }
}

pub fn ledger_coverage(handle: i64) -> f64 {
    ledgers_map()
        .lock()
        .unwrap()
        .get(&handle)
        .map(compute_coverage)
        .unwrap_or(100.0)
}

pub fn ledger_to_json(handle: i64) -> String {
    ledgers_map()
        .lock()
        .unwrap()
        .get(&handle)
        .map(|l| ledger_to_value(l).to_string())
        .unwrap_or_else(|| "{}".to_string())
}

pub fn ledger_build_defaults(handle: i64, options_json: Option<&str>, now_ms: i64) -> String {
    let mut map = ledgers_map().lock().unwrap();
    let Some(l) = map.get_mut(&handle) else {
        return "{}".to_string();
    };
    if l.obligations.is_empty() {
        for (id, desc) in [
            (
                "obl_manifest",
                "Inspect AndroidManifest components, permissions, and activities",
            ),
            (
                "obl_entrypoint",
                "Locate main entrypoint, Application class, and native JNI bindings",
            ),
            (
                "obl_license_verdict",
                "Identify license, subscription, or VIP check verdict function",
            ),
            (
                "obl_crypto_keys",
                "Discover hardcoded symmetric keys, salts, or keystore usages",
            ),
            (
                "obl_antitamper",
                "Map root detection, integrity signature check, or anti-debug guards",
            ),
        ] {
            l.obligations.insert(id.to_string(), desc.to_string());
        }
    }
    if let Some(opts) = options_json
        && let Ok(Value::Object(obj)) = serde_json::from_str::<Value>(opts)
        && let Some(Value::Array(custom)) = obj.get("obligations")
    {
        for (i, ob) in custom.iter().enumerate() {
            if let Some(ob_obj) = ob.as_object() {
                let fallback_id = format!("obl_{now_ms}_{i}");
                let id = ob_obj
                    .get("id")
                    .and_then(Value::as_str)
                    .unwrap_or(&fallback_id)
                    .trim();
                let desc = ob_obj
                    .get("description")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .trim();
                if !id.is_empty() {
                    l.obligations.insert(id.to_string(), desc.to_string());
                }
            }
        }
    }
    ledger_to_value(l).to_string()
}

pub fn ledger_evaluate_coverage(handle: i64) -> Value {
    let map = ledgers_map().lock().unwrap();
    let Some(l) = map.get(&handle) else {
        return json!({});
    };
    let coverage = compute_coverage(l);
    let resolved_unknowns = l
        .unknowns
        .values()
        .filter(|u| u.get("status").and_then(Value::as_str) == Some("RESOLVED"))
        .count();
    json!({
        "target": l.target,
        "coverage_percentage": coverage,
        "is_complete": coverage >= 100.0,
        "total_obligations": l.obligations.len(),
        "resolved_obligations": l.resolved_obligations.len(),
        "total_unknowns": l.unknowns.len(),
        "resolved_unknowns": resolved_unknowns,
        "call_paths_count": l.call_paths.len(),
    })
}

pub fn ledger_verify_unknown(handle: i64, id: &str) -> Value {
    let map = ledgers_map().lock().unwrap();
    let Some(l) = map.get(&handle) else {
        return json!({});
    };
    let tid = id.trim();
    let mut resolved = false;
    let mut evidence = String::new();
    if let Some(u) = l.unknowns.get(tid) {
        resolved = u.get("status").and_then(Value::as_str) == Some("RESOLVED");
        evidence = u
            .get("resolution_evidence")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
    }
    json!({
        "target": l.target,
        "id": id,
        "verified": resolved && !evidence.is_empty(),
        "evidence": evidence,
    })
}

pub fn ledger_build_call_path(
    handle: i64,
    from_sym: Option<&str>,
    to_sym: Option<&str>,
    intermediates_json: Option<&str>,
) -> Value {
    let mut map = ledgers_map().lock().unwrap();
    let Some(l) = map.get_mut(&handle) else {
        return json!({});
    };
    let mut path = Vec::new();
    path.push(from_sym.unwrap_or("entry").to_string());
    if let Some(raw) = intermediates_json
        && let Ok(Value::Array(arr)) = serde_json::from_str::<Value>(raw)
    {
        for item in arr {
            if let Some(node) = item.as_str()
                && !node.is_empty()
            {
                path.push(node.to_string());
            }
        }
    }
    path.push(to_sym.unwrap_or("terminal").to_string());
    let len = path.len();
    let path_json: Vec<Value> = path.iter().cloned().map(Value::String).collect();
    l.call_paths.push(path);
    json!({
        "target": l.target,
        "from": from_sym,
        "to": to_sym,
        "length": len,
        "path": path_json,
    })
}

pub fn ledger_get_call_graph(handle: i64) -> Value {
    let map = ledgers_map().lock().unwrap();
    let Some(l) = map.get(&handle) else {
        return json!({});
    };
    let mut nodes = HashSet::new();
    let mut edges = Vec::new();
    for path in &l.call_paths {
        for (i, node) in path.iter().enumerate() {
            nodes.insert(node.clone());
            if i + 1 < path.len() {
                edges.push(json!({
                    "source": node,
                    "target": path[i + 1],
                }));
            }
        }
    }
    let total_nodes = nodes.len();
    let total_edges = edges.len();
    let nodes_arr: Vec<Value> = nodes.into_iter().map(Value::String).collect();
    json!({
        "target": l.target,
        "nodes": nodes_arr,
        "edges": edges,
        "total_nodes": total_nodes,
        "total_edges": total_edges,
    })
}

pub fn bundle_new(
    bundle_id: &str,
    target: &str,
    created_at_ms: i64,
    provenance: &str,
    now_ms: i64,
) -> i64 {
    let b_id = bundle_id.trim();
    let id = if b_id.is_empty() {
        format!("bundle_{now_ms}")
    } else {
        b_id.to_string()
    };
    let prov = if provenance.trim().is_empty() {
        "AI-ssistant REA Engine".to_string()
    } else {
        provenance.trim().to_string()
    };
    let created = if created_at_ms <= 0 {
        now_ms
    } else {
        created_at_ms
    };
    let handle = NEXT_BUNDLE_HANDLE.fetch_add(1, Ordering::Relaxed);
    let state = BundleState {
        bundle_id: id,
        target: target.trim().to_string(),
        created_at_ms: created,
        provenance: prov,
        observations: Vec::new(),
        artifacts: Vec::new(),
    };
    bundles_map().lock().unwrap().insert(handle, state);
    handle
}

pub fn bundle_from_json(json_str: &str, now_ms: i64) -> i64 {
    let state = serde_json::from_str::<Value>(json_str)
        .map(|v| parse_bundle_from_value(&v, now_ms))
        .unwrap_or_else(|_| parse_bundle_from_value(&json!({}), now_ms));
    let handle = NEXT_BUNDLE_HANDLE.fetch_add(1, Ordering::Relaxed);
    bundles_map().lock().unwrap().insert(handle, state);
    handle
}

pub fn bundle_meta(handle: i64) -> Value {
    bundles_map()
        .lock()
        .unwrap()
        .get(&handle)
        .map(|b| {
            json!({
                "bundle_id": b.bundle_id,
                "target": b.target,
                "created_at_ms": b.created_at_ms,
                "provenance": b.provenance,
            })
        })
        .unwrap_or_else(|| json!({}))
}

pub fn bundle_add_observation(
    handle: i64,
    source_action: &str,
    observation: &str,
    limitation: &str,
    now_ms: i64,
) {
    if let Some(b) = bundles_map().lock().unwrap().get_mut(&handle) {
        b.observations.push(json!({
            "source_action": source_action,
            "observation": observation,
            "limitation": limitation,
            "timestamp": now_ms,
        }));
    }
}

pub fn bundle_add_artifact(handle: i64, path: &str, hash: &str, artifact_type: &str, now_ms: i64) {
    let kind = if artifact_type.is_empty() {
        "binary"
    } else {
        artifact_type
    };
    if let Some(b) = bundles_map().lock().unwrap().get_mut(&handle) {
        b.artifacts.push(json!({
            "path": path,
            "sha256": hash,
            "type": kind,
            "timestamp": now_ms,
        }));
    }
}

pub fn bundle_to_json(handle: i64) -> String {
    bundles_map()
        .lock()
        .unwrap()
        .get(&handle)
        .map(|b| bundle_to_value(b).to_string())
        .unwrap_or_else(|| "{}".to_string())
}

pub fn bundle_export_file(
    bundle_handle: i64,
    ledger_handle: i64,
    export_path: Option<&str>,
    base_dir: Option<&str>,
    now_ms: i64,
) -> Value {
    let bundle_opt = bundles_map().lock().unwrap().get(&bundle_handle).cloned();
    let Some(bundle) = bundle_opt else {
        return json!({ "error": "Invalid bundle handle" });
    };
    let ledger_val = ledgers_map()
        .lock()
        .unwrap()
        .get(&ledger_handle)
        .map(ledger_to_value)
        .unwrap_or_else(|| json!({}));

    let mut bundle_val = bundle_to_value(&bundle);
    if let Some(obj) = bundle_val.as_object_mut() {
        obj.insert("reconstruction_ledger".into(), ledger_val);
    }

    let tgt = if bundle.target.is_empty() {
        "default_target".to_string()
    } else {
        bundle.target.clone()
    };
    let out_path = match export_path.map(str::trim).filter(|s| !s.is_empty()) {
        Some(p) => p.to_string(),
        None => {
            let dir = base_dir
                .map(Path::new)
                .map(|p| p.to_path_buf())
                .unwrap_or_else(std::env::temp_dir);
            dir.join(format!("rea_bundle_{tgt}_{now_ms}.json"))
                .to_string_lossy()
                .into_owned()
        }
    };

    let out_file = Path::new(&out_path);
    if let Some(parent) = out_file.parent()
        && let Err(e) = fs::create_dir_all(parent)
    {
        return json!({ "error": e.to_string() });
    }
    let tmp_path = format!("{out_path}.tmp");
    let serialized = match serde_json::to_string_pretty(&bundle_val) {
        Ok(s) => s,
        Err(e) => return json!({ "error": format!("Failed to serialize bundle JSON: {e}") }),
    };
    if let Err(e) = File::create(&tmp_path).and_then(|mut f| {
        f.write_all(serialized.as_bytes())?;
        f.flush()
    }) {
        return json!({ "error": e.to_string() });
    }
    if out_file.exists() {
        let _ = fs::remove_file(out_file);
    }
    if fs::rename(&tmp_path, out_file).is_err() {
        return json!({ "error": format!("Failed to rename atomic bundle file to {out_path}") });
    }
    let size_bytes = fs::metadata(out_file).map(|m| m.len()).unwrap_or(0);

    json!({
        "target": tgt,
        "bundle_id": bundle.bundle_id,
        "exported_path": out_path,
        "size_bytes": size_bytes,
    })
}

pub fn bundle_import_file(import_path: &str, now_ms: i64) -> Value {
    let trimmed = import_path.trim();
    if trimmed.is_empty() {
        return json!({ "error": "Import path cannot be empty" });
    }
    let path = Path::new(trimmed);
    let Ok(raw) = fs::read_to_string(path) else {
        return json!({ "error": format!("Evidence bundle file not found or unreadable: {import_path}") });
    };
    let Ok(val) = serde_json::from_str::<Value>(&raw) else {
        return json!({ "error": "Malformed bundle JSON" });
    };

    let bundle_state = parse_bundle_from_value(&val, now_ms);
    let tgt = if bundle_state.target.trim().is_empty() {
        "default_target".to_string()
    } else {
        bundle_state.target.trim().to_string()
    };
    let obs_count = bundle_state.observations.len();
    let art_count = bundle_state.artifacts.len();
    let b_id = bundle_state.bundle_id.clone();

    let bundle_handle = NEXT_BUNDLE_HANDLE.fetch_add(1, Ordering::Relaxed);
    bundles_map()
        .lock()
        .unwrap()
        .insert(bundle_handle, bundle_state);

    let ledger_handle = if let Some(ledger_val) = val.get("reconstruction_ledger") {
        let ledger_state = parse_ledger_from_value(ledger_val);
        let h = NEXT_LEDGER_HANDLE.fetch_add(1, Ordering::Relaxed);
        ledgers_map().lock().unwrap().insert(h, ledger_state);
        h
    } else {
        0
    };

    json!({
        "bundle_handle": bundle_handle,
        "ledger_handle": ledger_handle,
        "target": tgt,
        "bundle_id": b_id,
        "observations_count": obs_count,
        "artifacts_count": art_count,
        "imported": true,
    })
}

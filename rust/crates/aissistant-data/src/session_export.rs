//! Session export serialization, integrity verification, redaction, and digests.

use regex::Regex;
use serde_json::{Map, Value};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::fmt::Write as _;
use std::sync::OnceLock;

pub const FORMAT: &str = "ai-ssistant.session-export";
pub const SCHEMA_VERSION: i64 = 2;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn secret_kv_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"((?i-u:\b(?:api[_-]?key|access[_-]?token|refresh[_-]?token|id[_-]?token|token|password|passwd|secret|client[_-]?secret)\s*[:=]\s*))([^ \t\n\x0B\f\r,;&]+)").unwrap())
}
fn secret_query_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"([?&](?i-u:api[_-]?key|access[_-]?token|refresh[_-]?token|token|password|secret)=)([^&# \t\n\x0B\f\r]+)").unwrap())
}
fn secret_bearer_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i-u)(\bbearer\s+)([A-Za-z0-9._~+/-]{8,})").unwrap())
}
fn secret_auth_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"((?i-u:\bauthorization\s*:\s*(?:bearer|basic)\s+))([^\r\n]+)").unwrap()
    })
}
fn secret_cookie_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"((?i-u:\b(?:set-cookie|cookie)\s*:\s*))([^\r\n]+)").unwrap())
}
fn secret_openai_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?-u)\bsk-[A-Za-z0-9_-]{8,}\b").unwrap())
}
fn secret_stripe_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?-u)\b(?:sk|rk)_(?:live|test)_[A-Za-z0-9]{8,}\b").unwrap())
}
fn secret_jwt_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?-u)\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\b").unwrap()
    })
}

/// Redacts credential-like patterns inside free-form strings across runtime and export persistence.
pub fn redact_sensitive_data(content: Option<String>) -> Result<String, String> {
    let Some(text) = content else {
        return Ok(String::new());
    };
    if text.is_empty() {
        return Ok(String::new());
    }
    let mut r = secret_kv_re()
        .replace_all(&text, "${1}[REDACTED]")
        .into_owned();
    r = secret_query_re()
        .replace_all(&r, "${1}[REDACTED]")
        .into_owned();
    r = secret_bearer_re()
        .replace_all(&r, "${1}[REDACTED]")
        .into_owned();
    r = secret_auth_re()
        .replace_all(&r, "${1}[REDACTED]")
        .into_owned();
    r = secret_cookie_re()
        .replace_all(&r, "${1}[REDACTED]")
        .into_owned();
    r = secret_openai_re()
        .replace_all(&r, regex::NoExpand("[REDACTED]"))
        .into_owned();
    r = secret_stripe_re()
        .replace_all(&r, regex::NoExpand("[REDACTED]"))
        .into_owned();
    r = secret_jwt_re()
        .replace_all(&r, regex::NoExpand("[REDACTED]"))
        .into_owned();
    Ok(r)
}

fn contains_api_key_pattern(low: &str) -> bool {
    let mut start = 0usize;
    while let Some(rel) = low[start..].find("api") {
        let idx = start + rel + 3;
        let rest = &low[idx..];
        if rest.starts_with("key") {
            return true;
        }
        if let Some(ch) = rest.chars().next()
            && rest[ch.len_utf8()..].starts_with("key")
        {
            return true;
        }
        start = start + rel + 1;
    }
    false
}

/// Port of `sanitizeFileNameTitle` (`SessionExport.java`).
pub fn sanitize_file_name_title(title: Option<String>) -> Result<String, String> {
    let safe_title = title.as_deref().map(java_trim).unwrap_or("");
    let mut collapsed = String::with_capacity(safe_title.len().min(48));
    let mut prev_underscore = false;
    for ch in safe_title.chars() {
        let mapped = if ch.is_ascii_alphanumeric() || matches!(ch, '.' | '-') {
            ch
        } else {
            '_'
        };
        if mapped == '_' {
            if !prev_underscore {
                collapsed.push('_');
                prev_underscore = true;
            }
        } else {
            collapsed.push(mapped);
            prev_underscore = false;
        }
    }
    if collapsed.is_empty() {
        return Ok("session".to_string());
    }
    if collapsed.len() > 48 {
        collapsed.truncate(48);
    }
    Ok(collapsed)
}

/// Port of `isSensitiveExportKey` (`SessionExport.java`).
pub fn is_sensitive_export_key(key: Option<String>) -> Result<bool, String> {
    let Some(raw) = key else {
        return Ok(false);
    };
    let low = raw.to_lowercase();
    if low
        .chars()
        .any(|c| matches!(c, '\n' | '\r' | '\u{0085}' | '\u{2028}' | '\u{2029}'))
    {
        return Ok(false);
    }
    Ok(contains_api_key_pattern(&low)
        || low.contains("password")
        || low.contains("secret")
        || low.contains("token")
        || low.contains("credential")
        || low.contains("draft"))
}

/// Port of `sha256Hex` (`SessionExport.java`).
pub fn sha256_hex(value: Option<String>) -> Result<String, String> {
    let input = value.unwrap_or_default();
    Ok(sha256_slice(&input))
}

fn sha256_slice(input: &str) -> String {
    let digest = Sha256::digest(input.as_bytes());
    let mut out = String::with_capacity(64);
    for byte in digest {
        let _ = write!(out, "{byte:02x}");
    }
    out
}

fn canonical_json(val: &Value) -> String {
    fn sort_val(v: &Value) -> Value {
        match v {
            Value::Object(map) => {
                let mut sorted: BTreeMap<String, Value> = BTreeMap::new();
                for (k, inner) in map {
                    sorted.insert(k.clone(), sort_val(inner));
                }
                let mut out = Map::new();
                for (k, inner) in sorted {
                    out.insert(k, inner);
                }
                Value::Object(out)
            }
            Value::Array(arr) => Value::Array(arr.iter().map(sort_val).collect()),
            _ => v.clone(),
        }
    }
    let raw = serde_json::to_string(&sort_val(val)).unwrap_or_default();
    let mut out = String::with_capacity(raw.len());
    for ch in raw.chars() {
        let code = ch as u32;
        if (0x0080..0x00A0).contains(&code) || (0x2000..0x2100).contains(&code) {
            let _ = write!(out, "\\u{code:04x}");
        } else {
            out.push(ch);
        }
    }
    out
}

fn redact_value(val: &Value) -> Value {
    match val {
        Value::Object(map) => {
            let mut out = Map::new();
            for (k, v) in map {
                if is_sensitive_export_key(Some(k.clone())).unwrap_or(false) {
                    out.insert(k.clone(), Value::String("[REDACTED]".to_string()));
                } else {
                    out.insert(k.clone(), redact_value(v));
                }
            }
            Value::Object(out)
        }
        Value::Array(arr) => Value::Array(arr.iter().map(redact_value).collect()),
        Value::String(s) => {
            Value::String(redact_sensitive_data(Some(s.clone())).unwrap_or_default())
        }
        _ => val.clone(),
    }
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

fn ordered_events(session: &Value, runs: &[Value]) -> Value {
    let mut index: Vec<Map<String, Value>> = Vec::new();
    if let Some(Value::Array(bubbles)) = session.get("bubbles") {
        for (i, bubble) in bubbles.iter().enumerate() {
            if let Value::Object(bmap) = bubble {
                let mut m = Map::new();
                m.insert("event_id".into(), Value::String(format!("bubble:{i}")));
                m.insert("source_kind".into(), Value::String("SESSION_BUBBLE".into()));
                m.insert("source_index".into(), Value::from(i as i64));
                m.insert("sequence".into(), Value::from(i as i64));
                m.insert(
                    "role".into(),
                    Value::String(opt_str(bmap, "role", "note").into()),
                );
                m.insert("timestamp_ms".into(), Value::from(opt_i64(bmap, "t", 0)));
                m.insert(
                    "payload_ref".into(),
                    Value::String(format!("session.bubbles[{i}]")),
                );
                index.push(m);
            }
        }
    }
    for (run_idx, run) in runs.iter().enumerate() {
        let Some(run_map) = run.as_object() else {
            continue;
        };
        let Some(Value::Array(run_events)) = run_map.get("events") else {
            continue;
        };
        let task_run_id = run_map
            .get("task_run")
            .and_then(|v| v.as_object())
            .map(|tr| opt_str(tr, "run_id", ""))
            .unwrap_or("");
        for (ev_idx, ev) in run_events.iter().enumerate() {
            let Some(ev_map) = ev.as_object() else {
                continue;
            };
            let mut m = Map::new();
            let ev_id = ev_map
                .get("event_id")
                .and_then(|v| v.as_str())
                .map(ToString::to_string)
                .unwrap_or_else(|| format!("durable:{run_idx}:{ev_idx}"));
            let run_id = ev_map
                .get("run_id")
                .and_then(|v| v.as_str())
                .unwrap_or(task_run_id);
            let payload_ref = ev_map
                .get("payload_ref")
                .and_then(|v| v.as_str())
                .map(ToString::to_string)
                .unwrap_or_else(|| format!("durable_runs[{run_idx}].events[{ev_idx}]"));
            m.insert("event_id".into(), Value::String(ev_id));
            m.insert("source_kind".into(), Value::String("DURABLE_RUN".into()));
            m.insert("run_index".into(), Value::from(run_idx as i64));
            m.insert("source_index".into(), Value::from(ev_idx as i64));
            m.insert("run_id".into(), Value::String(run_id.into()));
            m.insert("epoch".into(), Value::from(opt_i64(ev_map, "epoch", 0)));
            m.insert(
                "sequence".into(),
                Value::from(opt_i64(ev_map, "sequence", ev_idx as i64)),
            );
            m.insert(
                "event_type".into(),
                Value::String(opt_str(ev_map, "event_type", "").into()),
            );
            m.insert(
                "timestamp_ms".into(),
                Value::from(opt_i64(ev_map, "timestamp_ms", 0)),
            );
            m.insert("payload_ref".into(), Value::String(payload_ref));
            index.push(m);
        }
    }
    index.sort_by(|l, r| {
        let lt = opt_i64(l, "timestamp_ms", 0);
        let rt = opt_i64(r, "timestamp_ms", 0);
        lt.cmp(&rt)
            .then_with(|| {
                let lr = if opt_str(l, "source_kind", "") == "SESSION_BUBBLE" {
                    0
                } else {
                    1
                };
                let rr = if opt_str(r, "source_kind", "") == "SESSION_BUBBLE" {
                    0
                } else {
                    1
                };
                lr.cmp(&rr)
            })
            .then_with(|| opt_str(l, "run_id", "").cmp(opt_str(r, "run_id", "")))
            .then_with(|| opt_i64(l, "epoch", 0).cmp(&opt_i64(r, "epoch", 0)))
            .then_with(|| opt_i64(l, "sequence", 0).cmp(&opt_i64(r, "sequence", 0)))
    });
    Value::Array(index.into_iter().map(Value::Object).collect())
}

fn evidence_index(runs: &[Value]) -> Value {
    let mut index = Vec::new();
    for (i, run) in runs.iter().enumerate() {
        let Some(run_map) = run.as_object() else {
            continue;
        };
        let Some(Value::Array(evd)) = run_map.get("evidence") else {
            continue;
        };
        let run_id = run_map
            .get("task_run")
            .and_then(|v| v.as_object())
            .map(|tr| opt_str(tr, "run_id", ""))
            .unwrap_or("");
        for (j, item) in evd.iter().enumerate() {
            let Some(imap) = item.as_object() else {
                continue;
            };
            let mut m = Map::new();
            m.insert("run_id".into(), Value::String(run_id.into()));
            m.insert(
                "evidence_id".into(),
                Value::String(opt_str(imap, "evidence_id", "").into()),
            );
            m.insert(
                "sha256".into(),
                Value::String(opt_str(imap, "sha256", "").into()),
            );
            m.insert(
                "relation".into(),
                Value::String(opt_str(imap, "relation", "").into()),
            );
            m.insert(
                "payload_ref".into(),
                Value::String(format!("durable_runs[{i}].evidence[{j}]")),
            );
            index.push(Value::Object(m));
        }
    }
    Value::Array(index)
}

fn scan_markers(val: &Value, path: &str, out: &mut Vec<Value>) {
    match val {
        Value::Object(map) => {
            for (k, v) in map {
                scan_markers(v, &format!("{path}.{k}"), out);
            }
        }
        Value::Array(arr) => {
            for (i, v) in arr.iter().enumerate() {
                scan_markers(v, &format!("{path}[{i}]"), out);
            }
        }
        Value::String(s) if s.contains("[too large to log]") => {
            out.push(Value::String(path.to_string()));
        }
        _ => {}
    }
}

fn parse_obj(raw: Option<&str>) -> Value {
    match raw.and_then(|s| serde_json::from_str::<Value>(s).ok()) {
        Some(Value::Object(m)) => Value::Object(m),
        _ => Value::Object(Map::new()),
    }
}

fn parse_arr(raw: Option<&str>) -> Vec<Value> {
    match raw.and_then(|s| serde_json::from_str::<Value>(s).ok()) {
        Some(Value::Array(a)) => a,
        _ => Vec::new(),
    }
}

/// Produces a v2 lossless portable session export bundle with canonical payload hashes.
pub fn create(
    session_json: Option<String>,
    runs_json: Option<String>,
    package_name: Option<String>,
    version_name: Option<String>,
    exported_at_ms: i64,
) -> Result<String, String> {
    let session_copy = redact_value(&parse_obj(session_json.as_deref()));
    let runs_vec = match redact_value(&Value::Array(parse_arr(runs_json.as_deref()))) {
        Value::Array(a) => a,
        _ => Vec::new(),
    };
    let runs_copy = Value::Array(runs_vec.clone());
    let ordered = ordered_events(&session_copy, &runs_vec);
    let ev_idx = evidence_index(&runs_vec);
    let mut markers = Vec::new();
    scan_markers(&session_copy, "session", &mut markers);
    scan_markers(&runs_copy, "durable_runs", &mut markers);

    let mut hashes = Map::new();
    hashes.insert("algorithm".into(), Value::String("SHA-256".into()));
    hashes.insert(
        "session".into(),
        Value::String(sha256_slice(&canonical_json(&session_copy))),
    );
    hashes.insert(
        "durable_runs".into(),
        Value::String(sha256_slice(&canonical_json(&runs_copy))),
    );
    hashes.insert(
        "ordered_events".into(),
        Value::String(sha256_slice(&canonical_json(&ordered))),
    );

    let mut app = Map::new();
    app.insert(
        "package".into(),
        Value::String(package_name.as_deref().map(java_trim).unwrap_or("").into()),
    );
    app.insert(
        "version".into(),
        Value::String(version_name.as_deref().map(java_trim).unwrap_or("").into()),
    );
    let app_val = Value::Object(app);

    let mut manifest = Map::new();
    manifest.insert("format".into(), Value::String(FORMAT.into()));
    manifest.insert("schema_version".into(), Value::from(SCHEMA_VERSION));
    manifest.insert("exported_at_ms".into(), Value::from(exported_at_ms));
    manifest.insert("app".into(), app_val.clone());
    manifest.insert("hashes".into(), Value::Object(hashes));
    manifest.insert(
        "limitations".into(),
        Value::Array(vec![
            Value::String("Credential-like values are redacted.".into()),
            Value::String(
                "External files and raw evidence paths are references, not copied artifacts."
                    .into(),
            ),
            Value::String("Truncated journal fields remain marked as truncated.".into()),
        ]),
    );

    let bubble_count = session_copy
        .get("bubbles")
        .and_then(|v| v.as_array())
        .map(|a| a.len() as i64)
        .unwrap_or(0);

    let mut out = Map::new();
    out.insert("format".into(), Value::String(FORMAT.into()));
    out.insert("schema_version".into(), Value::from(SCHEMA_VERSION));
    out.insert("exported_at_ms".into(), Value::from(exported_at_ms));
    out.insert("app".into(), app_val);
    out.insert("manifest".into(), Value::Object(manifest));
    out.insert("session".into(), session_copy);
    out.insert("durable_runs".into(), runs_copy);
    out.insert("ordered_events".into(), ordered);
    out.insert("evidence_index".into(), ev_idx);
    out.insert("truncation_markers".into(), Value::Array(markers));
    out.insert("bubble_count".into(), Value::from(bubble_count));
    out.insert("run_count".into(), Value::from(runs_vec.len() as i64));
    out.insert(
        "scope".into(),
        Value::String("Complete saved transcript and retained durable task records, including user, assistant, progress, command, tool-output, plan, evidence, recovery fields, and ordered event references.".into()),
    );
    out.insert(
        "privacy".into(),
        Value::String("Provider configuration, API keys, app-lock material, and credential-like values are excluded or redacted.".into()),
    );
    serde_json::to_string(&Value::Object(out)).map_err(|e| e.to_string())
}

/// Produces a v1 compatibility session export bundle.
pub fn create_legacy(
    session_json: Option<String>,
    runs_json: Option<String>,
    package_name: Option<String>,
    version_name: Option<String>,
    exported_at_ms: i64,
) -> Result<String, String> {
    let mut app = Map::new();
    app.insert(
        "package".into(),
        Value::String(package_name.as_deref().map(java_trim).unwrap_or("").into()),
    );
    app.insert(
        "version".into(),
        Value::String(version_name.as_deref().map(java_trim).unwrap_or("").into()),
    );
    let mut out = Map::new();
    out.insert("format".into(), Value::String(FORMAT.into()));
    out.insert("schema_version".into(), Value::from(1));
    out.insert("exported_at_ms".into(), Value::from(exported_at_ms));
    out.insert("app".into(), Value::Object(app));
    out.insert(
        "session".into(),
        redact_value(&parse_obj(session_json.as_deref())),
    );
    out.insert(
        "durable_runs".into(),
        redact_value(&Value::Array(parse_arr(runs_json.as_deref()))),
    );
    out.insert(
        "limitations".into(),
        Value::Array(vec![Value::String(
            "Compatibility export: v2 event index and hashes disabled.".into(),
        )]),
    );
    serde_json::to_string(&Value::Object(out)).map_err(|e| e.to_string())
}

fn valid_chronology(session: &Value, runs: &[Value], events: &[Value]) -> bool {
    let empty_bubbles = Vec::new();
    let bubbles = session
        .get("bubbles")
        .and_then(|v| v.as_array())
        .unwrap_or(&empty_bubbles);
    let count = bubbles.len();
    let mut seen_bubbles = vec![false; count];
    let mut expected_durable = 0usize;
    let mut seen_durable: Vec<Vec<bool>> = Vec::with_capacity(runs.len());
    for run in runs {
        let len = run
            .get("events")
            .and_then(|v| v.as_array())
            .map(|a| a.len())
            .unwrap_or(0);
        expected_durable += len;
        seen_durable.push(vec![false; len]);
    }
    if events.len() != count + expected_durable {
        return false;
    }
    for ev in events {
        let Some(emap) = ev.as_object() else {
            return false;
        };
        let source = opt_str(emap, "source_kind", "");
        let index = opt_i64(emap, "source_index", -1);
        if source == "SESSION_BUBBLE" {
            if index < 0 || (index as usize) >= count || seen_bubbles[index as usize] {
                return false;
            }
            let idx = index as usize;
            let Some(bmap) = bubbles[idx].as_object() else {
                return false;
            };
            if opt_i64(emap, "sequence", -1) != index
                || opt_str(emap, "event_id", "") != format!("bubble:{idx}")
                || opt_str(emap, "payload_ref", "") != format!("session.bubbles[{idx}]")
                || opt_str(bmap, "role", "note") != opt_str(emap, "role", "note")
            {
                return false;
            }
            seen_bubbles[idx] = true;
        } else if source == "DURABLE_RUN" {
            let run_idx = opt_i64(emap, "run_index", -1);
            if run_idx < 0
                || (run_idx as usize) >= seen_durable.len()
                || index < 0
                || (index as usize) >= seen_durable[run_idx as usize].len()
                || seen_durable[run_idx as usize][index as usize]
            {
                return false;
            }
            let ridx = run_idx as usize;
            let eidx = index as usize;
            let Some(orig) = runs[ridx]
                .get("events")
                .and_then(|v| v.as_array())
                .and_then(|a| a.get(eidx))
                .and_then(|v| v.as_object())
            else {
                return false;
            };
            if opt_str(emap, "event_id", "") != opt_str(orig, "event_id", "")
                || opt_i64(emap, "epoch", -1) != opt_i64(orig, "epoch", 0)
                || opt_i64(emap, "sequence", -1) != opt_i64(orig, "sequence", index)
                || opt_str(emap, "payload_ref", "") != opt_str(orig, "payload_ref", "")
            {
                return false;
            }
            seen_durable[ridx][eidx] = true;
        } else {
            return false;
        }
    }
    seen_bubbles.into_iter().all(|b| b)
        && seen_durable
            .into_iter()
            .all(|row| row.into_iter().all(|b| b))
}

fn hash_matches(val: &Value, expected: &str) -> bool {
    if expected.is_empty() {
        return false;
    }
    if expected == sha256_slice(&canonical_json(val)) {
        return true;
    }
    expected == sha256_slice(&serde_json::to_string(val).unwrap_or_default())
}

/// Validates a portable export bundle (format, v2 SHA-256 payload hashes, and chronology).
pub fn read(raw: Option<String>) -> Result<String, String> {
    let input = raw.unwrap_or_default();
    let Ok(Value::Object(bundle)) = serde_json::from_str::<Value>(&input) else {
        return Ok(r#"{"ok":false,"kind":"json","error":"Invalid export JSON"}"#.into());
    };
    if opt_str(&bundle, "format", "") != FORMAT {
        return Ok(r#"{"ok":false,"kind":"iae","error":"Unsupported export format"}"#.into());
    }
    let version = opt_i64(&bundle, "schema_version", 1);
    let session = match bundle.get("session") {
        Some(Value::Object(m)) => Value::Object(m.clone()),
        _ => Value::Object(Map::new()),
    };
    let runs_vec = match bundle.get("durable_runs") {
        Some(Value::Array(a)) => a.clone(),
        _ => Vec::new(),
    };
    if version >= 2 {
        let hashes = bundle
            .get("manifest")
            .and_then(|v| v.as_object())
            .and_then(|m| m.get("hashes"))
            .and_then(|v| v.as_object());
        let events_vec = match bundle.get("ordered_events") {
            Some(Value::Array(a)) => a.clone(),
            _ => Vec::new(),
        };
        let runs_val = Value::Array(runs_vec.clone());
        let ok = if let Some(h) = hashes {
            hash_matches(&session, opt_str(h, "session", ""))
                && hash_matches(&runs_val, opt_str(h, "durable_runs", ""))
                && hash_matches(
                    &Value::Array(events_vec.clone()),
                    opt_str(h, "ordered_events", ""),
                )
                && valid_chronology(&session, &runs_vec, &events_vec)
        } else {
            false
        };
        if !ok {
            return Ok(
                r#"{"ok":false,"kind":"iae","error":"Export integrity check failed"}"#.into(),
            );
        }
    }
    let mut res = Map::new();
    res.insert("ok".into(), Value::Bool(true));
    res.insert("schema_version".into(), Value::from(version));
    res.insert("session".into(), session);
    res.insert("durable_runs".into(), Value::Array(runs_vec));
    serde_json::to_string(&Value::Object(res)).map_err(|e| e.to_string())
}

/// Renders a human-readable Markdown summary derived from a validated export bundle.
pub fn markdown(bundle_json: Option<String>) -> Result<String, String> {
    let raw = bundle_json.unwrap_or_default();
    if java_trim(&raw).is_empty() {
        return Ok("# AI-ssistant session export\n\nInvalid bundle.".into());
    }
    let Ok(Value::Object(bundle)) = serde_json::from_str::<Value>(&raw) else {
        return Ok("# AI-ssistant session export\n\nInvalid bundle.".into());
    };
    let title = bundle
        .get("session")
        .and_then(|v| v.as_object())
        .map(|s| opt_str(s, "title", ""))
        .unwrap_or("");
    let events = bundle.get("ordered_events").and_then(|v| v.as_array());
    let mut out = String::from("# AI-ssistant session export\n\n");
    let _ = writeln!(out, "- Schema: {}", opt_i64(&bundle, "schema_version", 1));
    let _ = writeln!(out, "- Session: {title}");
    let _ = writeln!(
        out,
        "- Events: {}\n\n## Timeline",
        events.map(|a| a.len()).unwrap_or(0)
    );
    if let Some(arr) = events {
        for ev in arr {
            if let Some(emap) = ev.as_object() {
                let _ = writeln!(
                    out,
                    "- `{}` {}",
                    opt_str(emap, "event_id", ""),
                    opt_str(emap, "role", "note")
                );
            }
        }
    }
    Ok(out)
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "sanitizeFileNameTitle" => {
            crate::codec::to_json(sanitize_file_name_title(crate::codec::arg(args, 0)?))
        }
        "isSensitiveExportKey" => {
            crate::codec::to_json(is_sensitive_export_key(crate::codec::arg(args, 0)?))
        }
        "sha256Hex" => crate::codec::to_json(sha256_hex(crate::codec::arg(args, 0)?)),
        "create" => crate::codec::to_json(create(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
            crate::codec::arg(args, 4)?,
        )),
        "createLegacy" => crate::codec::to_json(create_legacy(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
            crate::codec::arg(args, 4)?,
        )),
        "read" => crate::codec::to_json(read(crate::codec::arg(args, 0)?)),
        "markdown" => crate::codec::to_json(markdown(crate::codec::arg(args, 0)?)),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn export_helpers_match_java() {
        assert_eq!(
            sanitize_file_name_title(Some("  ".into())).unwrap(),
            "session"
        );
        assert_eq!(
            sanitize_file_name_title(Some("a!__b".into())).unwrap(),
            "a_b"
        );
        assert!(is_sensitive_export_key(Some("apiKey".into())).unwrap());
        assert!(is_sensitive_export_key(Some("api_key".into())).unwrap());
        assert!(is_sensitive_export_key(Some("user_draft".into())).unwrap());
        assert!(!is_sensitive_export_key(Some("api_key\nline2".into())).unwrap());
        assert!(!is_sensitive_export_key(Some("title".into())).unwrap());
        assert_eq!(
            sha256_hex(Some("".into())).unwrap(),
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        );
    }

    #[test]
    fn redacts_secrets_and_roundtrips_canonical_hashes_even_after_key_reorder() {
        let session = json!({
            "id": "s1",
            "title": "Test",
            "bubbles": [
                {"role": "user", "text": "hello\u{200d}world", "t": 10},
                {"role": "assistant", "text": "api_key=sk-1234567890abcdef [too large to log]", "t": 20}
            ],
            "_meta": {"draft": "secret draft"}
        });
        let runs = json!([
            {
                "task_run": {"run_id": "run-1"},
                "events": [{"event_id": "run-1:e1:s1", "run_id": "run-1", "epoch": 1, "sequence": 1, "timestamp_ms": 15, "payload_ref": "inline:1"}],
                "evidence": [{"evidence_id": "ev-1", "sha256": "abc", "relation": "OBSERVED"}]
            }
        ]);
        let bundle_raw = create(
            Some(session.to_string()),
            Some(runs.to_string()),
            Some("com.aissistant.app".into()),
            Some("1.161.2".into()),
            1000,
        )
        .unwrap();
        assert!(!bundle_raw.contains("1234567890abcdef"));
        assert!(!bundle_raw.contains("secret draft"));

        // Reorder session keys to simulate Java org.json HashMap serialization.
        let mut parsed: Value = serde_json::from_str(&bundle_raw).unwrap();
        if let Some(sess_map) = parsed.get_mut("session").and_then(|v| v.as_object_mut()) {
            let mut reordered = Map::new();
            for (k, v) in sess_map.iter().rev() {
                reordered.insert(k.clone(), v.clone());
            }
            *sess_map = reordered;
        }
        let reordered_raw = serde_json::to_string(&parsed).unwrap();
        let validated: Value = serde_json::from_str(&read(Some(reordered_raw)).unwrap()).unwrap();
        assert_eq!(validated["ok"], true);
        assert_eq!(validated["schema_version"], 2);

        // Tamper session title -> must reject.
        parsed["session"]["title"] = Value::String("tampered".into());
        let tampered: Value =
            serde_json::from_str(&read(Some(serde_json::to_string(&parsed).unwrap())).unwrap())
                .unwrap();
        assert_eq!(tampered["ok"], false);
        assert_eq!(tampered["kind"], "iae");

        let legacy_raw = create_legacy(
            Some(session.to_string()),
            Some(runs.to_string()),
            Some("pkg".into()),
            Some("1.0".into()),
            500,
        )
        .unwrap();
        let legacy_ok: Value = serde_json::from_str(&read(Some(legacy_raw)).unwrap()).unwrap();
        assert_eq!(legacy_ok["ok"], true);
        assert_eq!(legacy_ok["schema_version"], 1);

        let md = markdown(Some(bundle_raw)).unwrap();
        assert!(md.contains("## Timeline"));
        assert!(md.contains("bubble:0"));
    }
}

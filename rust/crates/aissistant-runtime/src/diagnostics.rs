//! Domain module `diagnostics`.

use serde_json::Value;

use regex::Regex;
use serde::Serialize;
use std::sync::{Mutex, OnceLock};

const MAX_METRICS: usize = 48;

#[derive(Clone, Default)]
struct Metric {
    count: i64,
    total_ms: i64,
    max_ms: i64,
    last_value: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct MetricEntryJson {
    name: String,
    count: i64,
    total_ms: i64,
    max_ms: i64,
    last_value: i64,
}

fn store() -> &'static Mutex<Vec<(String, Metric)>> {
    static LOCK: OnceLock<Mutex<Vec<(String, Metric)>>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(Vec::new()))
}

fn name_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[a-z][a-z0-9_.-]{0,63}$").expect("valid metric name regex"))
}

pub fn safe_name(value: Option<&str>) -> String {
    let key = value.unwrap_or("").trim().to_ascii_lowercase();
    if name_regex().is_match(&key) {
        key
    } else {
        String::new()
    }
}

fn with_metric(name: Option<String>, f: impl FnOnce(&mut Metric)) -> Result<bool, String> {
    let key = safe_name(name.as_deref());
    if key.is_empty() {
        return Ok(false);
    }
    let mut guard = store().lock().unwrap_or_else(|e| e.into_inner());
    if let Some((_, m)) = guard.iter_mut().find(|(k, _)| k == &key) {
        f(m);
        return Ok(true);
    }
    if guard.len() >= MAX_METRICS {
        return Ok(false);
    }
    let mut m = Metric::default();
    f(&mut m);
    guard.push((key, m));
    Ok(true)
}

pub fn diag_count(name: Option<String>) -> Result<bool, String> {
    with_metric(name, |m| {
        m.count += 1;
    })
}

pub fn diag_duration(name: Option<String>, elapsed_ms: i64) -> Result<bool, String> {
    let bounded = elapsed_ms.max(0);
    with_metric(name, |m| {
        m.count += 1;
        m.total_ms += bounded;
        m.max_ms = m.max_ms.max(bounded);
    })
}

pub fn diag_gauge(name: Option<String>, value: i64) -> Result<bool, String> {
    let bounded = value.max(0);
    with_metric(name, |m| {
        m.last_value = bounded;
    })
}

pub fn diag_snapshot_json() -> Result<String, String> {
    let guard = store().lock().unwrap_or_else(|e| e.into_inner());
    let list: Vec<MetricEntryJson> = guard
        .iter()
        .map(|(k, m)| MetricEntryJson {
            name: k.clone(),
            count: m.count,
            total_ms: m.total_ms,
            max_ms: m.max_ms,
            last_value: m.last_value,
        })
        .collect();
    serde_json::to_string(&list).map_err(|e| e.to_string())
}

pub fn diag_metric_json(name: Option<String>) -> Result<String, String> {
    let key = safe_name(name.as_deref());
    if key.is_empty() {
        return Ok(String::new());
    }
    let guard = store().lock().unwrap_or_else(|e| e.into_inner());
    let Some((_, m)) = guard.iter().find(|(k, _)| k == &key) else {
        return Ok(String::new());
    };
    serde_json::to_string(&MetricEntryJson {
        name: key,
        count: m.count,
        total_ms: m.total_ms,
        max_ms: m.max_ms,
        last_value: m.last_value,
    })
    .map_err(|e| e.to_string())
}

pub fn diag_reset_for_tests() -> Result<bool, String> {
    let mut guard = store().lock().unwrap_or_else(|e| e.into_inner());
    guard.clear();
    Ok(true)
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "diagCount" => crate::codec::to_json(diag_count(crate::codec::arg(args, 0)?)),
        "diagDuration" => crate::codec::to_json(diag_duration(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "diagGauge" => crate::codec::to_json(diag_gauge(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )),
        "diagSnapshotJson" => crate::codec::to_json(diag_snapshot_json()),
        "diagMetricJson" => crate::codec::to_json(diag_metric_json(crate::codec::arg(args, 0)?)),
        "diagResetForTests" => crate::codec::to_json(diag_reset_for_tests()),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tracks_counters_and_snapshots() {
        diag_reset_for_tests().unwrap();
        assert!(diag_count(Some("stream.gap".to_string())).unwrap());
        assert!(
            !diag_metric_json(Some("stream.gap".to_string()))
                .unwrap()
                .is_empty()
        );
    }
}

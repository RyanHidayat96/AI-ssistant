//! Stateful durable run coordinator (`AgentRunCoordinator`), owning run lifecycle,
//! monotonic event ledger, stream cursor reconciliation, recovery state, and repo persistence.

use crate::boundary::redact_sensitive_data;
use crate::diagnostics::diag_count;
use crate::orchestrator::cursor;
use aissistant_data::domain::plan::plan_transition_step;
use aissistant_data::run_repo;
use serde_json::{Map, Value, json};
use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};

const MAX_HANDLES: usize = 256;

#[derive(Default)]
struct Store {
    next_handle: i64,
    items: HashMap<i64, CoordinatorState>,
}

struct CoordinatorState {
    active: bool,
    ledger_enabled: bool,
    queue_enabled: bool,
    event_sequence: i64,
    event_epoch: i64,
    terminal_revision: i64,
    current_turn_id: String,
    stream_epoch: i64,
    stream_ack: i64,
    lifecycle_state: String,
    checkpoint: String,
    repo_base_dir: Option<String>,
    repo_max_retained: i64,
    current_record: Option<Value>,
    direct_intents: Vec<(String, Value)>,
}

impl CoordinatorState {
    fn new() -> Self {
        Self {
            active: false,
            ledger_enabled: true,
            queue_enabled: true,
            event_sequence: 1,
            event_epoch: 1,
            terminal_revision: 0,
            current_turn_id: "turn_0".into(),
            stream_epoch: 1,
            stream_ack: 0,
            lifecycle_state: "RUNNING".into(),
            checkpoint: String::new(),
            repo_base_dir: None,
            repo_max_retained: 60,
            current_record: None,
            direct_intents: Vec::new(),
        }
    }
}

fn store() -> &'static Mutex<Store> {
    static LOCK: OnceLock<Mutex<Store>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(Store::default()))
}

fn with_coord<R>(h: i64, f: impl FnOnce(&mut CoordinatorState) -> R) -> Option<R> {
    let mut guard = store().lock().ok()?;
    guard.items.get_mut(&h).map(f)
}

fn opt_str<'a>(val: &'a Value, key: &str, default: &'a str) -> &'a str {
    val.get(key).and_then(Value::as_str).unwrap_or(default)
}

fn opt_i64(val: &Value, key: &str, default: i64) -> i64 {
    val.get(key).and_then(Value::as_i64).unwrap_or(default)
}

fn is_terminal_event_type(ev_type: &str) -> bool {
    matches!(
        ev_type,
        "RUN_STOPPED" | "RUN_COMPLETED" | "RUN_PAUSED" | "RUN_BLOCKED" | "RUN_FAILED"
    )
}

fn terminal_event_for(outcome: &str) -> &'static str {
    match outcome {
        "STOPPED" => "RUN_STOPPED",
        "PAUSED" => "RUN_PAUSED",
        "BLOCKED" => "RUN_BLOCKED",
        "COMPLETED" => "RUN_COMPLETED",
        _ => "RUN_FAILED",
    }
}

fn lifecycle_for_outcome(outcome: &str) -> &'static str {
    match outcome {
        "COMPLETED" => "COMPLETED",
        "STOPPED" => "STOPPED",
        "PAUSED" | "BLOCKED" => "PAUSED",
        _ => "FAILED",
    }
}

fn empty_lease() -> Value {
    json!({
        "package_name": "",
        "window_id": -1,
        "action": "",
        "state": "NONE",
        "acquired_at_ms": 0,
        "expires_at_ms": 0
    })
}

fn empty_recovery() -> Value {
    json!({
        "provider_wait_until_ms": 0,
        "background_job_pid": 0,
        "background_job_path": "",
        "partial_tool_effect": false,
        "is_cancelled": false,
        "resume_preconditions": "",
        "last_error": "",
        "controller_state": "",
        "run_state": "RUNNING",
        "provider_state": "READY",
        "stream_epoch": 0,
        "last_acknowledged_sequence": 0,
        "checkpoint": "",
        "target_operation_lease": empty_lease()
    })
}

fn canonical_event_id(run_id: &str, epoch: i64, sequence: i64) -> String {
    let clean = run_id.trim();
    let safe = if clean.is_empty() { "run" } else { clean };
    format!("{safe}:e{}:s{}", epoch.max(0), sequence.max(0))
}

fn persist_current(st: &CoordinatorState) {
    let Some(base_dir) = st.repo_base_dir.as_ref().filter(|s| !s.is_empty()) else {
        return;
    };
    let Some(rec) = st.current_record.as_ref() else {
        return;
    };
    let run_id = rec
        .get("task_run")
        .and_then(|tr| tr.get("run_id"))
        .and_then(Value::as_str)
        .unwrap_or("");
    if !run_id.is_empty()
        && let Ok(serialized) = serde_json::to_string(rec)
    {
        let _ = run_repo::save(
            base_dir.clone(),
            st.repo_max_retained.max(1),
            run_id.to_string(),
            serialized,
        );
    }
}

fn apply_recovery_overlay(st: &CoordinatorState, base: Value, step_json: &str) -> Value {
    let mut obj = match base {
        Value::Object(m) => m,
        _ => match empty_recovery() {
            Value::Object(m) => m,
            _ => Map::new(),
        },
    };
    let prev_provider = obj
        .get("provider_state")
        .and_then(Value::as_str)
        .unwrap_or("READY")
        .to_string();
    let provider_state = if st.lifecycle_state == "WAITING_PROVIDER" || prev_provider == "WAITING" {
        "WAITING"
    } else {
        "READY"
    };
    obj.insert("controller_state".into(), Value::String(step_json.into()));
    obj.insert(
        "run_state".into(),
        Value::String(st.lifecycle_state.clone()),
    );
    obj.insert(
        "provider_state".into(),
        Value::String(provider_state.into()),
    );
    obj.insert("stream_epoch".into(), Value::from(st.stream_epoch));
    obj.insert(
        "last_acknowledged_sequence".into(),
        Value::from(st.stream_ack),
    );
    obj.insert("checkpoint".into(), Value::String(st.checkpoint.clone()));
    if !obj.contains_key("target_operation_lease") {
        obj.insert("target_operation_lease".into(), empty_lease());
    }
    Value::Object(obj)
}

fn sync_recovery(st: &mut CoordinatorState, base_override: Option<Value>, step_json: &str) {
    let current_base = base_override.unwrap_or_else(|| {
        st.current_record
            .as_ref()
            .and_then(|r| r.get("recovery_state"))
            .cloned()
            .unwrap_or_else(empty_recovery)
    });
    let next_rec = apply_recovery_overlay(st, current_base, step_json);
    if let Some(rec) = st.current_record.as_mut().and_then(Value::as_object_mut) {
        rec.insert("recovery_state".into(), next_rec);
    }
}

fn add_event_sorted(rec: &mut Value, event: Value) -> bool {
    let Some(events) = rec.get("events").and_then(Value::as_array) else {
        return false;
    };
    let ev_id = opt_str(&event, "event_id", "").to_string();
    if ev_id.is_empty() {
        return false;
    }
    for existing in events {
        if opt_str(existing, "event_id", "") == ev_id
            || is_terminal_event_type(opt_str(existing, "event_type", ""))
        {
            return false;
        }
    }
    let Some(arr) = rec.get_mut("events").and_then(Value::as_array_mut) else {
        return false;
    };
    arr.push(event);
    arr.sort_by(|l, r| {
        opt_i64(l, "epoch", 0)
            .cmp(&opt_i64(r, "epoch", 0))
            .then_with(|| opt_i64(l, "sequence", 0).cmp(&opt_i64(r, "sequence", 0)))
            .then_with(|| opt_i64(l, "timestamp_ms", 0).cmp(&opt_i64(r, "timestamp_ms", 0)))
            .then_with(|| opt_str(l, "event_id", "").cmp(opt_str(r, "event_id", "")))
    });
    true
}

fn previous_event_id(st: &CoordinatorState) -> String {
    st.current_record
        .as_ref()
        .and_then(|r| r.get("events"))
        .and_then(Value::as_array)
        .and_then(|arr| arr.last())
        .and_then(|ev| ev.get("event_id"))
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string()
}

#[allow(clippy::too_many_arguments)]
fn record_event_internal(
    st: &mut CoordinatorState,
    ev_type: &str,
    source: &str,
    payload: &str,
    evidence_handle: &str,
    effect_class: &str,
    correlation_id: &str,
    idempotency_key: &str,
    now_ms: i64,
    step_json: &str,
) {
    if !st.ledger_enabled || st.current_record.is_none() {
        return;
    }
    let safe_source = redact_sensitive_data(Some(source.into())).unwrap_or_default();
    let safe_payload = redact_sensitive_data(Some(payload.into())).unwrap_or_default();
    let safe_handle = redact_sensitive_data(Some(evidence_handle.into())).unwrap_or_default();
    let redacted =
        source != safe_source || payload != safe_payload || evidence_handle != safe_handle;
    let seq = st.event_sequence;
    st.event_sequence += 1;
    let run_id = st
        .current_record
        .as_ref()
        .and_then(|r| r.get("task_run"))
        .and_then(|tr| tr.get("run_id"))
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let ev_id = canonical_event_id(&run_id, st.event_epoch, seq);
    let is_term = is_terminal_event_type(ev_type);
    let next_term_rev = if is_term {
        st.terminal_revision + 1
    } else {
        st.terminal_revision
    };
    let payload_ref = if safe_handle.is_empty() {
        format!("inline:{ev_id}")
    } else {
        format!("evidence:{safe_handle}")
    };
    let ts = if now_ms > 0 { now_ms } else { 1 };
    let corr = if correlation_id.is_empty() {
        st.current_turn_id.as_str()
    } else {
        correlation_id
    };
    let prev_ev = previous_event_id(st);
    let ev = json!({
        "event_id": ev_id,
        "run_id": run_id,
        "turn_id": st.current_turn_id,
        "epoch": st.event_epoch,
        "sequence": seq,
        "timestamp_ms": ts,
        "event_type": ev_type,
        "payload_version": 3,
        "visibility": "VISIBLE",
        "effect_class": if effect_class.trim().is_empty() { "NONE" } else { effect_class },
        "correlation_id": corr,
        "causation_id": prev_ev,
        "idempotency_key": idempotency_key,
        "profile_scope": "device:default",
        "payload_ref": payload_ref,
        "terminal_revision": next_term_rev,
        "source": if safe_source.is_empty() { "runtime" } else { safe_source.as_str() },
        "payload_summary": safe_payload,
        "evidence_handle": safe_handle,
        "redaction_status": if redacted { "REDACTED" } else { "CLEAN" }
    });
    let added = st
        .current_record
        .as_mut()
        .is_some_and(|rec| add_event_sorted(rec, ev));
    if added {
        st.terminal_revision = next_term_rev;
        let committed_raw =
            cursor::commit_local(st.stream_epoch, st.stream_ack, st.event_epoch, seq);
        if let Ok(cval) = serde_json::from_str::<Value>(&committed_raw) {
            st.stream_epoch = opt_i64(&cval, "epoch", st.stream_epoch);
            st.stream_ack = opt_i64(&cval, "acknowledgedSequence", st.stream_ack);
        }
        st.checkpoint = if is_term {
            "terminal".into()
        } else {
            "after_event".into()
        };
        sync_recovery(st, None, step_json);
        persist_current(st);
    }
}

pub fn coord_new() -> i64 {
    let mut guard = store().lock().unwrap_or_else(|e| e.into_inner());
    guard.next_handle += 1;
    let h = guard.next_handle;
    if guard.items.len() >= MAX_HANDLES
        && let Some(oldest) = guard.items.keys().min().copied()
    {
        guard.items.remove(&oldest);
    }
    guard.items.insert(h, CoordinatorState::new());
    h
}

pub fn coord_attach_repo(h: i64, base_dir: Option<String>, max_retained: i64) {
    let _ = with_coord(h, |st| {
        st.repo_base_dir = base_dir.filter(|s| !s.is_empty());
        st.repo_max_retained = max_retained.max(1);
    });
}

pub fn coord_set_ledger_enabled(h: i64, enabled: bool) {
    let _ = with_coord(h, |st| st.ledger_enabled = enabled);
}

pub fn coord_set_queue_enabled(h: i64, enabled: bool) {
    let _ = with_coord(h, |st| {
        st.queue_enabled = enabled;
        if enabled {
            st.direct_intents.clear();
        }
    });
}

pub fn coord_queue_enabled(h: i64) -> bool {
    with_coord(h, |st| st.queue_enabled).unwrap_or(true)
}

pub fn coord_current_record(h: i64) -> String {
    with_coord(h, |st| {
        st.current_record
            .as_ref()
            .and_then(|v| serde_json::to_string(v).ok())
            .unwrap_or_default()
    })
    .unwrap_or_default()
}

pub fn coord_begin(
    h: i64,
    run_id: String,
    session_id: String,
    prompt: String,
    mode: String,
    now_ms: i64,
    step_json: String,
) -> bool {
    with_coord(h, |st| {
        let ts = if now_ms > 0 { now_ms } else { 1 };
        let prev_running = st
            .current_record
            .as_ref()
            .and_then(|r| r.get("task_run"))
            .and_then(|tr| tr.get("outcome"))
            .and_then(Value::as_str)
            == Some("RUNNING");
        if prev_running {
            if let Some(rec) = st.current_record.as_mut()
                && let Some(tr) = rec.get_mut("task_run").and_then(Value::as_object_mut)
            {
                tr.insert("outcome".into(), Value::String("STOPPED".into()));
                tr.insert("ended_at_ms".into(), Value::from(ts));
            }
            record_event_internal(
                st,
                "RUN_STOPPED",
                "runtime",
                "Superseded by a new task run",
                "",
                "NONE",
                "",
                "",
                ts,
                &step_json,
            );
        }
        st.active = true;
        st.event_sequence = 1;
        st.event_epoch = 1;
        st.terminal_revision = 0;
        st.current_turn_id = "turn_0".into();
        st.stream_epoch = 1;
        st.stream_ack = 0;
        st.lifecycle_state = "RUNNING".into();
        st.checkpoint = "run_started".into();

        let safe_prompt = redact_sensitive_data(Some(prompt)).unwrap_or_default();
        let norm_mode = if mode.trim().is_empty() {
            "INFORMATION"
        } else {
            mode.as_str()
        };
        st.current_record = Some(json!({
            "schema_version": 3,
            "task_run": {
                "run_id": run_id,
                "session_id": session_id,
                "parent_message": safe_prompt,
                "task_mode": norm_mode,
                "started_at_ms": ts,
                "ended_at_ms": 0,
                "outcome": "RUNNING"
            },
            "plan": {
                "version": 1,
                "updated_at_ms": ts,
                "steps": []
            },
            "recovery_state": empty_recovery(),
            "events": [],
            "tool_invocations": [],
            "evidence": []
        }));
        record_event_internal(
            st,
            "RUN_STARTED",
            "user",
            &safe_prompt,
            "",
            "NONE",
            "",
            "",
            ts,
            &step_json,
        );
        true
    })
    .unwrap_or(false)
}

pub fn coord_restore(h: i64, record_json: String) -> String {
    let Ok(rec) = serde_json::from_str::<Value>(&record_json) else {
        return String::new();
    };
    if !rec.is_object() {
        return String::new();
    }
    with_coord(h, |st| {
        let outcome = rec
            .get("task_run")
            .and_then(|tr| tr.get("outcome"))
            .and_then(Value::as_str)
            .unwrap_or("FAILED");
        st.active = outcome == "RUNNING";

        let mut highest_epoch = 0i64;
        let mut max_term_rev = 0i64;
        let mut turn_id = "turn_0".to_string();
        if let Some(events) = rec.get("events").and_then(Value::as_array) {
            for ev in events {
                highest_epoch = highest_epoch.max(opt_i64(ev, "epoch", 0));
                max_term_rev = max_term_rev.max(opt_i64(ev, "terminal_revision", 0));
                let tid = opt_str(ev, "turn_id", "");
                if !tid.is_empty() {
                    turn_id = tid.to_string();
                }
            }
        }
        let ev_epoch = highest_epoch.max(1);
        let highest_seq = |ep: i64| -> i64 {
            rec.get("events")
                .and_then(Value::as_array)
                .map(|arr| {
                    arr.iter()
                        .filter(|ev| opt_i64(ev, "epoch", 0) == ep)
                        .map(|ev| opt_i64(ev, "sequence", 0))
                        .max()
                        .unwrap_or(0)
                })
                .unwrap_or(0)
        };
        st.event_epoch = ev_epoch;
        st.event_sequence = highest_seq(ev_epoch) + 1;
        st.terminal_revision = max_term_rev;
        st.current_turn_id = turn_id;

        let rs = rec
            .get("recovery_state")
            .cloned()
            .unwrap_or_else(empty_recovery);
        let rs_epoch = opt_i64(&rs, "stream_epoch", 0);
        let restored_epoch = ev_epoch.max(rs_epoch);
        let restored_ack = if rs_epoch == restored_epoch {
            highest_seq(restored_epoch).max(opt_i64(&rs, "last_acknowledged_sequence", 0))
        } else {
            highest_seq(restored_epoch)
        };
        st.stream_epoch = restored_epoch;
        st.stream_ack = restored_ack;
        st.lifecycle_state = opt_str(&rs, "run_state", "RUNNING").into();
        st.checkpoint = opt_str(&rs, "checkpoint", "").into();
        let ctrl_state = opt_str(&rs, "controller_state", "").to_string();
        st.current_record = Some(rec);
        ctrl_state
    })
    .unwrap_or_default()
}

pub fn coord_begin_turn(h: i64, turn: i32, step_json: String) {
    let _ = with_coord(h, |st| {
        st.current_turn_id = format!("turn_{}", turn.max(0));
        if st.current_record.is_some() {
            sync_recovery(st, None, &step_json);
            persist_current(st);
        }
    });
}

pub fn coord_persist_step_state(h: i64, step_json: String) {
    let _ = with_coord(h, |st| {
        if st.current_record.is_some() {
            sync_recovery(st, None, &step_json);
            persist_current(st);
        }
    });
}

pub fn coord_mark_effect_pending(h: i64, step_json: String) {
    let _ = with_coord(h, |st| {
        if st.current_record.is_some() {
            st.checkpoint = "before_effect".into();
            let mut base = st
                .current_record
                .as_ref()
                .and_then(|r| r.get("recovery_state"))
                .cloned()
                .unwrap_or_else(empty_recovery);
            if let Some(m) = base.as_object_mut() {
                m.insert("partial_tool_effect".into(), Value::Bool(true));
            }
            sync_recovery(st, Some(base), &step_json);
            persist_current(st);
        }
    });
}

pub fn coord_complete_effect_attempt(h: i64, step_json: String) {
    let _ = with_coord(h, |st| {
        if st.current_record.is_some() {
            st.checkpoint = "after_effect".into();
            let mut base = st
                .current_record
                .as_ref()
                .and_then(|r| r.get("recovery_state"))
                .cloned()
                .unwrap_or_else(empty_recovery);
            if let Some(m) = base.as_object_mut() {
                m.insert("partial_tool_effect".into(), Value::Bool(false));
            }
            sync_recovery(st, Some(base), &step_json);
            persist_current(st);
        }
    });
}

pub fn coord_update_plan(h: i64, plan_json: String, now_ms: i64, step_json: String) {
    let Ok(plan_val) = serde_json::from_str::<Value>(&plan_json) else {
        return;
    };
    if !plan_val.is_object() {
        return;
    }
    let version = opt_i64(&plan_val, "version", 1);
    let _ = with_coord(h, |st| {
        if let Some(rec) = st.current_record.as_mut().and_then(Value::as_object_mut) {
            rec.insert("plan".into(), plan_val);
            record_event_internal(
                st,
                "PLAN_UPDATED",
                "agent",
                &format!("Plan updated to version {version}"),
                "",
                "NONE",
                "",
                "",
                now_ms,
                &step_json,
            );
        }
    });
}

pub fn coord_complete_active_plan_step_from_evidence(
    h: i64,
    evidence_id: String,
    now_ms: i64,
    step_json: String,
) -> bool {
    if evidence_id.trim().is_empty() {
        return false;
    }
    with_coord(h, |st| {
        let Some(rec) = st.current_record.as_ref() else {
            return false;
        };
        let has_ev = rec
            .get("evidence")
            .and_then(Value::as_array)
            .is_some_and(|arr| {
                arr.iter()
                    .any(|e| opt_str(e, "evidence_id", "") == evidence_id)
            });
        if !has_ev {
            return false;
        }
        let Some(plan_val) = rec.get("plan") else {
            return false;
        };
        let active = plan_val
            .get("steps")
            .and_then(Value::as_array)
            .and_then(|steps| {
                steps
                    .iter()
                    .find(|s| opt_str(s, "status", "") == "in_progress")
            });
        let Some(active_step) = active else {
            return false;
        };
        let active_id = opt_str(active_step, "id", "").to_string();
        let predicate = opt_str(active_step, "success_predicate", "");
        if predicate.is_empty() {
            return false;
        }
        let plan_str = serde_json::to_string(plan_val).unwrap_or_default();
        let completed_plan = plan_transition_step(
            &plan_str,
            "complete",
            &active_id,
            Some(&evidence_id),
            now_ms,
        );
        if let Some(rec_mut) = st.current_record.as_mut().and_then(Value::as_object_mut) {
            rec_mut.insert("plan".into(), completed_plan);
        }
        record_event_internal(
            st,
            "PLAN_UPDATED",
            "runtime",
            &format!("Verified plan step {active_id} from durable evidence"),
            &evidence_id,
            "NONE",
            "",
            "",
            now_ms,
            &step_json,
        );
        true
    })
    .unwrap_or(false)
}

#[allow(clippy::too_many_arguments)]
pub fn coord_record_event(
    h: i64,
    ev_type: String,
    source: String,
    payload: String,
    evidence_handle: String,
    effect_class: String,
    correlation_id: String,
    idempotency_key: String,
    now_ms: i64,
    step_json: String,
) {
    let _ = with_coord(h, |st| {
        record_event_internal(
            st,
            &ev_type,
            &source,
            &payload,
            &evidence_handle,
            &effect_class,
            &correlation_id,
            &idempotency_key,
            now_ms,
            &step_json,
        );
    });
}

pub fn coord_record_tool_invocation(
    h: i64,
    inv_json: String,
    is_attempt: bool,
    now_ms: i64,
    step_json: String,
) {
    let Ok(Value::Object(mut inv)) = serde_json::from_str::<Value>(&inv_json) else {
        return;
    };
    let inputs = redact_sensitive_data(
        inv.get("inputs_summary")
            .and_then(Value::as_str)
            .map(ToString::to_string),
    )
    .unwrap_or_default();
    let result = redact_sensitive_data(
        inv.get("result_summary")
            .and_then(Value::as_str)
            .map(ToString::to_string),
    )
    .unwrap_or_default();
    inv.insert("inputs_summary".into(), Value::String(inputs.clone()));
    inv.insert("result_summary".into(), Value::String(result.clone()));

    let inv_id = inv
        .get("invocation_id")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let tool_id = inv
        .get("tool_id")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let effect_class = inv
        .get("effect_class")
        .and_then(Value::as_str)
        .unwrap_or("READ_ONLY")
        .to_string();
    let idemp = inv
        .get("idempotency_key")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let inv_val = Value::Object(inv);

    let _ = with_coord(h, |st| {
        let Some(rec) = st.current_record.as_mut() else {
            return;
        };
        if let Some(arr) = rec
            .get_mut("tool_invocations")
            .and_then(Value::as_array_mut)
        {
            if let Some(pos) = arr
                .iter()
                .position(|existing| opt_str(existing, "invocation_id", "") == inv_id)
            {
                arr[pos] = inv_val;
            } else {
                arr.push(inv_val);
            }
        }
        let (ev_type, summary) = if is_attempt {
            ("TOOL_ATTEMPT", format!("{tool_id}: {inputs}"))
        } else {
            ("TOOL_RESULT", format!("{tool_id}: {result}"))
        };
        record_event_internal(
            st,
            ev_type,
            "tool",
            &summary,
            "",
            &effect_class,
            &inv_id,
            &idemp,
            now_ms,
            &step_json,
        );
    });
}

pub fn coord_has_executed_idempotent_tool(h: i64, idempotency_key: Option<String>) -> bool {
    let Some(key) = idempotency_key.filter(|k| !k.is_empty()) else {
        return false;
    };
    with_coord(h, |st| {
        st.current_record
            .as_ref()
            .and_then(|r| r.get("tool_invocations"))
            .and_then(Value::as_array)
            .is_some_and(|arr| {
                arr.iter().any(|inv| {
                    opt_str(inv, "idempotency_key", "") == key
                        && matches!(
                            opt_str(inv, "verification_state", ""),
                            "VERIFIED" | "UNVERIFIED"
                        )
                })
            })
    })
    .unwrap_or(false)
}

pub fn coord_record_evidence(h: i64, ev_json: String, now_ms: i64, step_json: String) {
    let Ok(Value::Object(mut ev)) = serde_json::from_str::<Value>(&ev_json) else {
        return;
    };
    let src = redact_sensitive_data(
        ev.get("source")
            .and_then(Value::as_str)
            .map(ToString::to_string),
    )
    .unwrap_or_default();
    let snippet = redact_sensitive_data(
        ev.get("content_snippet")
            .and_then(Value::as_str)
            .map(ToString::to_string),
    )
    .unwrap_or_default();
    let ev_id = ev
        .get("evidence_id")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    ev.insert("source".into(), Value::String(src.clone()));
    ev.insert("content_snippet".into(), Value::String(snippet.clone()));

    let _ = with_coord(h, |st| {
        let Some(rec) = st.current_record.as_mut() else {
            return;
        };
        if let Some(arr) = rec.get_mut("evidence").and_then(Value::as_array_mut) {
            arr.push(Value::Object(ev));
        }
        record_event_internal(
            st,
            "EVIDENCE_CAPTURED",
            "runtime",
            &format!("{src}: {snippet}"),
            &ev_id,
            "NONE",
            "",
            "",
            now_ms,
            &step_json,
        );
    });
}

pub fn coord_update_recovery(h: i64, recovery_json: String, now_ms: i64, step_json: String) {
    let Ok(recovery) = serde_json::from_str::<Value>(&recovery_json) else {
        return;
    };
    if !recovery.is_object() {
        return;
    }
    let _ = with_coord(h, |st| {
        if st.current_record.is_none() {
            return;
        }
        let wait_until = opt_i64(&recovery, "provider_wait_until_ms", 0);
        let cancelled = recovery
            .get("is_cancelled")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        let cp = opt_str(&recovery, "checkpoint", "");
        st.lifecycle_state = opt_str(&recovery, "run_state", "RUNNING").into();
        let pending_wait = wait_until > now_ms;
        if pending_wait {
            st.lifecycle_state = "WAITING_PROVIDER".into();
        }
        if cancelled {
            st.lifecycle_state = "STOPPED".into();
        }
        if !cp.is_empty() {
            st.checkpoint = cp.into();
        }
        sync_recovery(st, Some(recovery), &step_json);
        if pending_wait {
            record_event_internal(
                st,
                "RECOVERY_SCHEDULED",
                "runtime",
                &format!("Wait until {wait_until}"),
                "",
                "NONE",
                "",
                "",
                now_ms,
                &step_json,
            );
        } else {
            persist_current(st);
        }
    });
}

pub fn coord_update_target_lease(
    h: i64,
    lease_json: Option<String>,
    now_ms: i64,
    step_json: String,
) {
    let parsed_lease = lease_json
        .as_deref()
        .filter(|s| !s.is_empty())
        .and_then(|s| serde_json::from_str::<Value>(s).ok())
        .filter(Value::is_object);
    let _ = with_coord(h, |st| {
        if st.current_record.is_none() {
            return;
        }
        let mut base = st
            .current_record
            .as_ref()
            .and_then(|r| r.get("recovery_state"))
            .cloned()
            .unwrap_or_else(empty_recovery);
        let summary = if let Some(ref lval) = parsed_lease {
            if let Some(m) = base.as_object_mut() {
                m.insert("target_operation_lease".into(), lval.clone());
            }
            format!(
                "{} {}",
                opt_str(lval, "state", "NONE"),
                opt_str(lval, "package_name", "")
            )
        } else {
            if let Some(m) = base.as_object_mut() {
                m.insert("target_operation_lease".into(), empty_lease());
            }
            "Target lease cleared".into()
        };
        sync_recovery(st, Some(base), &step_json);
        record_event_internal(
            st,
            "TARGET_LEASE",
            "runtime",
            &summary,
            "",
            "NONE",
            "",
            "",
            now_ms,
            &step_json,
        );
        persist_current(st);
    });
}

pub fn coord_ingest_stream_event(h: i64, event_json: String, step_json: String) -> String {
    let Ok(event) = serde_json::from_str::<Value>(&event_json) else {
        return "STALE_EPOCH".into();
    };
    if !event.is_object() {
        return "STALE_EPOCH".into();
    }
    with_coord(h, |st| {
        let Some(rec_run_id) = st
            .current_record
            .as_ref()
            .and_then(|r| r.get("task_run"))
            .and_then(|tr| tr.get("run_id"))
            .and_then(Value::as_str)
            .map(ToString::to_string)
        else {
            return "STALE_EPOCH".to_string();
        };
        let ev_run_id = opt_str(&event, "run_id", "");
        if !ev_run_id.is_empty() && ev_run_id != rec_run_id {
            return "STALE_EPOCH".into();
        }
        let ev_epoch = opt_i64(&event, "epoch", 0);
        let ev_seq = opt_i64(&event, "sequence", 0);
        let obs_raw = cursor::observe(st.stream_epoch, st.stream_ack, ev_epoch, ev_seq);
        let Ok(obs) = serde_json::from_str::<Value>(&obs_raw) else {
            return "STALE_EPOCH".into();
        };
        let disp = opt_str(&obs, "disposition", "STALE_EPOCH").to_string();
        st.stream_epoch = opt_i64(&obs, "epoch", st.stream_epoch);
        st.stream_ack = opt_i64(&obs, "acknowledgedSequence", st.stream_ack);
        if disp == "GAP" {
            let _ = diag_count(Some("stream.gap_recovery".into()));
            st.lifecycle_state = "RECOVERING".into();
            st.checkpoint = format!("stream_gap_expected_{}", st.stream_ack + 1);
            sync_recovery(st, None, &step_json);
            persist_current(st);
            return disp;
        }
        if disp != "ACCEPTED" {
            let metric = if disp == "DUPLICATE" {
                "stream.duplicate"
            } else {
                "stream.stale_epoch"
            };
            let _ = diag_count(Some(metric.into()));
            return disp;
        }
        let added = st
            .current_record
            .as_mut()
            .is_some_and(|rec| add_event_sorted(rec, event));
        if added {
            if ev_epoch == st.event_epoch {
                st.event_sequence = st.event_sequence.max(ev_seq + 1);
            }
            st.lifecycle_state = "RUNNING".into();
            st.checkpoint = "after_stream_event".into();
            sync_recovery(st, None, &step_json);
            persist_current(st);
        }
        disp
    })
    .unwrap_or_else(|| "STALE_EPOCH".into())
}

pub fn coord_finish(h: i64, outcome: String, now_ms: i64, step_json: String) {
    let _ = with_coord(h, |st| {
        st.active = false;
        let ts = if now_ms > 0 { now_ms } else { 1 };
        if st.current_record.is_some() {
            st.lifecycle_state = lifecycle_for_outcome(&outcome).into();
            st.checkpoint = "terminal".into();
            if let Some(rec) = st.current_record.as_mut() {
                if let Some(tr) = rec.get_mut("task_run").and_then(Value::as_object_mut) {
                    let prev_out = tr
                        .get("outcome")
                        .and_then(Value::as_str)
                        .unwrap_or("RUNNING");
                    if prev_out == "RUNNING" || prev_out == outcome {
                        tr.insert("outcome".into(), Value::String(outcome.clone()));
                        tr.insert("ended_at_ms".into(), Value::from(ts));
                    }
                }
                let mut base = rec
                    .get("recovery_state")
                    .cloned()
                    .unwrap_or_else(empty_recovery);
                if let Some(rmap) = base.as_object_mut()
                    && let Some(lease) = rmap
                        .get_mut("target_operation_lease")
                        .and_then(Value::as_object_mut)
                {
                    let prev_exp = lease
                        .get("expires_at_ms")
                        .and_then(Value::as_i64)
                        .unwrap_or(0);
                    lease.insert("state".into(), Value::String("RELEASED".into()));
                    lease.insert("expires_at_ms".into(), Value::from(ts.max(prev_exp)));
                }
                sync_recovery(st, Some(base), &step_json);
            }
            record_event_internal(
                st,
                terminal_event_for(&outcome),
                "runtime",
                &format!("Run finished with outcome: {outcome}"),
                "",
                "NONE",
                "",
                "",
                ts,
                &step_json,
            );
        }
    });
}

pub fn coord_reset(h: i64) {
    let _ = with_coord(h, |st| {
        let base_dir = st.repo_base_dir.clone();
        let max_ret = st.repo_max_retained;
        let ledger = st.ledger_enabled;
        let queue = st.queue_enabled;
        *st = CoordinatorState::new();
        st.repo_base_dir = base_dir;
        st.repo_max_retained = max_ret;
        st.ledger_enabled = ledger;
        st.queue_enabled = queue;
    });
}

pub fn coord_active(h: i64) -> bool {
    with_coord(h, |st| st.active).unwrap_or(false)
}

pub fn coord_lifecycle_state(h: i64) -> String {
    with_coord(h, |st| st.lifecycle_state.clone()).unwrap_or_else(|| "RUNNING".into())
}

pub fn coord_expected_stream_sequence(h: i64) -> i64 {
    with_coord(h, |st| st.stream_ack + 1).unwrap_or(1)
}

pub fn coord_direct_enqueue(h: i64, intent_id: String, intent_json: String) -> bool {
    let Ok(val) = serde_json::from_str::<Value>(&intent_json) else {
        return false;
    };
    with_coord(h, |st| {
        if st.direct_intents.iter().any(|(id, _)| id == &intent_id) {
            return false;
        }
        st.direct_intents.push((intent_id, val));
        true
    })
    .unwrap_or(false)
}

pub fn coord_direct_get(h: i64, intent_id: String) -> String {
    with_coord(h, |st| {
        st.direct_intents
            .iter()
            .find(|(id, _)| id == &intent_id)
            .and_then(|(_, v)| serde_json::to_string(v).ok())
            .unwrap_or_default()
    })
    .unwrap_or_default()
}

pub fn coord_direct_first(h: i64) -> String {
    with_coord(h, |st| {
        st.direct_intents
            .first()
            .and_then(|(_, v)| serde_json::to_string(v).ok())
            .unwrap_or_default()
    })
    .unwrap_or_default()
}

pub fn coord_direct_contains(h: i64, intent_id: String) -> bool {
    with_coord(h, |st| {
        st.direct_intents.iter().any(|(id, _)| id == &intent_id)
    })
    .unwrap_or(false)
}

pub fn coord_direct_remove(h: i64, intent_id: String) -> bool {
    with_coord(h, |st| {
        if let Some(pos) = st
            .direct_intents
            .iter()
            .position(|(id, _)| id == &intent_id)
        {
            st.direct_intents.remove(pos);
            true
        } else {
            false
        }
    })
    .unwrap_or(false)
}

pub fn coord_direct_clear(h: i64) -> i32 {
    with_coord(h, |st| {
        let len = st.direct_intents.len() as i32;
        st.direct_intents.clear();
        len
    })
    .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn coordinator_handles_gap_recovery_and_finish() {
        let h = coord_new();
        assert!(coord_begin(
            h,
            "run_gap".into(),
            "sess_1".into(),
            "Check api_key=sk-12345678".into(),
            "INFORMATION".into(),
            1000,
            "{}".into()
        ));
        assert!(coord_active(h));
        let rec: Value = serde_json::from_str(&coord_current_record(h)).unwrap();
        assert!(
            rec["task_run"]["parent_message"]
                .as_str()
                .unwrap()
                .contains("[REDACTED]")
        );

        // Out-of-order stream event triggers GAP -> RECOVERING.
        let late_ev = json!({
            "event_id": "run_gap:e1:s3",
            "run_id": "run_gap",
            "turn_id": "turn_1",
            "epoch": 1,
            "sequence": 3,
            "timestamp_ms": 1003,
            "event_type": "STEP_STARTED",
            "source": "provider",
            "payload_summary": "late"
        });
        assert_eq!(
            coord_ingest_stream_event(h, late_ev.to_string(), "{}".into()),
            "GAP"
        );
        assert_eq!(coord_lifecycle_state(h), "RECOVERING");
        assert_eq!(coord_expected_stream_sequence(h), 2);

        // Replay seq 2 then 3 returns lifecycle to RUNNING.
        let mid_ev = json!({
            "event_id": "run_gap:e1:s2",
            "run_id": "run_gap",
            "turn_id": "turn_1",
            "epoch": 1,
            "sequence": 2,
            "timestamp_ms": 1002,
            "event_type": "STEP_STARTED",
            "source": "provider",
            "payload_summary": "mid"
        });
        assert_eq!(
            coord_ingest_stream_event(h, mid_ev.to_string(), "{}".into()),
            "ACCEPTED"
        );
        assert_eq!(
            coord_ingest_stream_event(h, late_ev.to_string(), "{}".into()),
            "ACCEPTED"
        );
        assert_eq!(coord_lifecycle_state(h), "RUNNING");

        coord_finish(h, "COMPLETED".into(), 2000, "{}".into());
        assert!(!coord_active(h));
        assert_eq!(coord_lifecycle_state(h), "COMPLETED");
        let after_finish = json!({
            "event_id": "run_gap:e1:s99",
            "run_id": "run_gap",
            "epoch": 1,
            "sequence": 99,
            "timestamp_ms": 3000,
            "event_type": "STEP_STARTED"
        });
        coord_record_event(
            h,
            "STEP_STARTED".into(),
            "runtime".into(),
            after_finish.to_string(),
            String::new(),
            "NONE".into(),
            String::new(),
            String::new(),
            3000,
            "{}".into(),
        );
        let final_rec: Value = serde_json::from_str(&coord_current_record(h)).unwrap();
        // Terminal RUN_COMPLETED locked event history against late appends.
        assert_eq!(
            final_rec["events"].as_array().unwrap().last().unwrap()["event_type"],
            "RUN_COMPLETED"
        );
    }
}

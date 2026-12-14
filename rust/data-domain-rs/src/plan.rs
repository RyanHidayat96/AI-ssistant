//! Port of `Plan.java`: single-active-step invariant enforcement, structured
//! `update_plan` tool payload validation, and terminal/step transitions.

use regex::Regex;
use serde_json::{Map, Value, json};
use std::collections::HashSet;
use std::sync::OnceLock;

fn step_id_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[A-Za-z][A-Za-z0-9_-]{0,63}$").unwrap())
}

fn set_status(step: &mut Map<String, Value>, new_status: &str, ts_ms: i64, ev_id: Option<&str>) {
    let prev_started = step
        .get("started_at_ms")
        .and_then(Value::as_i64)
        .unwrap_or(0);
    let prev_completed = step
        .get("completed_at_ms")
        .and_then(Value::as_i64)
        .unwrap_or(0);
    let started = if new_status == "in_progress" && prev_started <= 0 {
        ts_ms
    } else {
        prev_started
    };
    let completed = if matches!(new_status, "completed" | "blocked" | "skipped") {
        ts_ms
    } else {
        prev_completed
    };
    step.insert("status".into(), Value::String(new_status.into()));
    step.insert("started_at_ms".into(), Value::from(started));
    step.insert("completed_at_ms".into(), Value::from(completed));
    if let Some(ev) = ev_id
        && !ev.is_empty()
    {
        step.insert("verification_evidence_id".into(), Value::String(ev.into()));
    }
}

pub fn plan_normalize_steps(steps_json: &str) -> Value {
    let Ok(Value::Array(steps)) = serde_json::from_str::<Value>(steps_json) else {
        return Value::Array(Vec::new());
    };
    let mut out = Vec::with_capacity(steps.len());
    let mut active_found = false;
    for item in steps {
        let Some(mut obj) = item.as_object().cloned() else {
            continue;
        };
        let status = obj
            .get("status")
            .and_then(Value::as_str)
            .unwrap_or("pending");
        if status == "in_progress" {
            if !active_found {
                active_found = true;
            } else {
                let started = obj
                    .get("started_at_ms")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                set_status(&mut obj, "pending", started, None);
            }
        }
        out.push(Value::Object(obj));
    }
    Value::Array(out)
}

pub fn plan_apply_tool_update(plan_json: &str, raw_steps_json: &str, now_ms: i64) -> Value {
    let err = |msg: String| json!({ "ok": false, "iae": msg });
    let Ok(Value::Array(raw_steps)) = serde_json::from_str::<Value>(raw_steps_json) else {
        return err("Plan must contain 1 through 7 steps".into());
    };
    if raw_steps.is_empty() || raw_steps.len() > 7 {
        return err("Plan must contain 1 through 7 steps".into());
    }

    let prev_plan = serde_json::from_str::<Value>(plan_json).unwrap_or_else(|_| json!({}));
    let prev_version = prev_plan
        .get("version")
        .and_then(Value::as_i64)
        .unwrap_or(1)
        .max(1);
    let prev_steps = prev_plan
        .get("steps")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();

    let mut next_steps = Vec::with_capacity(raw_steps.len());
    let mut seen_ids = HashSet::new();
    let mut has_active = false;

    for (i, item) in raw_steps.iter().enumerate() {
        let Some(raw) = item.as_object() else {
            return err(format!("Plan step {} must be an object", i + 1));
        };
        let id = raw
            .get("id")
            .and_then(Value::as_str)
            .map(str::trim)
            .unwrap_or("");
        let description = raw
            .get("text")
            .and_then(Value::as_str)
            .map(str::trim)
            .unwrap_or("");
        let status = raw
            .get("status")
            .and_then(Value::as_str)
            .map(str::trim)
            .unwrap_or("");

        if !step_id_re().is_match(id) || !seen_ids.insert(id.to_string()) {
            return err("Plan step IDs must be unique and use letters, digits, '_' or '-'".into());
        }
        let desc_len = description.encode_utf16().count();
        if !(3..=140).contains(&desc_len) {
            return err(format!(
                "Plan step {id} needs a 3..140 character description"
            ));
        }
        if !matches!(status, "pending" | "in_progress" | "completed" | "skipped") {
            return err(format!("Plan step {id} has an invalid status"));
        }
        if status == "in_progress" && has_active {
            return err("Plan may have at most one in_progress step".into());
        }
        has_active |= status == "in_progress";

        let prev = prev_steps
            .iter()
            .filter_map(Value::as_object)
            .find(|s| s.get("id").and_then(Value::as_str) == Some(id));

        let mut started = prev
            .and_then(|s| s.get("started_at_ms"))
            .and_then(Value::as_i64)
            .unwrap_or(0);
        let mut completed = prev
            .and_then(|s| s.get("completed_at_ms"))
            .and_then(Value::as_i64)
            .unwrap_or(0);
        let evidence_id = prev
            .and_then(|s| s.get("verification_evidence_id"))
            .and_then(Value::as_str)
            .unwrap_or("");
        let success_predicate = raw
            .get("success_predicate")
            .and_then(Value::as_str)
            .or_else(|| {
                prev.and_then(|s| s.get("success_predicate"))
                    .and_then(Value::as_str)
            })
            .map(str::trim)
            .unwrap_or("");
        let effect_class = raw
            .get("effect_class")
            .and_then(Value::as_str)
            .or_else(|| {
                prev.and_then(|s| s.get("effect_class"))
                    .and_then(Value::as_str)
            })
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("NONE");
        let fallback_boundary = raw
            .get("fallback_boundary")
            .and_then(Value::as_str)
            .or_else(|| {
                prev.and_then(|s| s.get("fallback_boundary"))
                    .and_then(Value::as_str)
            })
            .map(str::trim)
            .unwrap_or("");

        if success_predicate.encode_utf16().count() > 240
            || fallback_boundary.encode_utf16().count() > 240
        {
            return err(format!("Plan step {id} has oversized action contract"));
        }
        if status == "in_progress" && started <= 0 {
            started = now_ms;
        }
        if (status == "completed" || status == "skipped") && completed <= 0 {
            completed = now_ms;
        }

        next_steps.push(json!({
            "id": id,
            "description": description,
            "status": status,
            "started_at_ms": started,
            "completed_at_ms": completed,
            "verification_evidence_id": evidence_id,
            "success_predicate": success_predicate,
            "effect_class": effect_class,
            "fallback_boundary": fallback_boundary,
        }));
    }

    json!({
        "ok": true,
        "plan": {
            "version": prev_version + 1,
            "updated_at_ms": now_ms,
            "steps": next_steps,
        }
    })
}

pub fn plan_finalize_terminal(plan_json: &str, now_ms: i64, outcome: &str) -> Value {
    let prev_plan = serde_json::from_str::<Value>(plan_json).unwrap_or_else(|_| json!({}));
    let prev_version = prev_plan
        .get("version")
        .and_then(Value::as_i64)
        .unwrap_or(1)
        .max(1);
    let target_status = if outcome == "COMPLETED" {
        "completed"
    } else {
        "blocked"
    };
    let mut next_steps = Vec::new();
    if let Some(Value::Array(steps)) = prev_plan.get("steps") {
        for item in steps {
            let Some(mut obj) = item.as_object().cloned() else {
                continue;
            };
            if obj.get("status").and_then(Value::as_str) == Some("in_progress") {
                set_status(&mut obj, target_status, now_ms, None);
            }
            next_steps.push(Value::Object(obj));
        }
    }
    json!({
        "version": prev_version + 1,
        "updated_at_ms": now_ms,
        "steps": next_steps,
    })
}

pub fn plan_transition_step(
    plan_json: &str,
    op: &str,
    step_id: &str,
    ev_or_reason: Option<&str>,
    now_ms: i64,
) -> Value {
    let prev_plan = serde_json::from_str::<Value>(plan_json).unwrap_or_else(|_| json!({}));
    let prev_version = prev_plan
        .get("version")
        .and_then(Value::as_i64)
        .unwrap_or(1)
        .max(1);
    let mut next_steps = Vec::new();
    if let Some(Value::Array(steps)) = prev_plan.get("steps") {
        for item in steps {
            let Some(mut obj) = item.as_object().cloned() else {
                continue;
            };
            let id = obj.get("id").and_then(Value::as_str).unwrap_or("");
            let cur_status = obj.get("status").and_then(Value::as_str).unwrap_or("");
            match op {
                "start" => {
                    if id == step_id {
                        set_status(&mut obj, "in_progress", now_ms, None);
                    } else if cur_status == "in_progress" {
                        set_status(&mut obj, "pending", now_ms, None);
                    }
                }
                "complete" if id == step_id => {
                    set_status(&mut obj, "completed", now_ms, ev_or_reason);
                }
                "block" if id == step_id => {
                    set_status(&mut obj, "blocked", now_ms, ev_or_reason);
                }
                "skip" if id == step_id => {
                    set_status(&mut obj, "skipped", now_ms, None);
                }
                _ => {}
            }
            next_steps.push(Value::Object(obj));
        }
    }
    json!({
        "version": prev_version + 1,
        "updated_at_ms": now_ms,
        "steps": next_steps,
    })
}

pub fn plan_is_terminal(plan_json: &str) -> bool {
    let Ok(plan) = serde_json::from_str::<Value>(plan_json) else {
        return true;
    };
    let Some(Value::Array(steps)) = plan.get("steps") else {
        return true;
    };
    !steps.iter().any(|s| {
        matches!(
            s.get("status").and_then(Value::as_str),
            Some("pending" | "in_progress")
        )
    })
}

pub fn plan_has_verified_success(plan_json: &str) -> bool {
    let Ok(plan) = serde_json::from_str::<Value>(plan_json) else {
        return false;
    };
    let Some(Value::Array(steps)) = plan.get("steps") else {
        return false;
    };
    let mut declared = false;
    for s in steps {
        let pred = s
            .get("success_predicate")
            .and_then(Value::as_str)
            .unwrap_or("");
        if pred.is_empty() {
            continue;
        }
        declared = true;
        let status = s.get("status").and_then(Value::as_str).unwrap_or("");
        let ev = s
            .get("verification_evidence_id")
            .and_then(Value::as_str)
            .unwrap_or("");
        if status != "completed" || ev.is_empty() {
            return false;
        }
    }
    declared
}

//! Task step state machine and side-effect classification.

use regex::Regex;
use serde_json::{Map, Value, json};
use std::collections::HashMap;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Mutex, OnceLock};

pub const MAX_HISTORICAL_EVIDENCE_READS: i64 = 40;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn normalize_policy(text: Option<&str>) -> String {
    match text {
        None => String::new(),
        Some(t) => java_trim(&t.to_lowercase().replace('\u{2019}', "'")).to_string(),
    }
}

fn normalize_inspect_tool(name: Option<&str>) -> String {
    let Some(raw) = name else {
        return String::new();
    };
    let s = java_trim(raw);
    if let Some(rest) = s.strip_prefix("mcp__inspect__") {
        rest.to_string()
    } else {
        s.to_string()
    }
}

fn is_inspect_system_mutation(action: Option<&str>) -> bool {
    let norm = normalize_inspect_tool(action);
    matches!(
        norm.as_str(),
        "install_adb_package"
            | "push_adb_file"
            | "start_adb_activity"
            | "start_adb_app"
            | "stop_adb_app"
            | "uninstall_adb_package"
            | "start_frida_session"
            | "start_gdb_session"
            | "start_rizin_debug_session"
    )
}

fn shell_change_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:cp|mv|sed\s+-i|patch|apply|install|uninstall|mkdir|rm|chmod|chown|settings\s+put|setprop)\b").unwrap())
}
fn shell_transform_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:gradle|javac|kotlinc|make|cmake|ninja|apktool|jadx|baksmali|smali|zipalign|apksigner)\b").unwrap())
}
fn shell_verify_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s-u)\b(?:test|diff|cmp|sha(?:1|256)?sum|md5sum|file|wc)\b").unwrap()
    })
}
fn shell_operate_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:am\s+start|input|monkey)\b").unwrap())
}
fn shell_toolchain_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:agent_tool_(?:find|list|require|acquire|register)|command -v|which|type)\b").unwrap())
}
fn shell_observe_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s-u)\b(?:dumpsys|logcat|getprop|uiautomator|screencap|ps|pidof|pm\s+(?:path|dump|list))\b").unwrap())
}
fn shell_inspect_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s-u)\b(?:grep|rg|ag|find|strings|readelf|objdump|dexdump|sed|awk|cat|head|tail)\b",
        )
        .unwrap()
    })
}

fn redirect_key_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)^\[runtime\s+not[_ ]executed:\s*([a-z0-9_]+)")
            .expect("INFALLIBLE: constant redirect key regex")
    })
}

fn shell_phase_local(command: Option<&str>) -> &'static str {
    let low = normalize_policy(command);
    if shell_change_re().is_match(&low) {
        return "change";
    }
    if shell_transform_re().is_match(&low) {
        return "transform";
    }
    if shell_verify_re().is_match(&low) {
        return "verify";
    }
    if shell_operate_re().is_match(&low) {
        return "operate";
    }
    if shell_toolchain_re().is_match(&low) {
        return "toolchain";
    }
    if shell_observe_re().is_match(&low) {
        return "observe";
    }
    if shell_inspect_re().is_match(&low) {
        return "inspect";
    }
    "shell"
}

/// Classifies whether invoking `tool_name` with `action` may mutate device or workspace state.
pub fn may_have_side_effect(
    tool_name: Option<String>,
    action: Option<String>,
) -> Result<bool, String> {
    let name = match tool_name.as_deref().map(java_trim) {
        Some(s) if !s.is_empty() => s,
        _ => "tool",
    };
    if name == "inspect_dispatch" {
        return Ok(is_inspect_system_mutation(action.as_deref()));
    }
    if name == "run_shell" {
        let phase = shell_phase_local(action.as_deref());
        return Ok(!matches!(
            phase,
            "observe" | "inspect" | "verify" | "toolchain"
        ));
    }
    Ok(!matches!(
        name,
        "observe_app"
            | "take_screenshot"
            | "read_file"
            | "glob_files"
            | "grep_files"
            | "delegate_explore"
            | "team_board_read"
            | "team_wait"
            | "list_skills"
            | "list_capabilities"
            | "read_skill"
            | "read_reference"
            | "search_reference"
            | "read_evidence"
            | "list_evidence"
            | "read_learnings"
            | "save_checkpoint"
            | "save_learning"
    ))
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Phase {
    Start,
    Baseline,
    Inspect,
    Prepare,
    Act,
    Verify,
}

impl Phase {
    fn as_str(self) -> &'static str {
        match self {
            Self::Start => "START",
            Self::Baseline => "BASELINE",
            Self::Inspect => "INSPECT",
            Self::Prepare => "PREPARE",
            Self::Act => "ACT",
            Self::Verify => "VERIFY",
        }
    }

    fn parse(raw: &str) -> Self {
        match raw {
            "BASELINE" => Self::Baseline,
            "INSPECT" => Self::Inspect,
            "PREPARE" => Self::Prepare,
            "ACT" => Self::Act,
            "VERIFY" => Self::Verify,
            _ => Self::Start,
        }
    }
}

#[derive(Debug, Clone)]
struct StepState {
    max_iterations: i32,
    max_tool_batch: i32,
    max_wall_time_ms: i64,
    max_output_chars: i32,
    context_char_budget: i32,
    model_turn: i32,
    tool_step: i32,
    phase: Phase,
    observed: bool,
    acted: bool,
    verified: bool,
    outcome_check_required: bool,
    effect_state_uncertain: bool,
    historical_evidence_reads: i64,
    last_runtime_redirect: String,
    repeated_runtime_redirects: i32,
    replan_required: bool,
    started_at_ms: i64,
    phase_started_at_ms: i64,
}

impl StepState {
    fn new(
        max_iterations: i32,
        max_tool_batch: i32,
        max_wall_time_ms: i64,
        max_output_chars: i32,
        context_char_budget: i32,
    ) -> Self {
        Self {
            max_iterations: max_iterations.max(1),
            max_tool_batch: max_tool_batch.max(1),
            max_wall_time_ms: max_wall_time_ms.max(10_000),
            max_output_chars: max_output_chars.max(1024),
            context_char_budget: context_char_budget.max(10_000),
            model_turn: 0,
            tool_step: 0,
            phase: Phase::Start,
            observed: false,
            acted: false,
            verified: false,
            outcome_check_required: false,
            effect_state_uncertain: false,
            historical_evidence_reads: 0,
            last_runtime_redirect: String::new(),
            repeated_runtime_redirects: 0,
            replan_required: false,
            started_at_ms: -1,
            phase_started_at_ms: -1,
        }
    }

    fn snapshot_json(&self) -> Value {
        json!({
            "modelTurn": self.model_turn,
            "toolStep": self.tool_step,
            "maxIterations": self.max_iterations,
            "maxToolBatch": self.max_tool_batch,
            "maxOutputChars": self.max_output_chars,
            "phase": self.phase.as_str(),
            "observed": self.observed,
            "acted": self.acted,
            "verified": self.verified,
            "outcomeCheckRequired": self.outcome_check_required,
            "effectStateUncertain": self.effect_state_uncertain,
            "recoveryMarkerRequired": self.outcome_check_required || self.effect_state_uncertain,
        })
    }

    fn to_json_value(&self) -> Value {
        json!({
            "model_turn": self.model_turn,
            "tool_step": self.tool_step,
            "phase": self.phase.as_str(),
            "observed": self.observed,
            "acted": self.acted,
            "verified": self.verified,
            "outcome_check_required": self.outcome_check_required,
            "effect_state_uncertain": self.effect_state_uncertain,
            "historical_evidence_reads": self.historical_evidence_reads,
            "last_runtime_redirect": self.last_runtime_redirect,
            "repeated_runtime_redirects": self.repeated_runtime_redirects,
            "replan_required": self.replan_required,
            "started_at_ms": self.started_at_ms,
        })
    }
}

fn step_store() -> &'static Mutex<HashMap<i64, StepState>> {
    static STORE: OnceLock<Mutex<HashMap<i64, StepState>>> = OnceLock::new();
    STORE.get_or_init(|| Mutex::new(HashMap::new()))
}

fn next_step_id() -> i64 {
    static NEXT: AtomicI64 = AtomicI64::new(1);
    NEXT.fetch_add(1, Ordering::Relaxed)
}

fn insert_step(state: StepState) -> i64 {
    let id = next_step_id();
    let mut store = step_store().lock().unwrap_or_else(|e| e.into_inner());
    if store.len() >= 256 {
        let oldest = *store.keys().min().unwrap_or(&id);
        store.remove(&oldest);
    }
    store.insert(id, state);
    id
}

fn safe_tool_name(tool_name: Option<&str>) -> String {
    match tool_name.map(java_trim) {
        Some(s) if !s.is_empty() => s.to_string(),
        _ => "tool".to_string(),
    }
}

fn phase_for(tool_name: Option<&str>, action: Option<&str>) -> Phase {
    let name = safe_tool_name(tool_name);
    if matches!(
        name.as_str(),
        "read_file"
            | "glob_files"
            | "grep_files"
            | "delegate_explore"
            | "team_board_read"
            | "team_wait"
    ) {
        return Phase::Inspect;
    }
    if matches!(
        name.as_str(),
        "team_task_create"
            | "team_task_update"
            | "team_message"
            | "spawn_teammate"
            | "team_interrupt"
    ) {
        return Phase::Prepare;
    }
    if matches!(name.as_str(), "edit_file" | "write_file" | "revert_file") {
        return Phase::Act;
    }
    let raw = if name == "run_shell" {
        crate::policy::shell_phase(action.map(str::to_string)).unwrap_or_else(|_| "shell".into())
    } else {
        crate::policy::tool_phase(Some(name)).unwrap_or_else(|_| "prepare".into())
    };
    match raw.as_str() {
        "observe" => Phase::Baseline,
        "inspect" => Phase::Inspect,
        "reference" | "guidance" | "toolchain" => Phase::Prepare,
        "operate" | "transform" | "change" => Phase::Act,
        "verify" => Phase::Verify,
        _ => Phase::Prepare,
    }
}

fn executed(result: Option<&str>) -> bool {
    let not_exec = crate::policy::was_not_executed(result.map(str::to_string)).unwrap_or(false);
    let low = result.map(java_trim).unwrap_or("").to_ascii_lowercase();
    !not_exec && !low.starts_with("[runtime durability stop") && !low.starts_with("[tool error")
}

fn executed_completed_timed_scroll(result: Option<&str>) -> bool {
    let Some(res) = result else {
        return false;
    };
    if res.is_empty() {
        return false;
    }
    res.contains("\"timed_duration\":true") && !res.contains("\"blocked_by_protection\":true")
}

fn runtime_redirect_key(result: Option<&str>) -> String {
    let Some(res) = result else {
        return String::new();
    };
    let trimmed = java_trim(res);
    if let Some(cap) = redirect_key_re().captures(trimmed) {
        return cap[1].to_ascii_uppercase();
    }
    String::new()
}

pub fn step_new(
    max_iter: i32,
    max_batch: i32,
    max_wall_ms: i64,
    max_output_chars: i32,
    context_char_budget: i32,
) -> Result<i64, String> {
    Ok(insert_step(StepState::new(
        max_iter,
        max_batch,
        max_wall_ms,
        max_output_chars,
        context_char_budget,
    )))
}

pub fn step_from_json(json_str: Option<String>) -> Result<i64, String> {
    let mut state = StepState::new(40, 8, 15 * 60 * 1000, 32_000, 95_000);
    if let Some(raw) = json_str
        && let Ok(Value::Object(obj)) = serde_json::from_str::<Value>(&raw)
    {
        let mt = obj
            .get("model_turn")
            .and_then(Value::as_i64)
            .and_then(|v| i32::try_from(v).ok())
            .unwrap_or(0);
        state.model_turn = mt.clamp(0, state.max_iterations);
        state.tool_step = obj
            .get("tool_step")
            .and_then(Value::as_i64)
            .and_then(|v| i32::try_from(v).ok())
            .unwrap_or(0)
            .max(0);
        if let Some(ph) = obj.get("phase").and_then(Value::as_str) {
            state.phase = Phase::parse(ph);
        }
        state.observed = obj
            .get("observed")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        state.acted = obj.get("acted").and_then(Value::as_bool).unwrap_or(false);
        state.verified = obj
            .get("verified")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        state.outcome_check_required = obj
            .get("outcome_check_required")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        state.effect_state_uncertain = obj
            .get("effect_state_uncertain")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        state.historical_evidence_reads = obj
            .get("historical_evidence_reads")
            .and_then(Value::as_i64)
            .unwrap_or(0)
            .max(0);
        state.last_runtime_redirect = obj
            .get("last_runtime_redirect")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
        state.repeated_runtime_redirects = obj
            .get("repeated_runtime_redirects")
            .and_then(Value::as_i64)
            .and_then(|v| i32::try_from(v).ok())
            .unwrap_or(0)
            .max(0);
        state.replan_required = obj
            .get("replan_required")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        state.started_at_ms = obj
            .get("started_at_ms")
            .and_then(Value::as_i64)
            .unwrap_or(-1)
            .max(-1);
    }
    Ok(insert_step(state))
}

pub fn step_to_json(h: i64) -> Result<String, String> {
    let store = step_store().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid step handle: {h}"))?;
    Ok(st.to_json_value().to_string())
}

pub fn step_snapshot(h: i64) -> Result<String, String> {
    let store = step_store().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid step handle: {h}"))?;
    Ok(st.snapshot_json().to_string())
}

pub fn step_begin_turn(h: i64, turn: i32, now_ms: i64) -> Result<(), String> {
    let mut store = step_store().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get_mut(&h)
        .ok_or_else(|| format!("invalid step handle: {h}"))?;
    st.model_turn = turn.max(1);
    if st.started_at_ms <= 0 {
        st.started_at_ms = now_ms;
    }
    if st.phase_started_at_ms <= 0 {
        st.phase_started_at_ms = st.started_at_ms;
    }
    Ok(())
}

pub fn step_validate_tool_call(call_json: Option<String>) -> Result<String, String> {
    let Some(raw) = call_json else {
        return Ok(
            json!({"valid": false, "name": "", "arguments": {}, "error": "Null tool call"})
                .to_string(),
        );
    };
    let Ok(Value::Object(call)) = serde_json::from_str::<Value>(&raw) else {
        return Ok(
            json!({"valid": false, "name": "", "arguments": {}, "error": "Null tool call"})
                .to_string(),
        );
    };
    let Some(Value::Object(fn_obj)) = call.get("function") else {
        return Ok(json!({
            "valid": false,
            "name": "",
            "arguments": {},
            "error": "Missing 'function' object in tool call"
        })
        .to_string());
    };
    let name = fn_obj
        .get("name")
        .and_then(Value::as_str)
        .map(java_trim)
        .unwrap_or("");
    if name.is_empty() {
        return Ok(json!({
            "valid": false,
            "name": "",
            "arguments": {},
            "error": "Missing function name in tool call"
        })
        .to_string());
    }
    let args_obj: Map<String, Value> = match fn_obj.get("arguments") {
        Some(Value::Object(map)) => map.clone(),
        Some(Value::String(s)) => {
            let trimmed = java_trim(s);
            if trimmed.is_empty() {
                Map::new()
            } else {
                match serde_json::from_str::<Map<String, Value>>(trimmed) {
                    Ok(map) => map,
                    Err(e) => {
                        return Ok(json!({
                            "valid": false,
                            "name": name,
                            "arguments": {},
                            "error": format!("Malformed JSON arguments: {e}")
                        })
                        .to_string());
                    }
                }
            }
        }
        _ => Map::new(),
    };
    Ok(json!({
        "valid": true,
        "name": name,
        "arguments": Value::Object(args_obj),
        "error": ""
    })
    .to_string())
}

pub fn step_bound_tool_output(h: i64, output: Option<String>) -> Result<String, String> {
    let max_output_chars = {
        let store = step_store().lock().unwrap_or_else(|e| e.into_inner());
        let st = store
            .get(&h)
            .ok_or_else(|| format!("invalid step handle: {h}"))?;
        usize::try_from(st.max_output_chars.max(1024)).unwrap_or(1024)
    };
    let Some(text) = output else {
        return Ok(String::new());
    };
    let units: Vec<u16> = text.encode_utf16().collect();
    if units.len() <= max_output_chars {
        return Ok(text);
    }
    let half = max_output_chars / 2 - 100;
    let head = String::from_utf16_lossy(&units[..half]);
    let tail = String::from_utf16_lossy(&units[units.len() - half..]);
    Ok(format!(
        "{head}\n\n[... output truncated: {} chars exceeds limit of {max_output_chars} chars ...]\n\n{tail}",
        units.len()
    ))
}

pub fn step_check_budget_transition(
    h: i64,
    now_ms: i64,
    _current_context_chars: i32,
    user_stopped: bool,
) -> Result<String, String> {
    if user_stopped {
        return Ok("CANCEL".to_string());
    }
    let store = step_store().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid step handle: {h}"))?;
    if st.started_at_ms > 0 && now_ms.saturating_sub(st.started_at_ms) >= st.max_wall_time_ms {
        return Ok("FINISH".to_string());
    }
    if st.model_turn >= st.max_iterations {
        return Ok("FINISH".to_string());
    }
    Ok("CONTINUE".to_string())
}

pub fn step_is_context_compaction_needed(
    h: i64,
    current_context_chars: i32,
) -> Result<bool, String> {
    let store = step_store().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid step handle: {h}"))?;
    Ok(current_context_chars >= st.context_char_budget)
}

pub fn step_pending_effect_state(
    h: i64,
    tool_name: Option<String>,
    action: Option<String>,
) -> Result<String, String> {
    let next = phase_for(tool_name.as_deref(), action.as_deref());
    let store = step_store().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid step handle: {h}"))?;
    Ok(format!(
        "RUNTIME TASK STATE\nmodel_turn={}\ntool_step={}\nphase={}\npending_effect_tool={}\nresume_rule=The prior effectful step may have changed state. Observe the target before replaying it.\n",
        st.model_turn,
        st.tool_step + 1,
        next.as_str(),
        safe_tool_name(tool_name.as_deref())
    ))
}

pub fn step_record(
    h: i64,
    tool_name: Option<String>,
    action: Option<String>,
    result: Option<String>,
    now_ms: i64,
) -> Result<String, String> {
    let detected = phase_for(tool_name.as_deref(), action.as_deref());
    let ran = executed(result.as_deref());
    let is_failed = crate::policy::failed(result.clone()).unwrap_or(false);
    let effectful = may_have_side_effect(tool_name.clone(), action).unwrap_or(true);
    let safe_name = safe_tool_name(tool_name.as_deref());

    let mut store = step_store().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get_mut(&h)
        .ok_or_else(|| format!("invalid step handle: {h}"))?;

    let is_live_post_act_check = ran
        && !is_failed
        && !effectful
        && st.phase == Phase::Act
        && detected == Phase::Inspect
        && !matches!(
            safe_name.as_str(),
            "read_evidence"
                | "list_evidence"
                | "list_skills"
                | "list_capabilities"
                | "read_skill"
                | "read_reference"
                | "search_memory"
                | "team_board_read"
                | "team_wait"
                | "delegate_explore"
        );

    let mut next = if !ran {
        st.phase
    } else if st.verified || st.phase == Phase::Verify || is_live_post_act_check {
        Phase::Verify
    } else if st.phase == Phase::Act
        && matches!(detected, Phase::Baseline | Phase::Inspect | Phase::Prepare)
    {
        Phase::Act
    } else {
        detected
    };

    if ran {
        st.tool_step += 1;
    }
    let changed = ran && next != st.phase;

    if ran {
        if matches!(detected, Phase::Act | Phase::Verify) {
            st.last_runtime_redirect.clear();
            st.repeated_runtime_redirects = 0;
            st.replan_required = false;
        }
    } else {
        let key = runtime_redirect_key(result.as_deref());
        if !key.is_empty() {
            if key == st.last_runtime_redirect {
                st.repeated_runtime_redirects += 1;
            } else {
                st.last_runtime_redirect = key;
                st.repeated_runtime_redirects = 1;
            }
            if st.repeated_runtime_redirects >= 3 {
                st.replan_required = true;
            }
        }
    }

    if effectful && is_failed {
        st.effect_state_uncertain = true;
    }
    if ran && matches!(next, Phase::Baseline | Phase::Inspect) {
        st.observed = true;
        if st.effect_state_uncertain {
            st.effect_state_uncertain = false;
        }
    }
    if ran && next == Phase::Act {
        st.acted = true;
        st.outcome_check_required = !is_failed;
    }
    if ran
        && safe_name == "scroll_app"
        && !is_failed
        && executed_completed_timed_scroll(result.as_deref())
    {
        st.verified = true;
        st.outcome_check_required = false;
        st.effect_state_uncertain = false;
        next = Phase::Verify;
    }
    if ran && next == Phase::Verify && !is_failed {
        st.verified = true;
        st.outcome_check_required = false;
        st.effect_state_uncertain = false;
    }
    if ran {
        if changed && st.phase_started_at_ms > 0 {
            let metric = format!("task.phase.{}", st.phase.as_str().to_ascii_lowercase());
            let _ = crate::diagnostics::diag_duration(
                Some(metric),
                now_ms.saturating_sub(st.phase_started_at_ms),
            );
            st.phase_started_at_ms = now_ms;
        }
        st.phase = next;
    }

    let detail = if !ran {
        "Tool did not run. Correct its input or choose a different smallest step; do not claim progress."
    } else if is_failed {
        if effectful {
            "Tool did not establish success and target state may be unknown. Observe current state before replaying the same effectful action."
        } else {
            "Tool did not establish requested fact. Use this failure to choose one bounded alternative, not an unchanged retry."
        }
    } else if next == Phase::Act {
        "This may have changed target state. Verify requested outcome before another state-changing action or a completion claim."
    } else if next == Phase::Verify {
        "Use this outcome to conclude only what it proves, or choose one evidence-backed next action."
    } else if matches!(detected, Phase::Baseline | Phase::Inspect) {
        if st.tool_step >= 8 && !st.acted {
            "Multiple inspection steps completed. Do not repeat passive reads or formatting variants. Move to ACTION: apply the targeted patch, hook, or state change now."
        } else {
            "Use this evidence for the next decision. If it resolves current uncertainty, prepare, act, or verify; do not repeat equivalent inspection."
        }
    } else if detected == Phase::Prepare {
        "Prepared capability or reference is available. Use it for the smallest decision-changing action; do not repeat setup without new evidence."
    } else {
        "Use result to select the smallest next step."
    };

    let mut note = format!(
        "[RUNTIME STEP: turn {}, tool step {}, phase {}. {detail}",
        st.model_turn,
        st.tool_step,
        next.as_str()
    );
    if st.replan_required {
        note.push_str(" Same runtime redirect repeated; update plan or change lifecycle phase before another passive probe.");
    }
    if changed {
        note.push_str(" Phase changed.");
    }
    note.push(']');

    Ok(json!({
        "note": note,
        "changedPhase": changed,
    })
    .to_string())
}

pub fn step_state_summary(h: i64) -> Result<String, String> {
    let store = step_store().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get(&h)
        .ok_or_else(|| format!("invalid step handle: {h}"))?;
    Ok(format!(
        "RUNTIME TASK STATE: model turn {}; tool step {}; phase {}; observed={}; acted={}; verified={}; outcome_check_required={}; effect_state_uncertain={}.",
        st.model_turn,
        st.tool_step,
        st.phase.as_str(),
        st.observed,
        st.acted,
        st.verified,
        st.outcome_check_required,
        st.effect_state_uncertain
    ))
}

pub fn step_replan_redirect(
    h: i64,
    tool_name: Option<String>,
    action: Option<String>,
) -> Result<String, String> {
    let name = safe_tool_name(tool_name.as_deref());
    let requested = phase_for(Some(&name), action.as_deref());
    let mut store = step_store().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get_mut(&h)
        .ok_or_else(|| format!("invalid step handle: {h}"))?;
    if !st.replan_required {
        return Ok(String::new());
    }
    if name == "update_plan"
        || name == "save_checkpoint"
        || matches!(requested, Phase::Act | Phase::Verify)
    {
        st.last_runtime_redirect.clear();
        st.repeated_runtime_redirects = 0;
        st.replan_required = false;
        return Ok(String::new());
    }
    Ok(format!(
        "[RUNTIME NOT_EXECUTED: REPLAN_REQUIRED. The same runtime route was redirected {} times. Passive inspection is locked until you update the plan, perform one evidence-backed action, or run an outcome verification.]",
        st.repeated_runtime_redirects
    ))
}

pub fn step_consume_historical_evidence(h: i64, tool_name: Option<String>) -> Result<bool, String> {
    let name = tool_name.as_deref().unwrap_or("");
    if name != "read_evidence" && name != "list_evidence" {
        return Ok(true);
    }
    let mut store = step_store().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get_mut(&h)
        .ok_or_else(|| format!("invalid step handle: {h}"))?;
    st.historical_evidence_reads += 1;
    Ok(st.historical_evidence_reads <= MAX_HISTORICAL_EVIDENCE_READS)
}

pub fn step_confirm_outcome_verified(h: i64) -> Result<String, String> {
    let mut store = step_store().lock().unwrap_or_else(|e| e.into_inner());
    let st = store
        .get_mut(&h)
        .ok_or_else(|| format!("invalid step handle: {h}"))?;
    st.observed = true;
    st.verified = true;
    st.outcome_check_required = false;
    st.effect_state_uncertain = false;
    st.phase = Phase::Verify;
    Ok(json!({
        "note": "[RUNTIME STEP: outcome verified from fresh target evidence. Do not repeat the effect; deliver final result.]",
        "changedPhase": true,
    })
    .to_string())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "mayHaveSideEffect" => {
            let out =
                may_have_side_effect(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "stepNew" => Ok(Value::from(step_new(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
            crate::codec::arg(args, 4)?,
        )?)),
        "stepFromJson" => Ok(Value::from(step_from_json(crate::codec::arg(args, 0)?)?)),
        "stepToJson" => Ok(Value::String(step_to_json(crate::codec::arg(args, 0)?)?)),
        "stepSnapshot" => Ok(Value::String(step_snapshot(crate::codec::arg(args, 0)?)?)),
        "stepBeginTurn" => {
            step_begin_turn(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
            )?;
            Ok(Value::Null)
        }
        "stepValidateToolCall" => Ok(Value::String(step_validate_tool_call(crate::codec::arg(
            args, 0,
        )?)?)),
        "stepBoundToolOutput" => Ok(Value::String(step_bound_tool_output(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )?)),
        "stepCheckBudgetTransition" => Ok(Value::String(step_check_budget_transition(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
        )?)),
        "stepIsContextCompactionNeeded" => Ok(Value::Bool(step_is_context_compaction_needed(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )?)),
        "stepPendingEffectState" => Ok(Value::String(step_pending_effect_state(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        )?)),
        "stepRecord" => Ok(Value::String(step_record(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
            crate::codec::arg(args, 3)?,
            crate::codec::arg(args, 4)?,
        )?)),
        "stepStateSummary" => Ok(Value::String(step_state_summary(crate::codec::arg(
            args, 0,
        )?)?)),
        "stepReplanRedirect" => Ok(Value::String(step_replan_redirect(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        )?)),
        "stepConsumeHistoricalEvidence" => Ok(Value::Bool(step_consume_historical_evidence(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )?)),
        "stepConfirmOutcomeVerified" => Ok(Value::String(step_confirm_outcome_verified(
            crate::codec::arg(args, 0)?,
        )?)),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn step_controller_lifecycle_validation_and_replan() {
        let h = step_new(40, 8, 900_000, 1024, 95_000).unwrap();
        step_begin_turn(h, 1, 1000).unwrap();

        let val: Value = serde_json::from_str(
            &step_validate_tool_call(Some(
                r#"{"function":{"name":"run_shell","arguments":"{\"command\":\"id\"}"}}"#.into(),
            ))
            .unwrap(),
        )
        .unwrap();
        assert_eq!(val["valid"], true);
        assert_eq!(val["name"], "run_shell");

        let out_res: Value = serde_json::from_str(
            &step_record(
                h,
                Some("observe_app".into()),
                Some("observe_app".into()),
                Some("TARGET WINDOW".into()),
                2000,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(out_res["changedPhase"], true);

        let timed_scroll: Value = serde_json::from_str(
            &step_record(
                h,
                Some("scroll_app".into()),
                Some("scroll_app".into()),
                Some(r#"{"timed_duration":true}"#.into()),
                3000,
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(timed_scroll["changedPhase"], true);
        let timed_note = timed_scroll["note"].as_str().unwrap_or("");
        assert!(!timed_note.contains("Verify requested outcome"));
        assert!(timed_note.contains("phase VERIFY"));
        let snap: Value = serde_json::from_str(&step_snapshot(h).unwrap()).unwrap();
        assert_eq!(snap["verified"], true);
        assert_eq!(snap["phase"], "VERIFY");

        // Replan gate after 3 identical redirects
        let h2 = step_new(40, 8, 900_000, 1024, 95_000).unwrap();
        for _ in 0..3 {
            let _ = step_record(
                h2,
                Some("observe_app".into()),
                None,
                Some("[RUNTIME NOT_EXECUTED: OBSERVATION_GATE]".into()),
                1000,
            )
            .unwrap();
        }
        assert!(
            step_replan_redirect(h2, Some("observe_app".into()), None)
                .unwrap()
                .contains("REPLAN_REQUIRED")
        );
        assert!(
            step_replan_redirect(h2, Some("update_plan".into()), None)
                .unwrap()
                .is_empty()
        );

        let long_txt = "😀".repeat(600); // 1200 UTF-16 code units
        let bounded = step_bound_tool_output(h, Some(long_txt)).unwrap();
        assert!(bounded.contains("1200 chars exceeds limit of 1024"));

        let saved = step_to_json(h).unwrap();
        let h_restored = step_from_json(Some(saved)).unwrap();
        assert_eq!(
            step_state_summary(h).unwrap(),
            step_state_summary(h_restored).unwrap()
        );
    }

    #[test]
    fn post_action_live_shell_inspect_verifies_while_read_evidence_does_not() {
        let h = step_new(40, 8, 900_000, 1024, 95_000).unwrap();
        step_begin_turn(h, 1, 1000).unwrap();

        let _ = step_record(
            h,
            Some("run_shell".into()),
            Some("rm -f java_vs_rust.md java_vs_rust.csv".into()),
            Some("ok".into()),
            2000,
        )
        .unwrap();
        let after_rm: Value = serde_json::from_str(&step_snapshot(h).unwrap()).unwrap();
        assert_eq!(after_rm["phase"], "ACT");
        assert_eq!(after_rm["acted"], true);
        assert_eq!(after_rm["verified"], false);

        let _ = step_record(
            h,
            Some("read_evidence".into()),
            Some("read_evidence".into()),
            Some("old".into()),
            3000,
        )
        .unwrap();
        let after_ev: Value = serde_json::from_str(&step_snapshot(h).unwrap()).unwrap();
        assert_eq!(after_ev["phase"], "ACT");
        assert_eq!(after_ev["verified"], false);

        let _ = step_record(
            h,
            Some("run_shell".into()),
            Some("ls -la /tmp/ws | grep -i java_vs_rust".into()),
            Some("matches=0".into()),
            4000,
        )
        .unwrap();
        let after_ls: Value = serde_json::from_str(&step_snapshot(h).unwrap()).unwrap();
        assert_eq!(after_ls["phase"], "VERIFY");
        assert_eq!(after_ls["verified"], true);
        assert_eq!(after_ls["outcomeCheckRequired"], false);
    }

    #[test]
    fn take_screenshot_is_read_only() {
        assert_eq!(
            may_have_side_effect(
                Some("take_screenshot".into()),
                Some("take_screenshot {}".into())
            ),
            Ok(false)
        );
    }
}

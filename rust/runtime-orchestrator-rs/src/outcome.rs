//! Exact Rust port of `OutcomeEffectLedger.java`.

use regex::Regex;
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::{Mutex, OnceLock};

const MAX_LEDGERS: usize = 128;

fn commit_control_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"(?i)(?:desc|text)="[^"]*(?:send|submit|save|post|publish|confirm|approve|pay|delete|finish|done)[^"]*"|(?:id|resource)=?[^\s"]*(?:send|submit|save|post|publish|confirm|approve|pay|delete|finish|done)"#).ok()
    }).as_ref()
}

fn success_state_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"(?i)(?:desc|text)="[^"]*(?:delivered|sent|success(?:ful)?|completed|saved|submitted|published|confirmed|approved|done)[^"]*""#).ok()
    }).as_ref()
}

fn failure_state_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)(?:not delivered|failed|failure|error|retry|pending|unsent|cancelled)")
            .ok()
    })
    .as_ref()
}

fn ws_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\s+").ok()).as_ref()
}

fn normalize_ws(value: &str) -> String {
    let low = value.to_lowercase();
    let trimmed = low.trim();
    if let Some(re) = ws_re() {
        re.replace_all(trimmed, " ").into_owned()
    } else {
        trimmed.to_string()
    }
}

fn parse_args(args_json: Option<&str>) -> Option<Value> {
    let raw = args_json?.trim();
    if raw.is_empty() || raw == "null" {
        return None;
    }
    serde_json::from_str::<Value>(raw)
        .ok()
        .filter(Value::is_object)
}

fn canonical_json(obj: &Value) -> String {
    let Some(map) = obj.as_object() else {
        return String::new();
    };
    let mut keys: Vec<&String> = map.keys().collect();
    keys.sort();
    let mut out = String::new();
    for key in keys {
        let val_str = match map.get(key) {
            None | Some(Value::Null) => String::new(),
            Some(Value::String(s)) => s.trim().to_string(),
            Some(other) => other.to_string().trim().to_string(),
        };
        out.push_str(key);
        out.push('=');
        out.push_str(&val_str);
        out.push(';');
    }
    out
}

fn effect_fingerprint(tool_name: &str, args: &Value) -> String {
    let t = tool_name.trim().to_lowercase();
    if t.is_empty() {
        return String::new();
    }
    format!("{t}|{}", canonical_json(args))
}

fn action_for(tool_name: &str, args: &Value) -> String {
    if tool_name == "run_shell" {
        return args
            .get("command")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
    }
    if tool_name == "rea_dispatch" {
        return args
            .get("tool")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
    }
    args.to_string()
}

fn is_successful_effect(tool_name: &str, args: Option<&Value>, output: &str) -> bool {
    let side_effect = match args {
        None => true,
        Some(a) => runtime_step_rs::port::may_have_side_effect(
            Some(tool_name.to_string()),
            Some(action_for(tool_name, a)),
        )
        .unwrap_or(true),
    };
    if !side_effect {
        return false;
    }
    if output.trim().is_empty() {
        return false;
    }
    let low = output.to_lowercase();
    !low.contains("not executed")
        && !low.contains("tool error")
        && !low.contains("runtime not_executed")
        && !failure_state_re().is_some_and(|re| re.is_match(output))
}

fn contains_visible_payload(output: &str, payload: &str) -> bool {
    let norm_out = normalize_ws(output);
    let norm_pay = normalize_ws(payload);
    norm_out.contains(&format!("text=\"{norm_pay}\""))
        || norm_out.contains(&format!("desc=\"{norm_pay}\""))
}

struct LedgerState {
    goal: String,
    draft_package: String,
    draft_payload: String,
    committed_package: String,
    committed_payload: String,
    verified: bool,
    completed_fingerprints: HashSet<String>,
}

impl LedgerState {
    fn new(goal: &str) -> Self {
        Self {
            goal: goal.to_string(),
            draft_package: String::new(),
            draft_payload: String::new(),
            committed_package: String::new(),
            committed_payload: String::new(),
            verified: false,
            completed_fingerprints: HashSet::new(),
        }
    }

    fn block_duplicate(&self, tool_name: Option<&str>, args_json: Option<&str>) -> String {
        if !self.verified {
            return String::new();
        }
        let Some(args) = parse_args(args_json) else {
            return String::new();
        };
        let fp = effect_fingerprint(tool_name.unwrap_or(""), &args);
        if !fp.is_empty() && self.completed_fingerprints.contains(&fp) {
            return "[RUNTIME NOT_EXECUTED: OUTCOME_ALREADY_VERIFIED. Fresh evidence already proved this exact effect. Do not replay it; give the final result.]".to_string();
        }
        String::new()
    }

    fn record(
        &mut self,
        tool_name: Option<&str>,
        args_json: Option<&str>,
        result: Option<&str>,
    ) -> String {
        if self.verified {
            return json!({
                "verified": true,
                "summary": "Outcome was already verified by fresh target evidence."
            })
            .to_string();
        }
        let tname = tool_name.unwrap_or("");
        let output = result.unwrap_or("");
        let args = parse_args(args_json);
        if is_successful_effect(tname, args.as_ref(), output)
            && let Some(ref a) = args
        {
            self.completed_fingerprints
                .insert(effect_fingerprint(tname, a));
        }

        if tname == "act_app"
            && let Some(ref a) = args
            && output.contains("ok=true")
        {
            let action = a
                .get("action")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim()
                .to_lowercase();
            let pkg = a
                .get("package")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim();
            if action == "set_text" {
                let payload = a.get("text").and_then(Value::as_str).unwrap_or("").trim();
                if !payload.is_empty() && normalize_ws(&self.goal).contains(&normalize_ws(payload))
                {
                    self.draft_package = pkg.to_string();
                    self.draft_payload = payload.to_string();
                }
            } else if action == "click"
                && !self.draft_payload.is_empty()
                && self.draft_package == pkg
                && commit_control_re().is_some_and(|re| re.is_match(output))
            {
                self.committed_package = self.draft_package.clone();
                self.committed_payload = self.draft_payload.clone();
            }
            return json!({"verified": false, "summary": ""}).to_string();
        }

        if tname != "observe_app" || args.is_none() || self.committed_payload.is_empty() {
            return json!({"verified": false, "summary": ""}).to_string();
        }
        let a = args.as_ref().expect("checked");
        let pkg = a
            .get("package")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim();
        if self.committed_package != pkg || failure_state_re().is_some_and(|re| re.is_match(output))
        {
            return json!({"verified": false, "summary": ""}).to_string();
        }
        if contains_visible_payload(output, &self.committed_payload)
            && success_state_re().is_some_and(|re| re.is_match(output))
        {
            self.verified = true;
            return json!({
                "verified": true,
                "summary": "A post-action target observation contains the requested payload and a success state."
            })
            .to_string();
        }
        json!({"verified": false, "summary": ""}).to_string()
    }
}

struct LedgerTable {
    next_id: i64,
    order: VecDeque<i64>,
    map: HashMap<i64, LedgerState>,
}

impl Default for LedgerTable {
    fn default() -> Self {
        Self {
            next_id: 1,
            order: VecDeque::new(),
            map: HashMap::new(),
        }
    }
}

fn table() -> &'static Mutex<LedgerTable> {
    static LOCK: OnceLock<Mutex<LedgerTable>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(LedgerTable::default()))
}

pub fn ledger_new(goal: Option<String>) -> i64 {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    let id = t.next_id;
    t.next_id += 1;
    t.order.push_back(id);
    t.map
        .insert(id, LedgerState::new(goal.as_deref().unwrap_or("")));
    while t.order.len() > MAX_LEDGERS {
        if let Some(evict) = t.order.pop_front() {
            t.map.remove(&evict);
        }
    }
    id
}

pub fn ledger_set_goal(handle: i64, goal: Option<String>) {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(l) = t.map.get_mut(&handle) {
        l.goal = goal.unwrap_or_default();
    }
}

pub fn ledger_block_duplicate(
    handle: i64,
    tool_name: Option<String>,
    args_json: Option<String>,
) -> String {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get(&handle)
        .map(|l| l.block_duplicate(tool_name.as_deref(), args_json.as_deref()))
        .unwrap_or_default()
}

pub fn ledger_record(
    handle: i64,
    tool_name: Option<String>,
    args_json: Option<String>,
    result: Option<String>,
) -> String {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get_mut(&handle)
        .map(|l| {
            l.record(
                tool_name.as_deref(),
                args_json.as_deref(),
                result.as_deref(),
            )
        })
        .unwrap_or_else(|| json!({"verified": false, "summary": ""}).to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn verifies_committed_payload_on_observe_and_blocks_replay() {
        let h = ledger_new(Some("send halo".into()));
        let r1: Value = serde_json::from_str(&ledger_record(
            h,
            Some("act_app".into()),
            Some(r#"{"package":"com.demo","action":"set_text","text":"halo"}"#.into()),
            Some("ok=true".into()),
        ))
        .unwrap();
        assert_eq!(r1["verified"], false);

        let r2: Value = serde_json::from_str(&ledger_record(
            h,
            Some("act_app".into()),
            Some(r#"{"package":"com.demo","action":"click","node":"btn"}"#.into()),
            Some(r#"ok=true desc="send""#.into()),
        ))
        .unwrap();
        assert_eq!(r2["verified"], false);

        let r3: Value = serde_json::from_str(&ledger_record(
            h,
            Some("observe_app".into()),
            Some(r#"{"package":"com.demo"}"#.into()),
            Some(r#"text="halo" desc="delivered""#.into()),
        ))
        .unwrap();
        assert_eq!(r3["verified"], true);

        let blocked = ledger_block_duplicate(
            h,
            Some("act_app".into()),
            Some(r#"{"package":"com.demo","action":"click","node":"btn"}"#.into()),
        );
        assert!(blocked.contains("OUTCOME_ALREADY_VERIFIED"));
    }
}

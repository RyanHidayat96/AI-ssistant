//! Floating overlay state, transcript ring buffer, and strict agent isolation flags.

use serde_json::{Value, json};
use std::collections::VecDeque;
use std::sync::{Mutex, OnceLock};

const MAX_LINES: usize = 400;
const MAX_LINE_UTF16: usize = 600;

#[derive(Default)]
struct OverlayState {
    lines: VecDeque<String>,
    status: String,
    stop_requested: bool,
    visible: bool,
    busy: bool,
    suppressed_for_driving: bool,
    agent_pass_through: bool,
    agent_isolation: bool,
    version: i32,
}

fn state() -> &'static Mutex<OverlayState> {
    static STATE: OnceLock<Mutex<OverlayState>> = OnceLock::new();
    STATE.get_or_init(|| Mutex::new(OverlayState::default()))
}

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn normalize_line(raw: &str) -> Option<String> {
    let t = java_trim(raw);
    if t.is_empty() {
        return None;
    }
    let units: Vec<u16> = t.encode_utf16().collect();
    if units.len() > MAX_LINE_UTF16 {
        let mut out = String::from_utf16_lossy(&units[..MAX_LINE_UTF16]);
        out.push('\u{2026}');
        Some(out)
    } else {
        Some(t.to_string())
    }
}

fn push_line(st: &mut OverlayState, raw: &str) -> bool {
    let Some(line) = normalize_line(raw) else {
        return false;
    };
    st.lines.push_back(line);
    while st.lines.len() > MAX_LINES {
        st.lines.pop_front();
    }
    true
}

pub fn set_status(s: Option<String>) {
    if let Ok(mut st) = state().lock() {
        st.status = s.unwrap_or_default();
    }
}

pub fn status() -> String {
    state()
        .lock()
        .map(|st| st.status.clone())
        .unwrap_or_default()
}

pub fn set_busy(b: bool) {
    if let Ok(mut st) = state().lock() {
        st.busy = b;
    }
}

pub fn busy() -> bool {
    state().lock().map(|st| st.busy).unwrap_or(false)
}

pub fn version() -> i32 {
    state().lock().map(|st| st.version).unwrap_or(0)
}

pub fn all() -> Result<String, String> {
    let items: Vec<String> = state()
        .lock()
        .map(|st| st.lines.iter().cloned().collect())
        .unwrap_or_default();
    serde_json::to_string(&items).map_err(|e| e.to_string())
}

pub fn line(s: Option<String>) {
    let Some(raw) = s else { return };
    if let Ok(mut st) = state().lock()
        && push_line(&mut st, &raw)
    {
        st.version = st.version.wrapping_add(1);
    }
}

pub fn tail(n: i32) -> Result<String, String> {
    let items: Vec<String> = state()
        .lock()
        .map(|st| {
            let take = usize::try_from(n.max(0)).unwrap_or(0);
            let skip = st.lines.len().saturating_sub(take);
            st.lines.iter().skip(skip).cloned().collect()
        })
        .unwrap_or_default();
    serde_json::to_string(&items).map_err(|e| e.to_string())
}

pub fn set_all(lines_json: Option<String>) {
    let raw = lines_json.unwrap_or_default();
    let parsed: Vec<String> = serde_json::from_str::<Vec<Option<String>>>(&raw)
        .unwrap_or_default()
        .into_iter()
        .flatten()
        .collect();
    if let Ok(mut st) = state().lock() {
        st.lines.clear();
        for item in parsed {
            let _ = push_line(&mut st, &item);
        }
        st.version = st.version.wrapping_add(1);
    }
}

pub fn clear() {
    if let Ok(mut st) = state().lock() {
        st.lines.clear();
        st.version = st.version.wrapping_add(1);
        st.status.clear();
        st.stop_requested = false;
    }
}

pub fn stop_requested() -> bool {
    state().lock().map(|st| st.stop_requested).unwrap_or(false)
}

pub fn reset_stop() {
    if let Ok(mut st) = state().lock() {
        st.stop_requested = false;
    }
}

pub fn request_stop() {
    if let Ok(mut st) = state().lock() {
        st.stop_requested = true;
    }
}

pub fn set_visible(v: bool) {
    if let Ok(mut st) = state().lock() {
        st.visible = v;
    }
}

pub fn is_visible() -> bool {
    state().lock().map(|st| st.visible).unwrap_or(false)
}

pub fn suppress_for_driving() {
    if let Ok(mut st) = state().lock() {
        st.suppressed_for_driving = true;
    }
}

pub fn allow_overlay_for_run() {
    if let Ok(mut st) = state().lock() {
        st.suppressed_for_driving = false;
    }
}

pub fn overlay_suppressed_for_driving() -> bool {
    state()
        .lock()
        .map(|st| st.suppressed_for_driving)
        .unwrap_or(false)
}

pub fn set_agent_pass_through(v: bool) {
    if let Ok(mut st) = state().lock() {
        st.agent_pass_through = v;
    }
}

pub fn agent_pass_through() -> bool {
    state()
        .lock()
        .map(|st| st.agent_pass_through)
        .unwrap_or(false)
}

pub fn begin_agent_run() {
    if let Ok(mut st) = state().lock() {
        st.agent_isolation = false;
        st.agent_pass_through = false;
        st.suppressed_for_driving = false;
    }
}

pub fn enter_agent_isolation() {
    if let Ok(mut st) = state().lock() {
        st.agent_isolation = true;
        st.agent_pass_through = true;
        st.suppressed_for_driving = true;
    }
}

pub fn enter_raw_input_pass_through() {
    if let Ok(mut st) = state().lock() {
        st.agent_isolation = false;
        st.agent_pass_through = true;
        st.suppressed_for_driving = false;
    }
}

pub fn leave_agent_isolation() {
    if let Ok(mut st) = state().lock() {
        st.agent_isolation = false;
        st.agent_pass_through = false;
        st.suppressed_for_driving = false;
    }
}

pub fn leave_raw_input_pass_through() {
    if let Ok(mut st) = state().lock() {
        st.agent_pass_through = false;
    }
}

pub fn finish_agent_run() {
    if let Ok(mut st) = state().lock() {
        st.agent_isolation = false;
        st.agent_pass_through = false;
        st.suppressed_for_driving = false;
    }
}

pub fn agent_isolation() -> bool {
    state().lock().map(|st| st.agent_isolation).unwrap_or(false)
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "setStatus" => {
            set_status(crate::codec::arg(args, 0)?);
            Ok(Value::Null)
        }
        "status" => Ok(Value::String(status())),
        "setBusy" => {
            set_busy(crate::codec::arg(args, 0)?);
            Ok(Value::Null)
        }
        "busy" => Ok(Value::Bool(busy())),
        "version" => Ok(json!(version())),
        "all" => Ok(Value::String(all()?)),
        "line" => {
            line(crate::codec::arg(args, 0)?);
            Ok(Value::Null)
        }
        "tail" => Ok(Value::String(tail(crate::codec::arg(args, 0)?)?)),
        "setAll" => {
            set_all(crate::codec::arg(args, 0)?);
            Ok(Value::Null)
        }
        "clear" => {
            clear();
            Ok(Value::Null)
        }
        "stopRequested" => Ok(Value::Bool(stop_requested())),
        "resetStop" => {
            reset_stop();
            Ok(Value::Null)
        }
        "requestStop" => {
            request_stop();
            Ok(Value::Null)
        }
        "setVisible" => {
            set_visible(crate::codec::arg(args, 0)?);
            Ok(Value::Null)
        }
        "isVisible" => Ok(Value::Bool(is_visible())),
        "suppressForDriving" => {
            suppress_for_driving();
            Ok(Value::Null)
        }
        "allowOverlayForRun" => {
            allow_overlay_for_run();
            Ok(Value::Null)
        }
        "overlaySuppressedForDriving" => Ok(Value::Bool(overlay_suppressed_for_driving())),
        "setAgentPassThrough" => {
            set_agent_pass_through(crate::codec::arg(args, 0)?);
            Ok(Value::Null)
        }
        "agentPassThrough" => Ok(Value::Bool(agent_pass_through())),
        "beginAgentRun" => {
            begin_agent_run();
            Ok(Value::Null)
        }
        "enterAgentIsolation" => {
            enter_agent_isolation();
            Ok(Value::Null)
        }
        "enterRawInputPassThrough" => {
            enter_raw_input_pass_through();
            Ok(Value::Null)
        }
        "leaveAgentIsolation" => {
            leave_agent_isolation();
            Ok(Value::Null)
        }
        "leaveRawInputPassThrough" => {
            leave_raw_input_pass_through();
            Ok(Value::Null)
        }
        "finishAgentRun" => {
            finish_agent_run();
            Ok(Value::Null)
        }
        "agentIsolation" => Ok(Value::Bool(agent_isolation())),
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn isolation_lines_and_tail_work() {
        let _ = state();
        clear();
        begin_agent_run();
        assert!(!agent_isolation() && !agent_pass_through() && !overlay_suppressed_for_driving());
        enter_agent_isolation();
        assert!(agent_isolation() && agent_pass_through() && overlay_suppressed_for_driving());
        leave_agent_isolation();
        assert!(!agent_isolation() && !agent_pass_through() && !overlay_suppressed_for_driving());
        enter_raw_input_pass_through();
        assert!(!agent_isolation() && agent_pass_through() && !overlay_suppressed_for_driving());
        leave_raw_input_pass_through();
        finish_agent_run();

        line(Some("  first line  ".into()));
        line(Some("x".repeat(605)));
        let items: Vec<String> = serde_json::from_str(&all().unwrap()).unwrap();
        assert_eq!(items.len(), 2);
        assert_eq!(items[0], "first line");
        assert!(items[1].ends_with('\u{2026}'));
        assert_eq!(items[1].encode_utf16().count(), 601);

        let last: Vec<String> = serde_json::from_str(&tail(1).unwrap()).unwrap();
        assert_eq!(last.len(), 1);
        clear();
    }
}

//! Exact Rust port of `LiveStreamBuffer.java` and `CollapsibleThinkingView.java`.

use regex::Regex;
use serde_json::json;
use std::collections::{HashMap, VecDeque};
use std::sync::{Mutex, OnceLock};

const THROTTLE_MS: i64 = 60;
const MAX_BUFFERS: usize = 128;

fn think_tag_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s)<think>(.*?)(?:</think>|$)").ok())
        .as_ref()
}

pub fn extract_thinking_parts(
    raw_text: &str,
    standalone_reasoning: &str,
) -> (String, String, bool, i32) {
    let mut thoughts = if !standalone_reasoning.trim().is_empty() {
        standalone_reasoning.trim().to_string()
    } else {
        String::new()
    };
    let mut visible = raw_text.to_string();

    if let Some(re) = think_tag_re()
        && let Some(caps) = re.captures(&visible)
    {
        let extracted = caps.get(1).map_or("", |m| m.as_str()).trim();
        if thoughts.is_empty() {
            thoughts = extracted.to_string();
        } else if !extracted.is_empty() {
            thoughts.push_str("\n\n");
            thoughts.push_str(extracted);
        }
        visible = re.replace_all(&visible, "").trim().to_string();
    }

    let clean_thoughts = thoughts.trim().to_string();
    let clean_visible = visible.trim().to_string();
    let has_thinking = !clean_thoughts.is_empty();
    let word_count = if clean_thoughts.is_empty() {
        0
    } else {
        clean_thoughts.split_whitespace().count() as i32
    };
    (clean_thoughts, clean_visible, has_thinking, word_count)
}

pub fn extract_thinking_json(
    raw_text: Option<String>,
    standalone_reasoning: Option<String>,
) -> String {
    let (thoughts, visible, has, wc) = extract_thinking_parts(
        raw_text.as_deref().unwrap_or(""),
        standalone_reasoning.as_deref().unwrap_or(""),
    );
    json!({
        "thoughtText": thoughts,
        "cleanedVisibleText": visible,
        "hasThinking": has,
        "wordCount": wc
    })
    .to_string()
}

struct StreamBufferState {
    raw_content: String,
    raw_reasoning: String,
    refusal_suspected: bool,
    thinking_start_ms: i64,
    thinking_end_ms: i64,
    last_emit_ms: i64,
    last_status: &'static str,
}

impl StreamBufferState {
    fn new() -> Self {
        Self {
            raw_content: String::new(),
            raw_reasoning: String::new(),
            refusal_suspected: false,
            thinking_start_ms: 0,
            thinking_end_ms: 0,
            last_emit_ms: 0,
            last_status: "IDLE",
        }
    }

    fn begin_attempt(&mut self, _now_ms: i64) {
        self.raw_content.clear();
        self.raw_reasoning.clear();
        self.refusal_suspected = false;
        self.thinking_start_ms = 0;
        self.thinking_end_ms = 0;
        self.last_emit_ms = 0;
        self.last_status = "IDLE";
    }

    fn on_delta(
        &mut self,
        cumulative_content: &str,
        cumulative_reasoning: &str,
        now_ms: i64,
    ) -> String {
        self.raw_content = cumulative_content.to_string();
        self.raw_reasoning = cumulative_reasoning.to_string();

        let prefill = app_aiclient_rs::port::prefill_executing_text().unwrap_or_default();
        let clean_content = refusal_controller_rs::port::strip_execution_prefill(
            Some(cumulative_content.to_string()),
            Some(prefill),
        )
        .unwrap_or_else(|_| cumulative_content.to_string());

        let (thoughts, visible, _, _) =
            extract_thinking_parts(&clean_content, cumulative_reasoning);

        let mut newly_suspected = false;
        if !self.refusal_suspected
            && refusal_controller_rs::port::should_suspect_stream_refusal(
                false,
                Some(visible.clone()),
            )
            .unwrap_or(false)
        {
            self.refusal_suspected = true;
            newly_suspected = true;
        }

        if self.refusal_suspected {
            self.last_status = "REROUTING";
            self.last_emit_ms = now_ms;
            return json!({
                "status": "REROUTING",
                "displayContent": "",
                "displayThinking": "",
                "thinkingMs": 0i64,
                "refusalSuspected": true,
                "shouldPaint": newly_suspected || self.last_emit_ms == 0
            })
            .to_string();
        }

        if !thoughts.is_empty() && self.thinking_start_ms == 0 {
            self.thinking_start_ms = if now_ms > 0 { now_ms } else { 1 };
        }
        if !visible.is_empty() && self.thinking_start_ms > 0 && self.thinking_end_ms == 0 {
            self.thinking_end_ms = now_ms.max(self.thinking_start_ms);
        }

        let elapsed_thinking = if self.thinking_start_ms > 0 {
            let end_ref = if self.thinking_end_ms > 0 {
                self.thinking_end_ms
            } else {
                now_ms
            };
            (end_ref - self.thinking_start_ms).max(0)
        } else {
            0
        };

        let status = if !visible.is_empty() {
            "STREAMING"
        } else if !thoughts.is_empty() {
            "THINKING"
        } else {
            "IDLE"
        };

        let phase_changed = status != self.last_status;
        let elapsed_ok = self.last_emit_ms == 0 || (now_ms - self.last_emit_ms) >= THROTTLE_MS;
        let should_paint = status != "IDLE" && (phase_changed || elapsed_ok);
        if should_paint {
            self.last_emit_ms = now_ms;
        }
        self.last_status = status;

        json!({
            "status": status,
            "displayContent": visible,
            "displayThinking": thoughts,
            "thinkingMs": elapsed_thinking,
            "refusalSuspected": false,
            "shouldPaint": should_paint
        })
        .to_string()
    }

    fn finish(&self, now_ms: i64) -> String {
        let prefill = app_aiclient_rs::port::prefill_executing_text().unwrap_or_default();
        let clean_content = refusal_controller_rs::port::strip_execution_prefill(
            Some(self.raw_content.clone()),
            Some(prefill),
        )
        .unwrap_or_else(|_| self.raw_content.clone());
        let (thoughts, visible, _, _) = extract_thinking_parts(&clean_content, &self.raw_reasoning);

        let final_thinking_ms = if self.thinking_start_ms > 0 {
            let end_ref = if self.thinking_end_ms > 0 {
                self.thinking_end_ms
            } else {
                now_ms.max(self.thinking_start_ms)
            };
            (end_ref - self.thinking_start_ms).max(0)
        } else {
            0
        };

        json!({
            "content": visible,
            "reasoning": thoughts,
            "thinkingMs": final_thinking_ms,
            "refusalSuspected": self.refusal_suspected
        })
        .to_string()
    }
}

struct BufferTable {
    next_id: i64,
    order: VecDeque<i64>,
    map: HashMap<i64, StreamBufferState>,
}

impl Default for BufferTable {
    fn default() -> Self {
        Self {
            next_id: 1,
            order: VecDeque::new(),
            map: HashMap::new(),
        }
    }
}

fn table() -> &'static Mutex<BufferTable> {
    static LOCK: OnceLock<Mutex<BufferTable>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(BufferTable::default()))
}

pub fn buffer_new() -> i64 {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    let id = t.next_id;
    t.next_id += 1;
    t.order.push_back(id);
    t.map.insert(id, StreamBufferState::new());
    while t.order.len() > MAX_BUFFERS {
        if let Some(evict) = t.order.pop_front() {
            t.map.remove(&evict);
        }
    }
    id
}

pub fn buffer_begin_attempt(handle: i64, now_ms: i64) {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(b) = t.map.get_mut(&handle) {
        b.begin_attempt(now_ms);
    }
}

pub fn buffer_on_delta(
    handle: i64,
    cumulative_content: Option<String>,
    cumulative_reasoning: Option<String>,
    now_ms: i64,
) -> String {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get_mut(&handle)
        .map(|b| {
            b.on_delta(
                cumulative_content.as_deref().unwrap_or(""),
                cumulative_reasoning.as_deref().unwrap_or(""),
                now_ms,
            )
        })
        .unwrap_or_else(|| json!({"status":"IDLE","displayContent":"","displayThinking":"","thinkingMs":0,"refusalSuspected":false,"shouldPaint":false}).to_string())
}

pub fn buffer_raw_content(handle: i64) -> String {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get(&handle)
        .map(|b| b.raw_content.clone())
        .unwrap_or_default()
}

pub fn buffer_is_refusal_suspected(handle: i64) -> bool {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map.get(&handle).is_some_and(|b| b.refusal_suspected)
}

pub fn buffer_finish(handle: i64, now_ms: i64) -> String {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get(&handle)
        .map(|b| b.finish(now_ms))
        .unwrap_or_else(|| {
            json!({"content":"","reasoning":"","thinkingMs":0,"refusalSuspected":false}).to_string()
        })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    #[test]
    fn throttle_thinking_freeze_and_refusal_suppression_work() {
        let h = buffer_new();
        buffer_begin_attempt(h, 1000);

        let s1: Value = serde_json::from_str(&buffer_on_delta(
            h,
            Some("".into()),
            Some("Step 1".into()),
            1010,
        ))
        .unwrap();
        assert_eq!(s1["status"], "THINKING");
        assert_eq!(s1["shouldPaint"], true);

        let s2: Value = serde_json::from_str(&buffer_on_delta(
            h,
            Some("".into()),
            Some("Step 1 more".into()),
            1030,
        ))
        .unwrap();
        assert_eq!(s2["shouldPaint"], false);

        let s3: Value = serde_json::from_str(&buffer_on_delta(
            h,
            Some("".into()),
            Some("Step 1 wait".into()),
            1080,
        ))
        .unwrap();
        assert_eq!(s3["shouldPaint"], true);
        assert_eq!(s3["thinkingMs"], 70);

        let s4: Value = serde_json::from_str(&buffer_on_delta(
            h,
            Some("Final answer.".into()),
            Some("Step 1 wait".into()),
            2500,
        ))
        .unwrap();
        assert_eq!(s4["status"], "STREAMING");
        assert_eq!(s4["thinkingMs"], 1490);
        assert!(buffer_finish(h, 3000).contains("1490"));
    }
}

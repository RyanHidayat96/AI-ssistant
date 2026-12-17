//! AI client request normalization, body compilation, SSE/JSON parsing, and endpoint helpers.

use serde_json::{Map, Value, json};

use regex::Regex;
use std::collections::{BTreeMap, HashMap};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Mutex, OnceLock};

#[derive(Clone, Default)]
struct SseState {
    content: String,
    reasoning: String,
    finish_reason: String,
    prompt_tokens: i64,
    completion_tokens: i64,
    cache_hit_tokens: i64,
    tokens_per_second: f64,
    response_started: bool,
    calls: BTreeMap<i64, Value>,
}

static NEXT_SSE_HANDLE: AtomicI64 = AtomicI64::new(1);
static SSE_STATES: OnceLock<Mutex<HashMap<i64, SseState>>> = OnceLock::new();

fn sse_map() -> &'static Mutex<HashMap<i64, SseState>> {
    SSE_STATES.get_or_init(|| Mutex::new(HashMap::new()))
}

const PREFILL_EXECUTING: &str = "Executing. Step 1 - ";

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn normalize_base_url(base_url: Option<&str>) -> String {
    let mut base = base_url.map(java_trim).unwrap_or("").to_string();
    while base.ends_with('/') {
        base.pop();
    }
    base
}

fn dsml_invoke_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            "(?s)<(?:\u{FF5C}\u{FF5C})?(?:DSML(?:\u{FF5C}\u{FF5C})?)?[ \\t\\n\\x0B\\f\\r]*invoke[ \\t\\n\\x0B\\f\\r]+name=[\"']([^\"']+)[\"'][^>]*>((?s:.)*?)</(?:\u{FF5C}\u{FF5C})?(?:DSML(?:\u{FF5C}\u{FF5C})?)?[ \\t\\n\\x0B\\f\\r]*invoke>",
        )
        .unwrap()
    })
}

fn dsml_param_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            "(?s)<(?:\u{FF5C}\u{FF5C})?(?:DSML(?:\u{FF5C}\u{FF5C})?)?[ \\t\\n\\x0B\\f\\r]*parameter[ \\t\\n\\x0B\\f\\r]+name=[\"']([^\"']+)[\"'][^>]*>((?s:.)*?)</(?:\u{FF5C}\u{FF5C})?(?:DSML(?:\u{FF5C}\u{FF5C})?)?[ \\t\\n\\x0B\\f\\r]*parameter>",
        )
        .unwrap()
    })
}

/// Port of `prefillExecutingText` (`app-src/src/com/aissistant/app/AiClient.java:139`).
pub fn prefill_executing_text() -> Result<String, String> {
    Ok(PREFILL_EXECUTING.to_string())
}

/// Port of `stripPrefillPrefix` (`app-src/src/com/aissistant/app/AiClient.java:141`).
pub fn strip_prefill_prefix(text: Option<String>) -> Result<String, String> {
    let Some(t) = text else {
        return Ok(String::new());
    };
    Ok(t.strip_prefix(PREFILL_EXECUTING)
        .map(ToString::to_string)
        .unwrap_or(t))
}

/// Port of `chatCompletionsUrl` (`app-src/src/com/aissistant/app/AiClient.java:608`).
pub fn chat_completions_url(base_url: Option<String>) -> Result<String, String> {
    let base = normalize_base_url(base_url.as_deref());
    Ok(if base.ends_with("/chat/completions") {
        base
    } else {
        format!("{base}/chat/completions")
    })
}

/// Port of `probeUrl` (`app-src/src/com/aissistant/app/AiClient.java:613`).
pub fn probe_url(base_url: Option<String>, check_model: bool) -> Result<String, String> {
    let mut root = normalize_base_url(base_url.as_deref());
    if let Some(stripped) = root.strip_suffix("/chat/completions") {
        root = stripped.to_string();
    }
    Ok(if check_model {
        format!("{root}/chat/completions")
    } else {
        format!("{root}/models")
    })
}

/// Port of `isSseLine` (`app-src/src/com/aissistant/app/AiClient.java:621`).
pub fn is_sse_line(
    content_type_is_sse: bool,
    first_non_empty_line: Option<String>,
) -> Result<bool, String> {
    if content_type_is_sse {
        return Ok(true);
    }
    let Some(line) = first_non_empty_line.as_deref() else {
        return Ok(false);
    };
    Ok(line.starts_with("data:") || line.starts_with(':') || line.starts_with("event:"))
}

/// Port of `extractSseDataPayload` (`app-src/src/com/aissistant/app/AiClient.java:629`).
pub fn extract_sse_data_payload(line: Option<String>) -> Result<String, String> {
    let Some(raw) = line.as_deref() else {
        return Ok(String::new());
    };
    let Some(rest) = raw.strip_prefix("data:") else {
        return Ok(String::new());
    };
    Ok(java_trim(rest).to_string())
}

/// Port of `cutText` (`app-src/src/com/aissistant/app/AiClient.java:970`).
pub fn cut_text(s: Option<String>, max: i64) -> Result<String, String> {
    let Some(raw) = s else {
        return Ok(String::new());
    };
    let u16_len = raw.encode_utf16().count();
    if max < 0 {
        return Err(format!(
            "StringIndexOutOfBoundsException: Range [0, {max}) out of bounds for length {u16_len}"
        ));
    }
    let cap = max as usize;
    if u16_len <= cap {
        return Ok(raw);
    }
    let units: Vec<u16> = raw.encode_utf16().collect();
    let mut end = cap;
    if end > 0
        && (0xD800..=0xDBFF).contains(&units[end - 1])
        && (0xDC00..=0xDFFF).contains(&units[end])
    {
        end -= 1;
    }
    Ok(format!("{}...", String::from_utf16_lossy(&units[..end])))
}

/// Port of `extractEmbeddedToolCallTokens` (`app-src/src/com/aissistant/app/AiClient.java:980`).
pub fn extract_embedded_tool_call_tokens(text: Option<String>) -> Result<Vec<String>, String> {
    let mut tokens = Vec::new();
    let Some(raw) = text.as_deref() else {
        return Ok(tokens);
    };
    if !raw.contains("invoke") {
        return Ok(tokens);
    }
    for m in dsml_invoke_re().captures_iter(raw) {
        let raw_name = m.get(1).map(|g| java_trim(g.as_str())).unwrap_or("");
        let fn_name = if raw_name.eq_ignore_ascii_case("shell") {
            "run_shell"
        } else {
            raw_name
        };
        tokens.push(format!("I:{fn_name}"));
        let body = m.get(2).map(|g| g.as_str()).unwrap_or("");
        for pm in dsml_param_re().captures_iter(body) {
            let p_name = pm.get(1).map(|g| java_trim(g.as_str())).unwrap_or("");
            let p_val = pm.get(2).map(|g| java_trim(g.as_str())).unwrap_or("");
            let u16_len = p_name.encode_utf16().count();
            tokens.push(format!("P:{u16_len}:{p_name}:{p_val}"));
        }
    }
    Ok(tokens)
}

fn plain_messages_array(items: Vec<Value>) -> Vec<Value> {
    let mut out = Vec::with_capacity(items.len());
    for item in items {
        let Some(map) = item.as_object() else {
            continue;
        };
        let mut copy = Map::new();
        for (k, v) in map {
            if k == "reasoning_content" || k == "reasoning" {
                continue;
            }
            copy.insert(k.clone(), v.clone());
        }
        out.push(Value::Object(copy));
    }
    out
}

fn ensure_assistant_reasoning_content(items: Vec<Value>) -> Vec<Value> {
    let mut out = Vec::with_capacity(items.len());
    for item in items {
        let Some(mut map) = item.as_object().cloned() else {
            out.push(item);
            continue;
        };
        let role = map.get("role").and_then(Value::as_str).unwrap_or("");
        if role == "assistant" && !map.contains_key("reasoning_content") {
            map.insert(
                "reasoning_content".to_string(),
                Value::String(String::new()),
            );
        }
        out.push(Value::Object(map));
    }
    out
}

pub fn plain_messages_json(raw_json: Option<&str>) -> String {
    let raw = raw_json.unwrap_or("");
    let Ok(Value::Array(items)) = serde_json::from_str::<Value>(raw) else {
        return raw.to_string();
    };
    Value::Array(plain_messages_array(items)).to_string()
}

fn coalesce_messages_array(items: Vec<Value>) -> Vec<Value> {
    let mut out: Vec<Value> = Vec::with_capacity(items.len());
    let mut prev_is_str_user = false;
    for item in items {
        let Some(map) = item.as_object() else {
            continue;
        };
        let role = map.get("role").and_then(Value::as_str).unwrap_or("");
        let str_content = map.get("content").and_then(Value::as_str);
        if role == "user"
            && let Some(raw_content) = str_content
            && prev_is_str_user
            && let Some(Value::Object(prev_map)) = out.last_mut()
            && let Some(prev_str) = prev_map.get("content").and_then(Value::as_str)
        {
            let mut merged = java_trim(prev_str).to_string();
            let next = java_trim(raw_content);
            if !merged.is_empty() && !next.is_empty() {
                merged.push_str("\n\n");
                merged.push_str(next);
            } else if merged.is_empty() {
                merged = next.to_string();
            }
            prev_map.insert("content".to_string(), Value::String(merged));
            continue;
        }
        out.push(Value::Object(map.clone()));
        prev_is_str_user = role == "user" && str_content.is_some();
    }
    out
}

pub fn coalesce_consecutive_user_messages(raw_json: Option<&str>) -> String {
    let Some(raw) = raw_json else {
        return "[]".to_string();
    };
    let Ok(Value::Array(items)) = serde_json::from_str::<Value>(raw) else {
        return raw.to_string();
    };
    Value::Array(coalesce_messages_array(items)).to_string()
}

fn extract_message_text(val: Option<&Value>) -> String {
    match val {
        Some(Value::String(s)) => s.clone(),
        Some(Value::Array(parts)) => {
            let mut buf = String::new();
            for p in parts {
                if let Some(obj) = p.as_object() {
                    let kind = obj.get("type").and_then(Value::as_str).unwrap_or("");
                    if kind == "text"
                        && let Some(t) = obj.get("text").and_then(Value::as_str)
                    {
                        if !buf.is_empty() && !t.is_empty() {
                            buf.push('\n');
                        }
                        buf.push_str(t);
                    } else if kind == "image_url" {
                        if !buf.is_empty() {
                            buf.push('\n');
                        }
                        buf.push_str("[Image omitted: active local model is text-only]");
                    }
                }
            }
            buf
        }
        Some(Value::Null) | None => String::new(),
        Some(other) => other.to_string(),
    }
}

fn coalesce_consecutive_same_role(items: Vec<Value>, target_role: &str) -> Vec<Value> {
    let mut out: Vec<Value> = Vec::with_capacity(items.len());
    let mut prev_match = false;
    for item in items {
        let Some(map) = item.as_object() else {
            continue;
        };
        let role = map.get("role").and_then(Value::as_str).unwrap_or("");
        let str_content = map.get("content").and_then(Value::as_str);
        if role == target_role
            && let Some(raw_content) = str_content
            && prev_match
            && let Some(Value::Object(prev_map)) = out.last_mut()
            && let Some(prev_str) = prev_map.get("content").and_then(Value::as_str)
        {
            let mut merged = java_trim(prev_str).to_string();
            let next = java_trim(raw_content);
            if !merged.is_empty() && !next.is_empty() {
                merged.push_str("\n\n");
                merged.push_str(next);
            } else if merged.is_empty() {
                merged = next.to_string();
            }
            prev_map.insert("content".to_string(), Value::String(merged));
            continue;
        }
        out.push(Value::Object(map.clone()));
        prev_match = role == target_role && str_content.is_some();
    }
    out
}

fn flatten_non_tool_messages_array(items: Vec<Value>) -> Vec<Value> {
    let mut flat = Vec::with_capacity(items.len());
    for item in items {
        let Some(map) = item.as_object() else {
            continue;
        };
        let role = map.get("role").and_then(Value::as_str).unwrap_or("");
        if role == "tool" {
            let content = extract_message_text(map.get("content"));
            let trimmed = java_trim(&content);
            if !trimmed.is_empty() {
                flat.push(json!({
                    "role": "user",
                    "content": format!("[Tool output]\n{trimmed}")
                }));
            }
            continue;
        }
        let mut copy = Map::new();
        for (k, v) in map {
            if matches!(
                k.as_str(),
                "reasoning_content" | "reasoning" | "tool_calls" | "tool_call_id" | "name"
            ) {
                continue;
            }
            copy.insert(k.clone(), v.clone());
        }
        if role == "assistant" {
            let content = extract_message_text(copy.get("content"));
            if java_trim(&content).is_empty() {
                continue;
            }
            copy.insert("content".to_string(), Value::String(content));
        } else if copy.get("content").is_some_and(Value::is_array) {
            let content = extract_message_text(copy.get("content"));
            copy.insert("content".to_string(), Value::String(content));
        }
        flat.push(Value::Object(copy));
    }
    let merged_users = coalesce_messages_array(flat);
    let merged_both = coalesce_consecutive_same_role(merged_users, "assistant");
    let mut out = Vec::with_capacity(merged_both.len());
    let mut seen_non_system_user = false;
    for msg in merged_both {
        let role = msg.get("role").and_then(Value::as_str).unwrap_or("");
        if role == "system" {
            out.push(msg);
        } else if role == "assistant" && !seen_non_system_user {
            continue;
        } else {
            if role != "assistant" {
                seen_non_system_user = true;
            }
            out.push(msg);
        }
    }
    out
}

pub fn flatten_non_tool_messages(raw_json: Option<&str>) -> String {
    let Some(raw) = raw_json else {
        return "[]".to_string();
    };
    let Ok(Value::Array(items)) = serde_json::from_str::<Value>(raw) else {
        return raw.to_string();
    };
    Value::Array(flatten_non_tool_messages_array(items)).to_string()
}

pub fn has_image_parts(raw_json: Option<&str>) -> bool {
    let Some(raw) = raw_json else {
        return false;
    };
    let Ok(Value::Array(items)) = serde_json::from_str::<Value>(raw) else {
        return false;
    };
    for item in items {
        if let Some(map) = item.as_object()
            && map.get("content").is_some_and(Value::is_array)
        {
            return true;
        }
    }
    false
}

pub fn strip_image_parts(raw_json: Option<&str>) -> String {
    let raw = raw_json.unwrap_or("[]");
    let Ok(Value::Array(mut items)) = serde_json::from_str::<Value>(raw) else {
        return raw.to_string();
    };
    for item in &mut items {
        let Some(map) = item.as_object_mut() else {
            continue;
        };
        let Some(Value::Array(parts)) = map.get("content") else {
            continue;
        };
        let mut text = String::new();
        for part in parts {
            if let Some(p_obj) = part.as_object()
                && p_obj.get("type").and_then(Value::as_str) == Some("text")
                && let Some(t) = p_obj.get("text").and_then(Value::as_str)
            {
                text.push_str(t);
            }
        }
        map.insert("content".to_string(), Value::String(text));
    }
    Value::Array(items).to_string()
}

fn xml_tool_call_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?is)<tool_call>\s*([\s\S]*?)\s*</tool_call>").expect("regex"))
}

fn strip_xml_tool_calls(raw: &str) -> String {
    java_trim(&xml_tool_call_re().replace_all(raw, "")).to_string()
}

pub fn parse_embedded_tool_calls(text: Option<&str>) -> Value {
    let raw = text.unwrap_or("");
    let tokens = extract_embedded_tool_call_tokens(text.map(str::to_string)).unwrap_or_default();
    if !tokens.is_empty() {
        let mut result = Vec::new();
        let mut idx = 0i64;
        let mut current_fn: Option<String> = None;
        let mut current_args = Map::new();

        let push_call =
            |out: &mut Vec<Value>, i: i64, fn_name: String, args_map: Map<String, Value>| {
                out.push(json!({
                    "id": format!("call_dsml_{i}"),
                    "type": "function",
                    "function": {
                        "name": fn_name,
                        "arguments": Value::Object(args_map).to_string()
                    }
                }));
            };

        for token in tokens {
            if let Some(name) = token.strip_prefix("I:") {
                if let Some(prev) = current_fn.take() {
                    push_call(&mut result, idx, prev, std::mem::take(&mut current_args));
                    idx += 1;
                }
                current_fn = Some(name.to_string());
                current_args = Map::new();
            } else if let Some(rest) = token.strip_prefix("P:")
                && current_fn.is_some()
                && let Some((len_str, after_len)) = rest.split_once(':')
                && let Ok(key_len) = len_str.parse::<usize>()
            {
                let units: Vec<u16> = after_len.encode_utf16().collect();
                if key_len < units.len() && units[key_len] == u16::from(b':') {
                    let key = String::from_utf16_lossy(&units[..key_len]);
                    let val = String::from_utf16_lossy(&units[key_len + 1..]);
                    current_args.insert(key, Value::String(val));
                }
            }
        }
        if let Some(last) = current_fn {
            push_call(&mut result, idx, last, current_args);
        }
        return Value::Array(result);
    }

    if !raw.contains("<tool_call>") && !raw.contains("<TOOL_CALL>") {
        return Value::Array(Vec::new());
    }
    let mut xml_calls = Vec::new();
    for (idx, cap) in xml_tool_call_re().captures_iter(raw).enumerate() {
        let body = java_trim(cap.get(1).map_or("", |m| m.as_str()));
        if body.is_empty() {
            continue;
        }
        let Ok(parsed) = serde_json::from_str::<Value>(body) else {
            continue;
        };
        let Some(obj) = parsed.as_object() else {
            continue;
        };
        let name = obj
            .get("name")
            .or_else(|| obj.get("tool"))
            .and_then(Value::as_str)
            .map(java_trim)
            .unwrap_or("");
        if name.is_empty() {
            continue;
        }
        let args_str = match obj.get("arguments") {
            Some(Value::String(s)) => s.clone(),
            Some(Value::Object(m)) => Value::Object(m.clone()).to_string(),
            _ => "{}".to_string(),
        };
        xml_calls.push(json!({
            "id": format!("call_xml_{idx}"),
            "type": "function",
            "function": {
                "name": name,
                "arguments": args_str
            }
        }));
    }
    Value::Array(xml_calls)
}

pub fn build_request_body(spec: &Value) -> Value {
    let model = spec.get("model").and_then(Value::as_str).unwrap_or("");
    let minimal = spec
        .get("minimal")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let require_reasoning = spec
        .get("require_reasoning_content")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let use_prefill = spec
        .get("use_prefill")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let temperature = spec
        .get("temperature")
        .and_then(Value::as_f64)
        .unwrap_or(0.0);
    let thinking = spec.get("thinking").and_then(Value::as_i64).unwrap_or(-1);
    let max_tokens = spec.get("max_tokens").and_then(Value::as_i64).unwrap_or(0);
    let is_local_llama = spec
        .get("is_local_llama")
        .and_then(Value::as_bool)
        .unwrap_or(false);

    let mut used_prefill = false;
    let raw_msgs = spec
        .get("messages")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let mut outbound = raw_msgs;
    if use_prefill && spec.get("messages").is_some_and(Value::is_array) {
        outbound.push(json!({"role": "assistant", "content": PREFILL_EXECUTING}));
        used_prefill = true;
    }
    let cleaned = if minimal {
        plain_messages_array(outbound)
    } else if thinking > 0 || require_reasoning {
        ensure_assistant_reasoning_content(outbound)
    } else {
        outbound
    };
    let final_msgs = coalesce_messages_array(cleaned);

    let mut body = Map::new();
    body.insert(
        "model".to_string(),
        Value::String(java_trim(model).to_string()),
    );
    body.insert("messages".to_string(), Value::Array(final_msgs));
    body.insert("temperature".to_string(), json!(temperature));
    if max_tokens > 0 {
        body.insert("max_tokens".to_string(), json!(max_tokens));
    }
    body.insert("stream".to_string(), Value::Bool(true));
    if !minimal {
        body.insert("stream_options".to_string(), json!({"include_usage": true}));
    }
    if !minimal && thinking == 0 {
        body.insert("thinking".to_string(), json!({"type": "disabled"}));
        if is_local_llama {
            body.insert(
                "chat_template_kwargs".to_string(),
                json!({"enable_thinking": false}),
            );
        }
    } else if !minimal && thinking == 1 {
        body.insert(
            "reasoning_effort".to_string(),
            Value::String("low".to_string()),
        );
        if is_local_llama {
            body.insert(
                "chat_template_kwargs".to_string(),
                json!({"enable_thinking": true}),
            );
        }
    } else if !minimal && thinking == 2 {
        body.insert(
            "reasoning_effort".to_string(),
            Value::String("high".to_string()),
        );
        if is_local_llama {
            body.insert(
                "chat_template_kwargs".to_string(),
                json!({"enable_thinking": true}),
            );
        }
    }
    if !used_prefill
        && let Some(tools) = spec.get("tools").and_then(Value::as_array)
        && !tools.is_empty()
    {
        body.insert("tools".to_string(), Value::Array(tools.clone()));
        body.insert("tool_choice".to_string(), Value::String("auto".to_string()));
    }

    json!({
        "body": Value::Object(body).to_string(),
        "used_prefill": used_prefill
    })
}

pub fn sse_new() -> i64 {
    let h = NEXT_SSE_HANDLE.fetch_add(1, Ordering::Relaxed);
    if let Ok(mut g) = sse_map().lock() {
        g.insert(h, SseState::default());
    }
    h
}

fn extract_cache_hit_tokens(usage: &Map<String, Value>) -> Option<i64> {
    if let Some(v) = usage.get("prompt_cache_hit_tokens").and_then(Value::as_i64) {
        return Some(v);
    }
    if let Some(v) = usage
        .get("prompt_tokens_details")
        .and_then(Value::as_object)
        .and_then(|d| d.get("cached_tokens"))
        .and_then(Value::as_i64)
    {
        return Some(v);
    }
    usage.get("cache_read_input_tokens").and_then(Value::as_i64)
}

pub fn sse_feed(handle: i64, chunk_text: &str) -> Value {
    let Ok(chunk) = serde_json::from_str::<Value>(chunk_text) else {
        return json!({"ok": false, "error": "invalid stream frame; no commands were executed"});
    };
    if let Some(err_val) = chunk.get("error") {
        let error_body = match err_val {
            Value::String(s) => s.clone(),
            other => other.to_string(),
        };
        let cut_err = cut_text(Some(error_body.clone()), 600).unwrap_or_default();
        return json!({
            "ok": false,
            "error": format!("provider stream error: {cut_err}"),
            "error_body": error_body
        });
    }

    let Ok(mut g) = sse_map().lock() else {
        return json!({"ok": false, "error": "sse state lock error"});
    };
    let st = g.entry(handle).or_default();

    let mut usage_logged = false;
    if let Some(usage) = chunk.get("usage").and_then(Value::as_object) {
        st.prompt_tokens = usage
            .get("prompt_tokens")
            .and_then(Value::as_i64)
            .unwrap_or(st.prompt_tokens);
        st.completion_tokens = usage
            .get("completion_tokens")
            .and_then(Value::as_i64)
            .unwrap_or(st.completion_tokens);
        if let Some(hit) = extract_cache_hit_tokens(usage) {
            st.cache_hit_tokens = hit;
        }
        usage_logged = true;
    }
    if let Some(timings) = chunk.get("timings").and_then(Value::as_object) {
        if let Some(tps) = timings
            .get("predicted_per_second")
            .and_then(Value::as_f64)
            .filter(|&v| v > 0.0)
        {
            st.tokens_per_second = tps;
        }
        if st.prompt_tokens == 0 {
            st.prompt_tokens = timings.get("prompt_n").and_then(Value::as_i64).unwrap_or(0);
        }
        if st.completion_tokens == 0 {
            st.completion_tokens = timings
                .get("predicted_n")
                .and_then(Value::as_i64)
                .unwrap_or(0);
        }
    }

    let mut emit_delta = false;
    if let Some(choices) = chunk.get("choices").and_then(Value::as_array)
        && let Some(choice) = choices.first().and_then(Value::as_object)
    {
        if let Some(fr) = choice.get("finish_reason").and_then(Value::as_str) {
            st.finish_reason = fr.to_string();
        }
        if let Some(delta) = choice.get("delta").and_then(Value::as_object) {
            let piece = delta.get("content").and_then(Value::as_str).unwrap_or("");
            let think = delta
                .get("reasoning_content")
                .and_then(Value::as_str)
                .unwrap_or("");
            if !piece.is_empty() {
                st.content.push_str(piece);
            }
            if !think.is_empty() {
                st.reasoning.push_str(think);
            }
            if !piece.is_empty() || !think.is_empty() {
                st.response_started = true;
                emit_delta = true;
            }
            if let Some(tcs) = delta.get("tool_calls").and_then(Value::as_array) {
                if !tcs.is_empty() {
                    st.response_started = true;
                }
                for d in tcs {
                    let Some(d_obj) = d.as_object() else {
                        continue;
                    };
                    let idx = d_obj.get("index").and_then(Value::as_i64).unwrap_or(0);
                    let id0 = d_obj.get("id").and_then(Value::as_str).unwrap_or("");
                    let acc = st.calls.entry(idx).or_insert_with(|| {
                        json!({
                            "id": if id0.is_empty() { format!("call_{idx}") } else { id0.to_string() },
                            "type": "function",
                            "function": {"name": "", "arguments": ""}
                        })
                    });
                    if !id0.is_empty()
                        && let Some(acc_obj) = acc.as_object_mut()
                    {
                        acc_obj.insert("id".to_string(), Value::String(id0.to_string()));
                    }
                    if let Some(dfn) = d_obj.get("function").and_then(Value::as_object)
                        && let Some(acc_obj) = acc.as_object_mut()
                    {
                        let afn_val = acc_obj
                            .entry("function")
                            .or_insert_with(|| json!({"name": "", "arguments": ""}));
                        if let Some(afn) = afn_val.as_object_mut() {
                            if let Some(nv) = dfn.get("name").and_then(Value::as_str) {
                                let cur = afn.get("name").and_then(Value::as_str).unwrap_or("");
                                if cur.is_empty() {
                                    afn.insert("name".to_string(), Value::String(nv.to_string()));
                                }
                            }
                            if let Some(av) = dfn.get("arguments").and_then(Value::as_str) {
                                let cur =
                                    afn.get("arguments").and_then(Value::as_str).unwrap_or("");
                                afn.insert(
                                    "arguments".to_string(),
                                    Value::String(format!("{cur}{av}")),
                                );
                            }
                        }
                    }
                }
            }
        }
    }

    json!({
        "ok": true,
        "response_started": st.response_started,
        "emit_delta": emit_delta,
        "content": if emit_delta { st.content.clone() } else { String::new() },
        "reasoning": if emit_delta { st.reasoning.clone() } else { String::new() },
        "usage_logged": usage_logged,
        "prompt_tokens": st.prompt_tokens,
        "completion_tokens": st.completion_tokens,
        "cache_hit_tokens": st.cache_hit_tokens,
        "tokens_per_second": st.tokens_per_second
    })
}

pub fn sse_finish(handle: i64, done: bool) -> Value {
    let st = sse_map()
        .lock()
        .ok()
        .and_then(|mut g| g.remove(&handle))
        .unwrap_or_default();

    let mut arr: Vec<Value> = st.calls.values().cloned().collect();
    let mut visible_text = st.content.clone();
    if arr.is_empty()
        && (st.content.contains("invoke")
            || st.content.contains("<tool_call>")
            || st.content.contains("<TOOL_CALL>"))
        && let Value::Array(parsed) = parse_embedded_tool_calls(Some(&st.content))
    {
        if !parsed.is_empty()
            && (st.content.contains("<tool_call>") || st.content.contains("<TOOL_CALL>"))
        {
            visible_text = strip_xml_tool_calls(&visible_text);
        }
        arr = parsed;
    }

    if !arr.is_empty() {
        let has_truncated_args = st.finish_reason == "length"
            && arr.iter().any(|tc| {
                let args = tc
                    .pointer("/function/arguments")
                    .and_then(Value::as_str)
                    .map(java_trim)
                    .unwrap_or("");
                !args.is_empty() && serde_json::from_str::<Value>(args).is_err()
            });
        if has_truncated_args {
            return json!({
                "ok": false,
                "response_started": st.response_started,
                "finish_reason": st.finish_reason,
                "error": "incomplete model response (length); no commands were executed",
                "prompt_tokens": st.prompt_tokens,
                "completion_tokens": st.completion_tokens,
                "cache_hit_tokens": st.cache_hit_tokens,
                "tokens_per_second": st.tokens_per_second
            });
        }
        return json!({
            "ok": true,
            "response_started": st.response_started,
            "finish_reason": st.finish_reason,
            "text": visible_text,
            "reasoning": st.reasoning,
            "tool_calls": arr,
            "prompt_tokens": st.prompt_tokens,
            "completion_tokens": st.completion_tokens,
            "cache_hit_tokens": st.cache_hit_tokens,
            "tokens_per_second": st.tokens_per_second
        });
    }
    if (!done && st.finish_reason.is_empty())
        || (st.finish_reason == "length" && st.content.is_empty())
        || st.finish_reason == "content_filter"
    {
        let reason = if st.finish_reason.is_empty() {
            "stream disconnected"
        } else {
            &st.finish_reason
        };
        return json!({
            "ok": false,
            "response_started": st.response_started,
            "finish_reason": st.finish_reason,
            "error": format!("incomplete model response ({reason}); no commands were executed"),
            "prompt_tokens": st.prompt_tokens,
            "completion_tokens": st.completion_tokens,
            "cache_hit_tokens": st.cache_hit_tokens,
            "tokens_per_second": st.tokens_per_second
        });
    }
    if st.content.is_empty() && st.calls.is_empty() {
        return json!({
            "ok": false,
            "response_started": st.response_started,
            "finish_reason": st.finish_reason,
            "error": "empty model response; no commands were executed",
            "prompt_tokens": st.prompt_tokens,
            "completion_tokens": st.completion_tokens,
            "cache_hit_tokens": st.cache_hit_tokens,
            "tokens_per_second": st.tokens_per_second
        });
    }
    json!({
        "ok": true,
        "response_started": st.response_started,
        "finish_reason": st.finish_reason,
        "text": st.content,
        "reasoning": st.reasoning,
        "tool_calls": arr,
        "prompt_tokens": st.prompt_tokens,
        "completion_tokens": st.completion_tokens,
        "cache_hit_tokens": st.cache_hit_tokens,
        "tokens_per_second": st.tokens_per_second
    })
}

pub fn parse_non_stream_response(raw_text: &str) -> Value {
    let Ok(resp) = serde_json::from_str::<Value>(raw_text) else {
        let snippet = cut_text(Some(raw_text.to_string()), 400).unwrap_or_default();
        return json!({"ok": false, "error": format!("unexpected response: {snippet}")});
    };
    if let Some(err_val) = resp.get("error") {
        let error_body = match err_val {
            Value::String(s) => s.clone(),
            other => other.to_string(),
        };
        let cut_err = cut_text(Some(error_body.clone()), 600).unwrap_or_default();
        return json!({
            "ok": false,
            "error": format!("provider error: {cut_err}"),
            "error_body": error_body
        });
    }

    let mut message: Option<&Value> = None;
    let mut finish_reason = String::new();
    if let Some(choices) = resp.get("choices").and_then(Value::as_array)
        && let Some(c0) = choices.first()
    {
        let finish = c0
            .get("finish_reason")
            .and_then(Value::as_str)
            .unwrap_or("");
        finish_reason = finish.to_string();
        if finish == "content_filter" {
            return json!({"ok": false, "finish_reason": finish_reason, "error": format!("incomplete model response ({finish}); no commands were executed")});
        }
        message = c0.get("message").filter(|v| v.is_object());
        if message.is_none()
            && let Some(plain) = c0.get("text").and_then(Value::as_str)
            && !plain.is_empty()
        {
            return json!({"ok": true, "finish_reason": finish_reason, "text": plain});
        }
    }

    let Some(msg) = message else {
        let snippet = cut_text(Some(raw_text.to_string()), 400).unwrap_or_default();
        return json!({"ok": false, "error": format!("unexpected response: {snippet}")});
    };

    let text = msg
        .get("content")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let reasoning = msg
        .get("reasoning_content")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let calls_arr = if let Some(tc) = msg
        .get("tool_calls")
        .and_then(Value::as_array)
        .filter(|a| !a.is_empty())
    {
        Value::Array(tc.clone())
    } else if text.contains("invoke") {
        parse_embedded_tool_calls(Some(&text))
    } else {
        Value::Null
    };

    let mut prompt_tokens = 0i64;
    let mut completion_tokens = 0i64;
    let mut cache_hit_tokens = 0i64;
    let mut tokens_per_second = 0.0f64;
    if let Some(usage) = resp.get("usage").and_then(Value::as_object) {
        prompt_tokens = usage
            .get("prompt_tokens")
            .and_then(Value::as_i64)
            .unwrap_or(0);
        completion_tokens = usage
            .get("completion_tokens")
            .and_then(Value::as_i64)
            .unwrap_or(0);
        if let Some(hit) = extract_cache_hit_tokens(usage) {
            cache_hit_tokens = hit;
        }
    }
    if let Some(timings) = resp.get("timings").and_then(Value::as_object) {
        if let Some(tps) = timings
            .get("predicted_per_second")
            .and_then(Value::as_f64)
            .filter(|&v| v > 0.0)
        {
            tokens_per_second = tps;
        }
        if prompt_tokens == 0 {
            prompt_tokens = timings.get("prompt_n").and_then(Value::as_i64).unwrap_or(0);
        }
        if completion_tokens == 0 {
            completion_tokens = timings
                .get("predicted_n")
                .and_then(Value::as_i64)
                .unwrap_or(0);
        }
    }

    json!({
        "ok": true,
        "finish_reason": finish_reason,
        "text": text,
        "reasoning": reasoning,
        "tool_calls": calls_arr,
        "prompt_tokens": prompt_tokens,
        "completion_tokens": completion_tokens,
        "cache_hit_tokens": cache_hit_tokens,
        "tokens_per_second": tokens_per_second
    })
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "prefillExecutingText" => {
            let out = prefill_executing_text()?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "stripPrefillPrefix" => {
            let out = strip_prefill_prefix(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "chatCompletionsUrl" => {
            let out = chat_completions_url(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "probeUrl" => {
            let out = probe_url(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isSseLine" => {
            let out = is_sse_line(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "extractSseDataPayload" => {
            let out = extract_sse_data_payload(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "cutText" => {
            let out = cut_text(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "extractEmbeddedToolCallTokens" => {
            let out = extract_embedded_tool_call_tokens(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "coalesceConsecutiveUserMessages" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(coalesce_consecutive_user_messages(
                raw.as_deref(),
            )))
        }
        "flattenNonToolMessages" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(flatten_non_tool_messages(raw.as_deref())))
        }
        "hasImageParts" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::Bool(has_image_parts(raw.as_deref())))
        }
        "stripImageParts" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(strip_image_parts(raw.as_deref())))
        }
        "parseEmbeddedToolCalls" => {
            let txt: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                parse_embedded_tool_calls(txt.as_deref()).to_string(),
            ))
        }
        "buildRequestBody" => {
            let spec_raw: Option<String> = crate::codec::arg(args, 0)?;
            let spec: Value = spec_raw
                .as_deref()
                .and_then(|s| serde_json::from_str(s).ok())
                .unwrap_or_else(|| json!({}));
            Ok(Value::String(build_request_body(&spec).to_string()))
        }
        "sseNew" => Ok(Value::Number(sse_new().into())),
        "sseFeed" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let chunk: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                sse_feed(h, chunk.as_deref().unwrap_or("")).to_string(),
            ))
        }
        "sseFinish" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let done: bool = crate::codec::arg(args, 1)?;
            Ok(Value::String(sse_finish(h, done).to_string()))
        }
        "parseNonStreamResponse" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                parse_non_stream_response(raw.as_deref().unwrap_or("")).to_string(),
            ))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preserves_prefill_and_dsml_extraction() {
        assert_eq!(prefill_executing_text().unwrap(), "Executing. Step 1 - ");
        assert_eq!(
            strip_prefill_prefix(Some("Executing. Step 1 - ok".into())).unwrap(),
            "ok"
        );
        let tokens = extract_embedded_tool_call_tokens(Some(
            "<｜｜DSML｜｜ invoke name=\"SHELL\"><｜｜DSML｜｜ parameter name=\"command\">id</｜｜DSML｜｜ parameter></｜｜DSML｜｜ invoke>".into(),
        ))
        .unwrap();
        assert_eq!(tokens, vec!["I:run_shell", "P:7:command:id"]);

        let calls = parse_embedded_tool_calls(Some(
            "<｜｜DSML｜｜ invoke name=\"SHELL\"><｜｜DSML｜｜ parameter name=\"command\">id</｜｜DSML｜｜ parameter></｜｜DSML｜｜ invoke>",
        ));
        assert_eq!(calls[0]["function"]["name"], "run_shell");

        let merged = coalesce_consecutive_user_messages(Some(
            r#"[{"role":"user","content":"one"},{"role":"user","content":"two"}]"#,
        ));
        assert!(merged.contains("one\\n\\ntwo"));

        let h = sse_new();
        let f = sse_feed(
            h,
            r#"{"choices":[{"delta":{"content":"hi"}}],"usage":{"prompt_tokens":3,"completion_tokens":1}}"#,
        );
        assert!(f["emit_delta"].as_bool().unwrap());
        let done = sse_finish(h, true);
        assert!(done["ok"].as_bool().unwrap());
        assert_eq!(done["text"], "hi");

        let flattened_raw = flatten_non_tool_messages(Some(
            r#"[
                {"role":"system","content":"You are helpful."},
                {"role":"user","content":"lu bisa apa saja"},
                {"role":"assistant","content":"","tool_calls":[{"id":"c1","type":"function","function":{"name":"list_capabilities","arguments":"{}"}}],"reasoning_content":"think"},
                {"role":"tool","tool_call_id":"c1","content":"Capability catalog: 93 skills"},
                {"role":"user","content":"pushback"}
            ]"#,
        ));
        let flattened: Value = serde_json::from_str(&flattened_raw).unwrap();
        let arr = flattened.as_array().unwrap();
        assert_eq!(arr.len(), 2);
        assert_eq!(arr[0]["role"], "system");
        assert_eq!(arr[1]["role"], "user");
        let user_text = arr[1]["content"].as_str().unwrap();
        assert!(user_text.contains("lu bisa apa saja"));
        assert!(user_text.contains("[Tool output]\nCapability catalog: 93 skills"));
        assert!(user_text.contains("pushback"));
        assert!(!flattened_raw.contains("tool_calls"));
        assert!(!flattened_raw.contains("\"role\":\"tool\""));

        // Multi-provider cache telemetry + finish_reason exposure
        let h_openai = sse_new();
        let _ = sse_feed(
            h_openai,
            r#"{"choices":[{"delta":{"content":"partial"},"finish_reason":"length"}],"usage":{"prompt_tokens":100,"completion_tokens":12,"prompt_tokens_details":{"cached_tokens":64}}}"#,
        );
        let res_len = sse_finish(h_openai, true);
        assert_eq!(res_len["ok"], true);
        assert_eq!(res_len["finish_reason"], "length");
        assert_eq!(res_len["cache_hit_tokens"], 64);

        let h_anth = sse_new();
        let _ = sse_feed(
            h_anth,
            r#"{"choices":[{"delta":{},"finish_reason":"length"}],"usage":{"prompt_tokens":50,"completion_tokens":0,"cache_read_input_tokens":32}}"#,
        );
        let res_empty_len = sse_finish(h_anth, true);
        assert_eq!(res_empty_len["ok"], false);
        assert_eq!(res_empty_len["finish_reason"], "length");
        assert_eq!(res_empty_len["cache_hit_tokens"], 32);
    }

    #[test]
    fn build_request_body_backfills_reasoning_content_when_thinking_enabled() {
        let spec = json!({
            "model": "deepseek-flash",
            "thinking": 2,
            "temperature": 0.0,
            "messages": [
                {"role": "user", "content": "hi"},
                {"role": "assistant", "content": "step1", "tool_calls": [{"id": "c1"}]},
                {"role": "tool", "tool_call_id": "c1", "content": "ok"},
                {"role": "assistant", "content": "step2", "reasoning_content": "kept"}
            ]
        });
        let built = build_request_body(&spec);
        let body: Value = serde_json::from_str(built["body"].as_str().unwrap()).unwrap();
        let msgs = body["messages"].as_array().unwrap();
        assert_eq!(msgs[1]["reasoning_content"], "");
        assert_eq!(msgs[3]["reasoning_content"], "kept");

        let retry_spec = json!({
            "model": "deepseek-flash",
            "thinking": 0,
            "require_reasoning_content": true,
            "messages": [
                {"role": "assistant", "content": "prev"}
            ]
        });
        let retry_body: Value =
            serde_json::from_str(build_request_body(&retry_spec)["body"].as_str().unwrap())
                .unwrap();
        assert_eq!(retry_body["messages"][0]["reasoning_content"], "");

        let minimal_spec = json!({
            "model": "plain",
            "thinking": 2,
            "minimal": true,
            "require_reasoning_content": true,
            "messages": [
                {"role": "assistant", "content": "prev", "reasoning_content": "drop-me"}
            ]
        });
        let minimal_body: Value =
            serde_json::from_str(build_request_body(&minimal_spec)["body"].as_str().unwrap())
                .unwrap();
        assert!(
            minimal_body["messages"][0]
                .get("reasoning_content")
                .is_none()
        );

        let local_off = json!({
            "model": "local",
            "thinking": 0,
            "is_local_llama": true,
            "messages": [{"role": "user", "content": "hi"}]
        });
        let local_off_body: Value =
            serde_json::from_str(build_request_body(&local_off)["body"].as_str().unwrap()).unwrap();
        assert_eq!(
            local_off_body["chat_template_kwargs"]["enable_thinking"],
            false
        );

        let local_on = json!({
            "model": "local",
            "thinking": 2,
            "is_local_llama": true,
            "messages": [{"role": "user", "content": "hi"}]
        });
        let local_on_body: Value =
            serde_json::from_str(build_request_body(&local_on)["body"].as_str().unwrap()).unwrap();
        assert_eq!(
            local_on_body["chat_template_kwargs"]["enable_thinking"],
            true
        );

        let cloud_off = json!({
            "model": "deepseek-chat",
            "thinking": 0,
            "messages": [{"role": "user", "content": "hi"}]
        });
        let cloud_off_body: Value =
            serde_json::from_str(build_request_body(&cloud_off)["body"].as_str().unwrap()).unwrap();
        assert!(cloud_off_body.get("chat_template_kwargs").is_none());

        let flat_input = json!([
            {"role": "user", "content": [
                {"type": "text", "text": "cek foto ini"},
                {"type": "image_url", "image_url": {"url": "data:image/jpeg;base64,AAAA"}}
            ]},
            {"role": "assistant", "content": "siap", "reasoning_content": "cloud think"}
        ]);
        let flat_out = flatten_non_tool_messages_array(flat_input.as_array().unwrap().clone());
        let user_content = flat_out[0]["content"].as_str().unwrap();
        assert!(user_content.contains("cek foto ini"));
        assert!(user_content.contains("Image omitted"));
        assert!(!user_content.contains("AAAA"));
        assert!(flat_out[1].get("reasoning_content").is_none());

        let h_trunc = sse_new();
        sse_feed(
            h_trunc,
            r#"{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"read_file","arguments":"{\"path\":\"broken"}}]},"finish_reason":null}]}"#,
        );
        sse_feed(
            h_trunc,
            r#"{"choices":[{"delta":{},"finish_reason":"length"}]}"#,
        );
        let trunc_res = sse_finish(h_trunc, true);
        assert_eq!(trunc_res["ok"], false);
        assert_eq!(trunc_res["finish_reason"], "length");

        let h_xml = sse_new();
        sse_feed(
            h_xml,
            r#"{"choices":[{"delta":{"content":"Oke saya cek.\n<tool_call>\n{\"name\":\"read_file\",\"arguments\":{\"path\":\"a.txt\"}}\n</tool_call>"},"finish_reason":"stop"}]}"#,
        );
        let xml_res = sse_finish(h_xml, true);
        assert_eq!(xml_res["ok"], true);
        assert_eq!(xml_res["tool_calls"][0]["function"]["name"], "read_file");
        assert_eq!(xml_res["text"], "Oke saya cek.");
    }
}

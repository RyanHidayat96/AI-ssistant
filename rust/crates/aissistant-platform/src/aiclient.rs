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
    thinking_signature: String,
    finish_reason: String,
    prompt_tokens: i64,
    completion_tokens: i64,
    cache_hit_tokens: i64,
    tokens_per_second: f64,
    response_started: bool,
    calls: BTreeMap<i64, Value>,
}

const DEFAULT_ANTHROPIC_MAX_TOKENS: i64 = 8192;

static NEXT_SSE_HANDLE: AtomicI64 = AtomicI64::new(1);
static SSE_STATES: OnceLock<Mutex<HashMap<i64, SseState>>> = OnceLock::new();

fn sse_map() -> &'static Mutex<HashMap<i64, SseState>> {
    SSE_STATES.get_or_init(|| Mutex::new(HashMap::new()))
}

const PREFILL_EXECUTING: &str = "Executing. Step 1 - ";

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

/// Strips control, zero-width, non-ASCII characters, whitespace, and repeated leading `Bearer ` prefixes.
pub fn sanitize_api_key(raw: Option<String>) -> Result<String, String> {
    let cleaned: String = raw
        .unwrap_or_default()
        .chars()
        .filter(|&c| {
            c.is_ascii()
                && !c.is_control()
                && !matches!(
                    c,
                    '\u{200B}' | '\u{200C}' | '\u{200D}' | '\u{2060}' | '\u{FEFF}'
                )
        })
        .collect();
    let mut key = java_trim(&cleaned);
    loop {
        if key.len() >= 7 && key[..7].eq_ignore_ascii_case("bearer ") {
            key = java_trim(&key[7..]);
        } else {
            break;
        }
    }
    Ok(key.to_string())
}

/// Returns true when an Anthropic-format endpoint/credential should default to `Authorization: Bearer`.
pub fn anthropic_prefers_bearer(
    base_url: Option<String>,
    api_key: Option<String>,
) -> Result<bool, String> {
    let key = sanitize_api_key(api_key)?;
    let key_low = key.to_ascii_lowercase();
    if key_low.starts_with("sk-ant-oat") || key_low.starts_with("eyj") {
        return Ok(true);
    }
    let base = normalize_base_url(base_url.as_deref()).to_ascii_lowercase();
    Ok(base.contains("minimax")
        || base.contains(".azure.")
        || base.contains("foundry.azure")
        || base.contains("nousresearch")
        || base.contains("commandcode"))
}

fn strip_model_prefix(model: &str) -> String {
    let trimmed = java_trim(model).to_ascii_lowercase();
    if let Some((_, tail)) = trimmed.rsplit_once('/') {
        tail.to_string()
    } else {
        trimmed
    }
}

fn is_claude_model(model: &str) -> bool {
    let base = strip_model_prefix(model);
    base.starts_with("claude-") || base.contains("claude-")
}

fn is_legacy_manual_claude(model: &str) -> bool {
    let base = strip_model_prefix(model);
    if base.starts_with("claude-3") {
        return true;
    }
    if matches!(
        base.as_str(),
        "claude-sonnet-4" | "claude-opus-4" | "claude-haiku-4"
    ) {
        return true;
    }
    const LEGACY_PATTERNS: &[&str] = &[
        "claude-opus-4-0",
        "claude-opus-4.0",
        "claude-opus-4-1",
        "claude-opus-4.1",
        "claude-opus-4-5",
        "claude-opus-4.5",
        "claude-opus-4-2025",
        "claude-sonnet-4-0",
        "claude-sonnet-4.0",
        "claude-sonnet-4-5",
        "claude-sonnet-4.5",
        "claude-sonnet-4-2025",
        "claude-haiku-4-5",
        "claude-haiku-4.5",
        "claude-haiku-4-2025",
    ];
    LEGACY_PATTERNS.iter().any(|p| base.contains(p))
}

fn is_modern_claude(model: &str) -> bool {
    is_claude_model(model) && !is_legacy_manual_claude(model)
}

fn claude_forbids_sampling_params(model: &str) -> bool {
    if !is_claude_model(model) {
        return false;
    }
    let base = strip_model_prefix(model);
    base.contains("4-7")
        || base.contains("4.7")
        || base.contains("-5-")
        || base.contains("-5.")
        || base.ends_with("-5")
        || base.contains("mythos")
}

fn is_openai_reasoning_model(model: &str) -> bool {
    let base = strip_model_prefix(model);
    base.starts_with("o1")
        || base.starts_with("o3")
        || base.starts_with("o4")
        || base.starts_with("gpt-5")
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

/// Normalizes provider wire format (`"openai"` or `"anthropic"`), inferring from `base_url` when empty.
pub fn normalize_api_format(api_format: Option<&str>, base_url: Option<&str>) -> String {
    let raw = api_format.map(java_trim).unwrap_or("").to_ascii_lowercase();
    if matches!(
        raw.as_str(),
        "anthropic" | "anthropic-compatible" | "anthropic_compatible" | "messages"
    ) {
        return "anthropic".to_string();
    }
    if matches!(
        raw.as_str(),
        "openai" | "openai-compatible" | "openai_compatible"
    ) {
        return "openai".to_string();
    }
    let low = normalize_base_url(base_url).to_ascii_lowercase();
    if (low.ends_with("/messages") && !low.ends_with("/chat/completions"))
        || low.contains("://api.anthropic.com")
        || low.starts_with("api.anthropic.com")
    {
        "anthropic".to_string()
    } else {
        "openai".to_string()
    }
}

fn ends_with_version_segment(base: &str) -> bool {
    let Some((_, tail)) = base.rsplit_once('/') else {
        return false;
    };
    tail.starts_with('v') && tail.len() >= 2 && tail[1..].bytes().all(|b| b.is_ascii_digit())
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

/// Resolves the chat/messages endpoint URL for the given wire format (`"openai"` or `"anthropic"`).
pub fn endpoint_url(
    base_url: Option<String>,
    api_format: Option<String>,
) -> Result<String, String> {
    let fmt = normalize_api_format(api_format.as_deref(), base_url.as_deref());
    if fmt != "anthropic" {
        return chat_completions_url(base_url);
    }
    let mut base = normalize_base_url(base_url.as_deref());
    if let Some(stripped) = base.strip_suffix("/chat/completions") {
        base = stripped.to_string();
    }
    if base.ends_with("/messages") {
        Ok(base)
    } else if base.is_empty() {
        Ok("/v1/messages".to_string())
    } else if ends_with_version_segment(&base) {
        Ok(format!("{base}/messages"))
    } else {
        Ok(format!("{base}/v1/messages"))
    }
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

/// Format-aware probe URL (`POST .../messages` or `.../chat/completions` for model checks, `GET .../models` for provider checks).
pub fn probe_url_for_format(
    base_url: Option<String>,
    check_model: bool,
    api_format: Option<String>,
) -> Result<String, String> {
    let fmt = normalize_api_format(api_format.as_deref(), base_url.as_deref());
    if fmt != "anthropic" {
        return probe_url(base_url, check_model);
    }
    let messages_url = endpoint_url(base_url, Some("anthropic".to_string()))?;
    if check_model {
        Ok(messages_url)
    } else {
        let root = messages_url
            .strip_suffix("/messages")
            .unwrap_or(&messages_url);
        Ok(format!("{root}/models"))
    }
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
            if k == "reasoning_content"
                || k == "reasoning"
                || k == "reasoning_details"
                || k == "thinking_signature"
            {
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

fn extract_anthropic_text(val: Option<&Value>) -> String {
    match val {
        Some(Value::String(s)) => s.clone(),
        Some(Value::Array(parts)) => {
            let mut buf = String::new();
            for p in parts {
                if let Some(obj) = p.as_object()
                    && obj.get("type").and_then(Value::as_str) == Some("text")
                    && let Some(t) = obj.get("text").and_then(Value::as_str)
                {
                    if !buf.is_empty() && !t.is_empty() {
                        buf.push('\n');
                    }
                    buf.push_str(t);
                }
            }
            buf
        }
        Some(Value::Null) | None => String::new(),
        Some(other) => other.to_string(),
    }
}

fn convert_image_part_to_anthropic(part: &Map<String, Value>) -> Option<Value> {
    let url = part
        .get("image_url")
        .and_then(Value::as_object)
        .and_then(|u| u.get("url"))
        .and_then(Value::as_str)
        .map(java_trim)
        .unwrap_or("");
    if url.is_empty() {
        return None;
    }
    if let Some(rest) = url.strip_prefix("data:")
        && let Some((header, b64)) = rest.split_once(',')
    {
        let media_type = header
            .split(';')
            .next()
            .map(java_trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("image/png");
        let clean_b64: String = b64.chars().filter(|c| !c.is_whitespace()).collect();
        if !clean_b64.is_empty() {
            return Some(json!({
                "type": "image",
                "source": {
                    "type": "base64",
                    "media_type": media_type,
                    "data": clean_b64
                }
            }));
        }
    }
    if url.starts_with("http://") || url.starts_with("https://") {
        return Some(json!({
            "type": "image",
            "source": {
                "type": "url",
                "url": url
            }
        }));
    }
    None
}

fn append_anthropic_role_blocks(
    out: &mut Vec<(String, Vec<Value>)>,
    role: &str,
    mut blocks: Vec<Value>,
) {
    if blocks.is_empty() {
        return;
    }
    if let Some((last_role, last_blocks)) = out.last_mut()
        && last_role == role
    {
        last_blocks.append(&mut blocks);
        return;
    }
    out.push((role.to_string(), blocks));
}

fn build_anthropic_request_body(spec: &Value) -> Value {
    let model = spec.get("model").and_then(Value::as_str).unwrap_or("");
    let minimal = spec
        .get("minimal")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let omit_thinking = spec
        .get("omit_thinking")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let use_adaptive_thinking = spec
        .get("use_adaptive_thinking")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let omit_temperature = spec
        .get("omit_temperature")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let omit_reasoning_replay = spec
        .get("omit_reasoning_replay")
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
    let raw_max_tokens = spec.get("max_tokens").and_then(Value::as_i64).unwrap_or(0);

    let mut raw_msgs = spec
        .get("messages")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let allow_prefill = use_prefill
        && !minimal
        && thinking <= 0
        && spec.get("messages").is_some_and(Value::is_array);
    let mut used_prefill = false;
    if allow_prefill {
        raw_msgs.push(json!({"role": "assistant", "content": PREFILL_EXECUTING}));
        used_prefill = true;
    }

    let mut system_parts: Vec<String> = Vec::new();
    let mut role_blocks: Vec<(String, Vec<Value>)> = Vec::new();
    let mut missing_thinking_signature_on_tool_use = false;

    for item in raw_msgs {
        let Some(map) = item.as_object() else {
            continue;
        };
        let role = map.get("role").and_then(Value::as_str).unwrap_or("");
        if role == "system" {
            let sys_txt = extract_anthropic_text(map.get("content"));
            let trimmed = java_trim(&sys_txt);
            if !trimmed.is_empty() {
                system_parts.push(trimmed.to_string());
            }
            continue;
        }
        if role == "tool" {
            let tool_use_id = map
                .get("tool_call_id")
                .and_then(Value::as_str)
                .map(java_trim)
                .unwrap_or("");
            let text = extract_anthropic_text(map.get("content"));
            if tool_use_id.is_empty() {
                let trimmed = java_trim(&text);
                if !trimmed.is_empty() {
                    append_anthropic_role_blocks(
                        &mut role_blocks,
                        "user",
                        vec![json!({"type": "text", "text": format!("[Tool output]\n{trimmed}")})],
                    );
                }
            } else {
                append_anthropic_role_blocks(
                    &mut role_blocks,
                    "user",
                    vec![json!({
                        "type": "tool_result",
                        "tool_use_id": tool_use_id,
                        "content": text
                    })],
                );
            }
            continue;
        }
        if role == "assistant" {
            let mut blocks: Vec<Value> = Vec::new();
            let tool_calls = map
                .get("tool_calls")
                .and_then(Value::as_array)
                .cloned()
                .unwrap_or_default();
            let sig = map
                .get("thinking_signature")
                .and_then(Value::as_str)
                .map(java_trim)
                .unwrap_or("");
            let rc = map
                .get("reasoning_content")
                .or_else(|| map.get("reasoning"))
                .and_then(Value::as_str)
                .unwrap_or("");
            if !minimal
                && !omit_reasoning_replay
                && thinking > 0
                && !sig.is_empty()
                && !rc.is_empty()
            {
                blocks.push(json!({
                    "type": "thinking",
                    "thinking": rc,
                    "signature": sig
                }));
            } else if !tool_calls.is_empty() {
                missing_thinking_signature_on_tool_use = true;
            }
            let text = extract_anthropic_text(map.get("content"));
            if !text.is_empty() {
                blocks.push(json!({"type": "text", "text": text}));
            }
            for (idx, tc) in tool_calls.iter().enumerate() {
                let Some(tc_obj) = tc.as_object() else {
                    continue;
                };
                let id_raw = tc_obj
                    .get("id")
                    .and_then(Value::as_str)
                    .map(java_trim)
                    .unwrap_or("");
                let id = if id_raw.is_empty() {
                    format!("toolu_{idx}")
                } else {
                    id_raw.to_string()
                };
                let fn_obj = tc_obj.get("function").and_then(Value::as_object);
                let fn_name = fn_obj
                    .and_then(|f| f.get("name"))
                    .and_then(Value::as_str)
                    .map(java_trim)
                    .unwrap_or("");
                if fn_name.is_empty() {
                    continue;
                }
                let input_val = match fn_obj.and_then(|f| f.get("arguments")) {
                    Some(Value::Object(obj)) => Value::Object(obj.clone()),
                    Some(Value::String(raw_args)) => {
                        match serde_json::from_str::<Value>(java_trim(raw_args)) {
                            Ok(Value::Object(obj)) => Value::Object(obj),
                            _ => json!({}),
                        }
                    }
                    _ => json!({}),
                };
                blocks.push(json!({
                    "type": "tool_use",
                    "id": id,
                    "name": fn_name,
                    "input": input_val
                }));
            }
            append_anthropic_role_blocks(&mut role_blocks, "assistant", blocks);
            continue;
        }
        // "user" or any unknown conversational role
        let mut blocks: Vec<Value> = Vec::new();
        match map.get("content") {
            Some(Value::String(s)) => {
                if !s.is_empty() {
                    blocks.push(json!({"type": "text", "text": s}));
                }
            }
            Some(Value::Array(parts)) => {
                for part in parts {
                    let Some(p_obj) = part.as_object() else {
                        continue;
                    };
                    let kind = p_obj.get("type").and_then(Value::as_str).unwrap_or("");
                    if kind == "text" {
                        let txt = p_obj.get("text").and_then(Value::as_str).unwrap_or("");
                        if !txt.is_empty() {
                            blocks.push(json!({"type": "text", "text": txt}));
                        }
                    } else if kind == "image_url"
                        && let Some(img_block) = convert_image_part_to_anthropic(p_obj)
                    {
                        blocks.push(img_block);
                    }
                }
            }
            _ => {}
        }
        if blocks.is_empty() && role == "user" {
            blocks.push(json!({"type": "text", "text": "..."}));
        }
        append_anthropic_role_blocks(&mut role_blocks, "user", blocks);
    }

    if role_blocks.first().is_some_and(|(role, _)| role != "user") {
        role_blocks.insert(
            0,
            (
                "user".to_string(),
                vec![json!({"type": "text", "text": "Continue."})],
            ),
        );
    }

    let final_msgs: Vec<Value> = role_blocks
        .into_iter()
        .map(|(role, blocks)| {
            json!({
                "role": role,
                "content": blocks
            })
        })
        .collect();

    let mut effective_max_tokens = if raw_max_tokens > 0 {
        raw_max_tokens
    } else {
        DEFAULT_ANTHROPIC_MAX_TOKENS
    };
    let can_enable_thinking = !minimal
        && !used_prefill
        && !missing_thinking_signature_on_tool_use
        && (thinking == 1 || thinking == 2);

    let mut thinking_budget: Option<i64> = None;
    if can_enable_thinking {
        let desired = if thinking == 1 { 2048 } else { 8192 };
        if raw_max_tokens <= 0 {
            effective_max_tokens = effective_max_tokens.max(desired * 2);
            thinking_budget = Some(desired);
        } else if effective_max_tokens > 1024 {
            let clamped = desired.min(effective_max_tokens - 256).max(1024);
            thinking_budget = Some(clamped);
        }
    }

    let mut body = Map::new();
    body.insert(
        "model".to_string(),
        Value::String(java_trim(model).to_string()),
    );
    if !system_parts.is_empty() {
        body.insert(
            "system".to_string(),
            Value::String(system_parts.join("\n\n")),
        );
    }
    body.insert("messages".to_string(), Value::Array(final_msgs));
    body.insert("max_tokens".to_string(), json!(effective_max_tokens));
    body.insert("stream".to_string(), Value::Bool(true));

    let modern = is_modern_claude(model);
    if !minimal && (use_adaptive_thinking || (modern && can_enable_thinking)) {
        body.insert("thinking".to_string(), json!({"type": "adaptive"}));
        let effort = if thinking >= 2 { "high" } else { "low" };
        body.insert("output_config".to_string(), json!({"effort": effort}));
    } else if !minimal
        && !omit_thinking
        && !modern
        && can_enable_thinking
        && let Some(budget) = thinking_budget
    {
        body.insert(
            "thinking".to_string(),
            json!({"type": "enabled", "budget_tokens": budget}),
        );
    } else {
        if !omit_temperature && !claude_forbids_sampling_params(model) {
            body.insert("temperature".to_string(), json!(temperature));
        }
        if !minimal && !omit_thinking && !modern && thinking == 0 {
            body.insert("thinking".to_string(), json!({"type": "disabled"}));
        }
    }

    if !used_prefill
        && let Some(tools) = spec.get("tools").and_then(Value::as_array)
        && !tools.is_empty()
    {
        let mut ant_tools: Vec<Value> = Vec::with_capacity(tools.len());
        for t in tools {
            let Some(t_obj) = t.as_object() else {
                continue;
            };
            let fn_obj = t_obj
                .get("function")
                .and_then(Value::as_object)
                .unwrap_or(t_obj);
            let name = fn_obj
                .get("name")
                .and_then(Value::as_str)
                .map(java_trim)
                .unwrap_or("");
            if name.is_empty() {
                continue;
            }
            let desc = fn_obj
                .get("description")
                .and_then(Value::as_str)
                .unwrap_or("");
            let input_schema = fn_obj
                .get("parameters")
                .or_else(|| fn_obj.get("input_schema"))
                .filter(|v| v.is_object())
                .cloned()
                .unwrap_or_else(|| json!({"type": "object", "properties": {}}));
            ant_tools.push(json!({
                "name": name,
                "description": desc,
                "input_schema": input_schema
            }));
        }
        if !ant_tools.is_empty() {
            body.insert("tools".to_string(), Value::Array(ant_tools));
            body.insert("tool_choice".to_string(), json!({"type": "auto"}));
        }
    }

    json!({
        "body": Value::Object(body).to_string(),
        "used_prefill": used_prefill
    })
}

pub fn build_request_body(spec: &Value) -> Value {
    let api_format = normalize_api_format(
        spec.get("api_format").and_then(Value::as_str),
        spec.get("base_url").and_then(Value::as_str),
    );
    if api_format == "anthropic" {
        return build_anthropic_request_body(spec);
    }

    let model = spec.get("model").and_then(Value::as_str).unwrap_or("");
    let minimal = spec
        .get("minimal")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let omit_thinking = spec
        .get("omit_thinking")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let use_adaptive_thinking = spec
        .get("use_adaptive_thinking")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let omit_temperature = spec
        .get("omit_temperature")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let use_max_completion_tokens = spec
        .get("use_max_completion_tokens")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let omit_max_tokens = spec
        .get("omit_max_tokens")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let omit_stream_options = spec
        .get("omit_stream_options")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let omit_reasoning_replay = spec
        .get("omit_reasoning_replay")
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
    let cleaned = if minimal || omit_reasoning_replay {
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
    if !omit_temperature && !claude_forbids_sampling_params(model) {
        body.insert("temperature".to_string(), json!(temperature));
    }
    if max_tokens > 0 && !omit_max_tokens {
        if use_max_completion_tokens {
            body.insert("max_completion_tokens".to_string(), json!(max_tokens));
        } else {
            body.insert("max_tokens".to_string(), json!(max_tokens));
        }
    }
    body.insert("stream".to_string(), Value::Bool(true));
    if !minimal && !omit_stream_options {
        body.insert("stream_options".to_string(), json!({"include_usage": true}));
    }
    if !minimal {
        if use_adaptive_thinking {
            body.insert("thinking".to_string(), json!({"type": "adaptive"}));
        } else if !omit_thinking {
            if thinking == 0 {
                if !is_claude_model(model) && !is_openai_reasoning_model(model) {
                    body.insert("thinking".to_string(), json!({"type": "disabled"}));
                    if is_local_llama {
                        body.insert(
                            "chat_template_kwargs".to_string(),
                            json!({"enable_thinking": false}),
                        );
                    }
                }
            } else if thinking == 1 {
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
            } else if thinking == 2 {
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

fn map_anthropic_stop_reason(reason: &str) -> &str {
    match reason {
        "tool_use" => "tool_calls",
        "max_tokens" => "length",
        "end_turn" | "stop_sequence" => "stop",
        "refusal" => "content_filter",
        other => other,
    }
}

fn apply_anthropic_usage(st: &mut SseState, usage: &Map<String, Value>) -> bool {
    let mut touched = false;
    if let Some(v) = usage.get("input_tokens").and_then(Value::as_i64) {
        st.prompt_tokens = v;
        touched = true;
    }
    if let Some(v) = usage.get("output_tokens").and_then(Value::as_i64) {
        st.completion_tokens = v;
        touched = true;
    }
    if let Some(v) = usage.get("cache_read_input_tokens").and_then(Value::as_i64) {
        st.cache_hit_tokens = v;
        touched = true;
    }
    touched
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
        usage_logged = apply_anthropic_usage(st, usage)
            || usage.contains_key("prompt_tokens")
            || usage.contains_key("completion_tokens")
            || extract_cache_hit_tokens(usage).is_some();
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
    let mut stream_done = false;
    let event_type = chunk.get("type").and_then(Value::as_str).unwrap_or("");
    match event_type {
        "message_start" => {
            if let Some(msg) = chunk.get("message").and_then(Value::as_object)
                && let Some(usage) = msg.get("usage").and_then(Value::as_object)
                && apply_anthropic_usage(st, usage)
            {
                usage_logged = true;
            }
        }
        "content_block_start" => {
            let idx = chunk.get("index").and_then(Value::as_i64).unwrap_or(0);
            if let Some(cb) = chunk.get("content_block").and_then(Value::as_object) {
                let kind = cb.get("type").and_then(Value::as_str).unwrap_or("");
                if kind == "tool_use" {
                    let id0 = cb.get("id").and_then(Value::as_str).unwrap_or("");
                    let name0 = cb.get("name").and_then(Value::as_str).unwrap_or("");
                    let seed_args = cb
                        .get("input")
                        .and_then(Value::as_object)
                        .filter(|obj| !obj.is_empty())
                        .map(|obj| Value::Object(obj.clone()).to_string())
                        .unwrap_or_default();
                    st.response_started = true;
                    st.calls.insert(
                        idx,
                        json!({
                            "id": if id0.is_empty() { format!("toolu_{idx}") } else { id0.to_string() },
                            "type": "function",
                            "function": {
                                "name": name0,
                                "arguments": seed_args
                            }
                        }),
                    );
                } else if kind == "text"
                    && let Some(txt) = cb.get("text").and_then(Value::as_str)
                    && !txt.is_empty()
                {
                    st.content.push_str(txt);
                    st.response_started = true;
                    emit_delta = true;
                } else if kind == "thinking"
                    && let Some(th) = cb.get("thinking").and_then(Value::as_str)
                    && !th.is_empty()
                {
                    st.reasoning.push_str(th);
                    st.response_started = true;
                    emit_delta = true;
                }
            }
        }
        "content_block_delta" => {
            let idx = chunk.get("index").and_then(Value::as_i64).unwrap_or(0);
            if let Some(delta) = chunk.get("delta").and_then(Value::as_object) {
                let dtype = delta.get("type").and_then(Value::as_str).unwrap_or("");
                match dtype {
                    "text_delta" => {
                        let piece = delta.get("text").and_then(Value::as_str).unwrap_or("");
                        if !piece.is_empty() {
                            st.content.push_str(piece);
                            st.response_started = true;
                            emit_delta = true;
                        }
                    }
                    "thinking_delta" => {
                        let think = delta.get("thinking").and_then(Value::as_str).unwrap_or("");
                        if !think.is_empty() {
                            st.reasoning.push_str(think);
                            st.response_started = true;
                            emit_delta = true;
                        }
                    }
                    "signature_delta" => {
                        let sig = delta.get("signature").and_then(Value::as_str).unwrap_or("");
                        if !sig.is_empty() {
                            st.thinking_signature.push_str(sig);
                        }
                    }
                    "input_json_delta" => {
                        let partial = delta
                            .get("partial_json")
                            .and_then(Value::as_str)
                            .unwrap_or("");
                        if !partial.is_empty() {
                            st.response_started = true;
                            let acc = st.calls.entry(idx).or_insert_with(|| {
                                json!({
                                    "id": format!("toolu_{idx}"),
                                    "type": "function",
                                    "function": {"name": "", "arguments": ""}
                                })
                            });
                            if let Some(afn) =
                                acc.get_mut("function").and_then(Value::as_object_mut)
                            {
                                let cur =
                                    afn.get("arguments").and_then(Value::as_str).unwrap_or("");
                                afn.insert(
                                    "arguments".to_string(),
                                    Value::String(format!("{cur}{partial}")),
                                );
                            }
                        }
                    }
                    _ => {}
                }
            }
        }
        "content_block_stop" => {
            let idx = chunk.get("index").and_then(Value::as_i64).unwrap_or(0);
            if let Some(acc) = st.calls.get_mut(&idx)
                && let Some(afn) = acc.get_mut("function").and_then(Value::as_object_mut)
            {
                let cur = afn.get("arguments").and_then(Value::as_str).unwrap_or("");
                if java_trim(cur).is_empty() {
                    afn.insert("arguments".to_string(), Value::String("{}".to_string()));
                }
            }
        }
        "message_delta" => {
            if let Some(delta) = chunk.get("delta").and_then(Value::as_object)
                && let Some(sr) = delta.get("stop_reason").and_then(Value::as_str)
                && !sr.is_empty()
            {
                st.finish_reason = map_anthropic_stop_reason(sr).to_string();
            }
        }
        "message_stop" => {
            stream_done = true;
            if st.finish_reason.is_empty() && (!st.content.is_empty() || !st.calls.is_empty()) {
                st.finish_reason = if st.calls.is_empty() {
                    "stop".to_string()
                } else {
                    "tool_calls".to_string()
                };
            }
        }
        _ => {}
    }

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
        "stream_done": stream_done,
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

fn content_filter_error(reason: &str, detail: &str) -> String {
    let trimmed = java_trim(detail);
    if trimmed.is_empty() {
        return format!("incomplete model response ({reason}); no commands were executed");
    }
    let snippet = cut_text(Some(trimmed.to_string()), 240).unwrap_or_default();
    format!("incomplete model response ({reason}): {snippet}")
}

pub fn sse_finish(handle: i64, done: bool) -> Value {
    let st = sse_map()
        .lock()
        .ok()
        .and_then(|mut g| g.remove(&handle))
        .unwrap_or_default();

    let mut arr: Vec<Value> = st
        .calls
        .values()
        .cloned()
        .map(|mut tc| {
            if let Some(afn) = tc.get_mut("function").and_then(Value::as_object_mut) {
                let args = afn.get("arguments").and_then(Value::as_str).unwrap_or("");
                if java_trim(args).is_empty() {
                    afn.insert("arguments".to_string(), Value::String("{}".to_string()));
                }
            }
            tc
        })
        .collect();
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
            "thinking_signature": st.thinking_signature,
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
        let err = if reason == "content_filter" {
            content_filter_error(reason, &st.content)
        } else {
            format!("incomplete model response ({reason}); no commands were executed")
        };
        return json!({
            "ok": false,
            "response_started": st.response_started,
            "finish_reason": st.finish_reason,
            "error": err,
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
        "thinking_signature": st.thinking_signature,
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
            let detail = c0
                .get("message")
                .and_then(|m| {
                    m.get("content")
                        .and_then(Value::as_str)
                        .or_else(|| m.get("refusal").and_then(Value::as_str))
                })
                .or_else(|| c0.get("text").and_then(Value::as_str))
                .unwrap_or("");
            return json!({
                "ok": false,
                "finish_reason": finish_reason,
                "error": content_filter_error(finish, detail)
            });
        }
        message = c0.get("message").filter(|v| v.is_object());
        if message.is_none()
            && let Some(plain) = c0.get("text").and_then(Value::as_str)
            && !plain.is_empty()
        {
            return json!({"ok": true, "finish_reason": finish_reason, "text": plain});
        }
    } else if let Some(blocks) = resp.get("content").and_then(Value::as_array) {
        let raw_sr = resp
            .get("stop_reason")
            .and_then(Value::as_str)
            .unwrap_or("");
        let mapped_finish = map_anthropic_stop_reason(raw_sr).to_string();
        if mapped_finish == "content_filter" {
            let mut detail = String::new();
            for b in blocks {
                if let Some(t) = b
                    .get("text")
                    .and_then(Value::as_str)
                    .filter(|s| !s.is_empty())
                {
                    detail.push_str(t);
                }
            }
            return json!({
                "ok": false,
                "finish_reason": mapped_finish,
                "error": content_filter_error(&mapped_finish, &detail)
            });
        }
        let mut ant_text = String::new();
        let mut ant_reasoning = String::new();
        let mut ant_signature = String::new();
        let mut ant_calls: Vec<Value> = Vec::new();
        for (idx, b) in blocks.iter().enumerate() {
            let Some(obj) = b.as_object() else {
                continue;
            };
            match obj.get("type").and_then(Value::as_str).unwrap_or("") {
                "text" => {
                    if let Some(t) = obj.get("text").and_then(Value::as_str) {
                        ant_text.push_str(t);
                    }
                }
                "thinking" => {
                    if let Some(th) = obj.get("thinking").and_then(Value::as_str) {
                        ant_reasoning.push_str(th);
                    }
                    if let Some(sig) = obj.get("signature").and_then(Value::as_str)
                        && !sig.is_empty()
                    {
                        ant_signature = sig.to_string();
                    }
                }
                "tool_use" => {
                    let id = obj
                        .get("id")
                        .and_then(Value::as_str)
                        .filter(|s| !s.is_empty())
                        .map(ToString::to_string)
                        .unwrap_or_else(|| format!("toolu_{idx}"));
                    let name = obj.get("name").and_then(Value::as_str).unwrap_or("");
                    let args = obj
                        .get("input")
                        .filter(|v| v.is_object())
                        .map(|v| v.to_string())
                        .unwrap_or_else(|| "{}".to_string());
                    ant_calls.push(json!({
                        "id": id,
                        "type": "function",
                        "function": {
                            "name": name,
                            "arguments": args
                        }
                    }));
                }
                _ => {}
            }
        }
        let usage = resp.get("usage").and_then(Value::as_object);
        let prompt_tokens = usage
            .and_then(|u| u.get("input_tokens"))
            .and_then(Value::as_i64)
            .unwrap_or(0);
        let completion_tokens = usage
            .and_then(|u| u.get("output_tokens"))
            .and_then(Value::as_i64)
            .unwrap_or(0);
        let cache_hit_tokens = usage
            .and_then(|u| u.get("cache_read_input_tokens"))
            .and_then(Value::as_i64)
            .unwrap_or(0);
        let calls_val = if ant_calls.is_empty() {
            Value::Null
        } else {
            Value::Array(ant_calls)
        };
        return json!({
            "ok": true,
            "finish_reason": mapped_finish,
            "text": ant_text,
            "reasoning": ant_reasoning,
            "thinking_signature": ant_signature,
            "tool_calls": calls_val,
            "prompt_tokens": prompt_tokens,
            "completion_tokens": completion_tokens,
            "cache_hit_tokens": cache_hit_tokens,
            "tokens_per_second": 0.0
        });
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
        "sanitizeApiKey" => {
            let out = sanitize_api_key(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "anthropicPrefersBearer" => {
            let out =
                anthropic_prefers_bearer(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(Value::Bool(out))
        }
        "normalizeApiFormat" => {
            let fmt: Option<String> = crate::codec::arg(args, 0)?;
            let base: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(normalize_api_format(
                fmt.as_deref(),
                base.as_deref(),
            )))
        }
        "chatCompletionsUrl" => {
            let out = chat_completions_url(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "endpointUrl" => {
            let out = endpoint_url(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "probeUrl" => {
            let out = probe_url(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "probeUrlForFormat" => {
            let out = probe_url_for_format(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
            )?;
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

    #[test]
    fn anthropic_protocol_urls_requests_sse_and_non_stream() {
        assert_eq!(
            normalize_api_format(None, Some("https://api.anthropic.com")),
            "anthropic"
        );
        assert_eq!(
            normalize_api_format(Some("openai"), Some("https://api.anthropic.com/v1")),
            "openai"
        );
        assert_eq!(
            endpoint_url(
                Some("https://api.anthropic.com".into()),
                Some("anthropic".into())
            )
            .unwrap(),
            "https://api.anthropic.com/v1/messages"
        );
        assert_eq!(
            endpoint_url(
                Some("https://api.z.ai/api/anthropic".into()),
                Some("anthropic".into())
            )
            .unwrap(),
            "https://api.z.ai/api/anthropic/v1/messages"
        );
        assert_eq!(
            endpoint_url(
                Some("https://proxy.example/v1/messages/".into()),
                Some("anthropic".into())
            )
            .unwrap(),
            "https://proxy.example/v1/messages"
        );
        assert_eq!(
            probe_url_for_format(
                Some("https://api.anthropic.com".into()),
                false,
                Some("anthropic".into())
            )
            .unwrap(),
            "https://api.anthropic.com/v1/models"
        );
        assert_eq!(
            probe_url_for_format(
                Some("https://api.anthropic.com/v1".into()),
                true,
                Some("anthropic".into())
            )
            .unwrap(),
            "https://api.anthropic.com/v1/messages"
        );

        let req_spec = json!({
            "api_format": "anthropic",
            "model": "claude-sonnet-4-20250514",
            "temperature": 0.2,
            "thinking": 2,
            "max_tokens": 0,
            "messages": [
                {"role": "system", "content": "Be concise."},
                {"role": "user", "content": [
                    {"type": "text", "text": "Inspect image"},
                    {"type": "image_url", "image_url": {"url": "data:image/png;base64,QUJD"}}
                ]},
                {
                    "role": "assistant",
                    "content": "Checking file",
                    "reasoning_content": "Need to call read_file",
                    "thinking_signature": "sig_abc",
                    "tool_calls": [{
                        "id": "toolu_1",
                        "type": "function",
                        "function": {"name": "read_file", "arguments": "{\"path\":\"a.txt\"}"}
                    }]
                },
                {"role": "tool", "tool_call_id": "toolu_1", "content": "hello"}
            ],
            "tools": [{
                "type": "function",
                "function": {
                    "name": "read_file",
                    "description": "Read a file",
                    "parameters": {"type": "object", "properties": {"path": {"type": "string"}}}
                }
            }]
        });
        let built = build_request_body(&req_spec);
        let body: Value = serde_json::from_str(built["body"].as_str().unwrap()).unwrap();
        assert_eq!(body["system"], "Be concise.");
        assert_eq!(body["max_tokens"], 16384);
        assert_eq!(body["thinking"]["type"], "enabled");
        assert_eq!(body["thinking"]["budget_tokens"], 8192);
        assert!(body.get("temperature").is_none());
        assert!(body.get("stream_options").is_none());
        assert_eq!(body["tools"][0]["name"], "read_file");
        assert_eq!(body["tools"][0]["input_schema"]["type"], "object");
        assert_eq!(body["messages"][0]["role"], "user");
        assert_eq!(body["messages"][0]["content"][1]["type"], "image");
        assert_eq!(body["messages"][0]["content"][1]["source"]["data"], "QUJD");
        assert_eq!(body["messages"][1]["content"][0]["type"], "thinking");
        assert_eq!(body["messages"][1]["content"][0]["signature"], "sig_abc");
        assert_eq!(body["messages"][1]["content"][2]["type"], "tool_use");
        assert_eq!(body["messages"][1]["content"][2]["input"]["path"], "a.txt");
        assert_eq!(body["messages"][2]["role"], "user");
        assert_eq!(body["messages"][2]["content"][0]["type"], "tool_result");
        assert_eq!(body["messages"][2]["content"][0]["tool_use_id"], "toolu_1");

        // Multi-chunk Anthropic SSE stream
        let h = sse_new();
        let _ = sse_feed(
            h,
            r#"{"type":"message_start","message":{"usage":{"input_tokens":120,"cache_read_input_tokens":80,"output_tokens":1}}}"#,
        );
        let _ = sse_feed(
            h,
            r#"{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}"#,
        );
        let f_think = sse_feed(
            h,
            r#"{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"plan step"}}"#,
        );
        assert_eq!(f_think["emit_delta"], true);
        let _ = sse_feed(
            h,
            r#"{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig_xyz"}}"#,
        );
        let _ = sse_feed(
            h,
            r#"{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}"#,
        );
        let f_txt = sse_feed(
            h,
            r#"{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Reading now."}}"#,
        );
        assert_eq!(f_txt["emit_delta"], true);
        let _ = sse_feed(
            h,
            r#"{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_9","name":"read_file","input":{}}}"#,
        );
        let _ = sse_feed(
            h,
            r#"{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"path\":"}}"#,
        );
        let _ = sse_feed(
            h,
            r#"{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"\"b.txt\"}"}}"#,
        );
        let _ = sse_feed(h, r#"{"type":"content_block_stop","index":2}"#);
        let _ = sse_feed(
            h,
            r#"{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":45}}"#,
        );
        let f_stop = sse_feed(h, r#"{"type":"message_stop"}"#);
        assert_eq!(f_stop["stream_done"], true);

        let fin = sse_finish(h, true);
        assert_eq!(fin["ok"], true);
        assert_eq!(fin["finish_reason"], "tool_calls");
        assert_eq!(fin["text"], "Reading now.");
        assert_eq!(fin["reasoning"], "plan step");
        assert_eq!(fin["thinking_signature"], "sig_xyz");
        assert_eq!(fin["prompt_tokens"], 120);
        assert_eq!(fin["completion_tokens"], 45);
        assert_eq!(fin["cache_hit_tokens"], 80);
        assert_eq!(fin["tool_calls"][0]["id"], "toolu_9");
        assert_eq!(fin["tool_calls"][0]["function"]["name"], "read_file");
        assert_eq!(
            fin["tool_calls"][0]["function"]["arguments"],
            r#"{"path":"b.txt"}"#
        );

        // Non-stream Anthropic JSON response
        let ns = parse_non_stream_response(
            r#"{"id":"msg_1","type":"message","role":"assistant","content":[{"type":"thinking","thinking":"hmm","signature":"sig_ns"},{"type":"text","text":"OK"},{"type":"tool_use","id":"toolu_ns","name":"ping","input":{"n":1}}],"stop_reason":"tool_use","usage":{"input_tokens":10,"output_tokens":7,"cache_read_input_tokens":4}}"#,
        );
        assert_eq!(ns["ok"], true);
        assert_eq!(ns["finish_reason"], "tool_calls");
        assert_eq!(ns["text"], "OK");
        assert_eq!(ns["reasoning"], "hmm");
        assert_eq!(ns["thinking_signature"], "sig_ns");
        assert_eq!(ns["tool_calls"][0]["function"]["name"], "ping");
        assert_eq!(ns["tool_calls"][0]["function"]["arguments"], r#"{"n":1}"#);
        assert_eq!(ns["prompt_tokens"], 10);
        assert_eq!(ns["completion_tokens"], 7);
        assert_eq!(ns["cache_hit_tokens"], 4);
    }

    #[test]
    fn api_key_sanitization_and_anthropic_auth_defaults() {
        assert_eq!(
            sanitize_api_key(Some("  Bearer sk-test-123\r\n\u{200B}\u{FEFF} ".into())).unwrap(),
            "sk-test-123"
        );
        assert_eq!(
            sanitize_api_key(Some("bearer Bearer sk-double-é".into())).unwrap(),
            "sk-double-"
        );
        assert!(
            anthropic_prefers_bearer(
                Some("https://api.anthropic.com".into()),
                Some("sk-ant-oat01-xyz".into())
            )
            .unwrap()
        );
        assert!(
            anthropic_prefers_bearer(
                Some("https://api.anthropic.com".into()),
                Some("eyJhbGciOiJIUzI1NiJ9.payload.sig".into())
            )
            .unwrap()
        );
        assert!(
            anthropic_prefers_bearer(
                Some("https://api.minimax.io/anthropic".into()),
                Some("sk-mm-1".into())
            )
            .unwrap()
        );
        assert!(
            anthropic_prefers_bearer(
                Some("https://my-res.services.ai.azure.com/anthropic".into()),
                Some("key".into())
            )
            .unwrap()
        );
        assert!(
            !anthropic_prefers_bearer(
                Some("https://api.anthropic.com".into()),
                Some("sk-ant-api03-abc".into())
            )
            .unwrap()
        );
    }

    #[test]
    fn modern_claude_defaults_and_granular_quirk_flags() {
        // OpenAI wire: cc/claude-sonnet-5-6 with thinking=0 omits thinking and temperature
        let modern_openai = json!({
            "model": "cc/claude-sonnet-5-6",
            "thinking": 0,
            "temperature": 0.2,
            "max_tokens": 1024,
            "messages": [{"role": "user", "content": "hi"}]
        });
        let modern_openai_body: Value =
            serde_json::from_str(build_request_body(&modern_openai)["body"].as_str().unwrap())
                .unwrap();
        assert!(modern_openai_body.get("thinking").is_none());
        assert!(modern_openai_body.get("temperature").is_none());
        assert_eq!(modern_openai_body["stream_options"]["include_usage"], true);

        // OpenAI wire: use_adaptive_thinking overrides thinking=0
        let adaptive_openai = json!({
            "model": "cc/claude-sonnet-5-6",
            "thinking": 0,
            "use_adaptive_thinking": true,
            "messages": [{"role": "user", "content": "hi"}]
        });
        let adaptive_openai_body: Value = serde_json::from_str(
            build_request_body(&adaptive_openai)["body"]
                .as_str()
                .unwrap(),
        )
        .unwrap();
        assert_eq!(adaptive_openai_body["thinking"]["type"], "adaptive");

        // OpenAI wire: o3 / gpt-5 skip thinking.type.disabled
        let o3_spec = json!({
            "model": "o3-mini",
            "thinking": 0,
            "messages": [{"role": "user", "content": "hi"}]
        });
        let o3_body: Value =
            serde_json::from_str(build_request_body(&o3_spec)["body"].as_str().unwrap()).unwrap();
        assert!(o3_body.get("thinking").is_none());

        // Anthropic wire: modern Claude uses adaptive + output_config.effort when thinking enabled
        let modern_ant_on = json!({
            "api_format": "anthropic",
            "model": "claude-opus-4-7",
            "thinking": 2,
            "temperature": 0.3,
            "messages": [{"role": "user", "content": "hi"}]
        });
        let modern_ant_on_body: Value =
            serde_json::from_str(build_request_body(&modern_ant_on)["body"].as_str().unwrap())
                .unwrap();
        assert_eq!(modern_ant_on_body["thinking"]["type"], "adaptive");
        assert_eq!(modern_ant_on_body["output_config"]["effort"], "high");
        assert!(modern_ant_on_body.get("temperature").is_none());

        // Anthropic wire: modern Claude with thinking=0 omits thinking & temperature
        let modern_ant_off = json!({
            "api_format": "anthropic",
            "model": "cc/claude-sonnet-5-6",
            "thinking": 0,
            "temperature": 0.3,
            "messages": [{"role": "user", "content": "hi"}]
        });
        let modern_ant_off_body: Value = serde_json::from_str(
            build_request_body(&modern_ant_off)["body"]
                .as_str()
                .unwrap(),
        )
        .unwrap();
        assert!(modern_ant_off_body.get("thinking").is_none());
        assert!(modern_ant_off_body.get("temperature").is_none());

        // Granular OpenAI quirk flags
        let quirk_spec = json!({
            "model": "custom-model",
            "thinking": 2,
            "temperature": 0.5,
            "max_tokens": 512,
            "omit_thinking": true,
            "omit_temperature": true,
            "use_max_completion_tokens": true,
            "omit_stream_options": true,
            "omit_reasoning_replay": true,
            "messages": [
                {"role": "assistant", "content": "prev", "reasoning_content": "r", "reasoning_details": [1], "thinking_signature": "s"}
            ]
        });
        let qbody: Value =
            serde_json::from_str(build_request_body(&quirk_spec)["body"].as_str().unwrap())
                .unwrap();
        assert!(qbody.get("reasoning_effort").is_none());
        assert!(qbody.get("thinking").is_none());
        assert!(qbody.get("temperature").is_none());
        assert!(qbody.get("max_tokens").is_none());
        assert_eq!(qbody["max_completion_tokens"], 512);
        assert!(qbody.get("stream_options").is_none());
        assert!(qbody["messages"][0].get("reasoning_content").is_none());
        assert!(qbody["messages"][0].get("reasoning_details").is_none());
        assert!(qbody["messages"][0].get("thinking_signature").is_none());

        let omit_max_spec = json!({
            "model": "custom-model",
            "max_tokens": 512,
            "omit_max_tokens": true,
            "messages": [{"role": "user", "content": "hi"}]
        });
        let omit_max_body: Value =
            serde_json::from_str(build_request_body(&omit_max_spec)["body"].as_str().unwrap())
                .unwrap();
        assert!(omit_max_body.get("max_tokens").is_none());
        assert!(omit_max_body.get("max_completion_tokens").is_none());
    }

    #[test]
    fn content_filter_preserves_upstream_detail_snippet() {
        let h = sse_new();
        let _ = sse_feed(
            h,
            r#"{"choices":[{"delta":{"content":"Cyber safeguards flagged this message. Apply at https://example.com"},"finish_reason":"content_filter"}]}"#,
        );
        let res = sse_finish(h, true);
        assert_eq!(res["ok"], false);
        assert_eq!(res["finish_reason"], "content_filter");
        assert!(
            res["error"]
                .as_str()
                .unwrap()
                .contains("Cyber safeguards flagged this message"),
            "expected snippet in error, got {}",
            res["error"]
        );

        let ns = parse_non_stream_response(
            r#"{"choices":[{"message":{"content":"Blocked by upstream policy"},"finish_reason":"content_filter"}]}"#,
        );
        assert_eq!(ns["ok"], false);
        assert_eq!(ns["finish_reason"], "content_filter");
        assert!(
            ns["error"]
                .as_str()
                .unwrap()
                .contains("Blocked by upstream policy")
        );
    }
}

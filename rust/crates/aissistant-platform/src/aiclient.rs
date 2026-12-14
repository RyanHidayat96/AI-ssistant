//! AI client request normalization and endpoint helpers.

use serde_json::Value;

use regex::Regex;
use std::sync::OnceLock;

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
    }
}

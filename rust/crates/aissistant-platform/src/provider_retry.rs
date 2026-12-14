//! Provider error classification, retry backoff, and cooldown keys.

use serde_json::Value;

use regex::Regex;
use sha2::{Digest, Sha256};
use std::sync::OnceLock;

const MAX_AUTOMATIC_WAIT_MS: i64 = 20_000;
const MAX_SESSION_COOLDOWN_RESUME_MS: i64 = 120_000;
const MAX_SESSION_COOLDOWN_RESUMES: i64 = 1;
const MAX_PROVIDER_COOLDOWN_MS: i64 = 4 * 60 * 60 * 1000;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn http_code_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\Ahttp ([0-9]{3})(?-u:\b)").unwrap())
}

fn retry_value_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r#"(?i-u)(?:retry[_ -]?after|retryDelay|quotaResetDelay|try again in)[\s"':=]*(\d+(?:\.\d+)?)\s*(ms|milliseconds?|s|seconds?|secs?|m|minutes?|mins?)?\b"#,
        )
        .unwrap()
    })
}

fn reset_value_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i-u)resets? in\s+(?:(\d+(?:\.\d+)?)\s*(?:hours?|hrs?|h)\b\s*)?(?:(\d+(?:\.\d+)?)\s*(?:minutes?|mins?|m)\b\s*)?(?:(\d+(?:\.\d+)?)\s*(?:seconds?|secs?|s)\b)?",
        )
        .unwrap()
    })
}

fn is_upstream_overload(status: i64, error: &str) -> bool {
    status == 503
        || error.contains("upstream overload")
        || error.contains("server overloaded")
        || error.contains("model overloaded")
        || error.contains("overloaded_error")
        || error.contains("service unavailable")
        || error.contains("server busy")
        || error.contains("at capacity")
        || error.contains("no capacity")
        || error.contains("temporarily unavailable")
        || (status == 429
            && ((error.contains("upstream")
                && (error.contains("overload")
                    || error.contains("capacity")
                    || error.contains("busy")))
                || error.contains("model at capacity")
                || error.contains("backend capacity")
                || error.contains("temporarily overloaded")))
}

fn with_jitter(base: i64, jitter: f64) -> i64 {
    // Match Java's Math.max(0.0, Math.min(1.0, jitter)) where NaN yields NaN -> (long) NaN == 0.
    let extra = if jitter.is_nan() {
        0i64
    } else {
        let spread = jitter.clamp(0.0, 1.0);
        ((base as f64) * 0.25 * spread) as i64
    };
    (i64::MAX / 2).min(base + extra)
}

fn milliseconds(value: f64, multiplier: i64) -> i64 {
    let scaled = (value * (multiplier as f64)).ceil();
    if scaled.is_nan() {
        0
    } else {
        scaled.min((i64::MAX / 2) as f64) as i64
    }
}

/// Port of `classifyName` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:36`).
pub fn classify_name(status: i64, message: Option<String>) -> Result<String, String> {
    let e = message.as_deref().unwrap_or("").to_lowercase();
    let mut st = status;
    if st == 0
        && let Some(caps) = http_code_re().captures(&e)
        && let Some(m) = caps.get(1)
        && let Ok(parsed) = m.as_str().parse::<i32>()
    {
        st = i64::from(parsed);
    }
    if st == 401
        || st == 403
        || e.contains("invalid_api_key")
        || e.contains("invalid api key")
        || e.contains("authentication_error")
    {
        return Ok("AUTH".to_string());
    }
    if st == 402
        || e.contains("insufficient_quota")
        || e.contains("billing_hard_limit")
        || e.contains("check your plan and billing")
        || e.contains("exceeded your current quota")
        || e.contains("insufficient credit")
        || e.contains("insufficient balance")
        || e.contains("credit balance")
        || e.contains("out of credits")
        || e.contains("payment required")
    {
        return Ok("BILLING".to_string());
    }
    if st == 413
        || e.contains("context_length_exceeded")
        || e.contains("maximum context")
        || e.contains("context window")
        || e.contains("context length")
        || e.contains("prompt too long")
        || e.contains("request too large")
        || e.contains("payload too large")
        || e.contains("request_too_large")
        || (e.contains("max_tokens") && (e.contains("exceed") || e.contains("too large")))
    {
        return Ok("REQUEST_SIZE".to_string());
    }
    if is_upstream_overload(st, &e) {
        return Ok("UPSTREAM_OVERLOAD".to_string());
    }
    if st == 429
        || e.contains("rate limit")
        || e.contains("rate_limit")
        || e.contains("too many requests")
        || e.contains("requests per minute")
        || e.contains("tokens per minute")
        || e.contains("requests per day")
        || e.contains("quota exceeded")
    {
        return Ok("ACCOUNT_LIMIT".to_string());
    }
    if ((500..=599).contains(&st) && st != 501 && st != 503 && st != 505)
        || st == 408
        || e.contains("connection reset")
        || e.contains("connection refused")
        || e.contains("broken pipe")
        || e.contains("socket timeout")
        || e.contains("timed out")
        || e.contains("network is unreachable")
        || e.contains("unable to resolve host")
        || e.contains("unknownhostexception")
        || e.contains("sslhandshakeexception")
        || e.contains("certpathvalidatorexception")
        || e.contains("ssl exception")
        || e.contains("tlsexception")
        || e.contains("unexpected end of stream")
        || e.contains("eofexception")
        || e.contains("malformed stream")
        || e.contains("corrupt stream")
        || e.contains("stream format error")
    {
        return Ok("TRANSIENT".to_string());
    }
    Ok(if e.is_empty() && st < 400 {
        "NONE"
    } else {
        "OTHER"
    }
    .to_string())
}

/// Port of `providerKey` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:77`).
pub fn provider_key(base_url: Option<String>, api_key: Option<String>) -> Result<String, String> {
    let mut base = base_url.as_deref().map(java_trim).unwrap_or("").to_string();
    while base.ends_with('/') {
        base.pop();
    }
    if let Some(stripped) = base.strip_suffix("/chat/completions") {
        base = stripped.to_string();
    }
    let combined = format!(
        "{base}\n{}",
        api_key.as_deref().map(java_trim).unwrap_or("")
    );
    let digest = Sha256::digest(combined.as_bytes());
    let mut out = String::with_capacity(64);
    for byte in digest {
        use std::fmt::Write;
        let _ = write!(out, "{byte:02x}");
    }
    Ok(out)
}

/// Port of `retryAfterBodyMs` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:108`).
pub fn retry_after_body_ms(body: Option<String>) -> Result<i64, String> {
    let Some(raw) = body.as_deref() else {
        return Ok(-1);
    };
    if let Some(caps) = retry_value_re().captures(raw) {
        let val = caps
            .get(1)
            .and_then(|m| m.as_str().parse::<f64>().ok())
            .unwrap_or(0.0);
        let unit = caps.get(2).map(|m| m.as_str().to_ascii_lowercase());
        let multiplier = match unit.as_deref() {
            Some(u) if u.starts_with("ms") || u.starts_with("millisecond") => 1,
            Some(u) if u.starts_with('m') => 60_000,
            _ => 1000,
        };
        return Ok(milliseconds(val, multiplier));
    }
    if let Some(caps) = reset_value_re().captures(raw)
        && (caps.get(1).is_some() || caps.get(2).is_some() || caps.get(3).is_some())
    {
        let h = caps
            .get(1)
            .and_then(|m| m.as_str().parse::<f64>().ok())
            .unwrap_or(0.0);
        let m = caps
            .get(2)
            .and_then(|m| m.as_str().parse::<f64>().ok())
            .unwrap_or(0.0);
        let s = caps
            .get(3)
            .and_then(|m| m.as_str().parse::<f64>().ok())
            .unwrap_or(0.0);
        return Ok(milliseconds(h * 3600.0 + m * 60.0 + s, 1000));
    }
    Ok(-1)
}

/// Port of `retryDelayMsByName` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:131`).
pub fn retry_delay_ms_by_name(
    failure_name: Option<String>,
    previous_failures: i64,
    hint_ms: i64,
    jitter: f64,
) -> Result<i64, String> {
    if hint_ms >= 0 {
        return Ok(1000.max(hint_ms));
    }
    let exponent = previous_failures.clamp(0, 10) as u32;
    let unit = if failure_name.as_deref() == Some("UPSTREAM_OVERLOAD") {
        2_000i64
    } else {
        1_000i64
    };
    let base = MAX_AUTOMATIC_WAIT_MS.min(unit << exponent);
    Ok(MAX_AUTOMATIC_WAIT_MS.min(with_jitter(base, jitter)))
}

/// Port of `persistentCooldownMs` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:143`).
pub fn persistent_cooldown_ms(
    previous_limits: i64,
    hint_ms: i64,
    jitter: f64,
) -> Result<i64, String> {
    let exponent = previous_limits.clamp(0, 16);
    let mut base = 60_000i64;
    for _ in 0..exponent {
        if base >= MAX_PROVIDER_COOLDOWN_MS {
            break;
        }
        base = MAX_PROVIDER_COOLDOWN_MS.min(base * 2);
    }
    let calculated = MAX_PROVIDER_COOLDOWN_MS.min(with_jitter(base, jitter));
    Ok(if hint_ms >= 0 {
        calculated.max(hint_ms)
    } else {
        calculated
    })
}

/// Port of `isDnsOrTlsOutage` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:157`).
pub fn is_dns_or_tls_outage(_status: i64, message: Option<String>) -> Result<bool, String> {
    let e = message.as_deref().unwrap_or("").to_lowercase();
    Ok(e.contains("unable to resolve host")
        || e.contains("unknownhostexception")
        || e.contains("sslhandshakeexception")
        || e.contains("certpathvalidatorexception")
        || e.contains("ssl exception")
        || e.contains("tlsexception")
        || e.contains("network is unreachable")
        || e.contains("connection refused"))
}

/// Port of `isContextLimit` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:165`).
pub fn is_context_limit(status: i64, message: Option<String>) -> Result<bool, String> {
    let e = message.as_deref().unwrap_or("").to_lowercase();
    Ok(status == 413
        || e.contains("context_length_exceeded")
        || e.contains("maximum context")
        || e.contains("context window")
        || e.contains("context length")
        || e.contains("prompt too long"))
}

/// Port of `isOutputLimit` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:172`).
pub fn is_output_limit(_status: i64, message: Option<String>) -> Result<bool, String> {
    let e = message.as_deref().unwrap_or("").to_lowercase();
    Ok(
        (e.contains("max_tokens") && (e.contains("exceed") || e.contains("too large")))
            || e.contains("maximum output")
            || e.contains("output token limit")
            || e.contains("max output tokens"),
    )
}

/// Port of `isMalformedStream` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:179`).
pub fn is_malformed_stream(message: Option<String>) -> Result<bool, String> {
    let e = message.as_deref().unwrap_or("").to_lowercase();
    Ok(e.contains("unexpected end of stream")
        || e.contains("eofexception")
        || e.contains("malformed stream")
        || e.contains("corrupt stream")
        || e.contains("stream format error")
        || e.contains("partial stream"))
}

/// Port of `shouldResumeSameProviderSession` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:192`).
pub fn should_resume_same_provider_session(
    wait_ms: i64,
    completed_resumes: i64,
) -> Result<bool, String> {
    Ok(wait_ms > MAX_AUTOMATIC_WAIT_MS
        && wait_ms <= MAX_SESSION_COOLDOWN_RESUME_MS
        && completed_resumes < MAX_SESSION_COOLDOWN_RESUMES)
}

/// Port of `canRetryPlain` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:197`).
pub fn can_retry_plain(status: i64, error: Option<String>) -> Result<bool, String> {
    if status != 400 || classify_name(status, error.clone())? != "OTHER" {
        return Ok(false);
    }
    let e = error.as_deref().unwrap_or("").to_lowercase();
    let optional_field =
        e.contains("thinking") || e.contains("reasoning") || e.contains("stream_options");
    Ok(optional_field
        && (e.contains("unsupported")
            || e.contains("unrecognized")
            || e.contains("unknown")
            || e.contains("extra inputs")
            || e.contains("extra fields")
            || e.contains("not permitted")))
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "classifyName" => {
            let out = classify_name(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "providerKey" => {
            let out = provider_key(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "retryAfterBodyMs" => {
            let out = retry_after_body_ms(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "retryDelayMsByName" => {
            let out = retry_delay_ms_by_name(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::num(args, 3)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "persistentCooldownMs" => {
            let out = persistent_cooldown_ms(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::num(args, 2)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isDnsOrTlsOutage" => {
            let out =
                is_dns_or_tls_outage(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isContextLimit" => {
            let out = is_context_limit(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isOutputLimit" => {
            let out = is_output_limit(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isMalformedStream" => {
            let out = is_malformed_stream(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "shouldResumeSameProviderSession" => {
            let out = should_resume_same_provider_session(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "canRetryPlain" => {
            let out = can_retry_plain(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

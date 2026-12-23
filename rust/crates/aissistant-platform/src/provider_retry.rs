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
        || status == 529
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
        || e.contains("prompt is too long")
        || e.contains("request too large")
        || e.contains("payload too large")
        || e.contains("request_too_large")
        || e.contains("exceed_context_size_error")
        || e.contains("exceeds the available context size")
        || e.contains("exceeds available context")
        || (e.contains("context size") && e.contains("exceed"))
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
    } else if let Some(stripped) = base.strip_suffix("/messages") {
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
        || e.contains("prompt too long")
        || e.contains("prompt is too long")
        || e.contains("exceed_context_size_error")
        || e.contains("exceeds the available context size")
        || e.contains("exceeds available context")
        || (e.contains("context size") && e.contains("exceed")))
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

/// Classifies HTTP 400/422 parameter rejection errors into a surgical retry action.
/// Returns one of: `ADAPTIVE_THINKING`, `USE_MAX_COMPLETION_TOKENS`, `OMIT_MAX_TOKENS`,
/// `OMIT_TEMPERATURE`, `OMIT_STREAM_OPTIONS`, `OMIT_REASONING_REPLAY`, `OMIT_THINKING`, or `NONE`.
pub fn classify_param_rejection(status: i64, error: Option<String>) -> Result<String, String> {
    if (status != 400 && status != 422) || classify_name(status, error.clone())? != "OTHER" {
        return Ok("NONE".to_string());
    }
    let e = error.as_deref().unwrap_or("").to_lowercase();
    if e.is_empty()
        || e.contains("model not found")
        || e.contains("unsupported model")
        || e.contains("model does not exist")
        || e.contains("invalid model")
        || e.contains("no such model")
    {
        return Ok("NONE".to_string());
    }

    let is_rejection_phrase = e.contains("unsupported")
        || e.contains("not supported")
        || e.contains("is not supported")
        || e.contains("unrecognized")
        || e.contains("unknown field")
        || e.contains("unknown parameter")
        || e.contains("unknown_parameter")
        || e.contains("unexpected keyword")
        || e.contains("extra inputs")
        || e.contains("extra fields")
        || e.contains("not permitted")
        || e.contains("not allowed")
        || e.contains("invalid_request_error")
        || e.contains("cannot be used")
        || e.contains("must not be set")
        || e.contains("disallowed")
        || e.contains("not valid for")
        || e.contains("invalid value")
        || e.contains("does not support")
        || e.contains("not enabled for")
        || e.contains("use 'max_completion_tokens'")
        || e.contains("use \"max_completion_tokens\"");

    let is_reasoning_backfill = e.contains("reasoning_content")
        && (e.contains("must be passed") || e.contains("missing") || e.contains("required"));
    if is_reasoning_backfill {
        return Ok("NONE".to_string());
    }

    let is_adaptive_or_mandatory = (e.contains("thinking") || e.contains("reasoning"))
        && (e.contains("thinking.type.adaptive")
            || e.contains("type.adaptive")
            || e.contains("use \"thinking.type.adaptive\"")
            || e.contains("use adaptive")
            || e.contains("thinking.type.disabled")
            || e.contains("cannot be disabled")
            || e.contains("can't be disabled")
            || e.contains("mandatory")
            || e.contains("cannot disable")
            || e.contains("must be enabled")
            || (e.contains("adaptive") && e.contains("disabled")));
    if is_adaptive_or_mandatory {
        return Ok("ADAPTIVE_THINKING".to_string());
    }

    if e.contains("max_completion_tokens") && (e.contains("max_tokens") || is_rejection_phrase) {
        return Ok("USE_MAX_COMPLETION_TOKENS".to_string());
    }

    if (e.contains("max_tokens") || e.contains("max_completion_tokens"))
        && is_rejection_phrase
        && !e.contains("exceed")
        && !e.contains("too large")
    {
        return Ok("OMIT_MAX_TOKENS".to_string());
    }

    if (e.contains("temperature") || e.contains("top_p") || e.contains("sampling"))
        && is_rejection_phrase
    {
        return Ok("OMIT_TEMPERATURE".to_string());
    }

    if e.contains("stream_options") && is_rejection_phrase {
        return Ok("OMIT_STREAM_OPTIONS".to_string());
    }

    if (e.contains("reasoning_content")
        || e.contains("reasoning_details")
        || e.contains("thinking_signature"))
        && is_rejection_phrase
    {
        return Ok("OMIT_REASONING_REPLAY".to_string());
    }

    if (e.contains("thinking")
        || e.contains("reasoning_effort")
        || e.contains("reasoning")
        || e.contains("output_config")
        || e.contains("chat_template_kwargs"))
        && is_rejection_phrase
    {
        return Ok("OMIT_THINKING".to_string());
    }

    Ok("NONE".to_string())
}

/// Port of `canRetryPlain` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:197`).
pub fn can_retry_plain(status: i64, error: Option<String>) -> Result<bool, String> {
    Ok(classify_param_rejection(status, error)? != "NONE")
}

fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = y - if m <= 2 { 1 } else { 0 };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

fn days_in_month(y: i64, m: i64) -> i64 {
    let leap = (y % 4 == 0 && y % 100 != 0) || (y % 400 == 0);
    match m {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 => {
            if leap {
                29
            } else {
                28
            }
        }
        _ => 0,
    }
}

fn parse_rfc1123_epoch_ms(s: &str) -> Option<i64> {
    let mut rest = s;
    let expected_dow: Option<i64> = if let Some((dow, after)) = rest.split_once(", ") {
        let code = match dow {
            "Sun" => 0,
            "Mon" => 1,
            "Tue" => 2,
            "Wed" => 3,
            "Thu" => 4,
            "Fri" => 5,
            "Sat" => 6,
            _ => return None,
        };
        rest = after;
        Some(code)
    } else {
        None
    };

    let parts: Vec<&str> = rest.split(' ').collect();
    if parts.len() != 5 {
        return None;
    }
    let (day_s, mon_s, year_s, time_s, zone_s) = (parts[0], parts[1], parts[2], parts[3], parts[4]);
    if day_s.is_empty() || day_s.len() > 2 || !day_s.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let day: i64 = day_s.parse().ok()?;
    let month: i64 = match mon_s {
        "Jan" => 1,
        "Feb" => 2,
        "Mar" => 3,
        "Apr" => 4,
        "May" => 5,
        "Jun" => 6,
        "Jul" => 7,
        "Aug" => 8,
        "Sep" => 9,
        "Oct" => 10,
        "Nov" => 11,
        "Dec" => 12,
        _ => return None,
    };
    if year_s.len() != 4 || !year_s.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let year: i64 = year_s.parse().ok()?;
    if day < 1 || day > days_in_month(year, month) {
        return None;
    }
    let tparts: Vec<&str> = time_s.split(':').collect();
    if (tparts.len() != 2 && tparts.len() != 3)
        || tparts
            .iter()
            .any(|p| p.len() != 2 || !p.bytes().all(|b| b.is_ascii_digit()))
    {
        return None;
    }
    let hour: i64 = tparts[0].parse().ok()?;
    let min: i64 = tparts[1].parse().ok()?;
    let sec: i64 = if tparts.len() == 3 {
        tparts[2].parse().ok()?
    } else {
        0
    };
    if hour > 23 || min > 59 || sec > 59 {
        return None;
    }
    let offset_secs: i64 = match zone_s {
        "GMT" | "UT" | "Z" => 0,
        _ if zone_s.len() == 5
            && (zone_s.starts_with('+') || zone_s.starts_with('-'))
            && zone_s[1..].bytes().all(|b| b.is_ascii_digit()) =>
        {
            let oh: i64 = zone_s[1..3].parse().ok()?;
            let om: i64 = zone_s[3..5].parse().ok()?;
            if oh > 23 || om > 59 {
                return None;
            }
            let mag = oh * 3600 + om * 60;
            if zone_s.starts_with('-') { -mag } else { mag }
        }
        _ => return None,
    };
    let days = days_from_civil(year, month, day);
    if let Some(dow) = expected_dow {
        let actual_dow = (days + 4).rem_euclid(7);
        if actual_dow != dow {
            return None;
        }
    }
    let secs = days * 86_400 + hour * 3600 + min * 60 + sec - offset_secs;
    secs.checked_mul(1000)
}

/// Port of `retryAfterMs` (`app-src/src/com/aissistant/app/ProviderRetryPolicy.java:36`).
pub fn retry_after_ms(raw: Option<String>, now_ms: i64) -> Result<i64, String> {
    let Some(raw_str) = raw else {
        return Ok(-1);
    };
    let value = java_trim(&raw_str);
    if value.is_empty() {
        return Ok(-1);
    }
    if let Ok(seconds) = value.parse::<f64>() {
        if !seconds.is_finite() || seconds < 0.0 {
            return Ok(-1);
        }
        return Ok(milliseconds(seconds, 1000));
    }
    match parse_rfc1123_epoch_ms(value) {
        Some(at) => Ok(at.saturating_sub(now_ms).max(0)),
        None => Ok(-1),
    }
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
        "classifyParamRejection" => {
            let out =
                classify_param_rejection(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "canRetryPlain" => {
            let out = can_retry_plain(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "retryAfterMs" => {
            let out = retry_after_ms(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_numeric_and_rfc1123_retry_after() {
        assert_eq!(retry_after_ms(Some("1.25".into()), 0).unwrap(), 1250);
        assert_eq!(
            retry_after_ms(Some("Wed, 21 Oct 2015 07:28:00 GMT".into()), 1445412470000).unwrap(),
            10_000
        );
        assert_eq!(retry_after_ms(Some("bad".into()), 0).unwrap(), -1);
    }

    #[test]
    fn recognizes_llama_cpp_context_overflow() {
        let msg = r#"HTTP 400: {"error":{"code":400,"message":"request (8217 tokens) exceeds the available context size (8192 tokens), try increasing it","type":"exceed_context_size_error","n_prompt_tokens":8217,"n_ctx":8192}}"#;
        assert_eq!(
            classify_name(400, Some(msg.into())).unwrap(),
            "REQUEST_SIZE"
        );
        assert!(is_context_limit(400, Some(msg.into())).unwrap());
    }

    #[test]
    fn recognizes_anthropic_overload_and_provider_key_normalization() {
        assert_eq!(
            classify_name(529, Some(r#"{"error":{"type":"overloaded_error"}}"#.into())).unwrap(),
            "UPSTREAM_OVERLOAD"
        );
        assert_eq!(
            provider_key(
                Some("https://api.anthropic.com/v1".into()),
                Some("k".into())
            )
            .unwrap(),
            provider_key(
                Some("https://api.anthropic.com/v1/messages".into()),
                Some("k".into())
            )
            .unwrap()
        );
    }

    #[test]
    fn classifies_param_rejections_and_preserves_negative_guards() {
        let adaptive_err = r#""thinking.type.disabled" is not supported for this model. Use "thinking.type.adaptive""#;
        assert_eq!(
            classify_param_rejection(400, Some(adaptive_err.into())).unwrap(),
            "ADAPTIVE_THINKING"
        );
        assert!(can_retry_plain(400, Some(adaptive_err.into())).unwrap());

        assert_eq!(
            classify_param_rejection(422, Some("Unrecognized parameter: reasoning_effort".into()))
                .unwrap(),
            "OMIT_THINKING"
        );
        assert_eq!(
            classify_param_rejection(
                400,
                Some("temperature is not supported for this model".into())
            )
            .unwrap(),
            "OMIT_TEMPERATURE"
        );
        assert_eq!(
            classify_param_rejection(
                400,
                Some("Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead.".into())
            )
            .unwrap(),
            "USE_MAX_COMPLETION_TOKENS"
        );
        assert_eq!(
            classify_param_rejection(400, Some("unsupported parameter stream_options".into()))
                .unwrap(),
            "OMIT_STREAM_OPTIONS"
        );
        assert_eq!(
            classify_param_rejection(
                400,
                Some("Extra inputs are not permitted: reasoning_content".into())
            )
            .unwrap(),
            "OMIT_REASONING_REPLAY"
        );
        assert_eq!(
            classify_param_rejection(400, Some("model not found".into())).unwrap(),
            "NONE"
        );
        assert_eq!(
            classify_param_rejection(400, Some("unsupported model".into())).unwrap(),
            "NONE"
        );
        assert_eq!(
            classify_param_rejection(400, Some("reasoning_content is required".into())).unwrap(),
            "NONE"
        );
        assert_eq!(
            classify_param_rejection(
                400,
                Some("invalid_request_error: reasoning_content must be passed".into())
            )
            .unwrap(),
            "NONE"
        );
    }
}

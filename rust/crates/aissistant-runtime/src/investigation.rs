//! Investigation evidence and claim verification.

use serde_json::Value;

use regex::Regex;
use std::sync::OnceLock;

const OBSERVATION_LIMIT: usize = 2100;
const REFERENCE_OBSERVATION_LIMIT: usize = 9000;
const REL_OBSERVED: &str = "OBSERVED";
const REL_DERIVED: &str = "DERIVED";
const REL_HYPOTHESIS: &str = "HYPOTHESIS";
const REL_DECISION: &str = "DECISION";

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn utf16_slice(s: &str, start: usize, end: usize) -> String {
    let units: Vec<u16> = s.encode_utf16().collect();
    let s_idx = start.min(units.len());
    let e_idx = end.min(units.len()).max(s_idx);
    String::from_utf16_lossy(&units[s_idx..e_idx])
}

fn ws_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?-u)\s+").unwrap())
}

fn failed_act_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s)(?-u:\b)(?:act_app|scroll_app)(?-u:\b).*(?-u:\b)ok=false(?-u:\b)").unwrap()
    })
}

fn normalize_policy(text: Option<&str>) -> String {
    match text {
        None => String::new(),
        Some(t) => java_trim(&t.to_lowercase().replace('\u{2019}', "'")).to_string(),
    }
}

fn has_nonzero_exit_line(low: &str) -> bool {
    let mut start = 0usize;
    let bytes = low.as_bytes();
    let check_slice = |line: &str| {
        if let Some(rest) = line.strip_prefix("[exit ")
            && let Some(digits) = rest.strip_suffix(']')
        {
            let mut it = digits.bytes();
            return matches!(it.next(), Some(b'1'..=b'9')) && it.all(|b| b.is_ascii_digit());
        }
        false
    };
    let mut i = 0usize;
    while i < bytes.len() {
        let ch = low[i..].chars().next().expect("valid utf8");
        let ch_len = ch.len_utf8();
        if matches!(ch, '\n' | '\r' | '\u{0085}' | '\u{2028}' | '\u{2029}') {
            if check_slice(&low[start..i]) {
                return true;
            }
            if ch == '\r' && i + 1 < bytes.len() && bytes[i + 1] == b'\n' {
                i += 2;
            } else {
                i += ch_len;
            }
            start = i;
        } else {
            i += ch_len;
        }
    }
    check_slice(&low[start..])
}

fn policy_was_not_executed(output: &str) -> bool {
    let low = normalize_policy(Some(output));
    if !low.starts_with('[') {
        return false;
    }
    let Some(close_byte) = low.find(']') else {
        return false;
    };
    let close_u16 = low[..close_byte].encode_utf16().count();
    if close_u16 == 0 || close_u16 > 900 {
        return false;
    }
    let header = &low[..close_byte];
    header.contains("not executed") || header.contains("not_executed")
}

fn policy_failed(output: &str) -> bool {
    if policy_was_not_executed(output) {
        return false;
    }
    let low = normalize_policy(Some(output));
    low.starts_with("[tool error")
        || low.starts_with("error:")
        || low.contains("permission denied")
        || low.contains("command not found")
        || low.contains("not running visible")
        || failed_act_re().is_match(&low)
        || has_nonzero_exit_line(&low)
}

fn compact(value: Option<&str>) -> String {
    let Some(raw) = value else {
        return "tool action".to_string();
    };
    if java_trim(raw).is_empty() {
        return "tool action".to_string();
    }
    java_trim(&ws_re().replace_all(raw, " ")).to_string()
}

fn excerpt(value: &str, cap: usize) -> String {
    let len = value.encode_utf16().count();
    if len <= cap {
        return value.to_string();
    }
    let half = (cap / 2).max(1);
    format!(
        "{}\n[... {} characters omitted; read saved evidence for the omitted range ...]\n{}",
        utf16_slice(value, 0, half),
        len - cap,
        utf16_slice(value, len - half, len)
    )
}

fn head_excerpt(value: &str, cap: usize, ev_id: &str) -> String {
    let len = value.encode_utf16().count();
    if len <= cap {
        return value.to_string();
    }
    let omitted = len - cap;
    format!(
        "{}\n[... {omitted} more characters; call read_evidence(id=\"{ev_id}\", offset={cap}) to read further ...]",
        utf16_slice(value, 0, cap)
    )
}

/// Port of `transitionTier` (`app-src/src/com/aissistant/app/runtime/InvestigationLedger.java:86`).
pub fn transition_tier(
    current_tier: Option<String>,
    verified_by_evidence: bool,
) -> Result<String, String> {
    let Some(tier) = current_tier else {
        return Ok(REL_OBSERVED.to_string());
    };
    if tier == REL_HYPOTHESIS {
        return Ok(if verified_by_evidence {
            REL_DERIVED
        } else {
            REL_HYPOTHESIS
        }
        .to_string());
    }
    if tier == REL_DERIVED {
        return Ok(if verified_by_evidence {
            REL_DECISION
        } else {
            REL_DERIVED
        }
        .to_string());
    }
    Ok(tier)
}

/// Port of `isClaimVerified` (`app-src/src/com/aissistant/app/runtime/InvestigationLedger.java:100`).
pub fn is_claim_verified(
    artifact_path: Option<String>,
    hash: Option<String>,
    exit_code: Option<i64>,
    explicit_verified: bool,
) -> Result<bool, String> {
    if explicit_verified {
        return Ok(true);
    }
    if artifact_path
        .as_deref()
        .is_some_and(|p| !java_trim(p).is_empty())
    {
        return Ok(true);
    }
    if hash
        .as_deref()
        .is_some_and(|h| java_trim(h).encode_utf16().count() >= 8)
    {
        return Ok(true);
    }
    Ok(exit_code == Some(0))
}

/// Port of `modelRecord` (`app-src/src/com/aissistant/app/runtime/InvestigationLedger.java:112`).
pub fn model_record(
    action: Option<String>,
    output: Option<String>,
    evidence_id: Option<String>,
) -> Result<String, String> {
    let raw_action = compact(action.as_deref());
    let raw_output = output
        .as_deref()
        .map(java_trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("(no output)");
    let failed = policy_failed(raw_output);
    let record_type = if failed { "UNKNOWN" } else { "OBSERVATION" };
    let limitation = if failed {
        "The operation did not establish the requested fact; use a fresh check to observe the current target before replaying an effect."
    } else {
        "Raw tool evidence is scoped to this operation and does not by itself prove the requested outcome."
    };
    let ev_id = evidence_id.as_deref().unwrap_or("unavailable");
    let body =
        if raw_action.starts_with("search_reference") || raw_action.starts_with("read_reference") {
            head_excerpt(raw_output, REFERENCE_OBSERVATION_LIMIT, ev_id)
        } else {
            excerpt(raw_output, OBSERVATION_LIMIT)
        };
    Ok(format!(
        "EVIDENCE RECORD\n\
         TYPE: {record_type}\n\
         SOURCE: {raw_action}\n\
         OBSERVATION:\n{body}\n\
         LIMITATIONS: {limitation}\n\
         EVIDENCE ID: {ev_id}\n\
         NEXT DECISION: distinguish what this record proves from what remains unknown; use the smallest next check."
    ))
}

/// Port of `historicalRecord` (`app-src/src/com/aissistant/app/runtime/InvestigationLedger.java:131`).
pub fn historical_record(output: Option<String>) -> Result<String, String> {
    let text = output.as_deref().unwrap_or("(no output)");
    Ok(format!(
        "{}\n[HISTORICAL EVIDENCE RETRIEVED: this retrieval was not saved again. Use its source facts; do not read evidence of this retrieval.]",
        excerpt(text, 2400)
    ))
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "transitionTier" => {
            let out = transition_tier(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isClaimVerified" => {
            let out = is_claim_verified(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "modelRecord" => {
            let out = model_record(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "historicalRecord" => {
            let out = historical_record(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reference_model_record_preserves_head_and_emits_offset_hint() {
        let prefix = "HEAD_";
        let middle = "M".repeat(6000);
        let suffix = "_END";
        let long_page = format!("{prefix}{middle}{suffix}{}", "Z".repeat(4000));
        let rec = model_record(
            Some("read_reference {\"url\":\"https://example.org\"}".to_string()),
            Some(long_page),
            Some("e-1.txt".to_string()),
        )
        .unwrap();
        assert!(rec.contains(&format!("{prefix}{middle}")));
        assert!(rec.contains("call read_evidence(id=\"e-1.txt\", offset=9000)"));
        assert!(!rec.contains("read saved evidence for the omitted range"));
    }
}

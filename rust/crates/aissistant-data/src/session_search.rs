//! Session search query parsing and matching.

use serde_json::Value;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn scope_from_prefix(raw: &str) -> Option<&'static str> {
    let upper = java_trim(raw).to_ascii_uppercase();
    match upper.as_str() {
        "SUMMARY" => Some("SUMMARY"),
        "USER" => Some("USER"),
        "ASSISTANT" => Some("ASSISTANT"),
        "PLAN" => Some("PLAN"),
        "COMMAND" => Some("COMMAND"),
        "ARTIFACT" => Some("ARTIFACT"),
        "EVIDENCE" => Some("EVIDENCE"),
        _ => None,
    }
}

fn contains_lower(value: Option<&str>, needle: &str) -> bool {
    value.is_some_and(|v| v.to_lowercase().contains(needle))
}

/// Port of `parseScopeName` (`app-src/src/com/aissistant/app/data/SessionSearch.java:21`).
pub fn parse_scope_name(raw: Option<String>) -> Result<String, String> {
    let text = raw.as_deref().map(java_trim).unwrap_or("");
    if let Some(split) = text.find(':')
        && split > 0
        && let Some(scope) = scope_from_prefix(&text[..split])
    {
        return Ok(scope.to_string());
    }
    Ok("SUMMARY".to_string())
}

/// Port of `parseTerm` (`app-src/src/com/aissistant/app/data/SessionSearch.java:31`).
pub fn parse_term(raw: Option<String>) -> Result<String, String> {
    let text = raw.as_deref().map(java_trim).unwrap_or("");
    if let Some(split) = text.find(':')
        && split > 0
        && scope_from_prefix(&text[..split]).is_some()
    {
        return Ok(java_trim(&text[split + 1..]).to_string());
    }
    Ok(text.to_string())
}

/// Port of `matchesBubbleFields` (`app-src/src/com/aissistant/app/data/SessionSearch.java:84`).
#[allow(clippy::too_many_arguments)]
pub fn matches_bubble_fields(
    scope_name: Option<String>,
    role: Option<String>,
    text: Option<String>,
    phase: Option<String>,
    latest: Option<String>,
    files_str: Option<String>,
    evidence_count: i64,
    needle: Option<String>,
) -> Result<bool, String> {
    let Some(ndl) = needle.as_deref() else {
        return Ok(false);
    };
    let scope = scope_name.as_deref().unwrap_or("");
    let r = role.as_deref().unwrap_or("");
    match scope {
        "USER" => Ok(r == "user" && contains_lower(text.as_deref(), ndl)),
        "ASSISTANT" => Ok(r == "assistant" && contains_lower(text.as_deref(), ndl)),
        "PLAN" => {
            if r != "run_activity" {
                return Ok(false);
            }
            let combined = format!(
                "{}\n{}",
                phase.as_deref().unwrap_or(""),
                latest.as_deref().unwrap_or("")
            );
            Ok(contains_lower(Some(&combined), ndl))
        }
        "COMMAND" => Ok(r == "tool"
            && text.as_deref().is_some_and(|t| t.starts_with("$ "))
            && contains_lower(text.as_deref(), ndl)),
        "ARTIFACT" => Ok(r == "run_activity" && contains_lower(files_str.as_deref(), ndl)),
        "EVIDENCE" => {
            if r != "run_activity" {
                return Ok(false);
            }
            let ev_str = evidence_count.to_string();
            Ok(contains_lower(latest.as_deref(), ndl) || contains_lower(Some(&ev_str), ndl))
        }
        _ => Ok(false),
    }
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "parseScopeName" => {
            let out = parse_scope_name(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "parseTerm" => {
            let out = parse_term(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "matchesBubbleFields" => {
            let out = matches_bubble_fields(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
                crate::codec::arg(args, 4)?,
                crate::codec::arg(args, 5)?,
                crate::codec::arg(args, 6)?,
                crate::codec::arg(args, 7)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_scopes_and_matches_fields() {
        assert_eq!(
            parse_scope_name(Some("command: id".into())).unwrap(),
            "COMMAND"
        );
        assert_eq!(parse_term(Some("command:  id ".into())).unwrap(), "id");
        assert_eq!(
            parse_scope_name(Some("unknown:foo".into())).unwrap(),
            "SUMMARY"
        );
        assert!(
            matches_bubble_fields(
                Some("COMMAND".into()),
                Some("tool".into()),
                Some("$ dumpsys activity".into()),
                None,
                None,
                None,
                0,
                Some("dumpsys".into())
            )
            .unwrap()
        );
    }
}

//! Session export filename sanitization and digests.

use serde_json::Value;

use sha2::{Digest, Sha256};

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn contains_api_key_pattern(low: &str) -> bool {
    let mut start = 0usize;
    while let Some(rel) = low[start..].find("api") {
        let idx = start + rel + 3;
        let rest = &low[idx..];
        if rest.starts_with("key") {
            return true;
        }
        if let Some(ch) = rest.chars().next()
            && rest[ch.len_utf8()..].starts_with("key")
        {
            return true;
        }
        start = start + rel + 1;
    }
    false
}

/// Port of `sanitizeFileNameTitle` (`app-src/src/com/aissistant/app/data/SessionExport.java:81`).
pub fn sanitize_file_name_title(title: Option<String>) -> Result<String, String> {
    let safe_title = title.as_deref().map(java_trim).unwrap_or("");
    let mut collapsed = String::with_capacity(safe_title.len().min(48));
    let mut prev_underscore = false;
    for ch in safe_title.chars() {
        let mapped = if ch.is_ascii_alphanumeric() || matches!(ch, '.' | '-') {
            ch
        } else {
            '_'
        };
        if mapped == '_' {
            if !prev_underscore {
                collapsed.push('_');
                prev_underscore = true;
            }
        } else {
            collapsed.push(mapped);
            prev_underscore = false;
        }
    }
    if collapsed.is_empty() {
        return Ok("session".to_string());
    }
    if collapsed.len() > 48 {
        collapsed.truncate(48);
    }
    Ok(collapsed)
}

/// Port of `isSensitiveExportKey` (`app-src/src/com/aissistant/app/data/SessionExport.java:294`).
pub fn is_sensitive_export_key(key: Option<String>) -> Result<bool, String> {
    let Some(raw) = key else {
        return Ok(false);
    };
    let low = raw.to_lowercase();
    if low
        .chars()
        .any(|c| matches!(c, '\n' | '\r' | '\u{0085}' | '\u{2028}' | '\u{2029}'))
    {
        return Ok(false);
    }
    Ok(contains_api_key_pattern(&low)
        || low.contains("password")
        || low.contains("secret")
        || low.contains("token")
        || low.contains("credential")
        || low.contains("draft"))
}

/// Port of `sha256Hex` (`app-src/src/com/aissistant/app/data/SessionExport.java:314`).
pub fn sha256_hex(value: Option<String>) -> Result<String, String> {
    let input = value.unwrap_or_default();
    let digest = Sha256::digest(input.as_bytes());
    let mut out = String::with_capacity(64);
    for byte in digest {
        use std::fmt::Write;
        let _ = write!(out, "{byte:02x}");
    }
    Ok(out)
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "sanitizeFileNameTitle" => {
            let out = sanitize_file_name_title(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isSensitiveExportKey" => {
            let out = is_sensitive_export_key(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "sha256Hex" => {
            let out = sha256_hex(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn export_helpers_match_java() {
        assert_eq!(
            sanitize_file_name_title(Some("  ".into())).unwrap(),
            "session"
        );
        assert_eq!(
            sanitize_file_name_title(Some("a!__b".into())).unwrap(),
            "a_b"
        );
        assert!(is_sensitive_export_key(Some("apiKey".into())).unwrap());
        assert!(is_sensitive_export_key(Some("api_key".into())).unwrap());
        assert!(is_sensitive_export_key(Some("user_draft".into())).unwrap());
        assert!(!is_sensitive_export_key(Some("api_key\nline2".into())).unwrap());
        assert!(!is_sensitive_export_key(Some("title".into())).unwrap());
        assert_eq!(
            sha256_hex(Some("".into())).unwrap(),
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        );
    }
}

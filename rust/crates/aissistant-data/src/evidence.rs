//! Evidence hashing and bounded snippet formatting.

use serde_json::Value;

use sha2::{Digest, Sha256};

fn utf16_slice(s: &str, start: usize, end: usize) -> String {
    let units: Vec<u16> = s.encode_utf16().collect();
    let s_idx = start.min(units.len());
    let e_idx = end.min(units.len()).max(s_idx);
    String::from_utf16_lossy(&units[s_idx..e_idx])
}

/// Port of `contentAddressedId` (`app-src/src/com/aissistant/app/data/run/Evidence.java:65`).
pub fn content_addressed_id(
    source: Option<String>,
    content: Option<String>,
) -> Result<String, String> {
    let input = format!(
        "{}:{}",
        source.as_deref().unwrap_or(""),
        content.as_deref().unwrap_or("")
    );
    let digest = Sha256::digest(input.as_bytes());
    let mut out = String::with_capacity(3 + 16);
    out.push_str("ev_");
    for byte in &digest[..8] {
        use std::fmt::Write;
        let _ = write!(out, "{byte:02x}");
    }
    Ok(out)
}

/// Port of `boundedSnippet` (`app-src/src/com/aissistant/app/data/run/Evidence.java:80`).
pub fn bounded_snippet(content: Option<String>, max_chars: i64) -> Result<String, String> {
    let Some(text) = content else {
        return Ok(String::new());
    };
    let u16_len = text.encode_utf16().count();
    if max_chars < 0 {
        return Err(format!(
            "StringIndexOutOfBoundsException: Range [0, {max_chars}) out of bounds for length {u16_len}"
        ));
    }
    let cap = max_chars as usize;
    if u16_len <= cap {
        return Ok(text);
    }
    Ok(format!("{}... [truncated]", utf16_slice(&text, 0, cap)))
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "contentAddressedId" => {
            let out =
                content_addressed_id(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "boundedSnippet" => {
            let out = bounded_snippet(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn content_id_and_snippet_match_java() {
        let id = content_addressed_id(Some("shell".into()), Some("ok".into())).unwrap();
        assert!(id.starts_with("ev_"));
        assert_eq!(id.len(), 19);
        assert_eq!(bounded_snippet(None, 10).unwrap(), "");
        assert_eq!(
            bounded_snippet(Some("abcdef".into()), 4).unwrap(),
            "abcd... [truncated]"
        );
        assert!(
            bounded_snippet(Some("abc".into()), -1)
                .unwrap_err()
                .contains("StringIndexOutOfBoundsException")
        );
    }
}

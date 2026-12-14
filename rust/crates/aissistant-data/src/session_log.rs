//! Session journal safe line formatting.

use serde_json::Value;

/// Port of `safe` (`app-src/src/com/aissistant/app/data/SessionLog.java:49`).
pub fn safe(id: Option<String>) -> Result<String, String> {
    let Some(raw) = id else {
        return Ok("default".to_string());
    };
    if raw.is_empty() {
        return Ok("default".to_string());
    }
    Ok(raw
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || matches!(c, '_' | '.' | '-') {
                c
            } else {
                '_'
            }
        })
        .collect())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "safe" => {
            let out = safe(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitizes_session_ids() {
        assert_eq!(safe(None).unwrap(), "default");
        assert_eq!(safe(Some("".into())).unwrap(), "default");
        assert_eq!(safe(Some("abc-1.2_3".into())).unwrap(), "abc-1.2_3");
        assert_eq!(safe(Some("a/b c:😀".into())).unwrap(), "a_b_c__");
    }
}

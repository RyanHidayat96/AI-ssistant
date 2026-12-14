//! Durable run ID validation and repository paths.

use serde_json::Value;

/// Port of `validRunId` (`app-src/src/com/aissistant/app/data/run/DurableRunRepository.java:219`).
pub fn valid_run_id(run_id: Option<String>) -> Result<bool, String> {
    let Some(id) = run_id else {
        return Ok(false);
    };
    let bytes = id.as_bytes();
    if bytes.is_empty() || bytes.len() > 128 {
        return Ok(false);
    }
    if !bytes[0].is_ascii_alphanumeric() {
        return Ok(false);
    }
    Ok(bytes[1..]
        .iter()
        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'.' | b'-')))
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "validRunId" => {
            let out = valid_run_id(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_run_ids_strictly() {
        assert!(valid_run_id(Some("run_2026-11.1".into())).unwrap());
        assert!(!valid_run_id(None).unwrap());
        assert!(!valid_run_id(Some("".into())).unwrap());
        assert!(!valid_run_id(Some("../escape".into())).unwrap());
        assert!(!valid_run_id(Some("-lead".into())).unwrap());
        assert!(!valid_run_id(Some("a".repeat(129))).unwrap());
    }
}

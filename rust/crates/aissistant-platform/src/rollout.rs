//! Feature flag and release rollout gates.

use serde_json::Value;

/// Port of `isKnown` (`app-src/src/com/aissistant/app/ReleaseRollout.java:29`).
pub fn is_known(name: Option<String>) -> Result<bool, String> {
    let Some(flag) = name.as_deref() else {
        return Ok(false);
    };
    Ok(matches!(
        flag,
        "runtime_ledger_v2"
            | "runtime_progressive_history_v2"
            | "runtime_activity_ui_v2"
            | "runtime_queue_v2"
            | "runtime_context_v2"
            | "runtime_tool_registry_v2"
            | "runtime_target_lease_v2"
            | "runtime_export_v2"
            | "runtime_diagnostics_v2"
    ))
}

/// Port of `defaultEnabled` (`app-src/src/com/aissistant/app/ReleaseRollout.java:31`).
pub fn default_enabled(name: Option<String>) -> Result<bool, String> {
    is_known(name)
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "isKnown" => {
            let out = is_known(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "defaultEnabled" => {
            let out = default_enabled(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn known_flags_match() {
        assert!(is_known(Some("runtime_ledger_v2".into())).unwrap());
        assert!(!is_known(None).unwrap());
        assert!(!default_enabled(Some("unknown".into())).unwrap());
    }
}

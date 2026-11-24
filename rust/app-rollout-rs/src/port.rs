//! The Rust port of `app-src/src/com/aissistant/app/ReleaseRollout.java`.

#![forbid(unsafe_code)]

/// Port of `isKnown` (`app-src/src/com/aissistant/app/ReleaseRollout.java:29`).
pub fn is_known(name: Option<String>) -> Result<bool, String> {
    let Some(flag) = name.as_deref() else {
        return Ok(false);
    };
    Ok(matches!(
        flag,
        "codex_ledger_v2"
            | "codex_progressive_history_v2"
            | "codex_activity_ui_v2"
            | "codex_queue_v2"
            | "codex_context_v2"
            | "codex_tool_registry_v2"
            | "codex_target_lease_v2"
            | "codex_export_v2"
            | "codex_diagnostics_v2"
    ))
}

/// Port of `defaultEnabled` (`app-src/src/com/aissistant/app/ReleaseRollout.java:31`).
pub fn default_enabled(name: Option<String>) -> Result<bool, String> {
    is_known(name)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn known_flags_match() {
        assert!(is_known(Some("codex_ledger_v2".into())).unwrap());
        assert!(!is_known(None).unwrap());
        assert!(!default_enabled(Some("unknown".into())).unwrap());
    }
}

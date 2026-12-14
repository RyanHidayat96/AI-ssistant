//! Pure Rust domain logic for Wave 9 (`TableScrollRenderer`, `CodeBlockCardView`,
//! `LocalModelCatalog`, `LocalModelFiles`, `StorageMaintenance`, `RuntimeDiagnostics`,
//! and `CapabilityCatalog`).

#![forbid(unsafe_code)]

use serde_json::{Value, json};

pub mod capability;
pub mod code_blocks;
pub mod diagnostics;
pub mod local_models;
pub mod storage;
pub mod table;

fn arg<T: serde::de::DeserializeOwned>(args: &[Value], i: usize) -> Result<T, String> {
    serde_json::from_value(args.get(i).cloned().unwrap_or(Value::Null))
        .map_err(|e| format!("argument {i}: {e}"))
}

fn to_json<T: serde::Serialize>(res: Result<T, String>) -> Result<Value, String> {
    serde_json::to_value(res?).map_err(|e| e.to_string())
}

fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        // TableScrollRenderer
        "containsTable" => to_json(table::contains_table(arg(args, 0)?)),
        "parseTable" => to_json(table::parse_table(arg(args, 0)?)),
        "formatAligned" => to_json(table::format_aligned(
            arg(args, 0)?,
            arg(args, 1)?,
            arg(args, 2)?,
        )),
        // CodeBlockCardView
        "containsCodeBlock" => to_json(code_blocks::contains_code_block(arg(args, 0)?)),
        "extractCodeBlocks" => to_json(code_blocks::extract_code_blocks(arg(args, 0)?)),
        // LocalModelCatalog + LocalModelFiles
        "parseCatalog" => to_json(local_models::parse_catalog(arg(args, 0)?)),
        "assessRam" => to_json(local_models::assess_ram(arg(args, 0)?, arg(args, 1)?)),
        "recommendedThreads" => to_json(local_models::recommended_threads(arg(args, 0)?)),
        "recommendedBatchThreads" => {
            to_json(local_models::recommended_batch_threads(arg(args, 0)?))
        }
        "recommendedCtxSize" => to_json(local_models::recommended_ctx_size(arg(args, 0)?)),
        "formatSizeGb" => to_json(local_models::format_size_gb(arg(args, 0)?)),
        "validateGgufHeader" => to_json(local_models::validate_gguf_header(arg(args, 0)?)),
        "sanitizeFilename" => to_json(local_models::sanitize_filename(
            arg(args, 0)?,
            arg(args, 1)?,
        )),
        "listGgufFiles" => to_json(local_models::list_gguf_files(arg(args, 0)?)),
        "deleteModelFile" => to_json(local_models::delete_model_file(
            arg(args, 0)?,
            arg(args, 1)?,
        )),
        "hasEnoughSpace" => to_json(local_models::has_enough_space(arg(args, 0)?, arg(args, 1)?)),
        // StorageMaintenance
        "sizeOf" => to_json(storage::size_of(arg(args, 0)?)),
        "managedBytes" => to_json(storage::managed_bytes(arg(args, 0)?)),
        "clearHistoricalEvidence" => to_json(storage::clear_historical_evidence(
            arg(args, 0)?,
            arg(args, 1)?,
        )),
        "clearCache" => to_json(storage::clear_cache(arg(args, 0)?)),
        "clearSessionExports" => to_json(storage::clear_session_exports(arg(args, 0)?)),
        "humanBytes" => to_json(storage::human_bytes(arg(args, 0)?)),
        // RuntimeDiagnostics
        "diagCount" => to_json(diagnostics::diag_count(arg(args, 0)?)),
        "diagDuration" => to_json(diagnostics::diag_duration(arg(args, 0)?, arg(args, 1)?)),
        "diagGauge" => to_json(diagnostics::diag_gauge(arg(args, 0)?, arg(args, 1)?)),
        "diagSnapshotJson" => to_json(diagnostics::diag_snapshot_json()),
        "diagMetricJson" => to_json(diagnostics::diag_metric_json(arg(args, 0)?)),
        "diagResetForTests" => to_json(diagnostics::diag_reset_for_tests()),
        // CapabilityCatalog
        "capOverview" => to_json(capability::cap_overview(
            arg(args, 0)?,
            arg(args, 1)?,
            arg(args, 2)?,
            arg(args, 3)?,
            arg(args, 4)?,
            arg(args, 5)?,
        )),
        "capDevice" => to_json(capability::cap_device(arg(args, 0)?, arg(args, 1)?)),
        "capLegacyHeader" => to_json(capability::cap_legacy_header(arg(args, 0)?, arg(args, 1)?)),
        "capToolRows" => to_json(capability::cap_tool_rows(arg(args, 0)?)),
        "capPage" => to_json(capability::cap_page(
            arg(args, 0)?,
            arg(args, 1)?,
            arg(args, 2)?,
        )),
        _ => Err(format!("no function `{name}`")),
    }
}

/// Runs `name` on the JSON array `args`; never unwinds into the caller.
pub fn call_json(name: &str, args: &str) -> String {
    let result = std::panic::catch_unwind(|| {
        let args: Vec<Value> = serde_json::from_str(args).map_err(|e| e.to_string())?;
        dispatch(name, &args)
    });
    match result {
        Ok(Ok(value)) => json!({"ok": value}),
        Ok(Err(message)) => json!({"error": message}),
        Err(panic) => {
            let message = panic
                .downcast_ref::<&str>()
                .map(ToString::to_string)
                .or_else(|| panic.downcast_ref::<String>().cloned())
                .unwrap_or_else(|| "panic".into());
            json!({"panic": message})
        }
    }
    .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn table_and_code_blocks() {
        let md = "| A | B |\n| --- | --- |\n| 1 | 2 |";
        assert!(table::contains_table(Some(md.to_string())).unwrap());
        let parsed: Value =
            serde_json::from_str(&table::parse_table(Some(md.to_string())).unwrap()).unwrap();
        assert_eq!(parsed["headers"].as_array().unwrap().len(), 2);

        let code_md = "Text\n```sh\necho hi\n```";
        assert!(code_blocks::contains_code_block(Some(code_md.to_string())).unwrap());
        let blocks: Value = serde_json::from_str(
            &code_blocks::extract_code_blocks(Some(code_md.to_string())).unwrap(),
        )
        .unwrap();
        assert_eq!(blocks[0]["language"], "sh");
        assert_eq!(blocks[0]["lineCount"], 1);
    }

    #[test]
    fn models_storage_diagnostics_and_capability() {
        assert_eq!(
            local_models::assess_ram(8 * 1024 * 1024 * 1024, 4).unwrap(),
            "OK"
        );
        assert_eq!(
            local_models::sanitize_filename(Some("/tmp/My Model?.gguf".to_string()), 1).unwrap(),
            "My_Model_.gguf"
        );
        assert_eq!(storage::human_bytes(2048).unwrap(), "2 KB");

        diagnostics::diag_reset_for_tests().unwrap();
        assert!(diagnostics::diag_count(Some("stream.gap".to_string())).unwrap());
        assert!(
            !diagnostics::diag_metric_json(Some("stream.gap".to_string()))
                .unwrap()
                .is_empty()
        );

        let page = capability::cap_page(
            "Built-in tools".to_string(),
            r#"["- a: one","- b: two"]"#.to_string(),
            1,
        )
        .unwrap();
        assert!(page.contains("Built-in tools 1-2 of 2"));
        assert!(capability::cap_page("Built-in tools".to_string(), "[]".to_string(), 2).is_err());
    }
}

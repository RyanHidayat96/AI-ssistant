//! Unified dispatcher entry for `runtime-apk-rs`.

use serde_json::{Value, json};

pub mod axml;
pub mod port;

fn arg<T: serde::de::DeserializeOwned>(args: &[Value], i: usize) -> Result<T, String> {
    serde_json::from_value(args.get(i).cloned().unwrap_or(Value::Null))
        .map_err(|e| format!("argument {i}: {e}"))
}

fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "inspectApk" => {
            let path: String = arg(args, 0)?;
            Ok(Value::String(port::inspect_apk(&path)?.to_string()))
        }
        "findSiblingSplitApks" => {
            let path: String = arg(args, 0)?;
            let out = port::find_sibling_split_apks(&path)?;
            serde_json::to_value(out).map_err(|e| e.to_string())
        }
        "formatMarkdown" => {
            let report_json: String = arg(args, 0)?;
            let out = port::format_markdown(&report_json)?;
            Ok(Value::String(out))
        }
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

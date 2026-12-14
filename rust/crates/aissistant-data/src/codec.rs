//! Shared JSON argument decoding and panic-safe invocation envelope.

use serde_json::{Value, json};
use std::time::{SystemTime, UNIX_EPOCH};

pub(crate) fn arg<T: serde::de::DeserializeOwned>(args: &[Value], i: usize) -> Result<T, String> {
    serde_json::from_value(args.get(i).cloned().unwrap_or(Value::Null))
        .map_err(|e| format!("argument {i}: {e}"))
}

pub(crate) fn now_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| i64::try_from(d.as_millis()).unwrap_or(i64::MAX))
        .unwrap_or(0)
}

pub(crate) fn to_json<T: serde::Serialize>(res: Result<T, String>) -> Result<Value, String> {
    serde_json::to_value(res?).map_err(|e| e.to_string())
}

pub(crate) fn invoke<F>(args_json: &str, f: F) -> String
where
    F: FnOnce(&[Value]) -> Result<Value, String>,
{
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let args: Vec<Value> = serde_json::from_str(args_json).map_err(|e| e.to_string())?;
        f(&args)
    }));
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

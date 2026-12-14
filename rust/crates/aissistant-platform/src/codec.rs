//! Shared JSON argument decoding and panic-safe invocation envelope.

use serde_json::{Value, json};

pub(crate) fn arg<T: serde::de::DeserializeOwned>(args: &[Value], i: usize) -> Result<T, String> {
    serde_json::from_value(args.get(i).cloned().unwrap_or(Value::Null))
        .map_err(|e| format!("argument {i}: {e}"))
}

pub(crate) fn num(args: &[Value], i: usize) -> Result<f64, String> {
    match args.get(i) {
        Some(Value::Object(o)) => match o.get("$num").and_then(Value::as_str) {
            Some("NaN") => Ok(f64::NAN),
            Some("Infinity") => Ok(f64::INFINITY),
            Some("-Infinity") => Ok(f64::NEG_INFINITY),
            Some("-0") => Ok(-0.0),
            _ => Err(format!("argument {i}: not a number")),
        },
        _ => arg(args, i),
    }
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

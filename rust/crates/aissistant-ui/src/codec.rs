//! Shared JSON argument decoding and panic-safe invocation envelope.

use serde_json::{Value, json};

pub(crate) fn arg<T: serde::de::DeserializeOwned>(args: &[Value], i: usize) -> Result<T, String> {
    serde_json::from_value(args.get(i).cloned().unwrap_or(Value::Null))
        .map_err(|e| format!("argument {i}: {e}"))
}

pub(crate) fn out_num(x: f64) -> Value {
    if x.is_nan() {
        json!({"$num": "NaN"})
    } else if x.is_infinite() {
        json!({"$num": if x > 0.0 { "Infinity" } else { "-Infinity" }})
    } else if x == 0.0 && x.is_sign_negative() {
        json!({"$num": "-0"})
    } else {
        json!(x)
    }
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

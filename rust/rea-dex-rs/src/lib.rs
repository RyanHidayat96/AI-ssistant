//! Unified dispatcher entry for `rea-dex-rs`.

use serde_json::{Value, json};

pub mod port;

fn arg<T: serde::de::DeserializeOwned>(args: &[Value], i: usize) -> Result<T, String> {
    serde_json::from_value(args.get(i).cloned().unwrap_or(Value::Null))
        .map_err(|e| format!("argument {i}: {e}"))
}

fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "countDexEntries" => {
            let path: String = arg(args, 0)?;
            Ok(Value::Number(port::count_dex_entries(&path)?.into()))
        }
        "findClassDexEntry" => {
            let path: String = arg(args, 0)?;
            let cls: String = arg(args, 1)?;
            Ok(Value::String(port::find_class_dex_entry(&path, &cls)?))
        }
        "parseClassMembers" => {
            let path: String = arg(args, 0)?;
            let desc: String = arg(args, 1)?;
            Ok(Value::String(
                port::parse_class_members(&path, &desc)?.to_string(),
            ))
        }
        "disassembleMethod" => {
            let path: String = arg(args, 0)?;
            let cls: String = arg(args, 1)?;
            let mtd: String = arg(args, 2)?;
            Ok(Value::String(
                port::disassemble_method(&path, &cls, &mtd)?.to_string(),
            ))
        }
        "traceMethodOrClassReferences" => {
            let path: String = arg(args, 0)?;
            let query: String = arg(args, 1)?;
            let limit: i64 = arg(args, 2)?;
            Ok(Value::String(
                port::trace_method_or_class_references(&path, &query, limit)?.to_string(),
            ))
        }
        "discoverJniBindings" => {
            let path: String = arg(args, 0)?;
            let limit: i64 = arg(args, 1)?;
            Ok(Value::String(
                port::discover_jni_bindings(&path, limit)?.to_string(),
            ))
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

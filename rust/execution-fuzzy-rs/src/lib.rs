//! Unified dispatcher entry for `execution-fuzzy-rs`.

use serde_json::{Value, json};

pub mod fuzzy;
pub mod local_files;
pub mod snapshots;
pub mod source_registry;

fn arg<T: serde::de::DeserializeOwned>(args: &[Value], i: usize) -> Result<T, String> {
    serde_json::from_value(args.get(i).cloned().unwrap_or(Value::Null))
        .map_err(|e| format!("argument {i}: {e}"))
}

fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "fuzzyReplace" => {
            let content: Option<String> = arg(args, 0)?;
            let old_s: Option<String> = arg(args, 1)?;
            let new_s: Option<String> = arg(args, 2)?;
            let replace_all: bool = arg(args, 3)?;
            Ok(Value::String(fuzzy::replace_json(
                content,
                old_s,
                new_s,
                replace_all,
            )?))
        }
        "fuzzyDiffPreview" => {
            let before: Option<String> = arg(args, 0)?;
            let after: Option<String> = arg(args, 1)?;
            let hint: i32 = arg(args, 2)?;
            Ok(Value::String(fuzzy::build_diff_preview(
                before, after, hint,
            )))
        }
        "isTrustedReleaseHost" => {
            let host: Option<String> = arg(args, 0)?;
            Ok(Value::Bool(source_registry::is_trusted_release_host(host)))
        }
        "validateToolSource" => {
            let n: Option<String> = arg(args, 0)?;
            let v: Option<String> = arg(args, 1)?;
            let u: Option<String> = arg(args, 2)?;
            let s: Option<String> = arg(args, 3)?;
            Ok(Value::String(source_registry::validate_json(n, v, u, s)))
        }
        "isCuratedToolSource" => {
            let n: Option<String> = arg(args, 0)?;
            let v: Option<String> = arg(args, 1)?;
            let h: Option<String> = arg(args, 2)?;
            let p: Option<String> = arg(args, 3)?;
            Ok(Value::Bool(source_registry::is_curated(n, v, h, p)))
        }
        "snapshotStoreNew" => {
            let wd: Option<String> = arg(args, 0)?;
            Ok(Value::from(snapshots::store_new(wd)))
        }
        "snapshotCapture" => {
            let h: i64 = arg(args, 0)?;
            let path: Option<String> = arg(args, 1)?;
            let existed: bool = arg(args, 2)?;
            let prior_b64: Option<String> = arg(args, 3)?;
            Ok(Value::String(snapshots::capture_b64(
                h, path, existed, prior_b64,
            )))
        }
        "snapshotPopLatest" => {
            let h: i64 = arg(args, 0)?;
            let opt_path: Option<String> = arg(args, 1)?;
            Ok(Value::String(snapshots::pop_latest_json(h, opt_path)))
        }
        "snapshotList" => {
            let h: i64 = arg(args, 0)?;
            Ok(Value::String(snapshots::list_json(h)))
        }
        "snapshotSize" => {
            let h: i64 = arg(args, 0)?;
            Ok(Value::from(snapshots::size(h)))
        }
        "resolvePath" => {
            let raw: Option<String> = arg(args, 0)?;
            let wd: Option<String> = arg(args, 1)?;
            Ok(Value::String(local_files::resolve_path_str(raw, wd)))
        }
        "isLikelyBinary" => {
            let b64: Option<String> = arg(args, 0)?;
            Ok(Value::Bool(local_files::is_likely_binary_b64(b64)))
        }
        "readFileDirect" => {
            let raw: Option<String> = arg(args, 0)?;
            let off: i32 = arg(args, 1)?;
            let lim: i32 = arg(args, 2)?;
            let wd: Option<String> = arg(args, 3)?;
            Ok(Value::String(local_files::read_file_direct(
                raw, off, lim, wd,
            )))
        }
        "writeFileDirect" => {
            let raw: Option<String> = arg(args, 0)?;
            let content: Option<String> = arg(args, 1)?;
            let wd: Option<String> = arg(args, 2)?;
            let snap_h: i64 = arg(args, 3)?;
            Ok(Value::String(local_files::write_file_direct(
                raw, content, wd, snap_h,
            )))
        }
        "editFileDirect" => {
            let raw: Option<String> = arg(args, 0)?;
            let old_s: Option<String> = arg(args, 1)?;
            let new_s: Option<String> = arg(args, 2)?;
            let rep_all: bool = arg(args, 3)?;
            let wd: Option<String> = arg(args, 4)?;
            let snap_h: i64 = arg(args, 5)?;
            Ok(Value::String(local_files::edit_file_direct(
                raw, old_s, new_s, rep_all, wd, snap_h,
            )))
        }
        "revertFileDirect" => {
            let raw: Option<String> = arg(args, 0)?;
            let wd: Option<String> = arg(args, 1)?;
            let snap_h: i64 = arg(args, 2)?;
            Ok(Value::String(local_files::revert_file_direct(
                raw, wd, snap_h,
            )))
        }
        "globFilesDirect" => {
            let pat: Option<String> = arg(args, 0)?;
            let sp: Option<String> = arg(args, 1)?;
            let wd: Option<String> = arg(args, 2)?;
            Ok(Value::String(local_files::glob_files_direct(pat, sp, wd)))
        }
        "grepFilesDirect" => {
            let pat: Option<String> = arg(args, 0)?;
            let sp: Option<String> = arg(args, 1)?;
            let inc: Option<String> = arg(args, 2)?;
            let max_m: i32 = arg(args, 3)?;
            let wd: Option<String> = arg(args, 4)?;
            Ok(Value::String(local_files::grep_files_direct(
                pat, sp, inc, max_m, wd,
            )))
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

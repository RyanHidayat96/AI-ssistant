//! Fuzzy text replacement, local file tools, snapshots, and trusted tool source verification.

use serde_json::Value;

pub mod local_files;
pub mod replacer;
pub mod snapshots;
pub mod source_registry;

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "fuzzyReplace" => {
            let content: Option<String> = crate::codec::arg(args, 0)?;
            let old_s: Option<String> = crate::codec::arg(args, 1)?;
            let new_s: Option<String> = crate::codec::arg(args, 2)?;
            let replace_all: bool = crate::codec::arg(args, 3)?;
            Ok(Value::String(replacer::replace_json(
                content,
                old_s,
                new_s,
                replace_all,
            )?))
        }
        "fuzzyDiffPreview" => {
            let before: Option<String> = crate::codec::arg(args, 0)?;
            let after: Option<String> = crate::codec::arg(args, 1)?;
            let hint: i32 = crate::codec::arg(args, 2)?;
            Ok(Value::String(replacer::build_diff_preview(
                before, after, hint,
            )))
        }
        "isTrustedReleaseHost" => {
            let host: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::Bool(source_registry::is_trusted_release_host(host)))
        }
        "validateToolSource" => {
            let n: Option<String> = crate::codec::arg(args, 0)?;
            let v: Option<String> = crate::codec::arg(args, 1)?;
            let u: Option<String> = crate::codec::arg(args, 2)?;
            let s: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(source_registry::validate_json(n, v, u, s)))
        }
        "isCuratedToolSource" => {
            let n: Option<String> = crate::codec::arg(args, 0)?;
            let v: Option<String> = crate::codec::arg(args, 1)?;
            let h: Option<String> = crate::codec::arg(args, 2)?;
            let p: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::Bool(source_registry::is_curated(n, v, h, p)))
        }
        "snapshotStoreNew" => {
            let wd: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::from(snapshots::store_new(wd)))
        }
        "snapshotCapture" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let path: Option<String> = crate::codec::arg(args, 1)?;
            let existed: bool = crate::codec::arg(args, 2)?;
            let prior_b64: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(snapshots::capture_b64(
                h, path, existed, prior_b64,
            )))
        }
        "snapshotPopLatest" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let opt_path: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(snapshots::pop_latest_json(h, opt_path)))
        }
        "snapshotList" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::String(snapshots::list_json(h)))
        }
        "snapshotSize" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::from(snapshots::size(h)))
        }
        "snapshotCollectTurnBaseline" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::String(snapshots::collect_turn_baseline_json(h)))
        }
        "snapshotRestoreBatch" => {
            let snapshots_json: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(snapshots::restore_batch_json(snapshots_json)))
        }
        "resolvePath" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            let wd: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(local_files::resolve_path_str(raw, wd)))
        }
        "isLikelyBinary" => {
            let b64: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::Bool(local_files::is_likely_binary_b64(b64)))
        }
        "readFileDirect" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            let off: i32 = crate::codec::arg(args, 1)?;
            let lim: i32 = crate::codec::arg(args, 2)?;
            let wd: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(local_files::read_file_direct(
                raw, off, lim, wd,
            )))
        }
        "writeFileDirect" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            let content: Option<String> = crate::codec::arg(args, 1)?;
            let wd: Option<String> = crate::codec::arg(args, 2)?;
            let snap_h: i64 = crate::codec::arg(args, 3)?;
            Ok(Value::String(local_files::write_file_direct(
                raw, content, wd, snap_h,
            )))
        }
        "editFileDirect" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            let old_s: Option<String> = crate::codec::arg(args, 1)?;
            let new_s: Option<String> = crate::codec::arg(args, 2)?;
            let rep_all: bool = crate::codec::arg(args, 3)?;
            let wd: Option<String> = crate::codec::arg(args, 4)?;
            let snap_h: i64 = crate::codec::arg(args, 5)?;
            Ok(Value::String(local_files::edit_file_direct(
                raw, old_s, new_s, rep_all, wd, snap_h,
            )))
        }
        "revertFileDirect" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            let wd: Option<String> = crate::codec::arg(args, 1)?;
            let snap_h: i64 = crate::codec::arg(args, 2)?;
            Ok(Value::String(local_files::revert_file_direct(
                raw, wd, snap_h,
            )))
        }
        "globFilesDirect" => {
            let pat: Option<String> = crate::codec::arg(args, 0)?;
            let sp: Option<String> = crate::codec::arg(args, 1)?;
            let wd: Option<String> = crate::codec::arg(args, 2)?;
            Ok(Value::String(local_files::glob_files_direct(pat, sp, wd)))
        }
        "grepFilesDirect" => {
            let pat: Option<String> = crate::codec::arg(args, 0)?;
            let sp: Option<String> = crate::codec::arg(args, 1)?;
            let inc: Option<String> = crate::codec::arg(args, 2)?;
            let max_m: i32 = crate::codec::arg(args, 3)?;
            let wd: Option<String> = crate::codec::arg(args, 4)?;
            Ok(Value::String(local_files::grep_files_direct(
                pat, sp, inc, max_m, wd,
            )))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

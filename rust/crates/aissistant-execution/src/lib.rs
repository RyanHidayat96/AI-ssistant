//! Shell execution shaping, tool policies, fuzzy file editing, snapshots, and storage maintenance.

#![forbid(unsafe_code)]

mod codec;
pub mod fuzzy;
pub mod rootshell;
pub mod storage;
pub mod tool_policy;
pub mod workspace;

/// Dispatches `(module, fn_name, args_json)` to an execution module.
pub fn dispatch_json(module: &str, fn_name: &str, args_json: &str) -> String {
    codec::invoke(args_json, |args| match module {
        "workspace" => workspace::dispatch(fn_name, args),
        "tool_policy" => tool_policy::dispatch(fn_name, args),
        "rootshell" => rootshell::dispatch(fn_name, args),
        "fuzzy" => fuzzy::dispatch(fn_name, args),
        "storage" => storage::dispatch(fn_name, args),
        _ => Err(format!("unknown execution module: {module}")),
    })
}

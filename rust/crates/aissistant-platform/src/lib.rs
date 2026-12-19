//! Platform utilities: AI client helpers, device hygiene, retry/cooldown, rollouts,
//! accessibility window filtering, and app-lock key derivation.

#![forbid(unsafe_code)]

pub mod aiclient;
mod codec;
pub mod hygiene;
pub mod overlay_hub;
pub mod provider_retry;
pub mod reference_reader;
pub mod rollout;
pub mod security;
pub mod window_filter;
pub mod wireless_adb;

/// Dispatches `(module, fn_name, args_json)` to a platform module.
pub fn dispatch_json(module: &str, fn_name: &str, args_json: &str) -> String {
    codec::invoke(args_json, |args| match module {
        "aiclient" => aiclient::dispatch(fn_name, args),
        "hygiene" => hygiene::dispatch(fn_name, args),
        "overlay_hub" => overlay_hub::dispatch(fn_name, args),
        "provider_retry" => provider_retry::dispatch(fn_name, args),
        "reference_reader" => reference_reader::dispatch(fn_name, args),
        "rollout" => rollout::dispatch(fn_name, args),
        "window_filter" => window_filter::dispatch(fn_name, args),
        "security" => security::dispatch(fn_name, args),
        "wireless_adb" => wireless_adb::dispatch(fn_name, args),
        _ => Err(format!("unknown platform module: {module}")),
    })
}

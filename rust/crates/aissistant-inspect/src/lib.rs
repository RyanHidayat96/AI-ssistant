//! Binary and package inspection analysis domain (APK/AXML, DEX, Frida templates, ELF/PCAP/ASAR/EVM, ledgers).

#![forbid(unsafe_code)]

pub mod adapter;
pub mod apk;
mod codec;
pub mod dex;
pub mod engine;
pub mod extra;
pub mod model;
pub mod registry;

/// Dispatches `(module, fn_name, args_json)` to an inspection module.
pub fn dispatch_json(module: &str, fn_name: &str, args_json: &str) -> String {
    codec::invoke(args_json, |args| match module {
        "registry" => registry::dispatch(fn_name, args),
        "adapter" => adapter::dispatch(fn_name, args),
        "engine" => engine::dispatch(fn_name, args),
        "model" => model::dispatch(fn_name, args),
        "apk" => apk::dispatch(fn_name, args),
        "dex" => dex::dispatch(fn_name, args),
        "extra" => extra::dispatch(fn_name, args),
        _ => Err(format!("unknown inspect module: {module}")),
    })
}

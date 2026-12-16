//! Pure-Rust UI parsers and formatting primitives (Markdown, tables, code blocks, theme contrast).

#![forbid(unsafe_code)]

pub mod bubble_spec;
pub mod code_blocks;
mod codec;
pub mod format;
pub mod inline_markdown;
pub mod markdown;
pub mod math;
pub mod table;
pub mod theme;

/// Dispatches `(module, fn_name, args_json)` to a UI module.
pub fn dispatch_json(module: &str, fn_name: &str, args_json: &str) -> String {
    codec::invoke(args_json, |args| match module {
        "bubble_spec" => bubble_spec::dispatch(fn_name, args),
        "markdown" => markdown::dispatch(fn_name, args),
        "inline_markdown" => inline_markdown::dispatch(fn_name, args),
        "table" => table::dispatch(fn_name, args),
        "code_blocks" => code_blocks::dispatch(fn_name, args),
        "theme" => theme::dispatch(fn_name, args),
        "format" => format::dispatch(fn_name, args),
        _ => Err(format!("unknown ui module: {module}")),
    })
}

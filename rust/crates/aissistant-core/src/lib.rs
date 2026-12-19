//! Unified native Rust core for AI-ssistant (`libaissistant_core.so`).
//!
//! Exports `Java_com_aissistant_core_NativeCore_*` JNI entry points backed by
//! 7 domain crates (`platform`, `execution`, `ui`, `data`, `inspect`, `runtime`, `agent`)
//! forming an 8-crate Cargo workspace.

use std::sync::atomic::{AtomicU64, Ordering};

pub const CRATE_COUNT: usize = 8;
pub const MODULE_COUNT: usize = 57;

static CALL_COUNT: AtomicU64 = AtomicU64::new(0);

/// Returns how many calls have crossed native dispatch or typed fast-paths.
pub fn call_count() -> u64 {
    CALL_COUNT.load(Ordering::Relaxed)
}

/// Resets the native execution counter (used by live JNI verification tests).
pub fn reset_call_count() {
    CALL_COUNT.store(0, Ordering::Relaxed);
}

/// Dispatches `(module, fn_name, args_json)` to one of the 7 domain crates.
pub fn dispatch_json(module: &str, fn_name: &str, args_json: &str) -> String {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    match module.split_once('.') {
        Some(("platform", sub)) => aissistant_platform::dispatch_json(sub, fn_name, args_json),
        Some(("execution", sub)) => aissistant_execution::dispatch_json(sub, fn_name, args_json),
        Some(("ui", sub)) => aissistant_ui::dispatch_json(sub, fn_name, args_json),
        Some(("data", sub)) => aissistant_data::dispatch_json(sub, fn_name, args_json),
        Some(("inspect", sub)) => aissistant_inspect::dispatch_json(sub, fn_name, args_json),
        Some(("runtime", sub)) => aissistant_runtime::dispatch_json(sub, fn_name, args_json),
        Some(("agent", sub)) => aissistant_agent::dispatch_json(sub, fn_name, args_json),
        _ => serde_json::json!({"error": format!("unknown module: {module}")}).to_string(),
    }
}

fn opt_string_arg(env: &mut jni::JNIEnv<'_>, s: &jni::objects::JString<'_>) -> Option<String> {
    if s.is_null() {
        return None;
    }
    let raw = env.get_raw();
    let mut stack = [0u16; 128];
    // SAFETY: `raw` is this thread's JNIEnv and `s` is a non-null JString reference.
    let len = unsafe { ((**raw).GetStringLength?)(raw, s.as_raw()) };
    let n = usize::try_from(len).unwrap_or(0);
    let mut heap = Vec::new();
    let units: &mut [u16] = if n <= stack.len() {
        &mut stack[..n]
    } else {
        heap.resize(n, 0);
        &mut heap
    };
    // SAFETY: `units` holds `len` UTF-16 code units matching `GetStringLength`.
    unsafe { ((**raw).GetStringRegion?)(raw, s.as_raw(), 0, len, units.as_mut_ptr()) };
    Some(String::from_utf16_lossy(units))
}

fn java_string(env: &mut jni::JNIEnv<'_>, text: &str) -> jni::sys::jstring {
    let mut stack = [0u16; 128];
    let mut heap = Vec::new();
    let units: &[u16] = if text.len() <= stack.len() {
        let mut n = 0;
        for u in text.encode_utf16() {
            stack[n] = u;
            n += 1;
        }
        &stack[..n]
    } else {
        heap.extend(text.encode_utf16());
        &heap
    };
    let Ok(len) = jni::sys::jsize::try_from(units.len()) else {
        return std::ptr::null_mut();
    };
    let raw = env.get_raw();
    // SAFETY: `raw` is this thread's JNIEnv, valid for the call.
    let Some(new_string) = (unsafe { (**raw).NewString }) else {
        return std::ptr::null_mut();
    };
    // SAFETY: `units` holds `len` UTF-16 code units for the duration of `NewString`.
    unsafe { new_string(raw, units.as_ptr(), len) }
}

fn run_catch<T: Default>(f: impl FnOnce() -> T) -> T {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(f)).unwrap_or_default()
}

/// JNI entry point for `com.aissistant.core.NativeCore.nativeCall`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_nativeCall<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    module: jni::objects::JString<'local>,
    fn_name: jni::objects::JString<'local>,
    args_json: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    let module = opt_string_arg(&mut env, &module).unwrap_or_default();
    let fn_name = opt_string_arg(&mut env, &fn_name).unwrap_or_default();
    let args_json = opt_string_arg(&mut env, &args_json).unwrap_or_else(|| "[]".to_string());
    let answer = dispatch_json(&module, &fn_name, &args_json);
    java_string(&mut env, &answer)
}

/// JNI entry point for `com.aissistant.core.NativeCore.nativeCrateCount`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_nativeCrateCount<'local>(
    _env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
) -> jni::sys::jint {
    CRATE_COUNT as jni::sys::jint
}

/// JNI entry point for `com.aissistant.core.NativeCore.nativeCallCount`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_nativeCallCount<'local>(
    _env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
) -> jni::sys::jlong {
    call_count() as jni::sys::jlong
}

/// JNI entry point for `com.aissistant.core.NativeCore.nativeResetCallCount`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_nativeResetCallCount<'local>(
    _env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
) {
    reset_call_count();
}

/// Typed zero-JSON fast path for `TaskRunPolicy.looksLikeRefusal`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_n_1looksLikeRefusal<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    text: jni::objects::JString<'local>,
) -> jni::sys::jboolean {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let text = opt_string_arg(&mut env, &text);
    let matched =
        run_catch(|| aissistant_runtime::policy::looks_like_refusal(text).unwrap_or(false));
    jni::sys::jboolean::from(matched)
}

/// Typed zero-JSON fast path for `AgentWindowFilter.hideSelfOverlays`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_n_1hideSelfOverlays<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    raw: jni::objects::JString<'local>,
    self_pkg: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let raw_opt = opt_string_arg(&mut env, &raw);
    let pkg_opt = opt_string_arg(&mut env, &self_pkg);
    let out = run_catch(|| {
        aissistant_platform::window_filter::hide_self_overlays(raw_opt, pkg_opt).unwrap_or_default()
    });
    java_string(&mut env, &out)
}

/// Typed zero-JSON fast path for `ProviderRetryPolicy.providerKey`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_n_1providerKey<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    base_url: jni::objects::JString<'local>,
    api_key: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let base = opt_string_arg(&mut env, &base_url);
    let key = opt_string_arg(&mut env, &api_key);
    let out = run_catch(|| {
        aissistant_platform::provider_retry::provider_key(base, key).unwrap_or_default()
    });
    java_string(&mut env, &out)
}

/// Typed zero-JSON fast path for `AppTheme.relativeLuminance`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_n_1relativeLuminance<'local>(
    _env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    color: jni::sys::jint,
) -> jni::sys::jdouble {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    run_catch(|| aissistant_ui::theme::relative_luminance(i64::from(color)).unwrap_or(0.0))
}

/// Typed zero-JSON fast path for `AppTheme.contrastRatio`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_n_1contrastRatio<'local>(
    _env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    fg: jni::sys::jint,
    bg: jni::sys::jint,
) -> jni::sys::jdouble {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    run_catch(|| aissistant_ui::theme::contrast_ratio(i64::from(fg), i64::from(bg)).unwrap_or(0.0))
}

/// Typed zero-JSON fast path for `AppTheme.isWcagAaCompliant`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_n_1isWcagAaCompliant<'local>(
    _env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    fg: jni::sys::jint,
    bg: jni::sys::jint,
) -> jni::sys::jboolean {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let compliant = run_catch(|| {
        aissistant_ui::theme::is_wcag_aa_compliant(i64::from(fg), i64::from(bg)).unwrap_or(false)
    });
    jni::sys::jboolean::from(compliant)
}

/// Typed zero-JSON fast path for `MarkdownBlockParser.parseBlocks`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_n_1parseMarkdownBlocks<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    markdown: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let md = opt_string_arg(&mut env, &markdown);
    let out = run_catch(|| {
        aissistant_ui::markdown::parse_blocks_json(md).unwrap_or_else(|_| "[]".to_string())
    });
    java_string(&mut env, &out)
}

/// Typed zero-JSON fast path for `MarkdownBlockParser.highlightCode`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_n_1highlightCode<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    lang: jni::objects::JString<'local>,
    code: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let lang = opt_string_arg(&mut env, &lang);
    let code = opt_string_arg(&mut env, &code);
    let out = run_catch(|| {
        aissistant_ui::markdown::highlight_code_json(lang, code)
            .unwrap_or_else(|_| "[]".to_string())
    });
    java_string(&mut env, &out)
}

/// Typed zero-JSON fast path for `MarkdownBlockParser.formatThinkingDuration`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_aissistant_core_NativeCore_n_1formatThinkingDuration<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    duration_ms: jni::sys::jlong,
    active: jni::sys::jboolean,
) -> jni::sys::jstring {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let out = run_catch(|| {
        aissistant_ui::markdown::format_thinking_duration(duration_ms, active != 0)
            .unwrap_or_default()
    });
    java_string(&mut env, &out)
}

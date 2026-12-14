//! Unified native Rust core for AI-ssistant, combining all 41 gated units into one JNI library.

use std::sync::atomic::{AtomicU64, Ordering};

pub const CRATE_COUNT: usize = 41;

static CALL_COUNT: AtomicU64 = AtomicU64::new(0);

/// Returns how many calls have crossed the unified native dispatch or typed fast-paths.
pub fn call_count() -> u64 {
    CALL_COUNT.load(Ordering::Relaxed)
}

/// Resets the native execution counter (used by tests verifying live JNI cutover).
pub fn reset_call_count() {
    CALL_COUNT.store(0, Ordering::Relaxed);
}

/// Dispatches `(crate_name, fn_name, args_json)` to one of the 28 ported crates.
pub fn dispatch_json(crate_name: &str, fn_name: &str, args_json: &str) -> String {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    match crate_name {
        "app-aiclient-rs" => app_aiclient_rs::call_json(fn_name, args_json),
        "app-hygiene-rs" => app_hygiene_rs::call_json(fn_name, args_json),
        "app-provider-retry-rs" => app_provider_retry_rs::call_json(fn_name, args_json),
        "app-rollout-rs" => app_rollout_rs::call_json(fn_name, args_json),
        "app-rootshell-rs" => app_rootshell_rs::call_json(fn_name, args_json),
        "app-tool-policy-rs" => app_tool_policy_rs::call_json(fn_name, args_json),
        "app-window-filter-rs" => app_window_filter_rs::call_json(fn_name, args_json),
        "data-evidence-rs" => data_evidence_rs::call_json(fn_name, args_json),
        "data-planstep-rs" => data_planstep_rs::call_json(fn_name, args_json),
        "data-run-repo-rs" => data_run_repo_rs::call_json(fn_name, args_json),
        "data-session-export-rs" => data_session_export_rs::call_json(fn_name, args_json),
        "data-session-log-rs" => data_session_log_rs::call_json(fn_name, args_json),
        "data-session-search-rs" => data_session_search_rs::call_json(fn_name, args_json),
        "execution-rs" => execution_rs::call_json(fn_name, args_json),
        "format-rs" => format_rs::call_json(fn_name, args_json),
        "markdown-ast-rs" => markdown_ast_rs::call_json(fn_name, args_json),
        "rea-adapter-rs" => rea_adapter_rs::call_json(fn_name, args_json),
        "rea-engine-rs" => rea_engine_rs::call_json(fn_name, args_json),
        "rea-model-rs" => rea_model_rs::call_json(fn_name, args_json),
        "rea-rs" => rea_rs::call_json(fn_name, args_json),
        "refusal-controller-rs" => refusal_controller_rs::call_json(fn_name, args_json),
        "runtime-boundary-rs" => runtime_boundary_rs::call_json(fn_name, args_json),
        "runtime-command-rs" => runtime_command_rs::call_json(fn_name, args_json),
        "runtime-investigation-rs" => runtime_investigation_rs::call_json(fn_name, args_json),
        "runtime-plancard-rs" => runtime_plancard_rs::call_json(fn_name, args_json),
        "runtime-policy-rs" => runtime_policy_rs::call_json(fn_name, args_json),
        "runtime-step-rs" => runtime_step_rs::call_json(fn_name, args_json),
        "security-rs" => security_rs::call_json(fn_name, args_json),
        "theme-rs" => theme_rs::call_json(fn_name, args_json),
        "runtime-apk-rs" => runtime_apk_rs::call_json(fn_name, args_json),
        "rea-dex-rs" => rea_dex_rs::call_json(fn_name, args_json),
        "ui-markdown-inline-rs" => ui_markdown_inline_rs::call_json(fn_name, args_json),
        "runtime-fenced-parser-rs" => runtime_fenced_parser_rs::call_json(fn_name, args_json),
        "runtime-router-rs" => runtime_router_rs::call_json(fn_name, args_json),
        "execution-fuzzy-rs" => execution_fuzzy_rs::call_json(fn_name, args_json),
        "runtime-teamwork-rs" => runtime_teamwork_rs::call_json(fn_name, args_json),
        "runtime-orchestrator-rs" => runtime_orchestrator_rs::call_json(fn_name, args_json),
        "rea-extra-engines-rs" => rea_extra_engines_rs::call_json(fn_name, args_json),
        "agent-domain-rs" => agent_domain_rs::call_json(fn_name, args_json),
        "data-domain-rs" => data_domain_rs::call_json(fn_name, args_json),
        "pure-domain-rs" => pure_domain_rs::call_json(fn_name, args_json),
        _ => serde_json::json!({"error": format!("unknown crate: {crate_name}")}).to_string(),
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

/// JNI entry point for `rustanything.AissistantCoreNative.nativeCall`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_nativeCall<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    crate_name: jni::objects::JString<'local>,
    fn_name: jni::objects::JString<'local>,
    args_json: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    let crate_name = opt_string_arg(&mut env, &crate_name).unwrap_or_default();
    let fn_name = opt_string_arg(&mut env, &fn_name).unwrap_or_default();
    let args_json = opt_string_arg(&mut env, &args_json).unwrap_or_else(|| "[]".to_string());
    let answer = dispatch_json(&crate_name, &fn_name, &args_json);
    java_string(&mut env, &answer)
}

/// JNI entry point for `rustanything.AissistantCoreNative.nativeCrateCount`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_nativeCrateCount<'local>(
    _env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
) -> jni::sys::jint {
    CRATE_COUNT as jni::sys::jint
}

/// JNI entry point for `rustanything.AissistantCoreNative.nativeCallCount`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_nativeCallCount<'local>(
    _env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
) -> jni::sys::jlong {
    call_count() as jni::sys::jlong
}

/// JNI entry point for `rustanything.AissistantCoreNative.nativeResetCallCount`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_nativeResetCallCount<'local>(
    _env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
) {
    reset_call_count();
}

/// Typed zero-JSON fast path for `TaskRunPolicy.looksLikeRefusal`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_n_1looksLikeRefusal<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    text: jni::objects::JString<'local>,
) -> jni::sys::jboolean {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let text = opt_string_arg(&mut env, &text);
    let matched = run_catch(|| runtime_policy_rs::port::looks_like_refusal(text).unwrap_or(false));
    jni::sys::jboolean::from(matched)
}

/// Typed zero-JSON fast path for `AgentWindowFilter.hideSelfOverlays`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_n_1hideSelfOverlays<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    raw: jni::objects::JString<'local>,
    self_pkg: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let raw_opt = opt_string_arg(&mut env, &raw);
    let pkg_opt = opt_string_arg(&mut env, &self_pkg);
    let out = run_catch(|| {
        app_window_filter_rs::port::hide_self_overlays(raw_opt, pkg_opt).unwrap_or_default()
    });
    java_string(&mut env, &out)
}

/// Typed zero-JSON fast path for `ProviderRetryPolicy.providerKey`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_n_1providerKey<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    base_url: jni::objects::JString<'local>,
    api_key: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let base = opt_string_arg(&mut env, &base_url);
    let key = opt_string_arg(&mut env, &api_key);
    let out =
        run_catch(|| app_provider_retry_rs::port::provider_key(base, key).unwrap_or_default());
    java_string(&mut env, &out)
}

/// Typed zero-JSON fast path for `AppTheme.relativeLuminance`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_n_1relativeLuminance<'local>(
    _env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    color: jni::sys::jint,
) -> jni::sys::jdouble {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    run_catch(|| theme_rs::port::relative_luminance(i64::from(color)).unwrap_or(0.0))
}

/// Typed zero-JSON fast path for `AppTheme.contrastRatio`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_n_1contrastRatio<'local>(
    _env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    fg: jni::sys::jint,
    bg: jni::sys::jint,
) -> jni::sys::jdouble {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    run_catch(|| theme_rs::port::contrast_ratio(i64::from(fg), i64::from(bg)).unwrap_or(0.0))
}

/// Typed zero-JSON fast path for `AppTheme.isWcagAaCompliant`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_n_1isWcagAaCompliant<'local>(
    _env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    fg: jni::sys::jint,
    bg: jni::sys::jint,
) -> jni::sys::jboolean {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let compliant = run_catch(|| {
        theme_rs::port::is_wcag_aa_compliant(i64::from(fg), i64::from(bg)).unwrap_or(false)
    });
    jni::sys::jboolean::from(compliant)
}

/// Typed zero-JSON fast path for `MarkdownBlockParser.parseBlocks`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_n_1parseMarkdownBlocks<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    markdown: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let md = opt_string_arg(&mut env, &markdown);
    let out = run_catch(|| {
        markdown_ast_rs::port::parse_blocks_json(md).unwrap_or_else(|_| "[]".to_string())
    });
    java_string(&mut env, &out)
}

/// Typed zero-JSON fast path for `MarkdownBlockParser.highlightCode`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_n_1highlightCode<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    lang: jni::objects::JString<'local>,
    code: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let lang = opt_string_arg(&mut env, &lang);
    let code = opt_string_arg(&mut env, &code);
    let out = run_catch(|| {
        markdown_ast_rs::port::highlight_code_json(lang, code).unwrap_or_else(|_| "[]".to_string())
    });
    java_string(&mut env, &out)
}

/// Typed zero-JSON fast path for `MarkdownBlockParser.formatThinkingDuration`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_AissistantCoreNative_n_1formatThinkingDuration<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    duration_ms: jni::sys::jlong,
    active: jni::sys::jboolean,
) -> jni::sys::jstring {
    CALL_COUNT.fetch_add(1, Ordering::Relaxed);
    let out = run_catch(|| {
        markdown_ast_rs::port::format_thinking_duration(duration_ms, active != 0)
            .unwrap_or_default()
    });
    java_string(&mut env, &out)
}

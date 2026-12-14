//! Android/Frida inspection script templates, validators, command builders, parsers, and session state.

use serde_json::{Value, json};

use regex::Regex;
use std::collections::HashMap;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Mutex, OnceLock};

#[derive(Clone, Default)]
struct FridaSessionEntry {
    session_id: String,
    target: String,
    pid: i64,
    status: String,
    started_at_ms: i64,
    scripts: std::collections::BTreeMap<String, String>,
    logs: Vec<String>,
}

#[derive(Clone)]
struct FridaManagerState {
    server_path: String,
    server_port: i64,
    server_pid: i64,
    sessions: HashMap<String, FridaSessionEntry>,
    next_session_seq: i64,
}

impl Default for FridaManagerState {
    fn default() -> Self {
        Self {
            server_path: "/data/local/tmp/frida-server".to_string(),
            server_port: 27042,
            server_pid: 0,
            sessions: HashMap::new(),
            next_session_seq: 0,
        }
    }
}

static NEXT_FRIDA_HANDLE: AtomicI64 = AtomicI64::new(1);
static FRIDA_STATES: OnceLock<Mutex<HashMap<i64, FridaManagerState>>> = OnceLock::new();

fn frida_map() -> &'static Mutex<HashMap<i64, FridaManagerState>> {
    FRIDA_STATES.get_or_init(|| Mutex::new(HashMap::new()))
}

fn shell_quote(s: &str) -> String {
    format!("'{}'", s.replace('\'', "'\\''"))
}

pub fn frida_new() -> i64 {
    let h = NEXT_FRIDA_HANDLE.fetch_add(1, Ordering::Relaxed);
    if let Ok(mut g) = frida_map().lock() {
        g.insert(h, FridaManagerState::default());
    }
    h
}

pub fn frida_server_launch_plan(
    handle: i64,
    binary_path: Option<&str>,
    port: i64,
    pidof_out: Option<&str>,
) -> Value {
    let mut path = "/data/local/tmp/frida-server".to_string();
    let mut final_port = 27042i64;
    if let Ok(mut g) = frida_map().lock() {
        let st = g.entry(handle).or_default();
        if let Some(bp) = binary_path
            && !bp.trim().is_empty()
        {
            st.server_path = bp.trim().to_string();
        }
        if (1..=65535).contains(&port) {
            st.server_port = port;
        }
        let probe = pidof_out.unwrap_or("").trim();
        if !probe.is_empty() {
            if let Ok(p) = frida_parse_first_pid(probe).parse::<i64>() {
                st.server_pid = p;
            }
            return json!({
                "already_running": true,
                "result": {
                    "status": "ALREADY_RUNNING",
                    "pid": st.server_pid,
                    "port": st.server_port,
                    "path": st.server_path
                }
            });
        }
        path = st.server_path.clone();
        final_port = st.server_port;
    }
    let q = shell_quote(&path);
    let launch_cmd =
        format!("chmod 755 {q} && {q} -l 127.0.0.1:{final_port} >/dev/null 2>&1 & echo $!");
    json!({
        "already_running": false,
        "launch_cmd": launch_cmd,
        "port": final_port,
        "path": path
    })
}

pub fn frida_server_apply_start(handle: i64, pid_out: &str) -> Value {
    let parsed_pid = frida_parse_first_pid(pid_out).parse::<i64>();
    let Ok(pid) = parsed_pid else {
        return json!({
            "status": "FAILED",
            "error": "Frida server did not return a process id"
        });
    };
    let mut port = 27042i64;
    let mut path = "/data/local/tmp/frida-server".to_string();
    if let Ok(mut g) = frida_map().lock() {
        let st = g.entry(handle).or_default();
        st.server_pid = pid;
        port = st.server_port;
        path = st.server_path.clone();
    }
    json!({
        "status": "STARTED",
        "pid": pid,
        "port": port,
        "path": path
    })
}

pub fn frida_server_stop(handle: i64) -> Value {
    if let Ok(mut g) = frida_map().lock()
        && let Some(st) = g.get_mut(&handle)
    {
        st.server_pid = 0;
    }
    json!({ "status": "STOPPED" })
}

pub fn frida_server_status(handle: i64, ps_output: Option<&str>) -> Value {
    let probe = ps_output.unwrap_or("").trim();
    if let Ok(st_guard) = frida_map().lock() {
        let st = st_guard.get(&handle).cloned().unwrap_or_default();
        let running = !probe.is_empty() || st.server_pid > 0;
        let pid_val = if !running {
            Value::Number(0.into())
        } else if st.server_pid > 0 {
            Value::Number(st.server_pid.into())
        } else {
            Value::String(probe.to_string())
        };
        return json!({
            "running": running,
            "pid": pid_val,
            "port": st.server_port,
            "binary_path": st.server_path
        });
    }
    json!({
        "running": false,
        "pid": 0,
        "port": 27042,
        "binary_path": "/data/local/tmp/frida-server"
    })
}

pub fn frida_parse_first_pid(output: &str) -> String {
    for raw_line in output.lines() {
        let trimmed = java_trim(raw_line);
        if trimmed.is_empty() {
            continue;
        }
        for tok in trimmed.split([' ', '\t', '\n', '\r', '\x0B', '\x0C']) {
            if !tok.is_empty() && tok.chars().all(|c| c.is_ascii_digit()) {
                return tok.to_string();
            }
        }
    }
    String::new()
}

pub fn frida_clamp_duration(duration_sec: i64) -> i64 {
    if duration_sec <= 0 {
        8
    } else {
        duration_sec.clamp(2, 30)
    }
}

pub fn frida_parse_processes(output: &str, filter: Option<&str>) -> Value {
    let q = filter.unwrap_or("").trim().to_lowercase();
    let mut rows = Vec::new();
    for line in output.lines() {
        let clean = line.trim();
        if clean.is_empty() || clean.starts_with("PID ") || clean.starts_with("USER ") {
            continue;
        }
        if q.is_empty() || clean.to_lowercase().contains(&q) {
            let parts: Vec<&str> = clean
                .split([' ', '\t', '\n', '\r', '\x0B', '\x0C'])
                .filter(|s| !s.is_empty())
                .collect();
            if parts.len() >= 2 {
                rows.push(json!({
                    "pid": parts[0],
                    "name": *parts.last().unwrap_or(&clean),
                    "raw": clean
                }));
            }
        }
    }
    Value::Array(rows)
}

pub fn frida_list_devices() -> Value {
    json!([{
        "id": "local",
        "name": "Local Device (Android Root)",
        "type": "local"
    }])
}

fn session_to_json(sess: &FridaSessionEntry) -> Value {
    let loaded: Vec<String> = sess.scripts.keys().cloned().collect();
    json!({
        "session_id": sess.session_id,
        "target": sess.target,
        "pid": sess.pid,
        "status": sess.status,
        "started_at_ms": sess.started_at_ms,
        "scripts_count": sess.scripts.len(),
        "loaded_scripts": loaded,
        "logs_count": sess.logs.len()
    })
}

pub fn frida_start_session(handle: i64, target_raw: &str, resolved_pid: i64, now_ms: i64) -> Value {
    let target = if target_raw.trim().is_empty() {
        "unknown"
    } else {
        target_raw.trim()
    };
    if !is_valid_process_target(Some(target.to_string())).unwrap_or(false) {
        return json!({
            "status": "INVALID_ARGUMENT",
            "error": "Target must be a package name or numeric process id"
        });
    }
    let pid = if let Ok(p) = target.parse::<i64>() {
        p
    } else {
        resolved_pid
    };
    let mut sess_out = Value::Null;
    if let Ok(mut g) = frida_map().lock() {
        let st = g.entry(handle).or_default();
        st.next_session_seq += 1;
        let sid = format!("frida_sess_{}_{}", now_ms, st.next_session_seq);
        let entry = FridaSessionEntry {
            session_id: sid.clone(),
            target: target.to_string(),
            pid,
            status: "ATTACHED".to_string(),
            started_at_ms: now_ms,
            scripts: std::collections::BTreeMap::new(),
            logs: Vec::new(),
        };
        sess_out = session_to_json(&entry);
        st.sessions.insert(sid, entry);
    }
    sess_out
}

pub fn frida_close_session(handle: i64, session_id: &str) -> Value {
    let sid = session_id.trim();
    if let Ok(mut g) = frida_map().lock()
        && let Some(st) = g.get_mut(&handle)
        && let Some(sess) = st.sessions.get_mut(sid)
    {
        sess.status = "CLOSED".to_string();
        return json!({
            "session_id": sid,
            "closed": true,
            "target": sess.target
        });
    }
    json!({
        "session_id": sid,
        "closed": false,
        "error": "Session not found"
    })
}

pub fn frida_resume_session(handle: i64, session_id: &str) -> Value {
    let sid = session_id.trim();
    if let Ok(mut g) = frida_map().lock()
        && let Some(st) = g.get_mut(&handle)
        && let Some(sess) = st.sessions.get_mut(sid)
    {
        sess.status = "RUNNING".to_string();
        return json!({
            "session_id": sid,
            "resumed": true
        });
    }
    json!({
        "session_id": sid,
        "resumed": false
    })
}

pub fn frida_load_script(
    handle: i64,
    session_id: &str,
    script_name: &str,
    script_source: &str,
) -> Value {
    let sid = session_id.trim();
    if let Ok(mut g) = frida_map().lock()
        && let Some(st) = g.get_mut(&handle)
        && let Some(sess) = st.sessions.get_mut(sid)
    {
        let name = if script_name.trim().is_empty() {
            "hook.js"
        } else {
            script_name.trim()
        };
        sess.scripts
            .insert(name.to_string(), script_source.to_string());
        sess.logs.push(format!(
            "[LOAD] Script {name} loaded ({} chars)",
            script_source.len()
        ));
        return json!({
            "session_id": sid,
            "script_name": script_name,
            "loaded": true,
            "script_bytes": script_source.len()
        });
    }
    json!({
        "session_id": sid,
        "script_name": script_name,
        "loaded": false,
        "error": format!("Session not found: {sid}")
    })
}

pub fn frida_unload_script(handle: i64, session_id: &str, script_name: &str) -> Value {
    let sid = session_id.trim();
    if let Ok(mut g) = frida_map().lock()
        && let Some(st) = g.get_mut(&handle)
        && let Some(sess) = st.sessions.get_mut(sid)
    {
        let removed = sess.scripts.remove(script_name).is_some();
        return json!({
            "session_id": sid,
            "script_name": script_name,
            "unloaded": removed
        });
    }
    json!({
        "session_id": sid,
        "script_name": script_name,
        "unloaded": false
    })
}

pub fn frida_session_status(handle: i64, session_id: &str) -> Value {
    let sid = session_id.trim();
    if let Ok(g) = frida_map().lock()
        && let Some(st) = g.get(&handle)
        && let Some(sess) = st.sessions.get(sid)
    {
        return session_to_json(sess);
    }
    json!({
        "session_id": sid,
        "status": "NOT_FOUND"
    })
}

pub fn frida_find_inject_cmd() -> &'static str {
    "for B in /data/adb/ai-ssistant/tools/shared/frida-inject/*/*/*/frida-inject \
     /data/adb/ai-ssistant/tools/shared/frida-inject/*/*/frida-inject \
     /data/adb/ai-ssistant/tools/bin/frida-inject \
     /data/local/tmp/frida-inject \
     /data/data/com.termux/files/usr/bin/frida-inject; do \
     [ -x \"$B\" ] && { printf '%s\\n' \"$B\"; exit 0; }; done; \
     command -v frida-inject 2>/dev/null || true"
}

pub fn frida_parse_find_inject_path(output: &str) -> String {
    for line in output.lines() {
        let trimmed = line.trim();
        if trimmed.starts_with('/') {
            return trimmed.to_string();
        }
    }
    String::new()
}

pub fn frida_build_instrument_bounded(
    target_raw: &str,
    bin: &str,
    template_name: Option<&str>,
    custom_script: Option<&str>,
    duration_sec: i64,
    spawn: bool,
    pid_out: Option<&str>,
) -> Value {
    let target = target_raw.trim();
    if !is_valid_process_target(Some(target.to_string())).unwrap_or(false) {
        return json!({
            "error": true,
            "result": {
                "status": "INVALID_ARGUMENT",
                "error": "Target must be a valid package name or numeric PID"
            }
        });
    }
    if bin.trim().is_empty() {
        return json!({
            "error": true,
            "result": {
                "status": "MISSING_RUNTIME",
                "error": "frida-inject native binary not found; install via agent_tool_setup frida-inject <ver> <abi> https://github.com/frida/frida/releases/... auto"
            }
        });
    }
    let script = match custom_script {
        Some(s) if !s.trim().is_empty() => s.to_string(),
        _ => template_script(template_name.map(str::to_string)).unwrap_or_default(),
    };
    let dur = frida_clamp_duration(duration_sec);
    let mode_flag = if digits_re().is_match(target) {
        format!("-p {target}")
    } else if spawn {
        format!("-f {}", shell_quote(target))
    } else {
        let pid = frida_parse_first_pid(pid_out.unwrap_or(""));
        if !pid.is_empty() && digits_re().is_match(&pid) {
            format!("-p {pid}")
        } else {
            format!("-f {}", shell_quote(target))
        }
    };
    let now_ms = crate::codec::now_millis();
    let marker = format!("__AISS_FRIDA_{now_ms}__");
    let script_path = format!("/data/local/tmp/aiss-frida-{now_ms}.js");
    let q_script = shell_quote(&script_path);
    let q_bin = shell_quote(bin.trim());
    let cmd = format!(
        "cat <<'{marker}' > {q_script}\n{script}\n{marker}\nchmod 644 {q_script}; timeout {dur} {q_bin} {mode_flag} -s {q_script} --eternalize=false 2>&1; RC=$?; rm -f {q_script}; echo \"exit_code=$RC\""
    );
    json!({
        "error": false,
        "binary": bin.trim(),
        "target": target,
        "mode": mode_flag,
        "duration_sec": dur,
        "cmd": cmd
    })
}

pub fn frida_trace_native_calls(target_app: &str, symbol: &str, limit: i64) -> Value {
    let sym = symbol.trim();
    let script = build_native_trace_script_static(Some(sym.to_string()), limit).unwrap_or_default();
    let cli = format!(
        "frida-trace -U -i {} {}",
        shell_quote(sym),
        shell_quote(target_app)
    );
    json!({
        "target": target_app,
        "symbol": sym,
        "hook_script": script,
        "cli_command": cli
    })
}

pub fn frida_trace_native_values(target_app: &str, symbol: &str, arg_types: &[String]) -> Value {
    let script = build_native_trace_script_static(Some(symbol.to_string()), 10).unwrap_or_default();
    json!({
        "target": target_app,
        "symbol": symbol,
        "arg_types": arg_types,
        "script": script
    })
}

pub fn frida_trace_dylib_resolution(target_app: &str) -> Value {
    let script = "Interceptor.attach(Module.findExportByName(null, 'dlopen'), {\n  onEnter: function(args) { this.path = Memory.readUtf8String(args[0]); },\n  onLeave: function(retval) { console.log('[DLOPEN] ' + this.path + ' -> ' + retval); }\n});\nInterceptor.attach(Module.findExportByName(null, 'android_dlopen_ext'), {\n  onEnter: function(args) { this.path = Memory.readUtf8String(args[0]); },\n  onLeave: function(retval) { console.log('[ANDROID_DLOPEN_EXT] ' + this.path + ' -> ' + retval); }\n});";
    json!({
        "target": target_app,
        "feature": "dylib_resolution",
        "script": script
    })
}

pub fn frida_trace_application_feature(target_app: &str, feature_name: &str) -> Value {
    let script = format!(
        "// High-level feature trace for: {feature_name}\nJava.perform(function() {{\n  console.log('[FEATURE_TRACE] Monitoring feature: {feature_name}');\n}});"
    );
    json!({
        "target": target_app,
        "feature": feature_name,
        "script": script
    })
}

pub fn android_parse_resolve_apk_path(output: &str) -> String {
    for raw_line in output.lines() {
        let trimmed = raw_line.trim();
        if let Some(rest) = trimmed.strip_prefix("package:") {
            let p = rest.trim();
            if !p.is_empty() {
                return p.to_string();
            }
        }
    }
    String::new()
}

pub fn android_is_supported_package_flag(filter: Option<&str>) -> bool {
    let Some(f) = filter else {
        return false;
    };
    matches!(f.trim(), "-3" | "-s" | "-d" | "-e" | "-f" | "-i" | "-u")
}

pub fn android_list_packages_cmd(filter: Option<&str>) -> String {
    if let Some(f) = filter
        && android_is_supported_package_flag(Some(f))
    {
        return format!("pm list packages {}", f.trim());
    }
    "pm list packages".to_string()
}

pub fn android_parse_lines(
    output: &str,
    strip_prefix: Option<&str>,
    skip_prefix: Option<&str>,
    filter: Option<&str>,
    limit: i64,
) -> Vec<String> {
    let cap = if limit <= 0 {
        500
    } else {
        limit.min(5000) as usize
    };
    let q = filter.unwrap_or("").trim().to_lowercase();
    let mut res = Vec::new();
    for line in output.lines() {
        let mut t = line.trim();
        if let Some(sp) = skip_prefix
            && !sp.is_empty()
            && t.starts_with(sp)
        {
            continue;
        }
        if let Some(pfx) = strip_prefix
            && !pfx.is_empty()
            && let Some(rest) = t.strip_prefix(pfx)
        {
            t = rest.trim();
        }
        if t.is_empty() {
            continue;
        }
        if !q.is_empty() && !t.to_lowercase().contains(&q) {
            continue;
        }
        res.push(t.to_string());
        if res.len() >= cap {
            break;
        }
    }
    res
}

pub fn android_build_setting_cmd(namespace: Option<&str>, key: Option<&str>) -> String {
    let ns = match namespace {
        Some(n) if !n.trim().is_empty() => n.trim(),
        _ => "system",
    };
    let Some(k) = key else {
        return String::new();
    };
    if !matches!(ns, "system" | "secure" | "global")
        || k.is_empty()
        || !k
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-'))
    {
        return String::new();
    }
    format!("settings get {ns} {k}")
}

pub fn android_build_logcat_cmd(line_count: i64, filter: Option<&str>) -> String {
    let count = if line_count <= 0 {
        50
    } else {
        line_count.min(500)
    };
    let mut cmd = format!("logcat -d -t {count}");
    if let Some(f) = filter
        && !f.is_empty()
    {
        cmd.push_str(" | grep -E ");
        cmd.push_str(&shell_quote(f));
    }
    cmd
}

pub fn android_start_activity_cmd(component: &str) -> Result<String, String> {
    if !is_valid_activity_component(Some(component.to_string())).unwrap_or(false) {
        return Err("INVALID_ARGUMENT: component".to_string());
    }
    Ok(format!("am start -n {component}"))
}

pub fn android_parse_start_activity(output: &str) -> Value {
    let failed = command_failed(Some(output.to_string())).unwrap_or(false)
        || output.contains("Error")
        || output.contains("Exception");
    json!({
        "output": output.trim(),
        "success": !failed
    })
}

pub fn android_stop_app_cmd(pkg: &str) -> Result<String, String> {
    if !is_valid_package_name(Some(pkg.to_string())).unwrap_or(false) {
        return Err("INVALID_ARGUMENT: package".to_string());
    }
    Ok(format!("am force-stop {pkg}"))
}

pub fn android_parse_stop_app(pkg: &str, output: &str) -> Value {
    json!({
        "output": output.trim(),
        "package": pkg,
        "success": !command_failed(Some(output.to_string())).unwrap_or(false)
    })
}

pub fn android_parse_dexdump_class(dump: &str) -> Value {
    let mut methods = Vec::new();
    let mut fields = Vec::new();
    let mut superclass = String::new();
    let mut access_flags = String::new();
    let mut in_methods = false;
    let mut in_fields = false;
    let mut cur_name = String::new();
    let mut cur_type = String::new();
    let mut cur_access = String::new();

    let flush_item = |in_m: bool,
                      in_f: bool,
                      n: &mut String,
                      t: &mut String,
                      a: &mut String,
                      ms: &mut Vec<Value>,
                      fs: &mut Vec<Value>| {
        if !n.is_empty() {
            let mut obj = serde_json::Map::new();
            obj.insert("name".to_string(), Value::String(std::mem::take(n)));
            obj.insert("signature".to_string(), Value::String(std::mem::take(t)));
            if !a.is_empty() {
                obj.insert("access".to_string(), Value::String(std::mem::take(a)));
            }
            if in_m {
                ms.push(Value::Object(obj));
            } else if in_f {
                fs.push(Value::Object(obj));
            }
        }
    };

    for raw in dump.lines() {
        let t = raw.trim();
        if t.starts_with("Superclass")
            && let Some(idx) = t.find(':')
        {
            superclass = t[idx + 1..].replace('\'', "").trim().to_string();
        } else if t.starts_with("Access flags")
            && let Some(idx) = t.find(':')
        {
            access_flags = t[idx + 1..].trim().to_string();
        } else if t.starts_with("Direct methods") || t.starts_with("Virtual methods") {
            flush_item(
                in_methods,
                in_fields,
                &mut cur_name,
                &mut cur_type,
                &mut cur_access,
                &mut methods,
                &mut fields,
            );
            in_methods = true;
            in_fields = false;
        } else if t.starts_with("Static fields") || t.starts_with("Instance fields") {
            flush_item(
                in_methods,
                in_fields,
                &mut cur_name,
                &mut cur_type,
                &mut cur_access,
                &mut methods,
                &mut fields,
            );
            in_fields = true;
            in_methods = false;
        } else if t.starts_with('#') {
            flush_item(
                in_methods,
                in_fields,
                &mut cur_name,
                &mut cur_type,
                &mut cur_access,
                &mut methods,
                &mut fields,
            );
        } else if t.starts_with("name")
            && let Some(idx) = t.find(':')
        {
            cur_name = t[idx + 1..].replace('\'', "").trim().to_string();
        } else if t.starts_with("type")
            && let Some(idx) = t.find(':')
        {
            cur_type = t[idx + 1..].replace('\'', "").trim().to_string();
        } else if t.starts_with("access")
            && let Some(idx) = t.find(':')
        {
            cur_access = t[idx + 1..].trim().to_string();
        }
    }
    flush_item(
        in_methods,
        in_fields,
        &mut cur_name,
        &mut cur_type,
        &mut cur_access,
        &mut methods,
        &mut fields,
    );

    json!({
        "found": !dump.trim().is_empty() && dump.contains("Class descriptor"),
        "superclass": superclass,
        "access_flags": access_flags,
        "methods": methods,
        "fields": fields
    })
}

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn pkg_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+$")
            .expect("INFALLIBLE: constant package regex")
    })
}

fn class_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"^\.?[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)*$")
            .expect("INFALLIBLE: constant class regex")
    })
}

fn digits_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[0-9]+$").expect("INFALLIBLE: constant digits regex"))
}

/// Port of `isValidPackageName` (`app-src/src/com/aissistant/app/rea/engine/ReaAndroidEngine.java:73`).
pub fn is_valid_package_name(value: Option<String>) -> Result<bool, String> {
    let Some(v) = value else {
        return Ok(false);
    };
    Ok(pkg_re().is_match(java_trim(&v)))
}

/// Port of `isValidProcessTarget` (`app-src/src/com/aissistant/app/rea/engine/ReaAndroidEngine.java:77`).
pub fn is_valid_process_target(value: Option<String>) -> Result<bool, String> {
    let Some(v) = value else {
        return Ok(false);
    };
    let target = java_trim(&v);
    Ok(digits_re().is_match(target) || pkg_re().is_match(target))
}

/// Port of `isValidActivityComponent` (`app-src/src/com/aissistant/app/rea/engine/ReaAndroidEngine.java:83`).
pub fn is_valid_activity_component(value: Option<String>) -> Result<bool, String> {
    let Some(v) = value else {
        return Ok(false);
    };
    let comp = java_trim(&v);
    let Some(slash) = comp.find('/') else {
        return Ok(false);
    };
    let Some(last_slash) = comp.rfind('/') else {
        return Ok(false);
    };
    if slash == 0 || slash != last_slash || slash >= comp.len() - 1 {
        return Ok(false);
    }
    let pkg = &comp[..slash];
    let cls = &comp[slash + 1..];
    Ok(pkg_re().is_match(pkg) && class_re().is_match(cls))
}

/// Port of `commandFailed` (`app-src/src/com/aissistant/app/rea/engine/ReaAndroidEngine.java:93`).
pub fn command_failed(output: Option<String>) -> Result<bool, String> {
    let Some(out) = output else {
        return Ok(false);
    };
    let v = out.to_ascii_lowercase();
    Ok(v.contains("[exit ")
        || v.contains("[timeout")
        || v.contains("[stopped")
        || v.contains("[uncertain delivery")
        || v.contains("root not granted")
        || v.contains("permission denied"))
}

fn is_ascii_digit_u16(u: u16) -> bool {
    (b'0' as u16..=b'9' as u16).contains(&u)
}

fn demangle_cpp(units: &[u16], orig: &str) -> String {
    let mut pos: usize = 2;
    if orig.starts_with("_ZN") || orig.starts_with("_NK") {
        pos = 3;
        let mut parts: Vec<String> = Vec::new();
        while pos < units.len() {
            let c = units[pos];
            if is_ascii_digit_u16(c) {
                let mut len: i32 = 0;
                while pos < units.len() && is_ascii_digit_u16(units[pos]) {
                    len = len
                        .wrapping_mul(10)
                        .wrapping_add(i32::from(units[pos]) - i32::from(b'0'));
                    pos += 1;
                }
                if let Ok(len_u) = usize::try_from(len)
                    && pos.saturating_add(len_u) <= units.len()
                {
                    parts.push(String::from_utf16_lossy(&units[pos..pos + len_u]));
                    pos += len_u;
                } else {
                    break;
                }
            } else if c == b'E' as u16 {
                break;
            } else {
                pos += 1;
            }
        }
        return format!("{}()", parts.join("::"));
    }

    let mut len: i32 = 0;
    while pos < units.len() && is_ascii_digit_u16(units[pos]) {
        len = len
            .wrapping_mul(10)
            .wrapping_add(i32::from(units[pos]) - i32::from(b'0'));
        pos += 1;
    }
    if len > 0
        && let Ok(len_u) = usize::try_from(len)
        && pos.saturating_add(len_u) <= units.len()
    {
        return format!("{}()", String::from_utf16_lossy(&units[pos..pos + len_u]));
    }
    orig.to_string()
}

fn demangle_swift(orig: &str) -> String {
    let clean = orig
        .strip_prefix("$s")
        .or_else(|| orig.strip_prefix("_T"))
        .unwrap_or(orig);
    let units: Vec<u16> = clean.encode_utf16().collect();
    let mut out = String::from("swift::");
    let mut pos: usize = 0;
    while pos < units.len() {
        let c = units[pos];
        if is_ascii_digit_u16(c) {
            let mut len: i32 = 0;
            while pos < units.len() && is_ascii_digit_u16(units[pos]) {
                len = len
                    .wrapping_mul(10)
                    .wrapping_add(i32::from(units[pos]) - i32::from(b'0'));
                pos += 1;
            }
            if let Ok(len_u) = usize::try_from(len)
                && pos.saturating_add(len_u) <= units.len()
            {
                if out.len() > 7 {
                    out.push('.');
                }
                out.push_str(&String::from_utf16_lossy(&units[pos..pos + len_u]));
                pos += len_u;
            } else {
                break;
            }
        } else {
            pos += 1;
        }
    }
    if out.len() > 7 { out } else { orig.to_string() }
}

/// Port of `demangleSymbol` (`app-src/src/com/aissistant/app/rea/engine/ReaBinaryEngine.java:354`).
pub fn demangle_symbol(symbol: Option<String>) -> Result<String, String> {
    let Some(s) = symbol else {
        return Ok(String::new());
    };
    if s.is_empty() {
        return Ok(String::new());
    }
    if s.starts_with("_Z") {
        let units: Vec<u16> = s.encode_utf16().collect();
        Ok(demangle_cpp(&units, &s))
    } else if s.starts_with("$s") || s.starts_with("_T") {
        Ok(demangle_swift(&s))
    } else {
        Ok(s)
    }
}

/// Port of `decodeElfMachineName` (`app-src/src/com/aissistant/app/rea/engine/ReaBinaryEngine.java:475`).
pub fn decode_elf_machine_name(machine: i64) -> Result<String, String> {
    let m = machine as i32;
    Ok(match m {
        0x03 => "x86".to_string(),
        0x28 => "arm".to_string(),
        0x3E => "x86_64".to_string(),
        0xB7 => "aarch64".to_string(),
        _ => format!("unknown_0x{:x}", m as u32),
    })
}

/// Port of `templateScript` (`app-src/src/com/aissistant/app/rea/engine/ReaFridaEngine.java:440`).
pub fn template_script(template_name: Option<String>) -> Result<String, String> {
    let Some(name) = template_name else {
        return Ok(GENERIC_TEMPLATE.to_string());
    };
    if name.eq_ignore_ascii_case("ssl_unpinning") {
        Ok(SSL_UNPINNING_TEMPLATE.to_string())
    } else if name.eq_ignore_ascii_case("keystore_dump") {
        Ok(KEYSTORE_DUMP_TEMPLATE.to_string())
    } else if name.eq_ignore_ascii_case("root_bypass_audit") {
        Ok(ROOT_BYPASS_AUDIT_TEMPLATE.to_string())
    } else {
        Ok(GENERIC_TEMPLATE.to_string())
    }
}

const SSL_UNPINNING_TEMPLATE: &str = concat!(
    "// Universal Android SSL Unpinning\n",
    "Java.perform(function() {\n",
    "  var X509TrustManager = Java.use('javax.net.ssl.X509TrustManager');\n",
    "  var SSLContext = Java.use('javax.net.ssl.SSLContext');\n",
    "  var TrustManager = Java.registerClass({\n",
    "    name: 'com.aissistant.rea.TrustManager',\n",
    "    implements: [X509TrustManager],\n",
    "    methods: {\n",
    "      checkClientTrusted: function(chain, authType) {},\n",
    "      checkServerTrusted: function(chain, authType) {},\n",
    "      getAcceptedIssuers: function() { return []; }\n",
    "    }\n",
    "  });\n",
    "  var TrustManagers = [TrustManager.$new()];\n",
    "  var SSLContext_init = SSLContext.init.overload('[Ljavax.net.ssl.KeyManager;', '[Ljavax.net.ssl.TrustManager;', 'java.security.SecureRandom');\n",
    "  SSLContext_init.implementation = function(km, tm, sr) {\n",
    "    console.log('[SSL_UNPINNING] Overriding SSLContext trust managers');\n",
    "    SSLContext_init.call(this, km, TrustManagers, sr);\n",
    "  };\n",
    "});\n",
);

const KEYSTORE_DUMP_TEMPLATE: &str = concat!(
    "// Android Keystore & Cipher Monitor\n",
    "Java.perform(function() {\n",
    "  var Cipher = Java.use('javax.crypto.Cipher');\n",
    "  Cipher.init.overload('int', 'java.security.Key').implementation = function(mode, key) {\n",
    "    console.log('[CIPHER_INIT] Algorithm: ' + this.getAlgorithm() + ' Mode: ' + mode + ' Key: ' + key.getAlgorithm());\n",
    "    return this.init(mode, key);\n",
    "  };\n",
    "});\n",
);

const ROOT_BYPASS_AUDIT_TEMPLATE: &str = concat!(
    "// Android Root Check Bypass Audit\n",
    "Java.perform(function() {\n",
    "  var File = Java.use('java.io.File');\n",
    "  File.exists.implementation = function() {\n",
    "    var path = this.getAbsolutePath();\n",
    "    if (path.indexOf('su') !== -1 || path.indexOf('magisk') !== -1 || path.indexOf('busybox') !== -1) {\n",
    "      console.log('[ROOT_CHECK_DETECTED] App probed for root binary: ' + path);\n",
    "      return false;\n",
    "    }\n",
    "    return this.exists();\n",
    "  };\n",
    "});\n",
);

const GENERIC_TEMPLATE: &str = "// Generic Hook Template\nJava.perform(function() { console.log('[REA_HOOK] Hook installed'); });\n";

/// Port of `buildNativeTraceScriptStatic` (`app-src/src/com/aissistant/app/rea/engine/ReaFridaEngine.java:493`).
pub fn build_native_trace_script_static(
    symbol: Option<String>,
    limit: i64,
) -> Result<String, String> {
    let sym = symbol.as_deref().unwrap_or("null");
    let lim = limit as i32;
    Ok(format!(
        concat!(
            "// Native function trace for {sym}\n",
            "var target = Module.findExportByName(null, '{sym}');\n",
            "if (target) {{\n",
            "  var count = 0;\n",
            "  Interceptor.attach(target, {{\n",
            "    onEnter: function(args) {{\n",
            "      if (count++ < {lim}) {{\n",
            "        console.log('[TRACE] {sym} called! arg0: ' + args[0] + ' arg1: ' + args[1]);\n",
            "      }}\n",
            "    }},\n",
            "    onLeave: function(retval) {{\n",
            "      console.log('[TRACE] {sym} returned: ' + retval);\n",
            "    }}\n",
            "  }});\n",
            "}}\n",
        ),
        sym = sym,
        lim = lim
    ))
}

fn char_digit_16(u: u16) -> i32 {
    match u {
        0x30..=0x39 => i32::from(u) - 0x30,
        0x41..=0x46 => i32::from(u) - 0x41 + 10,
        0x61..=0x66 => i32::from(u) - 0x61 + 10,
        _ => -1,
    }
}

/// Port of `extractEvmSelectors` (`app-src/src/com/aissistant/app/rea/engine/ReaManagedEngine.java:308`).
pub fn extract_evm_selectors(bytecode_hex: Option<String>) -> Result<Vec<String>, String> {
    let Some(raw) = bytecode_hex else {
        return Ok(Vec::new());
    };
    let trimmed = java_trim(&raw);
    if trimmed.is_empty() {
        return Ok(Vec::new());
    }
    let hex = trimmed
        .strip_prefix("0x")
        .or_else(|| trimmed.strip_prefix("0X"))
        .unwrap_or(trimmed);
    let units: Vec<u16> = hex.encode_utf16().collect();
    let mut code = vec![0u8; units.len() / 2];
    let mut i = 0;
    while i + 1 < units.len() {
        let hi = char_digit_16(units[i]);
        let lo = char_digit_16(units[i + 1]);
        code[i / 2] = ((hi << 4).wrapping_add(lo)) as u8;
        i += 2;
    }

    let mut selectors: Vec<String> = Vec::new();
    if code.len() > 6 {
        for idx in 0..(code.len() - 6) {
            if code[idx] == 0x63 {
                let sel = (u32::from(code[idx + 1]) << 24)
                    | (u32::from(code[idx + 2]) << 16)
                    | (u32::from(code[idx + 3]) << 8)
                    | u32::from(code[idx + 4]);
                if code[idx + 5] == 0x14 || (idx + 6 < code.len() && code[idx + 6] == 0x14) {
                    let sel_hex = format!("0x{sel:08x}");
                    if !selectors.contains(&sel_hex) {
                        selectors.push(sel_hex);
                    }
                }
            }
        }
    }
    Ok(selectors)
}

/// Port of `wasmSectionNameById` (`app-src/src/com/aissistant/app/rea/engine/ReaManagedEngine.java:331`).
pub fn wasm_section_name_by_id(id: i64) -> Result<String, String> {
    let n = id as i32;
    Ok(match n {
        0 => "custom".to_string(),
        1 => "type".to_string(),
        2 => "import".to_string(),
        3 => "function".to_string(),
        4 => "table".to_string(),
        5 => "memory".to_string(),
        6 => "global".to_string(),
        7 => "export".to_string(),
        8 => "start".to_string(),
        9 => "element".to_string(),
        10 => "code".to_string(),
        11 => "data".to_string(),
        _ => format!("unknown_{n}"),
    })
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "isValidPackageName" => {
            let out = is_valid_package_name(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isValidProcessTarget" => {
            let out = is_valid_process_target(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isValidActivityComponent" => {
            let out = is_valid_activity_component(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "commandFailed" => {
            let out = command_failed(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "demangleSymbol" => {
            let out = demangle_symbol(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "decodeElfMachineName" => {
            let out = decode_elf_machine_name(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "templateScript" => {
            let out = template_script(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "buildNativeTraceScriptStatic" => {
            let out = build_native_trace_script_static(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "extractEvmSelectors" => {
            let out = extract_evm_selectors(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "wasmSectionNameById" => {
            let out = wasm_section_name_by_id(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "fridaNew" => Ok(Value::Number(frida_new().into())),
        "fridaServerLaunchPlan" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let bin: Option<String> = crate::codec::arg(args, 1)?;
            let port: i64 = crate::codec::arg(args, 2)?;
            let probe: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(
                frida_server_launch_plan(h, bin.as_deref(), port, probe.as_deref()).to_string(),
            ))
        }
        "fridaServerApplyStart" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let out: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                frida_server_apply_start(h, out.as_deref().unwrap_or("")).to_string(),
            ))
        }
        "fridaServerStop" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::String(frida_server_stop(h).to_string()))
        }
        "fridaServerStatus" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let ps: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                frida_server_status(h, ps.as_deref()).to_string(),
            ))
        }
        "fridaParseFirstPid" => {
            let out: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(frida_parse_first_pid(
                out.as_deref().unwrap_or(""),
            )))
        }
        "fridaClampDuration" => {
            let d: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::Number(frida_clamp_duration(d).into()))
        }
        "fridaParseProcesses" => {
            let out: Option<String> = crate::codec::arg(args, 0)?;
            let f: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                frida_parse_processes(out.as_deref().unwrap_or(""), f.as_deref()).to_string(),
            ))
        }
        "fridaListDevices" => Ok(Value::String(frida_list_devices().to_string())),
        "fridaStartSession" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let target: Option<String> = crate::codec::arg(args, 1)?;
            let pid: i64 = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                frida_start_session(
                    h,
                    target.as_deref().unwrap_or(""),
                    pid,
                    crate::codec::now_millis(),
                )
                .to_string(),
            ))
        }
        "fridaCloseSession" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let sid: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                frida_close_session(h, sid.as_deref().unwrap_or("")).to_string(),
            ))
        }
        "fridaResumeSession" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let sid: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                frida_resume_session(h, sid.as_deref().unwrap_or("")).to_string(),
            ))
        }
        "fridaLoadScript" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let sid: Option<String> = crate::codec::arg(args, 1)?;
            let name: Option<String> = crate::codec::arg(args, 2)?;
            let script: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(
                frida_load_script(
                    h,
                    sid.as_deref().unwrap_or(""),
                    name.as_deref().unwrap_or("hook.js"),
                    script.as_deref().unwrap_or(""),
                )
                .to_string(),
            ))
        }
        "fridaUnloadScript" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let sid: Option<String> = crate::codec::arg(args, 1)?;
            let name: Option<String> = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                frida_unload_script(
                    h,
                    sid.as_deref().unwrap_or(""),
                    name.as_deref().unwrap_or(""),
                )
                .to_string(),
            ))
        }
        "fridaSessionStatus" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let sid: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                frida_session_status(h, sid.as_deref().unwrap_or("")).to_string(),
            ))
        }
        "fridaFindInjectCmd" => Ok(Value::String(frida_find_inject_cmd().to_string())),
        "fridaParseFindInjectPath" => {
            let out: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(frida_parse_find_inject_path(
                out.as_deref().unwrap_or(""),
            )))
        }
        "fridaBuildInstrumentBounded" => {
            let target: Option<String> = crate::codec::arg(args, 0)?;
            let bin: Option<String> = crate::codec::arg(args, 1)?;
            let tmpl: Option<String> = crate::codec::arg(args, 2)?;
            let custom: Option<String> = crate::codec::arg(args, 3)?;
            let dur: i64 = crate::codec::arg(args, 4)?;
            let spawn: bool = crate::codec::arg(args, 5)?;
            let pid_out: Option<String> = crate::codec::arg(args, 6)?;
            Ok(Value::String(
                frida_build_instrument_bounded(
                    target.as_deref().unwrap_or(""),
                    bin.as_deref().unwrap_or(""),
                    tmpl.as_deref(),
                    custom.as_deref(),
                    dur,
                    spawn,
                    pid_out.as_deref(),
                )
                .to_string(),
            ))
        }
        "fridaTraceNativeCalls" => {
            let target: Option<String> = crate::codec::arg(args, 0)?;
            let sym: Option<String> = crate::codec::arg(args, 1)?;
            let limit: i64 = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                frida_trace_native_calls(
                    target.as_deref().unwrap_or(""),
                    sym.as_deref().unwrap_or(""),
                    limit,
                )
                .to_string(),
            ))
        }
        "fridaTraceNativeValues" => {
            let target: Option<String> = crate::codec::arg(args, 0)?;
            let sym: Option<String> = crate::codec::arg(args, 1)?;
            let types: Vec<String> = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                frida_trace_native_values(
                    target.as_deref().unwrap_or(""),
                    sym.as_deref().unwrap_or(""),
                    &types,
                )
                .to_string(),
            ))
        }
        "fridaTraceDylibResolution" => {
            let target: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                frida_trace_dylib_resolution(target.as_deref().unwrap_or("")).to_string(),
            ))
        }
        "fridaTraceApplicationFeature" => {
            let target: Option<String> = crate::codec::arg(args, 0)?;
            let feat: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                frida_trace_application_feature(
                    target.as_deref().unwrap_or(""),
                    feat.as_deref().unwrap_or(""),
                )
                .to_string(),
            ))
        }
        "androidParseResolveApkPath" => {
            let out: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(android_parse_resolve_apk_path(
                out.as_deref().unwrap_or(""),
            )))
        }
        "androidListPackagesCmd" => {
            let f: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(android_list_packages_cmd(f.as_deref())))
        }
        "androidIsSupportedPackageFlag" => {
            let f: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::Bool(android_is_supported_package_flag(f.as_deref())))
        }
        "androidParseLines" => {
            let out: Option<String> = crate::codec::arg(args, 0)?;
            let strip: Option<String> = crate::codec::arg(args, 1)?;
            let skip: Option<String> = crate::codec::arg(args, 2)?;
            let filter: Option<String> = crate::codec::arg(args, 3)?;
            let limit: i64 = crate::codec::arg(args, 4)?;
            let list = android_parse_lines(
                out.as_deref().unwrap_or(""),
                strip.as_deref(),
                skip.as_deref(),
                filter.as_deref(),
                limit,
            );
            Ok(Value::String(
                serde_json::to_string(&list).map_err(|e| e.to_string())?,
            ))
        }
        "androidBuildSettingCmd" => {
            let ns: Option<String> = crate::codec::arg(args, 0)?;
            let k: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(android_build_setting_cmd(
                ns.as_deref(),
                k.as_deref(),
            )))
        }
        "androidBuildLogcatCmd" => {
            let lines: i64 = crate::codec::arg(args, 0)?;
            let f: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(android_build_logcat_cmd(lines, f.as_deref())))
        }
        "androidStartActivityCmd" => {
            let comp: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(android_start_activity_cmd(
                comp.as_deref().unwrap_or(""),
            )?))
        }
        "androidParseStartActivity" => {
            let out: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                android_parse_start_activity(out.as_deref().unwrap_or("")).to_string(),
            ))
        }
        "androidStopAppCmd" => {
            let pkg: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(android_stop_app_cmd(
                pkg.as_deref().unwrap_or(""),
            )?))
        }
        "androidParseStopApp" => {
            let pkg: Option<String> = crate::codec::arg(args, 0)?;
            let out: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                android_parse_stop_app(pkg.as_deref().unwrap_or(""), out.as_deref().unwrap_or(""))
                    .to_string(),
            ))
        }
        "androidParseDexdumpClass" => {
            let dump: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                android_parse_dexdump_class(dump.as_deref().unwrap_or("")).to_string(),
            ))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn android_validators_and_demangler() {
        assert!(is_valid_package_name(Some("com.aissistant.app".to_string())).unwrap());
        assert!(!is_valid_package_name(Some("single".to_string())).unwrap());
        assert!(is_valid_process_target(Some("1234".to_string())).unwrap());
        assert!(
            is_valid_activity_component(Some("com.aissistant.app/.MainActivity".to_string()))
                .unwrap()
        );
        assert!(command_failed(Some("[EXIT 1] permission denied".to_string())).unwrap());
        assert_eq!(
            demangle_symbol(Some("_ZN3Foo3barEv".to_string())).unwrap(),
            "Foo::bar()"
        );
        assert_eq!(
            demangle_symbol(Some("$s4Main5hello".to_string())).unwrap(),
            "swift::Main.hello"
        );
        assert_eq!(decode_elf_machine_name(0xB7).unwrap(), "aarch64");
    }

    #[test]
    fn evm_wasm_and_frida_templates() {
        let sels = extract_evm_selectors(Some("0x63a9059cbb146000".to_string())).unwrap();
        assert_eq!(sels, vec!["0xa9059cbb"]);
        assert_eq!(wasm_section_name_by_id(7).unwrap(), "export");
        assert!(
            template_script(Some("ssl_unpinning".to_string()))
                .unwrap()
                .contains("X509TrustManager")
        );
        assert!(
            build_native_trace_script_static(Some("open".to_string()), 5)
                .unwrap()
                .contains("count++ < 5")
        );
    }
}

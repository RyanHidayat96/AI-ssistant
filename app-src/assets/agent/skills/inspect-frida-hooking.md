# Dynamic Instrumentation and Frida Hooking

Use when attaching to target processes, injecting JavaScript hooks, bypassing SSL pinning, dumping keystore secrets, or tracing native functions dynamically with Frida.

## Core Directives
1. Verify `frida-server` status on the device via `inspect_dispatch` with `frida_session_status`. Start daemon if not running.
2. List attachable target processes with `list_frida_processes`.
3. Use built-in templates (`ssl_unpinning`, `keystore_dump`, `root_bypass_audit`, `native_trace`) via `instrument_with_frida` for automated hooks.
4. Trace native symbol execution, function arguments, and return values with `observe_native_calls` and `trace_native_values`.
5. Monitor dynamic library loading via `trace_dylib_resolution` to catch unpacked modules at the moment of `dlopen`.

## Analysis Procedures
- **Start or Verify Frida Session**:
  Call `inspect_dispatch` with `{"tool": "start_frida_session", "target": "<package_or_pid>"}` to attach to the target process.
- **Inject Pre-built Instrumentation**:
  Call `inspect_dispatch` with `{"tool": "instrument_with_frida", "target": "<package_name>", "options": {"template": "ssl_unpinning"}}` to bypass certificate verification.
- **Native Call Tracing**:
  Call `inspect_dispatch` with `{"tool": "observe_native_calls", "target": "<package_name>", "options": {"symbol": "<native_function>", "limit": 20}}` to trace live invocations.
- **Library Load Tracing**:
  Call `inspect_dispatch` with `{"tool": "trace_dylib_resolution", "target": "<package_name>"}` to log `dlopen` and `android_dlopen_ext` events.

## Evidence Output
Record attached PID, loaded hook scripts, intercepted parameters, and captured cryptographic keys in the session evidence ledger.

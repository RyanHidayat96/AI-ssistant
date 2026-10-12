# Process and service control

Use when the task involves starting, stopping, inspecting, or supervising processes, services, or app components.

1. Identify the exact target: package, process name, PID, service component, or activity. Use `pidof <name>`, `ps -A | grep <name>`, `dumpsys activity services <pkg>`.
2. Before any stop/kill, record the current state and a restart route (`am start -n <pkg>/<activity>`, `svc`, or the app's own launcher intent).
3. Prefer the component-level route over raw signals: `am force-stop <pkg>` stops one app cleanly; `am start-foreground-service`, `am stop-service`, `am start-service` control services without touching the framework.
4. Never signal framework processes (`system_server`, `zygote`, `surfaceflinger`, `init`) unless the task explicitly targets them — that restarts the UI or the device.
5. For a background job you started, keep the PID file, output path, and a cancellation route; verify termination with `kill -0 <pid>` afterwards.
6. Verify the effect from an independent view: process gone/present, service state, or user-visible behavior — not from the command's exit code.

## Report
- Target, prior state, action, verification, restart/rollback route.

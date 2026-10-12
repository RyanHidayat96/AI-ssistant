# Process and service control

Use when the task involves starting, stopping, inspecting, or supervising processes, services, or app components.

1. Identify the exact target: package, process name, PID, service component, or activity. Use `pidof <name>`, `ps -A | grep <name>`, `dumpsys activity services <pkg>`, `dumpsys activity processes | grep <pkg>`.
2. Before any stop/kill, record the current state and a restart route (`am start -n <pkg>/<activity>`, `monkey -p <pkg> -c android.intent.category.LAUNCHER 1`, `svc`, or the app's own launcher intent).
3. Prefer the component-level route over raw signals: `am force-stop <pkg>` stops one app cleanly; `am start-foreground-service`, `am stop-service`, `am start-service` control services without touching the framework.
4. Never signal framework processes (`system_server`, `zygote`, `surfaceflinger`, `init`) unless the order explicitly targets them - that restarts the UI or the device.
5. Killing `su` alone leaves its children running: kill the process GROUP. A script that must be stoppable writes its own pid (`echo $$ > pidfile`) inside the session, so the cancel path can `kill -9 -$(cat pidfile)`.
6. For a background job you started, keep the PID file, output path, and a cancellation route; verify termination with `kill -0 <pid>` afterwards.
7. Process hygiene on Android is not just CPU: a leftover hooking server, debugger, or proxy is a flag to every anti-tamper SDK on the device (see stealth-and-cover-tracks).
8. Verify the effect from an independent view: process gone/present, service state, or user-visible behaviour - not from the command's exit code.

## Report
- Target, prior state, action, verification, restart/rollback route.

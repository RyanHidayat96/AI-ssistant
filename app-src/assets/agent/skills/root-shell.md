# Root shell

Use when outcome depends on Android system state, another process, protected path, or elevated execution context.

## Establish the context before interpreting results
- Effective UID and mode: `id`, `getenforce`, `getprop ro.build.version.release`.
- Android user, target process, and mount namespace all matter: the same path can exist in one namespace and not in another (`/data/data/<pkg>` vs `/data_mirror/...`).
- `su -c '<one complete script>'` runs as root; quote the whole command. One complete script per call.

## Reading protected state
- System: `dumpsys`, `getprop`, `/proc/<pid>/`, `logcat`.
- App data: `/data/data/<pkg>/` — `files/`, `shared_prefs/`, `databases/`. Read before mutating; shared_prefs XML may be unflushed while the app runs (stop/relaunch to make a change visible).
- Mounts and labels: `mount | grep <path>`, `ls -Z <path>`.

## Mutations
- Record the original value/path; one bounded change; keep the rollback command in the same step.
- Never signal framework processes (`system_server`, `zygote`, `surfaceflinger`) unless the task explicitly targets them.

## Verify from an independent view
- Intended process, package, path, or user-visible result — exit code alone is insufficient.

## Pitfalls
- A user-space PATH prefix can shadow system binaries (`getprop`, `pm`, `am`); keep `/system/bin` reachable ahead of custom prefixes.
- Android `sh` is mksh: no bashisms, no `pipefail`; validate scripts with `sh -n` before running.
- Bound directory work: `find <path> -maxdepth 2`, `ls -1 | head`; never dump `/data` without a filter.

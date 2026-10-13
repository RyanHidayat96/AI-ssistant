# Root shell

Use when the outcome depends on Android system state, another process, protected storage, or elevated execution context. The app also runs on non-root devices: if `DEVICE FACTS` says `sandbox-shell: root unavailable`, use the app-private workspace and public Android APIs instead of trying to force a root route.

## Establish the context before interpreting results
- Identity and policy: `id` (uid + SELinux context), `getenforce`, `getprop ro.build.version.release`, `getprop ro.build.version.sdk`, `getprop ro.product.cpu.abi`.
- Root manager: `ls -d /data/adb/ksu /data/adb/magisk /data/adb/ap 2>/dev/null`; modules under `/data/adb/modules/` tell you which bypass stack already exists (zygisk, deny-list, mount-hiding, property spoof) before you build one.
- Namespace: `su -c` from an app runs in a mount namespace that can OVERLAY `/data/data` with a tmpfs holding only a few packages. When `du`, `ls` or `cat` under `/data/data/<pkg>` fails or lies as uid 0, reach it through PID 1's namespace: `nsenter -t 1 -m -- <cmd>`.
- Execution: `su -c '<one complete script>'` - quote the whole script. One complete script per call; keep independent decisions in separate calls.
- KernelSU without a running manager can make `su` HANG instead of failing. Detect it: a timeout with empty output means "not granted", not "no output"; report it and stop retrying, because every later command would block for the full timeout.
- There is no `ksud allowlist` command on current KernelSU-Next: the grant is a one-tap user action in the manager's Superuser list. Never hand-edit `/data/adb/ksu/.allowlist` - corrupting it can take root away from your own shell.

## Reading protected state
- System: `dumpsys <service>`, `getprop`, `/proc/<pid>/`, `logcat -b all -d`, `cmd <service>`.
- App data: `/data/data/<pkg>/` - `files/`, `shared_prefs/`, `databases/`, `cache/`. Read before mutating; `shared_prefs` XML may be unflushed while the app runs (stop or relaunch to make a change visible, and say which you did).
- Mounts, labels, namespaces: `mount | grep <path>`, `ls -Z <path>`, `cat /proc/<pid>/mountinfo`, `ls -l /proc/<pid>/root/data/data/`.
- Users and profiles: `pm list users`, `am get-current-user`, `/data/user/<n>/<pkg>` vs `/data_mirror/data_ce/null/<n>/<pkg>`.

## Mutations
- Record the original value/path/hash first; make one bounded change; keep the rollback command in the same step (`cp x x.bak`, `settings get` before `settings put`).
- Never signal framework processes (`system_server`, `zygote`, `surfaceflinger`, `init`) unless the order targets them explicitly - that restarts the UI or the device.
- Writes that must survive: check whether the mount is `ro` (`mount | grep ' /system '`), whether an overlay/module owns the file, and whether a reboot will revert it. State which of the three it is.

## Verify from an independent view
- Target process/package/path/user-visible result, not the exit code. Re-read the file, re-query the setting, relaunch the app, or observe the UI.
- For a change another process caches, force the re-read (restart the service, toggle the setting, or `am force-stop` + relaunch).

## Pitfalls
- A user-space PATH prefix can shadow system binaries (`getprop`, `pm`, `am`, `input`); keep `/system/bin` reachable ahead of custom prefixes.
- Android `sh` is mksh: no bash arrays, no `pipefail`, no `[[ ]]`. Validate with `sh -n` before running anything non-trivial.
- Bound directory work: `find <path> -maxdepth 2`, `ls -1 | head`; never dump `/data` or `/` without a filter.
- `toybox` provides `strings`, `xxd`, `sed`, `find` variants on `/system/bin`; there is usually no `python`, `java`, `zip`, `aapt`, `openssl`, `jq`.
- A second root context can exist (Termux's own prefix, a module's busybox). Verify WHICH root the command ran under before reusing its output.

## Report
- Context (uid, SELinux, manager, namespace), command, decisive output line, affected path, independent verification, rollback.

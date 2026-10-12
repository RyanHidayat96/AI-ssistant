# Shell and root

Use for shell-driven work across the device shell, Termux, a module's busybox, and any root-manager context.

## Detect the execution context first
- `id` (uid + SELinux context); manager presence: `ls -d /data/adb/ksu /data/adb/magisk /data/adb/ap 2>/dev/null`; shell flavor (mksh vs bash); mount namespace; Android user; PATH; available runtimes (`command -v`).
- Enumerate the real toolbox before choosing a method: what is on `/system/bin`, what a module provides, what a Termux prefix provides. Do not assume a path model - verify where each binary actually lives.
- Termux is reachable from the root shell as a user, not as root: `U=$(pm list packages -U | sed -n 's/.*com\.termux uid:\([0-9]*\).*/\1/p'); su $U -c 'P=/data/data/com.termux/files/usr; HOME=/data/data/com.termux/files/home PATH=$P/bin:$PATH LD_LIBRARY_PATH=$P/lib $P/bin/<cmd>'`. `pkg`/`apt` refuse to run as root; that is a tool policy, not a broken install.

## Make commands safe to rerun
- Quote every path (`"$WD/x"`), set the working directory explicitly, bound output (`head -c 4000`, `head -n 50`).
- Prefer idempotent steps: `mkdir -p`, `test -e || <create>`, `rm -f` for task-owned files only.
- One decision per call. Combine steps only when they form one indivisible script, and end it with a bounded success check.

## Keep artifact classes separate
- Session artefacts in `$WD`; reusable verified tools in `$TOOLS/shared/<name>/<version>/<abi>/`; task-only helpers in `$WD/.tools/`.
- Never park work in a shared scratch directory: a foreign file with a generic name is how a later run analyses the wrong target.

## Verify and classify
- Verify mutations from an independent view - another process, the app, or a fresh shell.
- On failure, classify before retrying: command syntax, missing runtime, permission, SELinux, namespace, resource, or target state. Change one variable per retry, and say which one changed.

## Report
- Context detected, command, result, affected path, next check.

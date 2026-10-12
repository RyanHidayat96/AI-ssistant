# Shell and root

Use for shell-driven work across ordinary Android shell, Termux, and root-manager contexts.

## Detect the execution context first
- `id` (uid + SELinux context), root manager: `ls -d /data/adb/ksu /data/adb/magisk /data/adb/ap 2>/dev/null`, shell flavor (mksh vs bash), mount namespace, Android user, PATH, and available runtimes.
- Do not assume a manager or path model: verify where each binary actually lives (`command -v <tool>`, `ls -l <path>`).

## Make commands safe to rerun
- Quote paths; set the working directory explicitly; bound output (`head -c 4000`).
- Prefer idempotent steps: `mkdir -p`, `test -e || <create>`, `rm -f` for task-owned files only.
- One decision per call. Combine steps only when they form one indivisible script, and end it with a bounded success check.

## Keep artifact classes separate
- Session artifacts in `$WD`, shared verified tools in `$TOOLS/shared/<name>/<version>/<abi>/`, task-only helpers in `$WD/.tools/`.
- Record command, exit status, relevant output, and the affected path.

## Verify and classify
- Verify mutations from an independent view — another process, the app, or a fresh shell.
- On failure, classify before retrying: command syntax, missing runtime, permission, namespace, resource, or target state. Change one variable per retry.

## Report
- Context detected, command, result, affected path, next check.

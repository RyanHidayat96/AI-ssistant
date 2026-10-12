# Automation and scripting

Use for repeatable command sequences, batch work, scheduled work, or task-specific helper scripts.

1. Make inputs, paths, output, side effects, the idempotency rule, and the stop condition explicit before writing the script.
2. Quote values, use strict failure handling compatible with the shell in use (Android `sh` is mksh: no bash arrays or `pipefail`), and emit concise stage/result markers that survive interruption.
3. Detect partial state before rerun; make steps idempotent (`mkdir -p`, `test -e ||`, marker files) so a re-run cannot double-apply.
4. Keep session scripts in the workspace; reusable generic tooling belongs in the shared tools cache.
5. Test a dry-run or harmless sample first, then verify the final state independently from the last exit code.
6. For background work, write the PID, output path, completion marker, cancellation route, and a non-blocking status check (see background-job-orchestration).

## Report
- Script path, inputs, side effects, verification, cleanup.

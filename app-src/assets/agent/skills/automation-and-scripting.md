# Automation and scripting

Use for repeatable command sequences, batch work, scheduled work, or task-specific helper scripts.

1. Make inputs, paths, output, side effects, the idempotency rule, and the stop condition explicit before writing the script.
2. Quote values, use strict failure handling compatible with the shell in use (Android `sh` is mksh: no bash arrays or `pipefail`), and emit concise stage/result markers that survive interruption.
3. Detect partial state before rerun; make steps idempotent (`mkdir -p`, `test -e ||`, marker files) so a re-run cannot double-apply.
4. Keep session scripts in the workspace; reusable generic tooling belongs in the shared tools cache. Scripts that must survive a kill write their own pid and a stage marker.
5. Test a dry-run or harmless sample first, then verify the final state independently from the last exit code.
6. For background work, write the PID, output path, completion marker, cancellation route, and a non-blocking status check (see background-job-orchestration).
7. Long-running batches: make them resumable by writing per-item results as you go (append-only ledger in `$WD`), so a stop costs only the unfinished items.
8. Scheduling on-device: there is no reliable cron; the working routes are `at`-like sleep-and-run detached scripts with a pid/marker file, a termux-job-scheduler where available, or the app's own scheduled task if it has one. State which one you used.

## Report
- Script path, inputs, side effects, verification, cleanup, and resume/stop point.

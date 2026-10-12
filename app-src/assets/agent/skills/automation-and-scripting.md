# Automation and scripting

Use for repeatable command sequences, batch work, scheduled work, or task-specific helper scripts.

1. Make inputs, paths, output, side effects, idempotency rule, and stop condition explicit.
2. Quote values, use compatible strict failure handling, and emit concise stage/result markers that survive interruption.
3. Detect partial state before rerun. Keep session scripts in workspace and reusable generic tooling in shared tools.
4. Test dry-run or harmless sample first, then verify final state independently from last exit code.

For background work, write PID, output path, completion marker, cancellation route, and non-blocking status check.

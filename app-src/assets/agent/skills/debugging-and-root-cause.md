# Debugging and root cause

Use for crashes, failures, regressions, hangs, incorrect output, or unexplained behaviour.

1. Capture symptom, trigger, environment, timestamp, expected state, and actual state. Keep the smallest decisive excerpt as evidence.
2. Reproduce once where useful - a recorded repro path beats repeating a crash. If reproduction is destructive, skip it and work from captured evidence.
3. Collect the smallest log, trace, metric, UI state, or artefact that distinguishes plausible causes. Rank hypotheses by evidence and cost; run one test that separates the leading alternatives before modifying code or system state.
4. Useful separators: crash buffer (`logcat -b crash -d`), process start/exit history (`dumpsys activity exit-info <pkg>`), stale vs fresh binary (`dumpsys package <pkg> | grep versionCode`), input data vs code (feed a known-good input), environment (same failure under a second user or namespace?), and your own history (did an earlier run of yours touch this app/setting/file?).
5. Apply the minimal evidence-backed fix, then verify the original trigger and one nearby regression case.
6. "Not found" or an empty result is evidence about observation scope, not proof of absence - state which alternative remains open.
7. Judge a step by its exit status, not by words in its output: a diagnostic report that quotes "not found" is not a failure. Getting this wrong makes a working route look broken and starts a wrong rewrite.
8. Three layers look identical to a user and must be separated before fixing: an explicit refusal (prose, no side effect), a mechanical gate/guard (its own note or counter), and a genuine failure (exit status, log line). Find which one fired and fix only that one.
9. Anti-loops: two identical results mean change the approach, not repeat the command. A route that fails for the same reason twice has already told you what it cannot do.

## Report
- Root-cause confidence, decisive evidence, rollback, residual uncertainty, next test if not conclusive.

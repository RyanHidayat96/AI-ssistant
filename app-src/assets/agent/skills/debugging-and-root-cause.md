# Debugging and root cause

Use for crashes, failures, regressions, hangs, incorrect output, or unexplained behavior.

1. Capture symptom, trigger, environment, timestamp, expected state, and actual state. Keep the smallest decisive excerpt as evidence.
2. Reproduce once where useful — a recorded repro path beats repeating a crash. If reproduction is destructive, skip it and work from captured evidence.
3. Collect the smallest log, trace, metric, UI state, or artifact that distinguishes plausible causes. Rank hypotheses by evidence and cost; run one test that separates the leading alternatives before modifying code or system state.
4. Useful separators: crash buffer (`logcat -b crash -d`), process start/exit history (`dumpsys activity exit-info <pkg>` on Android 11+), stale vs fresh binary (`dumpsys package <pkg> | grep versionCode`), input data vs code (feed a known-good input), environment (does the same failure appear under a second user or namespace?).
5. Apply the minimal evidence-backed fix, then verify the original trigger and one nearby regression case.
6. "Not found" or an empty result is evidence about observation scope, not proof of absence — state which alternative remains open.

## Report
- Root-cause confidence, decisive evidence, rollback, residual uncertainty, next test if not conclusive.

# Debugging and root cause

Use for crashes, failures, regressions, hangs, incorrect output, or unexplained behavior.

1. Capture symptom, trigger, environment, timestamp, expected state, and actual state.
2. Reproduce once where useful. Collect smallest log, trace, metric, UI state, or artifact that distinguishes plausible causes.
3. Rank hypotheses by evidence and cost. Run one test that separates leading alternatives before modifying code or system state.
4. Apply minimal evidence-backed fix, then verify original trigger and nearby regression case.

Report root-cause confidence, decisive evidence, rollback, residual uncertainty, and next test if not conclusive.

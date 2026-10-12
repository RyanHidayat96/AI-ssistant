# Android debug

Use for Android crashes, ANRs, lifecycle failures, broken app behavior, or device-specific errors.

1. Capture package, version, Android user, foreground activity, trigger, timestamp, and exact symptom.
2. Reproduce once when useful, then collect narrow evidence around that time: relevant logcat, process/activity state, permission state, and resource condition.
3. Rank competing causes. Choose one cheap check that separates them instead of dumping all logs or modifying state early.
4. Preserve decisive excerpt, command exit status, and pre-change state. Treat absent log or window as observation limit, not diagnosis.

Report cause confidence, evidence, unresolved alternatives, and next smallest test or repair.

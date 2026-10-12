# Android platform

Use when package, activity, service, permission, process, storage, profile, or Android lifecycle affects result.

1. Confirm package, user/profile, version, SDK, foreground activity, process state, installation layout, and root context.
2. Treat permissions, background limits, split APKs, scoped storage, namespaces, SELinux, and vendor behavior as separate hypotheses.
3. Query only subsystem tied to symptom. Capture current state before package or settings changes.
4. Relaunch only when route requires it; then verify exact activity, process, permission, or user-visible behavior.

Record Android user and namespace for every result that may differ across profiles or root contexts.

# Android platform

Use when package, activity, service, permission, process, storage, profile, or Android lifecycle affects result.

## Establish the context
- Package, Android user/profile (`am get-current-user`, `pm list users`), version, targetSdk (`dumpsys package <pkg> | grep -E 'targetSdk|versionName'`), foreground activity, process state, install layout (`pm path <pkg>`), root context (`id`).
- Facts differ per Android user and per mount namespace; state which user/context each recorded fact came from.

## Separate the hypotheses
- Permission vs policy restriction vs data vs vendor behavior are different causes:
  - granted/denied permissions: `dumpsys package <pkg> | grep -A40 'requested permissions'`
  - AppOps: `cmd appops get <pkg>`
  - background-start limits and battery state: `dumpsys deviceidle whitelist`, `dumpsys activity processes | grep <pkg>`
  - split-APK completeness: `pm path <pkg>` returns multiple paths for a bundle install
  - scoped storage and namespaces: compare as seen by the app process vs the shell
- Query only the subsystem tied to the symptom. One narrow query per hypothesis.

## Change discipline
- Capture current package/setting state before any `pm`/`settings`/`cmd` change; keep the old value for rollback.
- One change at a time; relaunch only when the route requires it.
- Verify by artifact: exact activity resumed, permission state, or user-visible behavior.

## Pitfalls
- `pm uninstall --user 0` removes the app for one user only; app data may remain under `/data/data/<pkg>`.
- Bundle/split installs need `pm install-create` / `install-write` / `install-commit`; plain `pm install` fails on split sets.
- The agent shell and an app process can live in different mount namespaces (see `/data_mirror`); a path visible in one may not exist in the other.
- Direct-boot and work-profile installs (`--user <id>`) are separate installations; do not assume one covers the other.

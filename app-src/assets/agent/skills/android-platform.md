# Android platform

Use when package, activity, service, permission, process, storage, user profile, or lifecycle affects the result.

## Establish the context
- Package, version, user/profile (`am get-current-user`, `pm list users`), targetSdk (`dumpsys package <pkg> | grep -E 'targetSdk|versionName|versionCode'`), foreground activity (`dumpsys window | grep mCurrentFocus`), process state, install layout (`pm path <pkg>`), root context (`id`).
- Facts differ per Android user and per mount namespace; state which user/context each recorded fact came from.

## Separate the hypotheses
- Permission vs policy vs data vs vendor behaviour are different causes:
  - granted/denied permissions: `dumpsys package <pkg> | grep -A40 'requested permissions'`
  - AppOps (runtime grants and special-access ops): `cmd appops get <pkg>` / `cmd appops set <pkg> <OP> allow`
  - background-start limits and battery state: `dumpsys deviceidle whitelist`, `dumpsys activity processes | grep <pkg>`
  - split-APK completeness: `pm path <pkg>` returns multiple paths for a bundle install
  - scoped storage and namespaces: compare what the app process sees (`/proc/<pid>/root/...`) with what the shell sees
- Query only the subsystem tied to the symptom. One narrow query per hypothesis.

## Components that surprise you
- Exported components are the cheapest entry: `cmd package query-activities -a <action>`, `pm dump <pkg> | grep -A3 'exported=true'`, then `am start -n <pkg>/<activity>`, `am startservice`, `am broadcast -a <action> --es k v`.
- Deep links: `am start -a android.intent.action.VIEW -d "<scheme>://<host>/<path>"` - many apps route a deep link into an internal screen without auth prompts.
- Debug builds: `run-as <pkg>` when `debuggable=true` gives the app's own data directory without root; check it before escalating.
- Work profiles / secondary users: `pm list users`, `am start --user <id>`, `pm install --user <id>`; an install is per user.

## Change discipline
- Capture current package/setting state before any `pm`/`settings`/`cmd` change; keep the old value for rollback.
- One change at a time; relaunch only when the route requires it.
- Verify by artefact: exact activity resumed, permission state, or user-visible behaviour.

## Pitfalls
- `pm uninstall --user 0 <pkg>` removes the app for one user and leaves data under `/data/data/<pkg>`; the un-do is a reinstall (data may still be there).
- `pm clear <pkg>` wipes one app's data irreversibly - only when the order covers that app.
- Bundle/split installs need `pm install-create` / `install-write` / `install-commit`; plain `pm install` fails on a split set.
- `INSTALL_FAILED_UPDATE_INCOMPATIBLE` means the signer changed: say it, and never silently uninstall the user's app to work around it.
- Direct-boot and work-profile installs are separate; one does not cover the other.
- `settings put` on `secure`/`global` keys often needs the app to re-read; some keys are read only at boot.
- `cmd package` subcommands vary by Android version - run `cmd package` with no arguments to see the real list before quoting a flag.

## Report
- Package/user context, observed state, decisive evidence, change made (with rollback), verification, remaining uncertainty.

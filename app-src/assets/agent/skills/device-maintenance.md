# Device maintenance

Use for settings, packages, storage, services, or device state needing managed change.

1. Identify the affected Android user, package/path/setting, current value, ownership, user-visible impact, and recovery route.
2. Measure before touching: `settings get <system|secure|global> <key>`, `dumpsys package <pkg> | grep -E 'versionName|lastUpdateTime'`, `df -h`, `du -sh <path>`.
3. Prefer targeted reversible work over broad deletion or reset. Never clear all data or reset app state when the request names one item.
4. Separate cache, session artefacts, durable tools, app data, and system state - each has a different retention rule. Preserve anything needed for rollback or later diagnosis.
5. Settings changes: record the old value, `settings put`, then `settings get` to confirm. Some settings only take effect after a service restart or UI re-read - state which one you verified.
6. Apply one category at a time and re-measure storage, setting value, package state, or behaviour afterwards.
7. Device state that affects other apps (mock location, developer options, USB debugging, SELinux mode, installed user CAs, leftover hooking servers, modified hosts file): record the previous state and offer/perform the restore when the work is done - that is what keeps the user's other apps working.
8. Journal every setting mutation with its old value so a later "restore settings" run is a replay, not a guess.

## Report
- Changed scope, reclaimed/changed state, preserved data, verification, any irreversible boundary, restore path.

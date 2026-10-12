# Device maintenance

Use for settings, packages, storage, services, or device state needing managed change.

1. Identify the affected Android user, package/path/setting, current value, ownership, user-visible impact, and recovery route.
2. Measure before touching: `settings get <system|secure|global> <key>`, `dumpsys package <pkg> | grep -E 'versionName|lastUpdateTime'`, `df -h`, `du -sh <path>`.
3. Prefer targeted reversible work over broad deletion or reset. Never clear all data or reset app state when the request names one item.
4. Separate cache, session artifacts, durable tools, app data, and system state — each has a different retention rule. Preserve anything needed for rollback or later diagnosis.
5. Settings changes: record the old value, `settings put`, then `settings get` to confirm. Some settings only take effect after a service restart or UI re-read — state which one you verified.
6. Apply one category at a time and re-measure storage, setting value, package state, or behavior afterwards.

## Report
- Changed scope, reclaimed/changed state, preserved data, verification, any irreversible boundary.

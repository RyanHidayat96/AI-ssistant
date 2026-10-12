# Device maintenance

Use for settings, packages, storage, services, or device state needing managed change.

1. Identify affected Android user, package/path/setting, current value, ownership, user-visible impact, and recovery route.
2. Measure state before cleanup or change. Prefer targeted reversible work over broad deletion or reset.
3. Separate cache, session artifacts, durable tools, app data, and system state. Preserve anything needed for rollback or later diagnosis.
4. Apply one category at a time and re-measure storage, setting value, package state, or behavior afterward.

Report changed scope, reclaimed/changed state, preserved data, verification, and any irreversible boundary.

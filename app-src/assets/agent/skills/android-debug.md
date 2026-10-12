# Android debug

Use for Android crashes, ANRs, lifecycle failures, broken app behavior, or device-specific errors.

## Anchor the symptom first
- Record package, version (`dumpsys package <pkg> | grep -E 'versionName|versionCode|lastUpdateTime'`), Android user, foreground activity (`dumpsys window | grep mCurrentFocus`), trigger, timestamp, and the exact observed vs expected behavior.
- Reproduce once only when it adds information; a clear recorded repro path is often worth more than repeating a destructive crash.

## Evidence, narrowest first
- Crash: `logcat -b crash -d`, then `logcat -d -v threadtime | grep -iE '<pkg>|FATAL EXCEPTION'`; `dumpsys dropbox --print` holds system crash reports.
- ANR: `dumpsys activity processes | grep -A3 <pkg>`; raw traces under `/data/anr/`.
- Permissions/routes: `dumpsys package <pkg> | grep -A40 'requested permissions'`; AppOps via `cmd appops get <pkg>`.
- Lifecycle/state: `dumpsys activity activities | grep -B2 -A8 <pkg>`; process start/exit history: `dumpsys activity exit-info <pkg>` (Android 11+).
- Keep the decisive line visible: filter by pid/time (`logcat -d -v threadtime --pid $(pidof <pkg>)`). Bound every dump with `head`.

## Rank, then cut
- Separate causes that fit the same symptom: code regression, denied/absent permission, background-start restriction, data corruption, resource exhaustion, vendor/ROM behavior.
- Pick the cheapest check that splits the top two hypotheses and run it once. Do not patch anything while still diagnosing.

## Report
- Cause with confidence, decisive evidence excerpt, unresolved alternatives, and the single next smallest test or repair.

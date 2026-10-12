# Android debug

Use for Android crashes, ANRs, lifecycle failures, broken app behaviour, or device-specific errors.

## Anchor the symptom first
- Record: package, version (`dumpsys package <pkg> | grep -E 'versionName|versionCode|lastUpdateTime'`), Android user, foreground activity (`dumpsys window | grep mCurrentFocus`), trigger, timestamp, and the exact observed vs expected behaviour.
- Reproduce once only when it adds information; a recorded repro path is worth more than repeating a destructive crash.
- Check whether YOUR OWN earlier run caused it: `dumpsys package <pkg> | grep -E 'installerPackageName|lastUpdateTime'` separates "the app is broken" from "we broke it".

## Evidence, narrowest first
- Crash: `logcat -b crash -d`, then `logcat -d -v threadtime | grep -iE '<pkg>|FATAL EXCEPTION'`; `dumpsys dropbox --print` holds system crash reports; native crashes leave tombstones under `/data/tombstones/`.
- ANR: `dumpsys activity processes | grep -A3 <pkg>`; traces under `/data/anr/` (`cat /data/anr/traces.txt` or the newest `anr_*`).
- Permissions/routes: `dumpsys package <pkg> | grep -A40 'requested permissions'`; AppOps via `cmd appops get <pkg>`.
- Lifecycle/state: `dumpsys activity activities | grep -B2 -A8 <pkg>`; process start/exit history: `dumpsys activity exit-info <pkg>` (Android 11+), which names the killing reason.
- Keep the decisive line visible: filter by pid/time (`logcat -d -v threadtime --pid $(pidof <pkg>)`). Bound every dump with `head`.
- When the app shows a message, log it verbatim: an on-screen verdict ("suspicious environment", "update required") is the most reliable string to grep for.

## Rank, then cut
- Separate causes that fit the same symptom: code regression, denied/absent permission, background-start restriction, data corruption, resource exhaustion, vendor/ROM behaviour, anti-tamper verdict, network dependence.
- Pick the cheapest check that splits the top two hypotheses and run it once. Do not patch anything while still diagnosing.
- Anti-tamper / licence verdicts (`PairIP`, `zimperium`, `integrity`, `root detected`) mean in-process repair is out of reach - see anti-tamper-and-detection and change the environment or the route instead of grinding the APK.

## Report
- Cause with confidence, decisive evidence excerpt, unresolved alternatives, and the single next smallest test or repair.

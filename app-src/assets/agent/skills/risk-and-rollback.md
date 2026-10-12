# Risk and rollback

Use before any irreversible or high-consequence step, and whenever the order is broad, ambiguous, or dangerous.

## Name the risk once, then work
- One line: what is lost if this goes wrong, and the smallest step that still proves the outcome. Then execute. Repeating the warning is a failed run.
- The only reasons to pause are proven technical impossibilities and facts only the user holds (an external credential, a physical key, a person's answer). Everything else is a route.

## Build the rollback before the change
- Files: `cp <f> <f>.bak` or a hash + copy in `$WD`.
- Settings: journal the old value (`settings get`) to `$WD/state.log` before `settings put`.
- Packages: record versionName/versionCode/`lastUpdateTime` + keep the previous APK; the un-do is `pm install -r` of the older build.
- Partitions/flash: keep the original image and its hash; the un-do is a reflash, never a hand-edit.
- Network/host state: record firewall/routing/DNS state; the un-do is a replay of the recorded values.
- Data: never destroy the only copy - even for "evidence" the working copy lives in `$WD` and the source stays untouched until the outcome is proven.

## Bound the blast radius
- One target, one window, one change at a time. Keep the target set explicit so a fast path cannot widen it by accident.
- Destructive or fleet-wide steps run as a bounded batch with a stop rule (error rate, count, time) and a status file so a kill does not lose track.
- Anything that reaches off-device needs an explicit destination and volume; otherwise it stays local.

## After the fact
- Verify the requested outcome AND the rollback path still exists (restore a copy, re-read the setting), because a rollback that cannot run is not a rollback.
- Report: what changed, where the restore material is, what was proven, what remains.

## Report
- Risk line (once), rollback inventory, blast radius, verification of both the outcome and the restore route.

# Android repair

Use after an Android symptom has a specific, evidence-backed repair route.

## Preconditions
- State target behaviour, baseline state (what the device shows/returns now), the changed component, the rollback path, and the exact verification condition before touching anything.

## Procedure
1. Make one narrow, reversible change. Do not combine package, permission, process, data, and build changes in one unexplained step.
2. Preserve the original first: `cp <file> <file>.bak`, record `settings get <ns> <key>`, note version/`lastUpdateTime`, or keep the previous APK/APK pair for an app you are replacing.
3. Rebuild/install/relaunch only when the route requires it. Never overwrite `/data/app/.../*.apk` in-place; always build in `$WD` -> `zipalign -p 4` -> `apksigner sign/verify` -> `pm install -r` (or `pm install-create`/`pm install-write`/`pm install-commit` for Split APKs) -> launch.
4. Verify the original trigger and one adjacent regression condition from current device state - not from the command exit code.

## Common routes and their verification
- Permission denied: grant via `pm grant` / `cmd appops set`, then re-run the trigger under the same user.
- App data corruption: export the current data first if the order wants evidence, then `pm clear` or targeted file repair, then relaunch and re-test.
- Disabled component: `pm enable <pkg>/<component>` or `cmd package set-enabled-setting`, verified by the component appearing in `dumpsys`.
- Version regression: install the older APK with `pm install -r -d`, verified by `lastUpdateTime` and the returning behaviour.
- Setting regression: `settings put` the recorded value back, confirmed by `settings get` and a relaunch/re-read.
- Signature/attestation refusal: environment change (deny-list, residue cleanup) rather than APK surgery; verified by the app reaching its normal screen.

## Rollback
- Every mutation carries its own rollback: restore the `.bak`, reinstall the previous APK, `settings put` the recorded value, or re-enable the disabled component. A rollback that cannot run is not a rollback - test the restore path when the change is expensive.

## Boundaries
- If only part of the outcome is verified, say exactly which part and what remains.
- Do not "repair" by clearing app data or resetting settings unless the order names that scope.

## Report
- Changed location, artifact/version if produced, observed before/after behaviour, remaining uncertainty, rollback location.

# Android repair

Use after an Android symptom has a specific, evidence-backed repair route.

## Preconditions
- State target behavior, baseline state (what the device shows/returns now), the changed component, the rollback path, and the exact verification condition before touching anything.

## Procedure
1. Make one narrow, reversible change. Do not combine package, permission, process, data, and build changes in one unexplained step.
2. Preserve the original first: `cp <file> <file>.bak`, record `settings get <ns> <key>`, or note package version/`lastUpdateTime`.
3. Rebuild/install/relaunch only when the route requires it. APK path: build -> `apksigner verify` -> `pm install -r` -> launch.
4. Verify the original trigger and one adjacent regression condition from current device state — not from the command exit code.

## Rollback
- Every mutation carries its own rollback: restore the `.bak`, reinstall the previous APK, `settings put` the recorded value, or re-enable the disabled component.

## Boundaries
- If only part of the outcome is verified, say exactly which part and what remains.
- Do not "repair" by clearing app data or resetting settings unless the request names that scope.

## Report
- Changed location, artifact/version if produced, observed before/after behavior, remaining uncertainty.

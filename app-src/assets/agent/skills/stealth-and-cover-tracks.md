# Stealth and cover tracks

Use when a run must not leave state that another app, service, or person can read afterwards.

## Pre-run
- Snapshot what you are about to change: `settings get <ns> <key>`, package version/`lastUpdateTime`, file hashes, process list, network state. Journal it to `$WD/state.log` so restore is a replay, not a guess.
- Decide the end state up front: what must be gone, what must look untouched, and what must remain as the user's own evidence.

## During
- Prefer no-server routes: on-disk patch, deep link, intent, content provider. A hooking server is a flag on the device.
- Work under your own session paths, and keep names non-descriptive in shared locations.
- Do not modify system props/props files unless the task requires persistence - and if it does, record the old value first.

## Cleanup (in this order)
1. Kill processes you started (by pid, not by name pattern you cannot verify), then confirm they are gone with `kill -0`.
2. Close listeners: find holders of the ports you used and kill them, never a process owned by the root-manager stack (match by cmdline for the module stack).
3. Delete your artefacts: hooking servers, scripts, logs, extracted trees, temp files under shared paths. A binary left in a scratch dir is exactly what a tamper SDK reports.
4. Restore state: `settings put` the recorded values, SELinux back to enforcing, revoke installed user CAs/cert pins you added, remove temp accounts, remove added deny-list entries you no longer need.
5. Verify and report: "clean" only when the evidence says so; otherwise report the residue item by item.

## Traffic and logs
- Delete captured traffic and credentials when the order does not require keeping them; when it does, move them out of shared paths and record the retention decision.
- Your own logcat/system log entries may exist: state whether you scrubbed app-visible traces, and never claim a scrub you did not verify.

## Report
- State snapshot path, changes made, residue removed, residue that cannot be removed, verification of the final state.

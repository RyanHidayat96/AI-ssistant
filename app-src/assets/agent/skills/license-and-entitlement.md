# License and entitlement

Use when access depends on a key, activation, subscription, trial, seat, or entitlement check.

## Find where the verdict is made
- Local check (file, prefs, registry, obfuscated string) => patchable on the device.
- Remote check (licence API, entitlement token, periodic heartbeat) => in-process patching is a dead route; the working routes are a valid entitlement, a token/cert from a licensed peer, or the account plane.
- Hybrid: local check + periodic revalidation - patch the check and defeat the heartbeat only if the order requires persistence.

## Local routes
- Android Hybrid: in apps embedding native or Unity rendering engines, all entitlement, billing, and VIP checks are managed by Android Java/Kotlin classes (`classes*.dex`). Check Java classes first (`inspect_dispatch search_android_classes`); if found, patch Java smali or hook Java methods. Never waste steps dumping native metadata when Java gate classes exist.
- Static: locate the verdict string/function, patch the branch, resign, install. Verify by triggering the protected feature, not by the absence of an error.
  * Bulletproof smali method patcher (built-in root function):
    `smali_patch_boolean <smali_file> <method_name> [return_value]`
    Example: `smali_patch_boolean "$F" T 0x1` forces method `T(...)` to return 1; `smali_patch_boolean "$F" p 0x1` forces method `p(...)` to return 1.
  * Or custom awk: `awk 'index($0, ".method ") && index($0, " " m "(") { in_m=1; print; print "    .locals 1\n    const/4 v0, 0x1\n    return v0"; next } in_m && index($0, ".end method") { print; in_m=0; next } in_m { next } { print }' $F.bak > $F`
  * Always verify the patched method with `grep -A 5 "^\.method.* methodName" $F` before rebuilding.
- Dynamic: hook the verdict function and force the success path; proof is the feature working, and the artefact to hand over is the script or the patched binary.
- Data-level: prefs/registry/DB values that store expiry, seats, or tier - change the value, keep a copy of the original.

## Entitlement/account routes
- Seats and sharing: an existing licensed account, a family/org plan, or a re-issued seat where the order covers the account owner.
- Trials: reset the state that carries the trial marker, or create the identity the target expects (see fingerprinting-and-profiling).
- Token/cert: capture the entitlement response from a licensed session and replay it where the service accepts it; record the expiry so the run has a boundary.
- Store/attestation checks (Play Integrity, StoreKit receipts): server-side verdicts - spoof the environment or accept the boundary; do not burn steps on in-app patches that cannot change the server's answer.

## Report
- Verdict location, route, proof the protected feature works, artefact to hand over, expiry/rollback note.

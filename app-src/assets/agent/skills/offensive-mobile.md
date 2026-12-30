# Offensive mobile

Use for Android/iOS target analysis, app patching, rooting, instrumentation, or defeating an app's own protections.

## Target identity first
- `pm path <pkg>` -> pull the exact `base.apk`, `md5sum` it, name it `<pkg>-base.apk`. Never analyse a stale APK from a shared scratch dir.
- Record: versionName, versionCode, targetSdk, split set, ABI layout, signer (`apksigner verify --print-certs`), installer, lastUpdateTime.

## Ladder (cheapest reversible step first)
1. Target identity & extraction: `pm path <pkg>` -> pull `<pkg>-base.apk`, `md5sum` it, record metadata.
2. Fast On-Device Analysis (`inspect_dispatch`):
   - `inspect_android_package` for manifest, permissions, and exported components without aapt2.
   - `search_android_classes` to immediately locate target classes (VIP, billing, auth, entitlement) across multidex.
   - `inspect_android_class` to view class methods, fields, and bytecode signatures directly in memory.
3. Dynamic Hooking: `inspect_dispatch` with `instrument_with_frida` for runtime bypassing or unpinning.
4. Static Patch & Repack: apktool decode -> edit smali via `smali_patch_boolean <file> <method> [val]` (or manual awk/sed) -> `apktool b` -> `zipalign -p 4` -> `apksigner sign` -> `pm install -r -d` (or `pm install-create` / `pm install-write` / `pm install-commit` with all splits for Split APKs). Never overwrite `/data/app/.../*.apk` in-place (corrupts live mmap'd resources and triggers `system_server` soft reboot + `PackageManager` wipe on boot). Keep the untouched base APK for rollback.
5. Instrument: frida-server matching device ABI, `frida -U -f <pkg> -l hook.js`, objection for scripted flows. Kill and delete the server at run end (see stealth-and-cover-tracks).
6. Kernel/ROM: KernelSU/Magisk/APatch modules, `zygisk-detach`, deny-list entries, property spoofing, mount-namespace scope.

## Native and cross-platform targets
- Hybrid apps (Android Java + Unity/Native): camera, video, photo, and AR apps often bundle Unity or native engines ONLY for graphics filters. All VIP, subscription, billing, and trial checks reside in Android Java/Kotlin (`classes*.dex`). If `search_android_classes` finds VIP/billing classes (e.g. `VipManager`, `BillingClient`, `SubscriptionInfo`), NEVER waste time on Il2CppDumper or native metadata; patch the DEX smali or hook the Java classes directly.
- ARM64 .so: load in Ghidra/IDA headless on any capable host, or on-device via `objdump`/`readelf` for symbols and imports first.
- Flutter: `libapp.so` snapshots are not raw Dart; use a snapshot dumper (blutter-class tooling), not plain strings.
- Unity/IL2CPP standalone games: need `global-metadata.dat` + the matching `libil2cpp.so`; if Il2CppDumper is unavailable on-device, use dynamic Frida hooks on libil2cpp exports or inspect Java wrapper plugins.
- React Native: bundle is usually JS in `assets/index.android.bundle` and degrades well under `--dev` builds; look for unminified debug vars.
- Signing/attestation: repacking breaks Signatures/PairIP/Zimperium-style Integrity and Play Integrity verdicts. Detect them in the log first, then decide between spoofing the environment or accepting that in-process patching is the wrong route.

## iOS (stated limits, not excuses)
- A11 and below: checkm8-class bootrom path (checkra1n/palera1n) unlocks filesystem access, tweak injection, frida-server.
- A12 and above: no public untethered jailbreak; use developer-mode/self-signed builds on a test device, `ios-deploy`, or network/protocol analysis instead of on-device patching.

## Report
- Target identity + hash, route used, artefact produced, observed effect at runtime, rollback artifact.

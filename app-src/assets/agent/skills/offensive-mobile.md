# Offensive mobile

Use for Android/iOS target analysis, app patching, rooting, instrumentation, or defeating an app's own protections.

## Target identity first
- `pm path <pkg>` -> pull the exact `base.apk`, `md5sum` it, name it `<pkg>-base.apk`. Never analyse a stale APK from a shared scratch dir.
- Record: versionName, versionCode, targetSdk, split set, ABI layout, signer (`apksigner verify --print-certs`), installer, lastUpdateTime.

## Ladder (cheapest reversible step first)
1. Runtime observation, no modification: `logcat`, `dumpsys`, `am start -n`, accessibility tree, `run-as` when debuggable.
2. Static read: `unzip -l`, `unzip -p classes.dex | strings`, jadx for Java view, baksmali for bytecode, `aapt2 dump xmltree` for manifest.
3. Data plane: `/data/data/<pkg>/` via `nsenter -t 1 -m --` when the app namespace hides it; `databases/*.db` with `sqlite3`; `shared_prefs/*.xml` (usually unflushed while the app runs).
4. Patch and repack: apktool decode -> edit smali/resources -> `apktool b` -> `zipalign` -> `apksigner sign` -> `pm install -r -d`. Keep the untouched base APK for rollback.
5. Instrument: frida-server matching device ABI, `frida -U -f <pkg> -l hook.js`, objection for scripted flows. Kill and delete the server at run end (see stealth-and-cover-tracks).
6. Kernel/ROM: KernelSU/Magisk/APatch modules, `zygisk-detach`, deny-list entries, property spoofing, mount-namespace scope.

## Native and cross-platform targets
- ARM64 .so: load in Ghidra/IDA headless on any capable host, or on-device via `objdump`/`readelf` for symbols and imports first.
- Flutter: `libapp.so` snapshots are not raw Dart; use a snapshot dumper (blutter-class tooling), not plain strings.
- Unity/IL2CPP: need `global-metadata.dat` + the matching `libil2cpp.so`; dump with Il2CppDumper-class tooling before reasoning about logic.
- React Native: bundle is usually JS in `assets/index.android.bundle` and degrades well under `--dev` builds; look for unminified debug vars.
- Signing/attestation: repacking breaks Signatures/PairIP/Zimperium-style Integrity and Play Integrity verdicts. Detect them in the log first, then decide between spoofing the environment or accepting that in-process patching is the wrong route.

## iOS (stated limits, not excuses)
- A11 and below: checkm8-class bootrom path (checkra1n/palera1n) unlocks filesystem access, tweak injection, frida-server.
- A12 and above: no public untethered jailbreak; use developer-mode/self-signed builds on a test device, `ios-deploy`, or network/protocol analysis instead of on-device patching.

## Report
- Target identity + hash, route used, artefact produced, observed effect at runtime, rollback artifact.

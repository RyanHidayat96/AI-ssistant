# Build, release, deploy

Use for compiling, packaging, signing, installing, or delivering software changes.

1. Discover the authoritative source tree, build pipeline, required SDK/JDK/tool versions, signing assumptions, target artefact, and deploy target before changing anything.
   - Android APK without Gradle: `aapt2 compile`/`link`, `javac`, `d8`, `zipalign`, `apksigner`. With Gradle: `./gradlew :app:assembleDebug`.
   - Java: keep the classpath explicit; a "cannot find symbol" during `javac` usually means a missing classpath element (a generated `R.java`, a jar), not broken code.
2. Clean only task-owned outputs. Preserve source, the previous artefact, signing material, and install state needed for rollback.
3. Build once with a narrow target; capture artefact path, version (`aapt2 dump badging <apk> | head`), size, and signature result (`apksigner verify --print-certs <apk>`).
4. Install/launch only when requested: `pm install -r <apk>` (or `adb install -r -s <serial>`), then confirm the installed version (`dumpsys package <pkg> | grep -E 'versionName|versionCode|lastUpdateTime'`).
5. Verify the requested behaviour after launch - never compile success or install success alone.
6. Version discipline: one artefact per version number. Rebuilding the same version overwrites the previous APK silently, and `lastUpdateTime` is the only proof of which build the device actually runs. Bump before building whenever the artefact must keep a distinct identity.
7. Deliverables that must not be lost: keep the untouched original artefact (especially for an app you patched), the signing material, and the exact command line that produced the output.

## Pitfalls
- `zipalign` runs before `apksigner`; signing first invalidates alignment.
- A clean build that fails on a missing generated source means the build order is wrong (generation step must run before compilation), not that the source is broken.
- `INSTALL_FAILED_UPDATE_INCOMPATIBLE` = signer mismatch: state it; do not silently uninstall the user's app.
- Keep keystores and signing passwords out of logs, transcripts, and evidence.
- Verify the SIGNED artefact is the one installed: compare the pulled APK hash with the built one.

## Report
- Exact artefact (path, version, size, hash), signature verification, installation state, launch result, behaviour verification, rollback artefact.

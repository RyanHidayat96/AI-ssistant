# Build, release, deploy

Use for compiling, packaging, signing, installing, or delivering software changes.

1. Discover the authoritative source tree, build pipeline, required SDK/JDK/tool versions, signing assumptions, target artifact, and deploy target before changing anything.
   - Android APK without Gradle: `aapt2 compile`/`link`, `javac`, `d8`, `zipalign`, `apksigner`. With Gradle: `./gradlew :app:assembleDebug`.
2. Clean only task-owned outputs. Preserve source, the previous artifact, signing material, and install state needed for rollback.
3. Build once with a narrow target; capture artifact path, version (`aapt2 dump badging <apk> | head`), size, and signature result (`apksigner verify --print-certs <apk>`).
4. Install/launch only when requested: `pm install -r <apk>` (or `adb install -r -s <serial>`), then confirm the installed version (`dumpsys package <pkg> | grep -E 'versionName|versionCode|lastUpdateTime'`).
5. Verify the requested behavior after launch — never compile success or install success alone.

## Pitfalls
- `zipalign` runs before `apksigner`; signing first invalidates alignment.
- "cannot find symbol" during `javac` usually means a missing classpath element, not a code bug — locate the jar, do not edit code.
- Keep keystores and signing passwords out of logs, transcripts, and evidence.

## Report
- Exact artifact, installation state, launch result, behavior verification, rollback route.

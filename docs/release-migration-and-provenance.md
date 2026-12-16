# Release, Migration, and Provenance

## Build & provenance contract

Release APKs are built via `build.ps1` (standalone `aapt2` + `javac` + `d8` + `zipalign` + `apksigner`), `build.cmd`, or Gradle (`app/build.gradle`), with Rust native libraries cross-compiled through `rust\build-android-libs.ps1`.

`build.ps1` emits `release\AI-ssistant-v<ver>.provenance.json` recording:
- Git revision and dirty flag
- SHA-256 digests of bundled assets and skills under `app-src/assets/`
- Resolved JDK, Android SDK (`platforms;android-35`, `build-tools;35.0.0`), ABI targets (`arm64-v8a`, `armeabi-v7a`), and signing key alias (never the private key or password)
- Final signed APK SHA-256 and signature verification output

## Compatibility & migration rules

- Domain repositories (`SessionRepository`, `DurableRunRepository`, `ModelStore`, `ModelRepository`) keep backward-compatible readers with atomic `.tmp` + `.bak` writes so upgrades preserve active chats, workspace bindings, and bootstrapped CLI tools across Non-Root and Root configurations.
- Temporary chats are excluded from disk persistence; regular JSONL transcripts and pre-turn file snapshots survive upgrades.

## Release gates

1. Rust formatting, clippy (`-D warnings`), and unit tests pass (`rust\Cargo.toml`).
2. Host native library builds and JVM + JNI reliability suites pass (`tests\run-reliability.ps1`).
3. Android `.so` libraries and signed APK pass `aapt2`, `d8`, `zipalign`, and `apksigner verify`.
4. Fresh install and upgrade paths retain existing settings, sessions, local GGUF state, and tool directories.
5. On-device checks cover provider connectivity, Accessibility/overlay/border behavior, and Stop interruption.

## Feature flags & runtime diagnostics

`ReleaseRollout` defines fixed device-persisted flags managed via `Store.releaseFlagEnabled`. Disabling any flag reverts only the affected projection or optional subsystem without deleting stored transcripts, runs, or workspace files.

| Flag | Area | Purpose |
| :--- | :--- | :--- |
| `runtime_ledger_v2` | Run storage | Structured run events, epoch counters, and blob references (`v1` reader retained) |
| `runtime_progressive_history_v2` | History UI | Cursor-paged transcript loading for long sessions |
| `runtime_activity_ui_v2` | Activity cards | Event-projected progress cards alongside chat bubbles |
| `runtime_queue_v2` | Task dispatcher | Queued prompt and background intent handling |
| `runtime_context_v2` | Context manager | Bounded context packet assembly before model calls |
| `runtime_tool_registry_v2` | Tool runtime | Shared tool provenance and Non-Root/Root source index |
| `runtime_target_lease_v2` | Accessibility / border | Target-operation lease tracking for border & recovery state |
| `runtime_diagnostics_v2` | Telemetry | In-memory metrics (`RuntimeDiagnostics`) for latency, retries, and truncation |
| `runtime_export_v2` | Session export | Versioned JSON bundle export and read-only import |

`RuntimeDiagnostics` tracks lightweight counters, gauges, and duration samples (provider attempts/retries, transcript render time, context compaction, and storage size) strictly in memory without capturing raw prompts or secrets.

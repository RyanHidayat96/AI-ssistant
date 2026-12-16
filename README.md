<p align="center">
  <img src="docs/assets/logo.png" width="96" height="96" alt="AI-ssistant logo" />
</p>

<h1 align="center">AI-ssistant</h1>

<p align="center">
  Android chat-first coding, inspection, and device-operations agent powered by a zero-AndroidX Java UI layer and a Rust JNI core.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026--35)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+ (API 26-35)" />
  <img src="https://img.shields.io/badge/Rust-1.97%2B%20%C2%B7%20JNI-000000?style=flat-square&logo=rust&logoColor=white" alt="Rust 1.97+ JNI" />
  <img src="https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20armeabi--v7a-4B5563?style=flat-square" alt="ABI arm64-v8a and armeabi-v7a" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square" alt="License GPL-3.0" /></a>
</p>

<p align="center">
  <a href="#features">Features</a> ·
  <a href="#compatibility">Compatibility</a> ·
  <a href="#installation">Installation</a> ·
  <a href="#permissions--security">Permissions &amp; Security</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="#building-from-source">Building</a> ·
  <a href="#documentation">Docs</a>
</p>

---

AI-ssistant runs cloud OpenAI-compatible models or local on-device GGUF models directly on Android, combining **Build** and **Plan (read-only)** agent modes, seamless **Non-Root ↔ Root** workspace parity, snapshot-backed editing, document/vision analysis, binary inspection, and optional Accessibility or root automation under explicit user control.

<p align="center">
  <img src="docs/assets/screenshot-home.png" width="240" alt="New Chat screen" />
  &nbsp;&nbsp;
  <img src="docs/assets/screenshot-models.png" width="240" alt="Local Model Library" />
  &nbsp;&nbsp;
  <img src="docs/assets/screenshot-settings.png" width="240" alt="Settings screen" />
</p>

## Features

- **Cloud & On-Device Inference**
  - Connects to any OpenAI-compatible endpoint with strict per-provider error cooldowns and refusal recovery (`ProviderCooldownStore`).
  - Full-screen **Local Model Library** (`llama.cpp` GGUF runtime) with live hardware RAM/CPU/storage fit tiers, `All / Compatible / Downloaded` filters, resumable pause/resume downloads, local `.gguf` import, and an optional local OpenAI API server (`127.0.0.1:4891`).
- **Coding, Planning & Workspace Sessions**
  - **Build & Plan (read-only) Modes:** Switch between active execution/editing and read-only planning (`PLAN_READONLY`) that inspects the workspace and produces a structured implementation plan without modifying files or running commands until approved.
  - **Seamless Non-Root ↔ Root Parity:** Unified workspace, runtime tool, and session storage so toggling between Non-Root and Root preserves chat history, projects, and tools; adaptive hybrid on-demand bootstrapping for portable CLI tools.
  - **Snapshot-Backed Editing & Direct Shell:** Binds project directories (`WorkspaceRegistry`), applies fuzzy source edits (`FuzzyEditReplacer`), records pre-turn snapshots (`FileSnapshotStore`) for file or turn rewind, and supports `$ <command>` direct shell shortcuts.
  - **Session Management:** Project-grouped drawer with latest-session resume, **bulk multi-select delete** across drawer and history, **Temporary Chat** (incognito, never persisted to disk), message branching/variant regeneration, and conversation export.
- **Unified Mobile UX, Controls & Approvals**
  - **Actions & Modes Sheet (`+`):** Quick **Attach**, **Shell `$`**, and **Workspace** tiles; live **Thinking effort** (`Off / Low / High / Auto`) and **Agent mode** controls; **Auto-approve**, **Agent teamwork**, **Temporary chat**, and manual `/compact` context compaction.
  - **Structured Approvals & Command Inspector:** Approval bottom sheet with category badge, full scrollable monospace command preview + Copy, and granular choices (*Allow once / Allow in this chat / Always allow / Deny*); edge-to-edge full-screen Command & Canvas Inspector with metadata chips, syntax-highlighted Command & Output cards, per-card Copy, and `Wrap` / horizontal scroll toggle.
  - **Themes, Languages & App Lock:** Zero-AndroidX **OLED Black & Light Mode** with Accent Color Presets across all sheets, popup menus, and floating overlays; **English & Indonesian** UI; PBKDF2 + biometric App Lock.
- **Device Automation & Fast UI Accelerator**
  - Optional Android Accessibility (`AgentA11y`), themed floating control overlay (`OverlayView`), and **translucent screen-edge status border with an instant floating Stop button** (`AgentBorder`), with own-window filtering (`AgentWindowFilter`).
  - Optional typed UI decision mode (`FastUiDriver`) to accelerate multi-step screen navigation when configured.
- **Multimodal & Document Pipeline**
  - Supports up to 10 image/file attachments per turn with downscaled base64 vision payloads for image-capable models.
  - Rust-native extraction (`aissistant-data`) parses PDF (`lopdf`), DOCX/XLSX (`zip`), CSV, JSON, logs, and source files directly on device; shares files cleanly via `AttachmentContentProvider` (`content://`) and saves generated images to gallery storage.
- **Inspection & Modular Skills**
  - Built-in `aissistant-inspect` inspection crate for APK/AXML, DEX bytecode, ELF/PCAP/ASAR/WASM analysis, and Frida hook templates.
  - Extensible markdown skills (`app-src/assets/agent/skills/`) and multi-perspective agent teamwork mode.

## Compatibility

| Target | Support |
| :--- | :--- |
| **Android Version** | Android 8.0 – 15 (`minSdk 26`, `targetSdk 35`) |
| **ABIs** | `arm64-v8a`, `armeabi-v7a` |
| **Non-Root** | Cloud & local GGUF chat, Build & Plan modes, project coding workspace, hybrid tool bootstrap, document/vision pipeline, binary inspection, Accessibility UI automation |
| **Root** (Magisk / KernelSU / APatch) | All Non-Root features plus approval-gated privileged shell execution and system inspection, sharing the same workspace, tools, and history |

## Installation

Download prebuilt signed APKs from the official [GitHub Releases](https://github.com/RyanHidayat96/AI-ssistant/releases) page.

> [!NOTE]
> Only download builds from official GitHub Releases or compile directly from this repository. Do not install third-party repacks from unverified mirrors.

### Quick Start

1. Install `AI-ssistant-v<version>.apk` on your Android device (`arm64-v8a` or `armeabi-v7a`).
2. Open **Settings → Manage models & providers** to add an OpenAI-compatible API provider, or open **Local Model Library** to download/import a `.gguf` model matched to your device RAM.
3. Optional: select a workspace folder from the drawer for coding tasks, or grant Accessibility / Overlay / Root access when prompted for device automation.

## Permissions & Security

AI-ssistant follows a least-privilege model: chat, coding, and local/cloud inference work without Accessibility, Overlay, or Root access.

| Permission / Capability | Required | Purpose |
| :--- | :--- | :--- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Yes (Cloud / Download) | Requests to user-configured API endpoints and GGUF model downloads |
| `FOREGROUND_SERVICE` / `POST_NOTIFICATIONS` | Optional | Keeps long-running agent tasks alive and notifies on completion or approval prompts |
| `SYSTEM_ALERT_WINDOW` | Optional | Displays live floating task controls while automating other apps |
| `AccessibilityService` (`AgentA11y`) | Optional | Reads screen hierarchy and performs UI actions in target apps (own overlay excluded) |
| `MANAGE_EXTERNAL_STORAGE` / Storage | Optional | Reads/edits user-selected workspace projects and opens attached files |
| `RECORD_AUDIO` | Optional | Voice-to-prompt dictation in the composer |
| `USE_BIOMETRIC` / `USE_FINGERPRINT` | Optional | Biometric unlock when app lock is enabled |
| `QUERY_ALL_PACKAGES` | Optional | Resolves launchable apps and external file viewers (`Open with`) |
| `READ_CONTACTS`, `CALL_PHONE` | Optional | Device-assistant contact lookup and call intents when explicitly triggered |
| Root (`su`) | Optional | Approval-gated root shell execution via `RootShell` |

### Security & Privacy Model

- **Credential Protection:** API keys are encrypted via `AndroidKeystoreProviderSecretStore`; app lock verification uses PBKDF2 in `aissistant-platform`.
- **Memory-Safe Core:** All 7 Rust domain crates enforce `#![forbid(unsafe_code)]`; `unsafe` JNI FFI code is isolated to `aissistant-core`.
- **Zero Cross-Provider Leakage:** Fallback cooldowns and refusal recovery never forward conversation payloads across different configured providers.
- **Local Data Ownership:** Session logs (`SessionLog` JSONL), workspace snapshots, and scratch artifacts stay strictly inside app-private storage or your chosen workspace directory.

See [SECURITY.md](SECURITY.md) for vulnerability reporting and full boundary details.

## Architecture

The codebase splits Android platform/UI wiring in zero-AndroidX Java from deterministic runtime, execution, parsing, and security logic in Rust (`libaissistant_core.so`, dispatched via `com.aissistant.core.NativeCore`):

```text
app-src/src/com/aissistant/app/       Android UI, OS services, JNI facades, Media/Overlay/A11y bridges
        |
        v  (com.aissistant.core.NativeCore JNI boundary)
rust/crates/
  aissistant-core        cdylib/rlib JNI router and dispatch registry
  aissistant-agent       tool schemas, prompts, teamwork board, branching, undo planner, skills
  aissistant-runtime     policy gates, refusal rotation, fenced parser, context compactor, SSE parser
  aissistant-execution   local file tools, fuzzy replacer, per-turn snapshots, root shell shaping
  aissistant-platform    HTTP client helpers, provider retry/cooldown, hygiene, PBKDF2 lock, rollouts
  aissistant-data        model/session repositories, PDF/DOCX/XLSX/search, exports, attachments, workspace
  aissistant-ui          Markdown AST, syntax highlighting, drawer grouping, WCAG palettes
  aissistant-inspect     APK/AXML, DEX bytecode, Frida templates, ELF/PCAP/ASAR/WASM inspectors
```

All 7 domain crates enforce `#![forbid(unsafe_code)]`; `unsafe` FFI code is isolated to `aissistant-core`.

## Building from Source

### Prerequisites

- **JDK:** 17 or newer
- **Android SDK:** `platforms;android-35` and `build-tools;35.0.0`
- **Rust:** `1.97` or newer (`edition = "2024"`) with `aarch64-linux-android` and `armv7-linux-androideabi` targets
- **Android NDK + `cargo-ndk`** (required when modifying `rust/` or rebuilding `.so` libraries)

Configure `sdk.dir` in `local.properties` (for Gradle) or `ANDROID_HOME` / `AI_SSISTANT_SDK` (for `build.ps1`). Copy `keystore.properties.example` to `keystore.properties` for custom release signing. Both files are gitignored.

### Build & Test (Windows PowerShell)

```powershell
# 1. Rust formatting, lints, and unit/contract tests
cargo fmt --all --check --manifest-path rust\Cargo.toml
cargo clippy --workspace --all-targets --manifest-path rust\Cargo.toml -- -D warnings
cargo test --workspace --manifest-path rust\Cargo.toml

# 2. Build host native library and run JVM + JNI reliability suite
cargo build --release --manifest-path rust\Cargo.toml -p aissistant-core
powershell -ExecutionPolicy Bypass -File tests\run-reliability.ps1

# 3. Cross-compile Android native libraries (arm64-v8a & armeabi-v7a)
powershell -ExecutionPolicy Bypass -File rust\build-android-libs.ps1

# 4. Build and optionally deploy signed APK -> release\AI-ssistant-v<ver>.apk
powershell -ExecutionPolicy Bypass -File build.ps1
powershell -ExecutionPolicy Bypass -File build.ps1 -Deploy
powershell -ExecutionPolicy Bypass -File build.ps1 -Deploy -Serial <device-serial>
```

### Gradle Build (Cross-Platform)

`app/build.gradle` maps `main` sources directly to `app-src/` and native binaries to `rust/jniLibs/`:

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

On Windows, use `.\gradlew.bat` instead of `./gradlew`.

## Project Layout

```text
app/                         Gradle application module wrapper
app-src/
  assets/agent/              Bundled agent identity (CORE.md, SOUL.md, AGENTS.md) and skill catalog
  manifest/                  AndroidManifest.xml (MainActivity, AgentService, AgentA11y, AttachmentContentProvider)
  res/                       Adaptive launcher icons, vector icons, strings (en / in), palettes, XML configs
  src/com/aissistant/        Java activities, services, thin JNI facades, runtime adapters, renderers
docs/                        Architecture specs, operational guides, assets, and ADRs
rust/                        8-crate Cargo workspace and Android NDK build scripts
tests/                       JVM + live JNI reliability and behavioral regression suites
build.ps1 / build.cmd        Standalone aapt2 + javac + d8 + apksigner pipeline
deploy.cmd                   Build, install, permission grant, and launch helper
```

## Documentation

- [Architecture Overview](docs/architecture.md)
- [Android Runtime Capability Matrix](docs/android-runtime-capability-matrix.md)
- [Operational Runbook](docs/operational-runbook.md)
- [Provider Recovery & Cooldowns](docs/provider-recovery.md)
- [Data Ownership, Retention & Export](docs/data-ownership-retention-and-export.md)
- [Binary & APK Inspection Guide](docs/binary-inspection.md)
- [Release Migration & Provenance](docs/release-migration-and-provenance.md)
- [Architecture Decision Records (`docs/adr/`)](docs/adr/)

## Bug Reports & Contributing

Before opening an issue on [GitHub Issues](https://github.com/RyanHidayat96/AI-ssistant/issues), verify you are on the latest release and include:

- APK version (`versionName`)
- Device model, Android version, and ROM (e.g., Pixel, HyperOS/MIUI, One UI)
- Operating mode (**Non-Root** or **Root** — Magisk / KernelSU / APatch)
- Clear reproduction steps and relevant redacted `adb logcat` output

See [CONTRIBUTING.md](CONTRIBUTING.md) for code conventions and PR verification steps.

## License

`AI-ssistant` is free software licensed under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](LICENSE) for the full text.

<p align="center">
  <img src="docs/assets/logo.png" width="96" height="96" alt="AI-ssistant logo" />
</p>

<h1 align="center">AI-ssistant</h1>

<p align="center">
  Autonomous on-device AI agent for Android — coding, UI automation, APK/binary inspection, and local GGUF or cloud models, with or without root.
</p>

<p align="center">
  <a href="https://github.com/RyanHidayat96/AI-ssistant/actions/workflows/ci.yml"><img src="https://github.com/RyanHidayat96/AI-ssistant/actions/workflows/ci.yml/badge.svg" alt="CI" /></a>
  <a href="https://github.com/RyanHidayat96/AI-ssistant/releases/latest"><img src="https://img.shields.io/github/v/release/RyanHidayat96/AI-ssistant?style=flat-square&color=10B981" alt="Latest Release" /></a>
  <a href="https://github.com/RyanHidayat96/AI-ssistant/releases"><img src="https://img.shields.io/github/downloads/RyanHidayat96/AI-ssistant/total?style=flat-square&color=2563EB" alt="Total Downloads" /></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+ (API 26+)" />
  <img src="https://img.shields.io/badge/Rust-1.97%2B%20%C2%B7%20JNI-000000?style=flat-square&logo=rust&logoColor=white" alt="Rust 1.97+ JNI" />
  <img src="https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20armeabi--v7a-4B5563?style=flat-square" alt="ABI arm64-v8a and armeabi-v7a" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square" alt="License GPL-3.0" /></a>
</p>

<p align="center">
  <a href="#what-you-can-do">What You Can Do</a> ·
  <a href="#features">Features</a> ·
  <a href="#compatibility">Compatibility</a> ·
  <a href="#installation">Installation</a> ·
  <a href="#permissions--security">Permissions &amp; Security</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="#building-from-source">Building</a> ·
  <a href="#documentation">Docs</a>
</p>

<p align="center">
  <a href="https://github.com/RyanHidayat96/AI-ssistant/releases/latest"><strong>Download Latest APK</strong></a> ·
  <a href="https://github.com/RyanHidayat96/AI-ssistant/discussions">Discussions</a> ·
  <a href="https://github.com/RyanHidayat96/AI-ssistant/issues/new/choose">Report an Issue</a>
</p>

---

AI-ssistant runs OpenAI- and Anthropic-compatible cloud models or local `.gguf` models directly on Android. It handles project-scoped file editing, read-only planning, document and image analysis, binary inspection, and optional Accessibility or root automation, with workspaces and history preserved whether root access is enabled or not.

<p align="center">
  <img src="docs/assets/screenshot-home.png" width="240" alt="New Chat screen" />
  &nbsp;&nbsp;
  <img src="docs/assets/screenshot-models.png" width="240" alt="Models & providers screen" />
  &nbsp;&nbsp;
  <img src="docs/assets/screenshot-settings.png" width="240" alt="Settings screen" />
</p>

## What You Can Do

- **Code directly inside an Android folder:** bind any workspace directory, inspect files, draft a read-only plan with `/plan`, tap **Execute Plan**, apply patches, and rewind per-turn snapshots.
- **Operate other Android apps hands-free:** read UI trees or capture stitched scrolling screenshots (`scroll_pages`) with automatic overlay/border hiding, then tap, scroll, or type via Accessibility.
- **Run models 100% offline + share them with Termux:** download or import `.gguf` models accelerated by Arm KleidiAI CPU, OpenCL (Adreno), or Vulkan (Mali/Exynos/Tensor/Adreno), and expose `http://127.0.0.1:4891/v1` to local apps.
- **Inspect APKs, binaries, and documents on device:** analyze APK manifests, AXML, DEX bytecode, ELF/WASM/ASAR/PCAP files, and extract text from PDF, DOCX, and XLSX attachments using native Rust parsers.
- **Stay in control with safe execution guards:** risky shell commands open a scrollable approval dialog; shutdown/reboot/soft-reboot commands (`power`) always require explicit confirmation even in **AUTO** mode, and unsafe in-place `/data/app/` APK overwrites are blocked and redirected to `zipalign` + `apksigner` + `pm install`.

## Features

- **Cloud, on-device GGUF, and Local API.** Organizes model setup into three tabs under **Models & providers** (**Cloud**, **On-Device**, and **Local API**). Works with any OpenAI-compatible (`/chat/completions`) or Anthropic-compatible (`/v1/messages`) endpoint (with per-provider error cooldowns, refusal recovery, and per-item `TEST` checks) or runs local `.gguf` models on device via `llama.cpp`, backed by a full-screen **Local Model Library** sorted by device RAM fit, resumable downloads, and local `.gguf` import. The **Choose model** picker supports instant first-character search ranked by prefix, path segment, and provider name. The dedicated **Local API** tab exposes a loopback OpenAI-compatible gateway (`127.0.0.1:4891/v1`) so Termux or other local apps can call either your Cloud or On-Device models.
- **Local hardware acceleration (`arm64-v8a`).** Ships multi-variant ARM64 CPU backends (`ARMv8.0`–`ARMv9.2` + Arm KleidiAI) with automatic performance-core pinning (`--cpu-mask`) and `Q8_0` KV caching, plus optional **OpenCL** (Snapdragon/Adreno) and **Vulkan** (Mali, Immortalis, Exynos Xclipse, Tensor, and Adreno, experimental) GPU backends. Configure globally under **On-Device** or override per model with a `0–99` GPU offload layer slider, live `--list-devices` probing, persistent OpenCL kernel caching, the Adreno 830 `GGML_OPENCL_COOPK_DP4A=0` fix, and automatic one-shot fallback to CPU on backend crashes, timeouts, or corrupted output.
- **Inline `/plan` and `/compact` workflows.** Type `/plan` in the composer to insert an inline read-only planning token where the agent inspects the workspace and produces a structured plan with a 1-tap **Execute Plan** action, or `/compact` to summarize long conversations directly from the input bar without interrupting flow.
- **Workspaces, snapshots, and Non-Root / Root parity.** Bind any directory as a project workspace, apply source patches with per-turn file snapshots for rewind, run direct `$` shell commands, and bootstrap portable CLI tools on demand. Workspaces, tools, and chat history use a shared layout so switching between Non-Root and Root keeps your setup intact.
- **Sessions, safety gates, and mobile controls.** Project-grouped history drawer, bulk delete, incognito temporary chats, response branching, and session export. The composer `+` menu switches thinking effort, teamwork, and auto-approve. Risky actions open a scrollable command approval sheet with per-action or per-chat permission rules, while device shutdown/reboot/soft-reboot (`power`) commands always require one-shot confirmation even in **AUTO** mode, and direct in-place `/data/app/` APK overwrites are redirected to safe `zipalign` + `apksigner` + `pm install` routes. Commands open in a full-screen viewer with syntax highlighting and line wrapping. Supports OLED dark/light themes, accent presets, English/Indonesian UI, and app lock.
- **Documents and images.** Attach up to 10 files or images per message. On-device Rust parsers extract text from PDF, DOCX, XLSX, CSV, JSON, logs, and source files, while images are downscaled for vision models, viewed in a swipeable multi-image fullscreen gallery, and saved to gallery storage when requested.
- **Device automation and binary inspection.** Optional Android Accessibility service with a floating control overlay and a translucent screen-edge border plus Stop button, anti-fling scrolling screenshots (`scroll_pages`) with automatic overlay/border suppression during capture, and an optional fast UI driver for multi-step navigation. Includes built-in inspectors for APK/AXML, DEX, ELF, PCAP, ASAR, WASM, Frida templates, modular markdown skills, and multi-agent teamwork.

## Compatibility

| Target | Support |
| :--- | :--- |
| **Android Version** | Android 8.0+ (`minSdk 26`, `targetSdk 35`) |
| **ABIs** | `arm64-v8a`, `armeabi-v7a` (on-device GGUF runtime requires `arm64-v8a`) |
| **Local GGUF Acceleration** | `Auto (CPU)` + Arm KleidiAI on all ARM64 SoCs; `OpenCL` on Snapdragon/Adreno; `Vulkan` (experimental) on Mali, Exynos, Tensor, and Adreno GPUs |
| **Non-Root** | Cloud and local GGUF chat, Build and Plan modes, workspaces, on-demand CLI tools, file/vision parsing, binary inspection, Accessibility UI automation |
| **Root** (Magisk / KernelSU / APatch) | Everything in Non-Root plus approval-gated privileged shell execution and system inspection, sharing the same workspace, tools, and history |

## Installation

Download signed APKs from [GitHub Releases](https://github.com/RyanHidayat96/AI-ssistant/releases).

> [!NOTE]
> Install only builds published on the official releases page or compiled from this repository.

### Auto-Update with Obtainium

Add this repository URL in [Obtainium](https://github.com/ImranR98/Obtainium) to track and install signed APK updates directly from GitHub Releases:

```text
https://github.com/RyanHidayat96/AI-ssistant
```

### Quick Start

1. Install `AI-ssistant-v<version>.apk` (`arm64-v8a` or `armeabi-v7a`).
2. Open **Settings -> Manage models & providers** to configure Cloud providers/models on the **Cloud** tab, open **Local Model Library** on the **On-Device** tab to download or import a `.gguf` file, or enable the `127.0.0.1:4891` gateway under **Local API**.
3. Optionally pick a workspace directory from the drawer for coding tasks, or grant Accessibility, Overlay, or Root permission when prompted for device automation.

## Permissions & Security

Chat, local inference, and coding workflows work without Accessibility, Overlay, or Root permissions.

| Permission / Capability | Required | Purpose |
| :--- | :--- | :--- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Cloud / downloads | Requests to configured API endpoints and GGUF downloads |
| `FOREGROUND_SERVICE` / `POST_NOTIFICATIONS` | Optional | Keeps long-running tasks active and alerts on completion or approval prompts |
| `SYSTEM_ALERT_WINDOW` | Optional | Floating controls and status border while automating other apps |
| `AccessibilityService` | Optional | Screen hierarchy inspection and UI actions in other apps (own overlay excluded) |
| `MANAGE_EXTERNAL_STORAGE` / Storage | Optional | Read/write access to selected workspace folders and attachments |
| `RECORD_AUDIO` | Optional | Voice dictation in the chat input |
| `USE_BIOMETRIC` / `USE_FINGERPRINT` | Optional | Biometric unlock when app lock is enabled |
| `QUERY_ALL_PACKAGES` | Optional | Lists launchable apps and external viewers (`Open with`) |
| `READ_CONTACTS`, `CALL_PHONE` | Optional | Contact lookup and call intents when explicitly asked |
| Root (`su`) | Optional | Approval-gated root shell execution |

- **Credentials:** API keys are stored encrypted via Android Keystore; app lock passwords use PBKDF2.
- **Provider isolation:** Per-provider fallback and refusal recovery never forward conversation payloads to a different provider.
- **Local storage:** Chat logs (JSONL), file snapshots, and temporary artifacts stay inside app-private storage or the selected workspace directory.

See [SECURITY.md](SECURITY.md) for vulnerability reporting and security boundaries.

## Architecture

UI and Android OS integrations live in a zero-AndroidX Java layer, calling into a Rust library (`libaissistant_core.so`) over `com.aissistant.core.NativeCore`:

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

The 7 domain crates enforce `#![forbid(unsafe_code)]`; `unsafe` JNI FFI code is isolated to `aissistant-core`.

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

# Optional: rebuild arm64-v8a llama.cpp backends (multi-variant CPU + KleidiAI, OpenCL, Vulkan)
powershell -ExecutionPolicy Bypass -File rust\build-llama-android.ps1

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

Before opening an issue on [GitHub Issues](https://github.com/RyanHidayat96/AI-ssistant/issues), check that you are on the latest release and include:

- APK version (`versionName`)
- Device model, Android version, and ROM (for example Pixel, HyperOS/MIUI, One UI)
- Operating mode (`Non-Root` or `Root` with Magisk / KernelSU / APatch)
- Reproduction steps and redacted `adb logcat` output

See [CONTRIBUTING.md](CONTRIBUTING.md) for code conventions and verification steps.

## License

`AI-ssistant` is licensed under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](LICENSE).

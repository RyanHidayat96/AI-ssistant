# Architecture

AI-ssistant splits Android platform integration and UI rendering (zero-AndroidX Java) from runtime logic, parsing, inspection, and security state (Rust, compiled into `libaissistant_core.so` and called through `com.aissistant.core.NativeCore`).

## Codebase layout

```text
app-src/src/com/aissistant/
  app/                 MainActivity, AgentService, AgentA11y, OverlayView, AgentBorder, local GGUF bridge
  app/runtime/         ApkInspector, ProviderCooldownStore, RuntimeDiagnostics, snapshot & sandbox helpers
  app/inspect/         Java facades into aissistant-inspect engines
  core/NativeCore      JNI dispatcher into libaissistant_core.so

rust/crates/
  aissistant-core      cdylib/rlib JNI router and dispatch table
  aissistant-agent     tool schemas, system prompts, teamwork board, branching, undo planner, skill catalog
  aissistant-runtime   turn loop, policy gates, refusal recovery, fenced tool parser, context compactor, SSE parser
  aissistant-execution file tools, fuzzy patch replacer, per-turn snapshots, root shell command shaping
  aissistant-platform  HTTP client helpers, retry/cooldown logic, hygiene filters, PBKDF2 lock, rollout checks
  aissistant-data      model and session stores, PDF/DOCX/XLSX extraction, export bundles, workspaces, attachments
  aissistant-ui        Markdown AST, syntax highlighting, project drawer grouping, light/dark palettes
  aissistant-inspect   APK/AXML, DEX bytecode, ELF, PCAP, ASAR, WASM, and Frida template analyzers
```

All seven Rust domain crates enforce `#![forbid(unsafe_code)]`; `unsafe` JNI FFI code stays inside `aissistant-core`.

## Subsystems

- **Inference & Local API:** OpenAI-compatible HTTP client (`AiClient`) with durable per-provider cooldown tracking (`ProviderCooldownStore`), alongside local `.gguf` inference via `llama.cpp`. `LocalOpenAiGateway` binds `127.0.0.1:4891/v1` on demand to route requests from Termux or other local apps to either configured Cloud providers or the active On-Device `.gguf` model.
- **Execution and modes:** Supports **Build** mode (file edits, shell execution, UI actions) and **Plan** mode (`PLAN_READONLY`, workspace reads and structured planning without mutations or shell side effects). Workspace binding, snapshots (`FileSnapshotStore`), and runtime tools share a single layout so switching between Non-Root and Root preserves sessions and projects.
- **Sessions and prompts:** Session transcripts are stored as JSONL with lazy loading, project-grouped drawer navigation, bulk deletion, temporary incognito chats, and response branching. System prompts and bundled skills live under `app-src/assets/agent/` (`CORE.md`, `SOUL.md`, `AGENTS.md`, `skills/`).
- **UI and overlays:** Custom zero-AndroidX views with OLED dark and light themes, accent presets, composer `+` action/mode controls, scrollable command approval sheets, and a full-screen command/output inspector.
- **Device automation:** Optional `AgentA11y` Accessibility service, floating control overlay (`OverlayView`), own-window filtering (`AgentWindowFilter`), translucent screen-edge border with an instant Stop button (`AgentBorder`), and an optional typed UI decision driver (`FastUiDriver`).

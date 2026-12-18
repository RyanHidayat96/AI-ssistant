# Android Runtime Capability Matrix

AI-ssistant runs on Android 8.0+ (`minSdk 26`, `targetSdk 35`) in both **Non-Root** and **Root** (`Magisk`, `KernelSU`, `APatch`) environments. Chat, coding workspaces, document/image processing, and local GGUF inference require neither Accessibility nor Root access.

## Mode comparison

| Capability | Non-Root | Root (Magisk / KernelSU / APatch) | Notes |
| :--- | :--- | :--- | :--- |
| Cloud OpenAI-compatible chat & streaming | Supported | Supported | Encrypted key storage; per-provider cooldowns |
| On-device GGUF inference (`llama.cpp`) | Supported | Supported | Hardware RAM tier detection; curated catalog + local import |
| Local OpenAI API (`127.0.0.1:4891/v1`) | Supported | Supported | Serves both configured Cloud and On-Device models to Termux/local apps |
| Build and Plan (read-only) agent modes | Supported | Supported | Plan mode blocks file writes and shell execution |
| Project workspace file read/patch/rewind | Supported | Supported | Pre-turn snapshots inside app-private storage |
| On-demand CLI tool bootstrap | Supported (app sandbox) | Supported (shared paths) | Preserved when toggling between Non-Root and Root |
| PDF, DOCX, XLSX, CSV, JSON, code extraction | Supported | Supported | Parsed natively in Rust (`aissistant-data`) |
| APK, DEX, ELF, PCAP, ASAR, WASM inspection | Supported | Supported | Inspects user-selected files or accessible package APKs |
| UI tree inspection and actions | Supported via Accessibility | Accessibility + `su` raw-input fallback | Requires `AgentA11y` enabled; own windows filtered |
| Floating controls & translucent border + Stop | Supported (`SYSTEM_ALERT_WINDOW`) | Supported | Non-focusable border; dedicated clickable Stop button |
| Privileged shell execution (`su`) | Not available | Supported (approval-gated) | Requires explicit confirmation unless Auto-approve is enabled |

## Shared state across mode switches

Workspaces, chat logs, and runtime tool directories resolve through a shared layout rather than separate root-only paths. Moving from Root to Non-Root (or enabling root later) retains existing conversations, model settings, and compatible user-space tools; only commands that explicitly require `su` prompt for root elevation.

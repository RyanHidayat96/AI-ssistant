# Codex local audit — static, read-only

Date: 2026-10-25

## Scope and non-actions

This audit inspected the locally installed Codex runtime, its supporting CUA Node runtime, Codex state layout, and the local `codex-webui` source/build. It did not run, patch, copy, delete, configure, authenticate to, or modify Codex. No Codex session content, credentials, or configuration values were copied into this repository.

## REA evidence

REA MCP handshake succeeded with server `rea` version `6.7.0` and protocol `2025-03-26`. `tools/list` returned 207 registered tools, including native/Ghidra-facing tools such as `open_binary`, `binary_overview`, `procedure_pseudo_code`, `batch_decompile`, `analyze_function`, `inspect_native_api`, `inspect_pe_resources`, and `close_binary`.

Native-analysis result is deliberately bounded:

- `codex.exe` is a 336,134,960-byte PE artifact. REA's first `inspect_pe_resources` call reported the default 64 MiB input budget was exceeded.
- A retry with the permitted 512 MiB limit, and `open_binary`, reported REA server-side errors without a structured diagnostic payload.
- The 28,666,368-byte `backend.exe` resource probe also returned an REA server-side error without structured result data.

Therefore this audit **does not claim successful Ghidra decompilation, recovered source, function identities, or runtime behavior** for either native executable. REA availability and its native-analysis API are verified; provider execution for these Windows artifacts remains an unresolved environmental/provider diagnostic.

## Artifact identities

| Artifact | Observed fact | SHA-256 |
|---|---|---|
| Active Codex CLI | PE executable, 336,134,960 bytes | `C81ED464E5E7CAFD09A5FA26AF390C480BED8E9FAB2A87A54B285FBD56E7122A` |
| `codex-webui` backend build | PE executable, 28,666,368 bytes | `E95A7E52A4BD22191224CD37272E85E3152736A438036CAEF5C568E22F12C896` |
| Supporting CUA runtime | Windows x64 Node runtime | manifest reports Node `24.21.0-cua.2`, runtime archive `cua-node-0.0.33` |

## Local runtime and state topology

The active executable is selected from the local Codex configuration. Its adjacent installation contains a `runtimes/cua_node` distribution with Node, `node_repl`, Playwright-related modules, and computer-use related modules. That is a desktop supporting runtime, not reusable Android application code.

The local Codex home separates state by concern:

| Concern | Observed storage family | Android lesson |
|---|---|---|
| Conversation history | session rollout files (`.jsonl` and compressed `.zst`) | Keep append-only raw events separate from rendered chat rows. |
| Durable runtime/UI state | SQLite and JSON state stores | Persist resumable run state independently of an Activity/View lifecycle. |
| Memory | dedicated memory stores and settings | Distinguish reusable learning, run checkpoints, and raw evidence. |
| Skills/plugins | installed skill/plugin trees and cache | Discover capability metadata lazily; do not place every skill body in every request. |
| Configuration | `config.toml` groups for model, project, feature, plugin, and MCP configuration | Store settings with explicit ownership and migration versioning; never mix secrets with chat transcript. |
| Wrapper-owned UI state | `codex-webui` data directory | Queue, drafts, highlights, and sidebar organization need durable app-owned state. |

Observed local scale demonstrates why paging matters: the session tree contains 1,130 files and roughly 4.85 GB. Runtime cache and plugin trees are also substantial. A mobile chat screen must never hydrate all of this class of data eagerly.

## `codex-webui` source audit

`codex-webui` is independently readable source, not the proprietary Codex core. Its declared stack is SvelteKit/TypeScript browser UI plus a Rust/Axum gateway which talks to `codex app-server`. Source inventory observed: 22 Svelte files, 23 TypeScript files, 76 Rust implementation files, 20 UI components, and at least 379 Rust test attributes. The source tree was already dirty; this audit did not modify it.

### Browser/UI patterns worth translating

- `chat-state.ts` normalizes item kinds, merges partial stream updates by stable ID, preserves terminal states, deduplicates entries, and reconciles turn ordering.
- `session-stream-cursor.ts` detects sequence gaps and epoch changes, then requests resynchronization rather than dropping or duplicating messages.
- `session-cache-policy.ts` separates fast interactive persistence from delayed stream persistence and immediately persists terminal states.
- `session-browser-cache.ts` uses bounded cache entries, TTL, timeout, and in-memory fallback; it is an optimization, not source of truth.
- `+page.svelte` keeps independent expansion state for items, tool output, file changes, turn logs, and live activity; detail is lazy-loaded instead of inflating the chat transcript.
- The composer models send, steer, and queue as distinct intents and uses a stable client message ID for dedupe/reconciliation.

### Gateway/backend patterns worth translating

- Browser is not authoritative. A durable backend/run store owns session, queue, completion, and activity state.
- Mutating operations are idempotent through request IDs plus parameter-hash conflict detection.
- Session list/detail are progressive: summaries first, recent turns next, older turns and heavy details only on explicit demand.
- Persisted history is reconciled with live runtime state so abandoned `running` markers become a visible stopped/recoverable state without rewriting raw history.
- Queue, draft, notifications, completion badges, filters, pins, and presets are persisted separately from Codex-owned transcript data.
- High-frequency stream updates are coalesced and bounded; reconnect is a normal state transition, not an error path.

### Source domains inspected

The Rust gateway separates domains for authentication, attachments, audit, automation, catalog/plugins/MCP, configuration, event mapping, Git, memory, notifications, queues, runtime process control, session summary/index/transcript/detail, static serving, terminal, thread/turn execution, UI state, workspace browsing, and WebSocket transport/dispatch. This separation is a useful reference for Android package boundaries, but should not be copied literally into one Java Activity.

## What cannot be ported as code

- `codex.exe` implementation is compiled proprietary code. No recovered implementation is available from this audit.
- Rust gateway, SvelteKit, browser IndexedDB, WebSocket control plane, desktop terminal ownership, and CUA Node are desktop/web architecture choices. Android needs equivalent responsibilities implemented with Android storage, lifecycle, foreground-service, accessibility, and native View constraints.
- Credentials, existing local session text, configuration values, and package caches are not implementation inputs for AI-ssistant.

## Consequence for integration

Port behavior and architecture patterns, not binaries, credentials, source files, or desktop assumptions. The companion plan converts this audit into isolated mobile phases with feature flags, migration checkpoints, rollback, and test gates.

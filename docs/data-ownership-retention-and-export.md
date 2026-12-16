# Data Ownership, Retention, and Export

## Store ownership

Runtime repositories split persistence between Java Android storage facades and Rust domain stores in `aissistant-data` / `aissistant-execution` / `aissistant-platform`.

| Store | Owner | Stored data | Retention rule |
| :--- | :--- | :--- | :--- |
| Run ledger & checkpoints | `DurableRunRepository`, `aissistant-data` | Run events, plan state, tool calls, evidence, recovery markers | Preserves active and recent runs; atomic `.tmp` + `sync()` + `.bak` before cleanup |
| Session transcripts | `SessionStore`, `SessionLog`, `SessionRepository`, `aissistant-data` | User/assistant/tool turns, project grouping, temporary incognito opt-out | Lazy JSONL paging; bulk multi-select delete removes selected session files cleanly |
| Provider & model config | `ModelStore`, `ModelRepository`, `AndroidKeystoreProviderSecretStore` | Provider endpoints, model settings, local `.gguf` catalog state | Raw API keys remain encrypted in Android Keystore; exports redact secrets |
| Prompts & skills | `app-src/assets/agent/` | Versioned `CORE.md`, `SOUL.md`, `AGENTS.md`, and modular skills | Read-only APK assets loaded on demand |
| Agent memory | `AgentMemory`, `ToolMemory` | Reusable project paths, device facts, validated notes | Scoped filtering drops stale guesses and credentials |
| Tools & workspaces | `ToolSourceRegistry`, `ToolWorkspace`, `FileSnapshotStore` | Project directory bindings, CLI tools, per-turn file snapshots | Shared Non-Root/Root paths; snapshots stay outside project source trees |
| Attachments | `AttachmentContentProvider`, `aissistant-data` | Picked images/documents, extracted text metadata, `content://` handles | Bounded per-turn limits (max 10 attachments); gallery images saved on request |
| Diagnostics | `RuntimeDiagnostics` | In-memory counters, duration gauges, and redacted runtime metrics | Bounded, non-secret operational metrics only |

## Export format

Portable session exports produce versioned JSON alongside optional Markdown transcripts:

- JSON exports include a manifest, schema version, redacted session metadata, ordered event and bubble index, artifact hashes, truncation markers, capability state, and run outcome.
- Exports never include API keys, auth tokens, raw private directories, or auto-executable replay instructions.
- Importing a bundle opens a read-only inspection/transcript view; imported command or UI-action records cannot execute automatically.

## Schema & cleanup invariants

1. Read legacy schemas before writing updated structures, taking `.bak` snapshots beforehand.
2. Preserve valid event prefixes when encountering a trailing truncated JSONL line; surface corrupt data instead of dropping files silently.
3. Cleanup sweeps retain active runs, recovery checkpoints, shared CLI tools, and session metadata before pruning temporary caches or scratch previews.

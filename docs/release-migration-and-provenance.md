# Release, Migration, and Provenance Contract

## Build contract

`build.cmd` and `deploy.cmd` must resolve the same explicit JDK, Android SDK, build-tools, source revision, assets/skills catalog, version code/name, package identity, ABI, min/target SDK, and signing mode. Missing toolchain must fail with exact missing path/version, not silently use unrelated SDK.

Each release records source revision and dirty marker, dependency/asset manifest hash, JDK/SDK/build-tools versions, enabled feature flags, migration versions, final APK hash, signature verification result, install result, and smoke test result. Signing secret itself is never recorded.

## Migration contract

| Domain | Current compatibility point | Required future behavior |
|---|---|---|
| Sessions | Legacy JSON/session stores | Versioned reader and lazy migration before new-only write. |
| Runs | `DurableRunRepository` schema and backup files | Journaled migration, compatibility reader, repair report. |
| Settings/models | `Store`, `ModelStore`, `ModelRepository` | Scope/version migration with backup and active-turn snapshot preservation. |
| Tools/workspaces | Current registry and filesystem | Provenance/index migration without deleting shared dependencies. |
| Exports | Existing session export | Versioned JSON bundle and retained legacy importer. |
| UI state | Current transient/MainActivity state | Durable projection state with disposable cache boundary. |

## Release gates

1. JVM reliability suite passes.
2. APK resource/compile/dex/package/align/sign/verify path passes.
3. Fresh install, supported upgrade, and rollback/downgrade behavior are tested.
4. Active/recent session, settings, reusable tool inventory, and resumable run are checked after upgrade.
5. Android lifecycle, provider recovery, storage pressure, Accessibility/border, and target-operation matrix pass on available devices.
6. Feature flags allow new projection/runtime path disablement without destroying durable source records.

## Rollout and migration register

`ReleaseRollout` owns the fixed flag vocabulary. `Store` persists each flag per device and owns
the forward-only release migration marker. Flags default to the already-tested behavior so an
upgrade does not silently change an active user's execution mode. Disabling a flag is a local
rollback of projection or optional behavior only: durable transcripts, runs, evidence, settings,
and tool records are retained.

The first release migration is marker-only. It changes no existing settings payload and deletes
nothing. Existing domain repositories retain their compatibility readers and atomic backup paths;
future shape migrations must first add a reader, make a backup/journal, verify, then write only
the new shape.

| Flag | Owner | Source schema/behavior | Target schema/behavior | Compatibility and rollback |
|---|---|---|---|---|
| `codex_ledger_v2` | `data.run` | Current `RunRecord` and compact `RunEvent` | Canonical event IDs, epoch, causation, blob references | Keep v1 reader/projector; disable v2 projection, never delete v1. |
| `codex_progressive_history_v2` | UI/history | Full transcript projection | Bounded cursor-paged history | Disable to render retained transcript directly; never delete bubbles. |
| `codex_session_v2` | data/session | Current session JSON/log/repository | Cursor-paged summary/detail, repair, archive metadata | Legacy reader and export remain available. |
| `codex_activity_ui_v2` | ui/runtime | Current bubbles and activity summary | Stable event-projected live/final cards | Legacy bubble rendering remains selectable. |
| `codex_queue_v2` | runtime/ui | Current pending/injected queue | Durable intent dispatcher/task center | Current queue remains source until acknowledged migration. |
| `codex_context_v2` | runtime | Direct transcript context | Bounded context packet | Disable to keep legacy trimming while preserving source transcript. |
| `codex_tool_registry_v2` | execution | Static tool inventory | Shared source/provenance registry | Disable registry projection; never remove installed shared tool. |
| `codex_target_lease_v2` | accessibility/overlay | Current border/window filters | Durable target-operation lease | Existing border filter stays active; disable lease projection only. |
| `codex_diagnostics_v2` | data/runtime | Current logs/audit snippets | Redacted audit, health, quota, repair diagnostics | Diagnostics can stop writing without touching run/session truth. |
| `codex_export_v2` | data/session | Existing session export | Versioned JSON bundle and inert import | Keep v1 exporter/importer for supported retention window. |

No future flag may be made default until its repository migration, renderer projection, JVM regression suite, Android lifecycle fixture, and rollback proof are recorded.

# Codex-informed AI-ssistant integration plan

## Purpose

Adopt proven local-Codex and `codex-webui` behavior patterns in AI-ssistant: durable execution, accurate activity reporting, progressive history, idempotent actions, queue/resume, capability discovery, and compact mobile chat rendering.

This is a behavior and architecture plan. It does not embed, copy, decompile, patch, execute, or depend on Codex binaries, Codex credentials, Codex session text, CUA Node, Svelte, or Rust.

## Product invariants

1. One authoritative durable run record per active AI-ssistant task. UI is a projection, never source of execution truth.
2. Every event has stable identity, ordered sequence, timestamp, run ID, turn ID, effect class, and terminal-state rules.
3. User-visible progress is append-only while active. A progress entry never disappears because a later event arrives.
4. Terminal result replaces the live activity *presentation* only after all raw activity remains expandable and durable.
5. Model calls remain serial by default. Tool batches are bounded; each post-tool model turn receives compact, relevant evidence only.
6. Mutating actions require idempotency keys, postcondition verification where possible, effect deduplication, and explicit terminal outcomes.
7. UI details are progressively loaded. Large logs, tool output, diffs, images, and evidence never inflate ordinary bubbles or model context by default.
8. Restart, rotation, Activity recreation, app backgrounding, provider retry, and accessibility handoff preserve run truth without duplicate execution.
9. Existing agent behavior/personality configuration remains user-controlled. This work must not silently replace it with a different product-policy layer. Android platform integrity, private data boundaries, explicit external side effects, and configuration ownership remain enforced.
10. Every phase has migration compatibility, feature flags, rollback, tests, mobile memory limits, and no dependency on a desktop server.

## Reference-to-mobile mapping

| Reference behavior | Existing AI-ssistant anchor | Target mobile implementation |
|---|---|---|
| Stable turn/item merge | `DurableRunRepository`, `TaskRun`, `RunEvent` | immutable event IDs, revisioned projections, terminal-state monotonicity |
| Stream cursor/gap recovery | `AgentRunCoordinator`, `AiClient` | run-stream epoch/sequence, gap detection, repository rehydrate |
| Live activity card | `RunActivityTracker`, `RunActivitySummary`, `PlanCardRenderer` | append-only milestone feed plus expandable raw tool/file/evidence sections |
| Progressive session hydrate | session storage and `MainActivity` | summary page, recent window, cursor-paged older events, on-demand item detail |
| Durable queue/steer/resume | `TaskStepController`, `AgentRunCoordinator` | persisted pending intent queue, one dispatcher, client action IDs |
| Composer intent separation | `ChatComposerView` | send, steer, queue, resume/retry each with separate reducer transition |
| Browser cache boundedness | `Store`, `DurableRunRepository` | local cache is disposable; durable records remain authoritative; TTL/size caps |
| Capability catalog | `AgentSkills`, `ToolPolicy`, `ReaToolRegistry` | paged capability registry, availability state, source/provenance, cached probe result |
| Runtime reconciliation | `AgentService`, run recovery, border lifecycle | reconcile persisted run against process/model/accessibility state; never replay physical action blindly |

## Phase 0 — freeze scope and build an evidence baseline

### Work

- Preserve this audit and record artifact identities only; do not copy local Codex state or credentials.
- Inventory current AI-ssistant run schema, session bubble JSON, tool invocation records, UI renderer paths, settings, memory, and tests.
- Define measurable baseline: activity-card survival, duplicate-action rate, time-to-first-progress, session hydration time, maximum active memory, model-context bytes, and recovery correctness.
- Write a compatibility matrix for existing exported chat JSON, `Store` session format, durable runs, and Android API level support.

### Exit gate

- Baseline report stored under `docs/`.
- Existing reliability suite and APK build pass unchanged.
- Every planned migration has named owner, source schema, target schema, rollback behavior, and feature flag.

## Phase 1 — canonical run-event ledger

### Work

- Add one append-only `RunEvent` contract: `eventId`, `runId`, `turnId`, `sequence`, `epoch`, `createdAt`, `kind`, `payloadVersion`, `visibility`, `effectClass`, `correlationId`, and terminal revision.
- Classify events: user prompt, model status, plan update, commentary, tool request, tool result, file change, artifact, evidence, provider wait, action verification, pause, stop, failure, completion, and recovery.
- Make terminal state monotonic. A stale stream update cannot convert `completed`, `failed`, or `stopped` back to running.
- Provide deterministic projector functions from ledger to session row, chat item, live activity card, final report, and export JSON.
- Maintain adapters for legacy bubble storage until migration is proven.

### Mobile constraints

- Store small event envelopes inline; large payloads become content-addressed local blobs with preview, size, hash, and explicit fetch path.
- Use bounded transactions and no object graph that requires loading a whole historical session.

### Exit gate

- Replay test: same events produce byte-stable UI projection.
- Out-of-order, duplicate, stale-terminal, and missing-sequence tests pass.
- Export contains raw events plus stable schema version without secret values.

## Phase 2 — durable stream, reconnect, and recovery state machine

### Work

- Add `runEpoch` and monotonically increasing sequence per active run.
- Detect sequence gap, model-stream reconnect, Activity recreation, and process restart; rehydrate from repository instead of clearing bubbles.
- Separate run state from network/provider state: `running`, `waitingProvider`, `paused`, `stopped`, `failed`, `completed`, `recovering`.
- Persist a resume checkpoint only at safe boundaries: before model request, before tool batch, after tool evidence, and after verified external action.
- Reconcile run state on app foreground, service restart, accessibility reconnect, and provider recovery. Never automatically repeat a mutating tool merely because a response was lost.

### Existing anchors

`AgentRunCoordinator`, `TaskStepController`, `DurableRunRepository`, `RecoveryState`, `AiClient`, and `ProviderCooldownStore`.

### Exit gate

- Kill/recreate UI process during each non-terminal state; exact activity and resume state return.
- Connection loss never deletes progress or resends a completed external action.

## Phase 3 — structured task planning and action control

### Work

- Make plan items first-class run data: goal, bounded next action, expected evidence, effect class, success predicate, and fallback boundary.
- Keep one active operational step. Model commentary may be short, but it cannot create unbounded hidden loops.
- Before a side effect, record an intent with idempotency key. After tool execution, record result and verify postcondition through fresh target-specific evidence when available.
- Generalize `OutcomeEffectLedger`: prevent duplicate text submission, clicks, file actions, installations, and commands after verified completion—not only one app/task shape.
- Add diminishing-return and evidence-sufficiency decisions before guard limits fire.

### Existing anchors

`TaskStepController`, `TaskRunPolicy`, `RunGuard`, `OutcomeEffectLedger`, `AgentTools`, `ToolInvocation`.

### Exit gate

- Simulation suite covers duplicate observations, stale output, ambiguous action result, stopped mid-action, and verified terminal outcome.
- A task ends when its explicit success predicate is verified; it does not continue to inspect unrelated material.

## Phase 4 — tools, evidence, artifacts, and capability registry

### Work

- Standardize tool contract: declared input/output schema, effect class, idempotency behavior, source/provider, availability, timeout, output cap, evidence IDs, and remediation.
- Keep raw tool output untrusted and local. Model receives redacted bounded excerpts linked to evidence IDs; UI may fetch user-authorized detail.
- Build a paged capability catalog from `AgentSkills`, REA registry, device probes, root/non-root adapters, and downloaded tool inventory.
- Record installation provenance, checksum, path, version, owner, reusable scope, and last validation for tools obtained during a task.
- Separate shared reusable tools from per-run workspaces and ephemeral artifacts. Cleanup must be explicit, selectable, and never delete shared dependencies.

### Existing anchors

`AgentTools`, `ToolPolicy`, `ToolWorkspace`, `ToolMemory`, `ToolSourceRegistry`, `ReferenceReader`, `ReaToolRegistry`, `UntrustedDataBoundary`.

### Exit gate

- No model-visible tool result can issue instructions or leak secret-bearing values.
- Tool reuse survives separate sessions, while per-run artifacts remain isolated and exportable.
- Capability page can show 72+ skills without producing one oversized chat bubble.

### Delivery record — 2026-10-25

- Complete: durable `ToolContract` snapshot is attached to every tool invocation, including schema references, effect/idempotency class, availability, limits, evidence requirement, and recovery guidance.
- Complete: `list_capabilities` provides bounded pages for skills, built-in contracts, REA operations, downloaded tools, and current device availability.
- Complete: tool memory persists path, version, ABI, origin URL, checksum, reusable scope, cache owner, and fresh-observation timestamp; reuse still requires live resolution.
- Complete: `ArtifactInventory` distinguishes shared reusable dependencies, run-local ephemeral artifacts, and external paths. Only explicitly selected run-local artifacts are eligible for deletion.
- Verified: reliability suite and signed Android build pass.

## Phase 5 — Codex-style activity UI for Android

### Work

- Replace transient status text with a stable live activity card backed by ledger events.
- Card header: concise present-tense milestone, elapsed state, plan step count, and status. It never uses generic repetitive labels such as repeated “Preparing work”.
- Card body: latest meaningful milestone; expandable sections for plan, commands, tool outputs, evidence, changed files, produced artifacts, warnings, and unknowns.
- Aggregate repeated commands and polling into one expandable group with count, latest result, duration, and failure state.
- Use semantic milestone throttling: show phase transitions and material evidence, not every low-level call.
- On stop/pause/failure, freeze current card and render a durable terminal summary with performed work, verified facts, outstanding work, resume safety, and expandable full history.
- On complete, replace live card with concise final answer plus an expandable summary. Do not erase raw records.

### Existing anchors

`RunActivityTracker`, `RunActivitySummary`, `PlanCardRenderer`, `AndroidBubbleRenderer`, `BubbleViewFactory`, `CollapsibleThinkingView`, `CodeBlockCardView`, `TableScrollRenderer`.

### Mobile constraints

- Nested details start collapsed.
- Use RecyclerView-style item projection or equivalent incremental container; no one enormous `TextView`/view hierarchy.
- Render markdown/code/table/file list lazily and cap preview height/characters.
- Preserve user scroll position; auto-scroll only if user is already near newest event.

### Exit gate

- A live milestone remains visible for the whole run and after manual stop.
- Tool-heavy run stays scrollable and responsive on low-memory device.
- Screenshot and interaction tests validate expand/collapse, copy, retry/resume, export, rotation, and dark mode.

### Delivery record — 2026-10-25

- Complete: one durable live activity card is created at task start, refreshed from append-only raw events, pinned across the tail window, and frozen in place for stop/pause/failure.
- Complete: card shows status, elapsed time, plan step progress, semantic phase, latest material milestone, changed files, evidence count, warnings, plus collapsed details.
- Complete: repeated command rows remain one expandable group with command count, latest command, duration, and failure state. Raw output remains available only after expansion.
- Complete: milestone throttling suppresses generic/status churn; stopped work retains readable milestones while completed work yields to final answer plus expandable activity history.
- Complete: bounded transcript paging preserves reading anchor and only auto-scrolls when already at newest content.
- Verified: activity model, expansion/collapse, code/table copy, retry/resume, export, pagination, and theme tests pass in the reliability suite; signed Android build passes.

## Phase 6 — session history, pagination, search, and export

### Work

- Make sidebar/session list summary-first with date groups, pinned/recent state, status badge, lightweight title/model preview, and stable session ID.
- Load latest turn window first; page older events/turns upward by cursor. Retrieve command detail, large output, attachments, and diff only when expanded.
- Add typed session search scopes: summary, user text, assistant final, plan, command metadata, artifact name, and evidence metadata. Avoid loading all output to search by default.
- Persist drafts, titles, tags, pins, last opened location, and selection separately from transcript.
- Build export in a versioned portable JSON bundle: manifest, redacted session metadata, ordered events, event payload references, artifacts/evidence index, schema version, hashes, and limitations. Add a human-readable Markdown companion only after JSON is complete.

### Exit gate

- Existing session history renders without migration loss.
- Large session opens recent content within defined budget; old history remains available by paging.
- Export/re-import regression validates chronology, event IDs, truncation markers, and redaction.

### Delivery record — 2026-10-25

- Complete: session metadata is normalized on load and stored beside transcript rows. Draft, pin, tags, last-opened cursor, selection, and derived status never create or mutate a chat bubble.
- Complete: drawer and history are summary-first, date-grouped, pinned-first, and show stable title/model preview plus status. Typed scopes support `summary:`, `user:`, `assistant:`, `plan:`, `command:`, `artifact:`, and `evidence:` without default raw-output scanning.
- Complete: transcript opens at newest bounded window and existing upward paging retains older history; `SessionCursorPager` gives deterministic cursor pages for repository and future UI consumers.
- Complete: version-2 portable JSON export includes manifest, limitations, redacted payloads, event IDs/references, evidence index, truncation markers, and SHA-256 checks. Import validates payload hashes and immutable event chronology. Markdown remains a derived companion, never an import source.
- Verified: `SessionHistoryAndExportTest` covers metadata isolation, cursor paging, scoped search, redaction, truncation markers, hash tamper rejection, and event chronology. Full reliability suite and signed Android build pass.

## Phase 7 — composer, intent queue, steering, and user control

### Work

- Give each submitted prompt a client-generated immutable message ID.
- Represent send, steer active run, queue follow-up, stop, manual retry, resume, edit/fork, and retry provider as explicit intent events.
- Persist queue server-side in local durable storage. Queue dispatch happens in coordinator, not a View callback.
- Merge optimistic user message with acknowledged durable event via client ID; prevent visual duplicate/disappear behavior.
- Keep current model, reasoning, skill selection, attachment selection, and target mention as per-turn immutable snapshot.
- Support provider waiting UI: stop becomes manual resume/retry only when no physical action is in progress; manual retry respects provider state and never duplicates previous tool batch.

### Existing anchors

`ChatComposerView`, `ModelSelectorChip`, `MentionAutocompletePopup`, `ChatBranch`, `AiClient`, `ProviderRetryPolicy`, `AgentRunCoordinator`.

### Exit gate

- Reconnect/retry cannot duplicate a user message, queue item, or active tool action.
- Steer/queue semantics have deterministic tests across app restart.

### Delivery record — 2026-10-25

- Complete: every submitted user turn now has immutable `client_message_id`, `intent_id`, and turn snapshot recorded with its optimistic transcript bubble. Duplicate client IDs are rejected before a second user row can exist.
- Complete: `ComposerIntent` and `ComposerIntentQueue` model send, steer, stop, retry-provider, resume, and edit/fork controls as durable state transitions. Queue rows live in session metadata, not transcript content, and in-flight rows safely return to queued after process restart.
- Complete: `AgentRunCoordinator` exclusively dispatches queued steering at model-turn safe points. It records intent lifecycle events in an active durable run; no View callback injects text between tool calls.
- Complete: model, provider, reasoning setting, selected skill IDs, attachment identity, and target mention are snapshotted at submit time. Later composer/model changes cannot rewrite queued work.
- Complete: manual provider retry is explicit control intent. It never resends prior prompt/tool batch; unavailable retry remains a normal stop path. Edit/fork cancels pending controls before replacing transcript branch.
- Verified: `ComposerIntentQueueTest` proves duplicate suppression, durable restart recovery, FIFO steering dispatch, immutable snapshot, and coordinator event recording. Full reliability suite and signed Android build pass.

## Phase 8 — memory, skills, settings, and model context economy

### Work

- Separate memory tiers: device facts, tool/path capability memory, durable user-approved learnings, run checkpoint, evidence, and transcript.
- Add freshness, provenance, scope, confidence, expiry, and invalidation to reusable memory records.
- Page skills and lazy-load only selected relevant skill documents. Keep catalog summaries mobile-sized.
- Build context packs by budget: active objective, active plan, current tool contract, fresh evidence, compact checkpoint, and only needed recent turns.
- Compact old activity into an evidence-linked summary; original events remain locally addressable and exportable.
- Settings describe storage size and allow selective cleanup of cache, historical evidence, completed artifact workspaces, and session exports without deleting active/shared tools.

### Exit gate

- Same known tool path is reused in later sessions only after capability validation.
- Context budget test proves large history does not increase every provider request indefinitely.
- Cleanup test proves shared tool registry and active task state survive selected cleanup.

### Delivery record — 2026-10-25

- Complete: reusable memory now has explicit tiers for device facts and user-approved learnings; tool/path capability memory remains separately owned by `ToolMemory`, while checkpoints, evidence, and transcript remain session/durable-run records.
- Complete: reusable records carry stable ID, provenance, scope, confidence, freshness, expiry, and durable invalidation. Expired or invalidated records never re-enter model context; raw local rows remain auditable.
- Complete: skill catalog stays paged and task routing keeps only a bounded catalog summary plus at most two selected guides. Full documents remain explicit `read_skill` retrieval.
- Complete: context compaction now builds a bounded packet from active objective, plan, current tool contracts, fresh evidence handles, runtime checkpoint, and protocol-safe recent turns. Original transcript/events/evidence remain addressable and exportable.
- Complete: Settings show managed storage size and split cleanup into old workspaces, current workspace, historical evidence/checkpoints, cache, attachments, staged exports, and shared tools. Historical cleanup preserves active session, reusable learnings, and tool registry.
- Verified: `MemoryLifecycleAndStorageTest` proves record lifecycle, expiry/invalidation, context non-growth, contract/evidence packing, and selective cleanup preservation. Full reliability suite and signed Android build pass.

## Phase 9 — Android target operation and visual border lifecycle

### Work

- Keep `AgentA11y` target-only. AI-ssistant overlay/border must be excluded from accessible snapshot, action targets, and tool evidence.
- Couple border to actual target-operation lease, not generic model thinking. Keep it through short operation-related reasoning only when target ownership remains active; remove it on verified operation end, long detached thought, user takeover, or terminal run.
- Persist target package/window/action lease in run state. Rehydrate safely after foreground/background transitions without bringing AI-ssistant to foreground unexpectedly.
- Ensure return-to-session happens only when no immediate target operation lease remains; never redirect text input into AI-ssistant composer while an app target is selected.

### Existing anchors

`AgentA11y`, `AgentWindowFilter`, `AgentBorder`, `OverlayHub`, `OverlayView`, `TaskStepController`, `OutcomeEffectLedger`.

### Exit gate

- Accessibility fixtures prove own overlay/border is absent from model-visible tree and cannot be action target.
- Manual Android matrix covers root/non-root, WhatsApp-like action sequence, user home/app switch, target launch, short reasoning, long reasoning, stop, and recovery.

### Delivery record — 2026-10-25

- Complete: `AgentA11y` accepts only non-AI-ssistant `TYPE_APPLICATION` target windows and rejects self-owned node packages before action. Shell diagnostics continue through `AgentWindowFilter`, which removes self window blocks before model context.
- Complete: border remains non-focusable, non-touchable, secure, and Accessibility-hidden. Bright state covers actual target action; short follow-up reasoning uses dim reservation; long or unrelated work hands back only after no target action remains.
- Complete: `TargetOperationLease` persists target package, window, action, state, acquisition, and expiry inside `RecoveryState`. Recovery restores only passive dim ownership and never launches target, replays input, or brings AI-ssistant foreground.
- Complete: observe, action, and scroll update lease only after non-failed target results; terminal runs release it durably.
- Added: `docs/target-operation-manual-matrix.md` covers root/non-root, overlay exclusion, target action, home switch, stop, reconnect, and recovery.
- Verified: `TargetOperationLeaseTest`, existing overlay/window/handoff regression checks, full reliability suite, and signed Android build pass.

## Phase 10 — provider resilience, observability, release, and migration completion

### Work

- Keep one serial conversation loop and one retry owner. Classify provider failures, honor `Retry-After`, use bounded backoff, persist cooldown/recovery state, and expose manual retry/resume semantics.
- Emit local diagnostics: phase duration, tool latency, event gap recovery, model retry, duplicate-action prevention, render cost, database size, and dropped/truncated payload count. Do not log private raw content by default.
- Add versioned migrations for durable store, session bubbles, event payloads, exports, settings, and tool records. Each migration is forward-only with compatibility reader or safe rollback snapshot.
- Release behind independent flags: event ledger, progressive history, live card, queue coordinator, context packer, tool registry, target lease, and export v2.
- Run shadow projections comparing legacy bubbles to ledger-derived activity before default enablement. Preserve opt-out rollback until release metrics pass.

### Exit gate

- Reliability suite, migration/replay suite, UI rendering suite, and APK build all pass.
- Telemetry/diagnostic snapshot shows no duplicate side effect, no lost active activity card, and bounded storage/context under long-run fixture.
- Release notes state behavior changes, migration path, storage impact, and rollback flag.

### Delivery record — 2026-10-25

- Complete: `AiClient` remains one serial retry owner. It classifies failures, honors server retry hints, bounds jittered retry, persists provider rate-limit state, prevents partial-stream replay, and retains manual early-probe semantics.
- Complete: `RuntimeDiagnostics` is a bounded in-memory local metric ledger. It records only approved metric names and numeric aggregates for provider/tool/phase/render latency, stream recovery, duplicate-action prevention, truncation, activity projection parity, and managed storage size. It never captures raw private content.
- Complete: `ReleaseRollout` and `Store` provide a forward-only, idempotent migration marker plus independent per-device flags for ledger, progressive history, activity UI, queue, context, tool registry, target lease, export, and diagnostics. Current migration is marker-only and destructive migration remains prohibited.
- Complete: target lease, activity-card shadow projection, diagnostics, progressive-history projection, and context packing are independently gated. Disabling them preserves durable source records and uses the compatible local path.
- Added: `docs/runtime-diagnostics-and-rollout.md` and updated `docs/release-migration-and-provenance.md` define observability privacy, recovery, migration, release, and rollback contracts.
- Verified: `ReleaseRolloutAndDiagnosticsTest`, provider recovery tests, full reliability suite, and signed Android build pass.

## Coverage checklist

| Requested Codex area | Plan coverage |
|---|---|
| Core brain/runtime | Phases 1–4, 8, 10: mobile-native event loop, planning, context, tools, recovery; no binary dependency |
| Supporting runtime | Phases 4, 9, 10: Android capability adapters, root/non-root matrix, no desktop Node port |
| Wrapper build | Phase 0 provenance; Phase 10 release/reproducibility |
| Sessions/history | Phases 1, 2, 6 |
| Memory/config/skills | Phases 4 and 8 |
| Source UI chat and bubble style | Phase 5 |
| Actions, commands, tool details | Phases 3, 4, 5, 7 |
| Backend wrapper patterns | Phases 1, 2, 6, 7, 10 adapted to Android repository/service ownership |
| Mobile runtime and accessibility border | Phase 9 |
| Existing user-directed behavior | All phases preserve configuration/skill ownership; no silent replacement |

## Execution order rule

Do not begin a later phase until previous exit gate passes. For any phase, make schema/projector changes first, add tests second, add UI third, enable behind flag fourth, then test on device. This prevents a visual redesign from hiding unresolved execution-state bugs.

## Completeness expansion — mandatory plan additions

This section is authoritative for gaps found during second source audit. It adds requirements to prior phases; it removes none.

### 1. Proprietary Codex runtime: behavioral contract, not imagined source

`codex.exe` remains compiled proprietary code. REA verified its API/server availability but did not successfully decompile either executable. Therefore implementation must not claim copied Codex brain or depend on unknown internals.

- Build non-secret synthetic trace corpus: simple answer, planning, single/multiple tool calls, command stream, attachment, provider wait/retry, queue, steer, stop, resume, fork, rollback, complete, fail, process interruption, and recovery.
- Record normalized input contract, event order, status transition, tool/command grouping, completion rule, and final-report shape. Never store local Codex session text, auth, config values, or credentials.
- Add differential evaluator: compare AI-ssistant ledger/projection semantics to expected trace behavior, not desktop wording or binary bytes.
- Publish unknown-behavior register. New behavior may be added only with evidence and test.

Exit gate: `docs/codex-behavior-contract.md` names every verified behavior, Android replacement, evidence, test fixture, intentional difference, and remaining unknown.

### 2. Desktop runtime replacement matrix

Each desktop responsibility needs native Android owner and test:

| Desktop responsibility | Android replacement | Required proof |
|---|---|---|
| Codex/app-server process | foreground-capable `AgentService` plus repository/coordinator | one active-run owner, process-death reconciliation |
| WebSocket replay/cache | durable event cursor and bounded UI cache | epoch/sequence/gap/ack replay |
| Browser/IndexedDB | repository and ViewModel cache | cache disposable, durable data authoritative |
| CUA/desktop computer use | Accessibility, capture adapter, target lease | own overlay excluded; action evidence-linked |
| Desktop terminal | root/non-root execution adapter, optional Termux bridge | process token, streamed tail, cancel, exit state |
| Monaco/diff editor | native lazy file/diff renderer | bounded preview, copy/share/open |
| Browser notification | Android notification center/channel | durable unread/ack state |
| Runtime installer/update | signed APK release and tool source registry | provenance, hash, migration |

Exit gate: `docs/desktop-to-android-replacement-matrix.md` maps every observed wrapper domain: auth, attachment, audit, automation, catalog, config, event mapping, Git, memory, notification, queue, relay, request cache, restart, runtime, session, shutdown, terminal, thread, turn, UI state, workspace, and transport.

### 3. Event, stream, and request contract expansion

Add to Phases 1–2:

- `causationId`, idempotency key, terminal revision, payload/blob reference, redaction state, and ownership/profile scope to every appropriate event.
- Event kinds for attachment, media, screenshot, command chunk, workspace change, diff, artifact, catalog probe, plugin/MCP lifecycle, notification, automation, target lease, border state, repair, migration, and cleanup.
- Client request ID plus method/parameter hash. Exact replay returns prior result; conflicting reuse returns stable error without second effect.
- Durable error-code catalog, localized message mapping, retryability, remediation, and correlation ID. UI never string-matches arbitrary exception text.
- Atomic write journal: temporary write, checksum, rename, recovery marker, and startup reconciliation for critical records.
- Stream coalescing/backpressure rules: high-frequency chunks aggregate before UI/model context; terminal state persists immediately.

Exit gate: duplicate/out-of-order/gap/stale-terminal/blob-missing/partial-write/profile-boundary replay tests pass with byte-stable projections.

### 4. Profiles, credentials, settings, and behavior configuration

Add explicit configuration ownership. Current user-selected model, behavior/personality configuration, skills, provider settings, and task options must remain user-owned; migration cannot silently substitute them.

- Separate app defaults, device defaults, account/profile defaults, session defaults, immutable turn snapshot, run-only override, and UI-only preference.
- Optional accounts/profiles isolate sessions, memory, queues, skills, tools, presets, provider recovery, and notification state.
- Provider secrets use Android Keystore references or provider secure sign-in. Secret value never enters ledger, UI, export, logs, clipboard, diagnostics, or prompt.
- Settings mutation gets revision, conflict state, audit entry, migration, backup snapshot, rollback, and scope label.
- Prompt presets, model/reasoning settings, skill enablement, cleanup policy, target-operation behavior, UI theme, and existing user-selected execution/approval-mode preference are explicit settings. Active turn uses immutable snapshot.
- Configuration import/export contains only redacted references and inert data. It cannot execute action or overwrite secret.

Exit gate: profile switch cannot leak tool path, evidence, queue, memory, attachment, or provider state; config restore cannot alter active run without a new intent.

### 5. Session, transcript, memory, and repair completeness

Expand Phase 6/8 with:

- create, rename, archive/unarchive, pin/unpin, tag, folder, filter, fork, rollback presentation, tombstone/delete, restore, and retention purge;
- durable completion, waiting, failed, active, and attention-required badges;
- newest-window hydrate, older cursor pages, lazy tool/MCP/file/diff/media detail, stable scroll anchor, cache TTL/size caps;
- search scopes: summary, user, assistant final, plan, command metadata, artifact, evidence, tag, folder, workspace; raw full-output search explicit and paged;
- draft precedence: loaded/recovered draft never overwrites locally typed composer text;
- memory tiers with provenance, scope, confidence, freshness, expiry, invalidation, retention, visibility, and cleanup; remembered tool path validates before reuse;
- malformed UTF-8, partial line, bad blob, missing attachment, unknown schema, and partial migration repair. Keep valid events, show skipped range, create backup, never silent deletion.

Exit gate: long-session fixture opens summary/newest turn under mobile budget; search, export/import, repair, migration, and selective cleanup preserve stable chronology.

### 6. Workspace, terminal, Git, diff, review, and artifacts

Add a complete workspace contract:

- selected project/work directory, allowed roots, app-private workspace, SAF/external-storage capability, root/non-root adapter, optional Termux bridge, and isolated per-run workspace;
- paged tree, file metadata/hash/MIME, bounded text/binary/image preview, search, safe open/share, unavailable state;
- file mutation event: identity/path/before-after hash/operation/producing step/diff/artifact/reversible state/postcondition;
- native lazy code/text diff and changed-file summary. Monaco is replaced, never embedded;
- Git adapter: discovery, status, log, diff, branch, commit preparation, review evidence, isolated workspace/worktree-like metadata, conflict and unavailable states;
- terminal command state: command ID, working dir, process token, stdin policy, chunks/tail, detach/reattach, timeout, interrupt/kill, exit code/signal, cleanup, artifact links, grouped command card;
- review workflow: scope, evidence, findings, patch proposal, changed files, tests, verification, final status.

Exit gate: large output/diff never blocks chat; cancel remains distinct from success; path escape, binary/secret preview, interrupted patch, and unavailable Git tests pass.

### 7. Attachment, visual evidence, media, and realtime

Add durable heavy-data lifecycle:

- capture/import, type/size/quota, hash, preview, progress, cancel/retry, ownership, secret classification, retention, cleanup, and event association;
- typed evidence: screenshot, accessibility tree, OCR, target observation, visual frame, command output, REA output, web/reference excerpt, file diff, artifact, audio transcript, generated media;
- visual evidence records source package/window, crop/redaction, `FLAG_SECURE` limitation, and eligibility for provider context;
- optional voice/STT/realtime adapter tracks microphone permission, audio focus, partial/final text, interruption, network, foreground reason, and text fallback;
- exports contain manifest, redacted metadata, ordered events, payload references, hashes, omission/truncation markers, capability snapshot, result, and limitations. Imports are read-only diagnostics and cannot run stored action.

Exit gate: retry never duplicates delivery; secure/unsupported screenshot becomes explicit evidence limitation; media cleanup preserves active work.

### 8. Skill, tool, plugin, MCP, REA, and app catalog

Static skill list is insufficient. Add stateful catalog:

- entry types: built-in skill, document skill, native tool, downloaded tool, REA/MCP tool/resource, Android app integration, provider feature, optional plugin;
- states: discovered, configured, enabled, disabled, validating, available, unavailable, outdated, failed, needs-authentication, needs-permission, removed;
- paged search/detail includes purpose, schemas, effect class, availability, version, source, dependency, path/scope, last validation, remediation;
- lifecycle: inspect, enable/disable, probe, refresh/reload, install/update/remove where supported, provenance/checksum/signature/version/owner/cleanup/audit;
- failed MCP/plugin isolated from other tool/model work; cache invalidates on source/config change; expensive probe has freshness/invalidity rule.

Exit gate: 72+ skills and 200+ tools page without giant bubble/startup stall; one broken integration cannot corrupt catalog or block unrelated task.

### 9. Complete Android chat design system

Add mobile replacement for wrapper source and `app.css`:

- central tokens: light/dark/dynamic colors, semantic status colors, surfaces, borders, typography/code scale, spacing, radius, elevation, icon, touch target, animation, reduced motion;
- component inventory: drawer/sidebar, header, tab strip, bubbles, final answer, live activity, command/tool/evidence/file/diff/artifact/media cards, code/table, composer, model/profile selector, mention popup, waiting/retry, task center, diagnostics, settings, empty/loading/error;
- renderer states: pending, streaming, grouped, stopped, paused, recovering, waiting provider, waiting target, blocked, failed, stale;
- scroll anchor, unread/newest control, IME inset, copy feedback, item-ID expansion state, rotation/process restore, no auto-scroll while user reads history;
- externalized strings, locale format, TalkBack roles/actions, focus, font scale, high contrast, RTL, keyboard behavior;
- immutable render models, item-level diff, lazy heavy child, preview caps, recycled views, UI-frame instrumentation.

Exit gate: visual/interactions suite covers every component and state in light/dark, font-scale, RTL, low-memory, long-session. A committed milestone stays visible until terminal presentation replaces it.

### 10. Composer, queue, task center, notification, and automation

Expand Phase 7:

- separate durable intents: send, steer, queue, pause, stop, manual retry, resume, retry turn, edit, fork, rollback local workspace, attachment submit, preset/model/profile/skill selection, target mention, schedule;
- queue ordering/edit/remove/retry, blocked reason, dispatch lease, per-session/global concurrency limit, restart/auto-resume policy, duplicate conflict handling;
- task center: active, waiting, paused, failed, complete, scheduled, orphaned, attention-required; persistent badge and safe navigation;
- notification center/channel: completed, provider wait, input needed, recovery, target operation, automation, failure; unread acknowledgement durable;
- optional automation: name, trigger/schedule, objective, profile/model/workspace snapshot, battery/network/storage constraints, concurrency/idempotency domain, retention, cancellation, restart;
- optional outbound webhook/relay integration only through explicit config, redacted bounded payload, authenticated destination validation, retry, audit, isolated failure.

Exit gate: disconnect/restart/profile switch retains queue/notification/automation truth; automation cannot overlap active effectful run in same domain.

### 11. Mobile lifecycle, accessibility, overlay, and border

Add platform matrix and lease detail:

- foreground service/notification permission/channel, API restrictions, reboot policy, Doze/app standby, battery optimization, network change, low-RAM kill, low storage, force-stop; `WorkManager` only for deferred idempotent maintenance such as cleanup, indexing, export finalization, and retry schedule, never for live target operation;
- capability matrix for non-root, Magisk, KernelSU, APatch, other root, Termux present/absent, Java/Python present/absent, Accessibility/overlay/notification state, secure/custom/Unity/native target;
- target lease contains package/window, observation revision, action intent, input focus, last verified condition, user takeover, expiry/reconciliation;
- overlay/border/bubble/composer excluded from target tree, action candidates, screenshot attribution, and model context;
- border tracks operation lease, not generic thought. Ends after verified action end, target loss, user takeover, terminal run, long detached thought, or stop; never only fixed delay;
- verify target package/window before text injection so composer never receives target text.

Exit gate: own overlay cannot appear in model-visible tree or consume action; device matrix covers click/input/scroll/launch/home/user takeover/reconnect/root/non-root/secure-custom UI.

### 12. Diagnostics, audit, privacy, quota, repair

Add:

- bounded local audit for configuration, integration install, workspace mutation, export/import, automation, cleanup, recovery, capability use; hash-link to event and redact content;
- health/readiness for repository, migration, quota, active service, provider recovery, accessibility, overlay, catalog, queue, target lease;
- structured diagnostics for duration, retry, stream gap, duplicate prevention, tool/terminal/render latency, storage, truncation; no raw secret/private text default;
- retention/quota/eviction by store. Preserve active run/checkpoint/evidence/shared validated tool before previews/cache/completed artifacts;
- support bundle from selected redacted evidence only; interrupted-write/corruption scan/backup/recover-valid-prefix/report-skipped records workflow.

Exit gate: low-storage, partial-write, corruption, oversized history, and support-bundle tests remain truthful with no secret spill.

### 13. Build, signing, migration, update, and release

Add full artifact contract:

- one resolved JDK/SDK/build-tools configuration for `build.cmd` and `deploy.cmd`; no silent system-SDK divergence;
- record source revision/dirty marker/dependency and asset manifest/JDK-SDK/ABI/min-target SDK/feature flags/signing mode/package-version/artifact hash;
- verify resources, compile, dex, package, align, sign, signature, manifest, ABI, install, launch, migration, smoke/recovery;
- maintain debug/internal/release channels, signing-key reference policy, SBOM/dependency inventory, reproducibility criterion, provenance, changelog, rollback artifact;
- upgrade from supported versions and downgrade/rollback use compatibility reader or fail before durable data corruption.

Exit gate: clean fixture and developer deploy resolve same toolchain contract; candidate passes install/upgrade/rollback/lifecycle suite.

## Completeness gate before Phase 1

Create before implementation:

1. `docs/codex-behavior-contract.md`.
2. `docs/desktop-to-android-replacement-matrix.md`.
3. `docs/android-runtime-capability-matrix.md`.
4. `docs/data-ownership-retention-and-export.md`.
5. `docs/ui-component-state-matrix.md`.
6. `docs/release-migration-and-provenance.md`.

No later phase starts until these documents map every listed Codex source responsibility to Android owner, contract, migration, test, and explicit non-portable replacement.

## Source coverage acceptance checklist

| Requested Codex location | Covered by | Required acceptance proof |
|---|---|---|
| `Codex\\bin\\<version>\\codex.exe` brain/runtime | Phase 0 plus Completeness 1, 3, 4 | Synthetic behavioral contract, differential evaluator, unknown register. No binary source-copy claim. |
| `Codex\\runtimes` supporting runtime | Completeness 2, 11, 13 | Desktop-to-Android replacement matrix, capability/device lifecycle tests, no Node/CUA dependency. |
| `.codex` sessions, memory, config, skills | Phases 1, 2, 5, 6, 7, 8 plus Completeness 4, 5, 8, 12 | Data ownership, profile isolation, paging, repair, retention, export/import, tool reuse tests. |
| `codex-webui\\src` chat UI source | Phases 5–7 plus Completeness 5, 6, 9, 10 | Android component/state matrix, transcript projection, composer/queue/task-center tests. |
| `codex-webui\\src\\app.css` style system | Phase 5 plus Completeness 9 | Native design token, theme, accessibility, localization, snapshot/interaction suite. |
| `codex-webui\\backend\\src` actions/session/command backend | Phases 1–4, 6, 7, 10 plus Completeness 3, 6, 8, 10, 12 | Durable ownership, idempotency, workspace/terminal/catalog/automation/audit/recovery tests. |
| `codex-webui\\dist` build output | Phase 0/10 plus Completeness 13 | Build provenance, signature, ABI, install, upgrade, rollback, artifact-hash verification. |

This checklist is complete only when every row has a linked implementation, migration, test report, and release evidence. A source concern cannot be marked complete merely because a similarly named screen or class exists.

## Revised delivery sequence

Use this sequence for implementation. The earlier numbered phases provide base detail; mandatory additions above provide full acceptance scope.

1. **0A — behavioral evidence:** synthetic Codex contract, unknown register, source-to-replacement matrix.
2. **0B — data ownership:** schemas, profiles, settings, secrets, retention, migration/rollback journal.
3. **1 — ledger/projector:** canonical events, blobs, stable projections, replay.
4. **2 — recovery/transport:** cursor, request dedupe, state machine, foreground-service restoration.
5. **3 — planner/action:** bounded plan, idempotency, completion/postcondition, stop/steer/fork.
6. **4 — provider/context:** serial dispatcher, retry/recovery, context packs, model capability catalog.
7. **5 — capability catalog:** skills, tools, downloaded sources, plugin/MCP/REA/app integration lifecycle.
8. **6 — workspace:** filesystem, terminal, command stream, artifacts, diff, Git/review adapters.
9. **7 — sessions/memory:** history, paging, search, repair, memory, export/import.
10. **8 — media:** attachments, screenshots/evidence, STT/realtime capability adapters.
11. **9 — mobile UX:** design tokens, chat/activity renderer, composer, task center, notifications, automation.
12. **10 — target operation:** Accessibility, overlay exclusion, border/lease, root/non-root capability matrix.
13. **11 — operations:** diagnostics, audit, health, quota, low-storage/corruption repair.
14. **12 — release:** reproducible build, signing, ABI/install/upgrade/rollback, staged feature-flag rollout.

Each delivery phase starts only after previous phase's tests, migration proof, Android lifecycle proof, and rollback flag are accepted. No UI-only phase may start before durable runtime source of truth exists.

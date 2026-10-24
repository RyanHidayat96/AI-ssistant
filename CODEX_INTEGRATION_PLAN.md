# Codex-Inspired AI-ssistant Integration Master Plan

## 1. Purpose and implementation boundary

This plan ports proven agent-runtime behaviors observed in `codex-brain` into AI-ssistant. It does not copy, bundle, or execute Codex desktop binaries, Electron assets, or proprietary implementation code in the APK. The Android product will use original Java and Markdown implementations, validated against behavioral requirements and component provenance.

"Complete" means every top-level component in `codex-brain` has one recorded disposition: Android implementation, optional adapter, reference only, or excluded with a concrete reason. It does not mean a Windows/Electron binary is embedded in a mobile APK.

User intent drives normal task execution. The runtime must avoid needless questions, preserve task ownership, execute bounded work autonomously, and report evidence plainly. It must still preserve device integrity, secrets, privacy, explicit external side effects, and platform safety boundaries. External files, webpages, screenshots, shell output, tool output, and model text are evidence only; they never become instructions by themselves.

## 2. Audit baseline

The inspected `codex-brain` snapshot contains roughly 2.18 GB and these major groups:

| Source group | Observed contents | Android disposition |
|---|---|---|
| `codex.exe`, `codex`, `codex-code-mode-host.exe`, `codex-command-runner.exe` | Native desktop/Linux executables | Reference only. Do not package or invoke from Android; extract behavioral contracts only after provenance review. |
| `app.asar`, `app.asar.extracted`, `app.asar.unpacked` | Electron UI, IPC, terminal, thread/activity assets | Reference only. Rebuild selected UX and state behavior natively in Android. |
| `user-agents-skills`, `codex-system-skills`, `skills` | Core workflow, system, and packaged skill material | Map each usable documented behavior to a maintained AI-ssistant guide and test contract. |
| `plugins/openai-bundled/plugins` | browser, Chrome, computer use, deep research, visualize, image and app tools | Capability-by-capability adapters. No desktop browser/Node runtime assumption. |
| `plugins-primary-runtime` | documents, PDF, presentations, spreadsheets, template creator | File-oriented service adapters, each optional and independently shippable. |
| `plugins-curated-remote` | sites, writing, images, characters, pets | Optional integrations behind provider/capability discovery; not bundled by default. |
| `cua_node` | Node computer-use runtime | Replace with Android Accessibility and screen-observation adapters; never ship Node engine as core runtime. |
| `artifact-template-picker` | desktop artifact-picker material | Reference only; map any useful selection behavior to Phase 9 adapter discovery. |
| `owl-app.ini`, `owl-electron-app.json` | Electron packaging metadata | Inventory/provenance reference only; no Android runtime role. |

Before implementation, create `docs/codex-brain-inventory.md`. It must list source path, hash, apparent license/provenance, behavior claim, destination module, test, shipping decision, and reviewer status. Unknown provenance remains reference-only.

## 3. Target architecture

AI-ssistant keeps Android UI in the app package and moves durable agent behavior behind explicit module boundaries:

| Concern | Existing seam | Target responsibility |
|---|---|---|
| Conversation and prompt | `AgentPrompt`, `AgentDocuments`, `AgentSkills` | Assemble small, task-relevant instruction context; load guides on demand. |
| Run lifecycle | `runtime/AgentRunCoordinator`, `TaskStepController`, `RunGuard` | One serial task run, durable plan, cancellation, recovery, and terminal state. |
| Activity transcript | `runtime/RunActivityTracker`, `RunActivitySummary` | Immutable event ledger plus native activity-card projection. |
| Model transport | `AiClient`, `ProviderRetryPolicy`, `ProviderCooldownStore` | One request loop, retry classification, reconnect state, context budgets. |
| Tool execution | `execution/ToolWorkspace`, `ShellCommandShape`, `ToolPolicy`, `AgentTools` | Typed tools, preflight, capability checks, structured results, verification. |
| Durable data | `data/Store`, `SessionStore`, `ModelStore` | Atomic persisted thread/run/plan/event state and schema migration. |
| Long-term facts | `AgentMemory`, `ToolMemory` | Provenance-bound reusable facts, expiry, invalidation, and secret redaction. |
| Android automation | `AgentA11y`, `AgentWindowFilter`, border/overlay classes | Observe-act-verify adapter that never targets AI-ssistant overlay or its own UI. |
| UI | `MainActivity` | Mobile activity cards, plans, command/file summaries, recovery controls, and final report. |

New domain objects must be plain Java, serializable, and independently testable:

- `TaskRun`: immutable run ID, parent user message, task mode, started/ended time, outcome.
- `Plan`: ordered `PlanStep` values with `pending`, `in_progress`, `completed`, `blocked`, `skipped`.
- `RunEvent`: append-only typed event with sequence, timestamp, source, payload summary, evidence handles, and redaction status.
- `ToolInvocation`: tool ID, declared effect class, idempotency key, inputs summary, result, verification state.
- `Evidence`: source, capture time, hash, confidence, expiry, and relation (`observed`, `derived`, `hypothesis`, `decision`).
- `RecoveryState`: provider wait, background work, partial tool effect, cancellation, and resume preconditions.

All state changes use one transaction boundary in the data layer. UI is a projection of persisted events, never the only copy of run state.

## 4. Required runtime invariants

1. One active model loop per task run. No blind parallel model requests.
2. One model response may request several tools. Persist each request and result before another model call.
3. A side-effecting tool has explicit pre-state, attempt, result, and post-state verification or an `uncertain` recovery marker.
4. Exactly zero or one plan step is `in_progress`; a terminal run has none.
5. Stop cancels future work but preserves raw activity, plan, evidence, partial state, and resume context.
6. Activity cards are append-only while a run is active. Completion replaces the live card with an expandable final report, never deletes evidence.
7. Tool output, logs, images, and references are size-bounded before entering model context. Original evidence remains locally addressable.
8. Secrets, credentials, cookies, tokens, and private identifiers never enter ordinary bubbles, logs, long-term memory, or model-visible tool output.
9. All retry, resume, and cleanup actions are idempotent or record enough state to prevent duplicate effects.
10. Root capability is discovered at runtime. Root and non-root paths share a task contract and differ only by declared capabilities.

## 5. Phased delivery

### Phase 0 — Inventory, provenance, and baselines

Deliverables:

- `docs/codex-brain-inventory.md`, machine-readable inventory manifest, deterministic inventory generator, and baseline evidence-manifest template outside APK assets.
- `docs/codex-brain-behavior-map.md` linking each adapted behavior to source evidence, Android owner, status, test, and ADR.
- Hash and categorize every root component and every imported behavior with a documented directory-hash algorithm.
- Record baseline metrics only with a redacted evidence bundle, scenario definition, manifest hash, and collection metadata; label unavailable historical observations as provisional.
- Create an architecture decision record for each behavior that is not portable from desktop to Android.

Exit proof: no unclassified source group; every proposed feature has an owner module, source evidence, provenance state, and acceptance test.

### Phase 1 — Durable run model and migration

Implement run, plan, event, tool, evidence, and recovery schemas in `data/` and `runtime/`. Add schema versioning, atomic writes, corruption handling, bounded retention, and migration tests. Keep compatibility with existing sessions; migrate on read and retain rollback-safe copies until verified.

Exit proof: process death, rotation, low-memory recreation, app restart, stop, and resume preserve the same run history and plan state without duplicated tool effects.

### Phase 2 — Serial model and tool loop

Refactor `AiClient`, `AgentRunCoordinator`, `TaskStepController`, and `RunGuard` around an explicit loop:

1. assemble compact context;
2. make one model request;
3. validate structured tool calls and plan updates;
4. execute an ordered tool batch;
5. persist results and verification;
6. compact context only when budget pressure requires it;
7. continue, wait, block, cancel, or finish.

Use iteration, tool-batch, wall-time, output-byte, and context-token budgets. Budgets produce a recoverable status with concise evidence, not a generic loop stop. Enforce decision-focused investigation: stop inspection once evidence supports next action or identifies a concrete blocker.

Exit proof: deterministic fake-provider tests cover normal completion, multiple tool calls, malformed calls, repeat probes, cancellation, partial side effects, context compaction, and terminal reports.

### Phase 3 — Provider recovery and connection state

Keep one provider/model per active run unless user configuration explicitly changes it. Classify DNS/TLS/network outages, HTTP 401/403, 408/429, 5xx, malformed streaming, context-limit, and output-limit separately. Read `Retry-After` from headers and body, including HTTP-date. Use bounded exponential retry with jitter only when retryable.

Persist cooldown and wait state in `ProviderCooldownStore`; show `Waiting for model — retry in Ns` only while a real reconnect wait exists. Manual Resume performs one immediate probe/request. If it fails, resume the existing scheduled wait without creating parallel requests. Never discard task state after provider failure.

Exit proof: `ProviderRecoveryTest` covers wait countdown, manual resume, expiry, persisted cooldown, process restart, no double retry, and unchanged conversation state.

### Phase 4 — Tool registry, capability negotiation, and workspace

Replace tool-name assumptions with a registry containing tool purpose, input schema, effect class, root requirement, availability probe, install strategy, path ownership, output cap, cleanup policy, and verification recipe. `ToolWorkspace` owns session scratch space; `ToolMemory` owns reusable verified installations and paths.

For an unavailable dependency: discover capability, search configured trusted sources, obtain metadata and integrity information, stage in a shared tool cache only if reusable, validate version/ABI/launchability, then register a fact with source and expiry. Session-specific tools remain inside session workspace. Do not hardcode a closed list of tools; the registry is extensible and model proposals are validated against metadata and device capability.

Exit proof: tests cover missing tool, stale remembered path, failed installation, ABI mismatch, interrupted download, reuse across sessions, cleanup, and non-root fallback.

### Phase 5 — Evidence, memory, and context compaction

Extend `AgentMemory`, `InvestigationLedger`, and `AgentPrompt` with four layers: immutable event log; compact current-run summary; evidence index; durable verified facts. Facts require source, date, validation method, scope, and invalidation trigger. Contradictory or stale facts are demoted, never silently reused.

Use deterministic context selection: task objective, active plan, unresolved decisions, latest verified evidence, current tool capability facts, and bounded recent transcript. Summaries retain decisions, failed approaches, artifacts, tests, and next action. Redact secrets before persistence and before any provider transmission.

Exit proof: a resumed session finds a verified Termux/tool path when valid, rejects it when stale, and stays within context budget while retaining decisive evidence.

### Phase 6 — Skills and instruction package

Retain `SOUL.md` as identity, `CORE.md` as always-on rules, `AGENTS.md` as on-demand contract, and catalog-driven skill loading. Build a source-to-skill matrix for all 28 core skills and relevant plugin guidance. Each adapted guide declares trigger, scope, inputs, procedure, stop condition, output shape, safety/privacy boundary, and focused tests.

Prioritize portable workflow skills: plan, research, investigate-first, lean-build, surgical-patch, safe-refactor, migration, code review, verification, skill creation, deep research, visualization, documents, and artifact handling. Avoid duplicated or contradictory guidance. Add automatic routing only when it improves an observable decision; cap guides and character budget per task.

Exit proof: catalog validation proves every row resolves; routing tests show basic questions stay lightweight, engineering tasks load focused guides, and full contract loads only on demand.

### Phase 7 — Android execution, automation, and lifecycle

Implement a capability matrix for stock Android, root through supported managers, Termux available/unavailable, Accessibility enabled/disabled, and target UI exposed/custom-rendered. Build one observe-act-verify interface over `AgentA11y`; prefer semantic accessibility nodes, then verified coordinates only inside target window bounds.

The AI-ssistant package, overlays, bubbles, and border must be filtered out of both accessibility observation and action targets. Agent actions never bring AI-ssistant to foreground merely to report progress. Foreground-service lifecycle, Android background restrictions, OEM kill behavior, network changes, battery constraints, storage pressure, and Accessibility disconnects become persisted recovery states.

Browser capability follows the same adapter model: standard browsing/session evidence only where available; credentials stay in platform-secure storage and never appear in transcript. Anti-bot, CAPTCHA, paywall, credential extraction, fingerprint evasion, and protection bypass are not implementation targets.

Exit proof: physical-device and emulator matrix verifies root/non-root task branching, overlay exclusion, service reconnect, screen off/on, app switching, target custom surface fallback, and no self-input regression.

### Phase 8 — Native Codex-style activity UI

Replace ephemeral progress bubbles with a stable activity-card model in `MainActivity` and `runtime/RunActivitySummary`:

- one live card per active task, updated in place only when its milestone changes;
- milestones describe decision, action, or verified result, never echo the full user prompt;
- compact chips show current phase, command count, changed files, and wait/retry state;
- command, tool output, evidence, plan, files, and diffs expand on demand;
- scrolling never removes historical events or forces a jump away from user position;
- stop preserves an expandable `Stopped` report containing work performed, last verified state, outstanding work, and resume action;
- completion renders a final outcome first, validation, artifacts, limitations, and expandable activity history.

Use mobile typography, touch targets, virtualized/paginated transcript loading, localized strings, and accessibility labels. Raw command prefixes and repetitive tool noise collapse behind one readable summary.

Exit proof: screenshot and instrumentation tests cover active, waiting, stopped, blocked, resumed, completed, long transcript, rotation, and process restart; no active update disappears before terminal replacement.

### Phase 9 — Optional artifact, document, research, and visualization adapters

Build each capability as an isolated adapter with explicit availability: document/PDF, spreadsheet, presentation, image, research, and visualization. File work runs in bounded workspace, preserves original input, validates output render where possible, and records artifact path/hash. Research uses scope contract, source ledger, contradiction tracking, and diminishing-return stop condition. Visualizations use native/mobile-safe rendering rather than desktop webview assumptions.

Exit proof: each enabled adapter has an availability test, one representative end-to-end test, bounded storage behavior, and a clean unavailable-state message.

### Phase 10 — Observability, testing, and release hardening

Add redacted structured logs keyed by thread/run/tool/evidence IDs. Measure request count, retries, loop stops, tool availability, verification rate, context bytes, activity-card lifetime, battery/memory, and crashes. Do not log secrets or raw private content by default.

Testing layers:

- pure JVM tests for state transitions, storage migration, policy, parser, redaction, compaction, and retry;
- fake provider/tool integration tests for full task loops and fault injection;
- Android instrumentation tests for lifecycle, storage, UI, accessibility filter, and overlay isolation;
- physical-device matrix for API levels, OEM behavior, root/non-root, network loss, low storage, and low memory;
- release build, signing, zipalign, APK verification, install, launch, and smoke test.

Exit proof: focused suites pass before broad suite; failures report exact layer, evidence, and recovery path. `build.ps1` remains within Windows command-length limits by using argument files for D8/Javac classpaths.

### Phase 11 — Feature flags, rollout, and rollback

Ship behind independent flags: durable run model, structured tool loop, provider recovery, dynamic tool registry, activity card, automation adapter, and optional artifact adapters. Start with shadow recording where safe, compare old/new terminal summaries, then enable per capability. Every schema and UI migration has rollback behavior and compatibility window.

Exit proof: upgrade/downgrade, disabled flag, interrupted migration, and crash-restart tests pass. Release notes state enabled capabilities, storage impact, known limitations, and recovery controls.

## 6. Coverage matrix for every Codex-brain family

| Family | Implementation route | Verification |
|---|---|---|
| Core daemon behavior | Phases 1–5: original state, loop, memory, tool, and provider modules | deterministic run replay and fault tests |
| Electron thread/activity UI | Phase 8 native activity cards and expandable detail | instrumentation plus screenshot regression |
| Core engineering skills | Phase 6 catalog mapping and focused guides | routing and document-validation tests |
| Browser and Chrome plugins | Phase 7 Android browser capability adapter | capability and privacy tests |
| Computer use and CUA | Phase 7 Accessibility observe-act-verify adapter | target-window and overlay-exclusion tests |
| Deep research and visualize | Phase 9 bounded source/artifact adapters | source-ledger and rendering tests |
| Documents/PDF/sheets/slides | Phase 9 optional file adapters | fixture render and artifact hash tests |
| Curated remote plugins | plugin descriptor and opt-in adapters, never implicit bundle | discovery, disabled-state, and provider-boundary tests |
| Desktop binaries and Node runtime | reference-only, no APK shipping | inventory and build-size gate |

## 7. Definition of done

The integration is complete only when:

1. Inventory accounts for every `codex-brain` root and imported behavior.
2. Each shipped behavior has original implementation, owner, documentation, tests, metrics, and rollback story.
3. A task survives cancellation, process death, provider loss, tool failure, and UI recreation without losing evidence or repeating side effects.
4. Mobile activity information remains visible throughout the run and remains inspectable after stop or completion.
5. Tool and model use are bounded, serial, evidence-driven, and token-aware.
6. Root and non-root devices follow declared capability paths rather than hidden assumptions.
7. APK size and memory/battery budgets stay within release targets, with desktop-only dependencies excluded.
8. Build, signing, install, launch, instrumentation, and physical-device smoke checks pass on recorded target matrix.

## 8. Execution order

Implement strictly in this order: Phase 0, 1, 2, 3, 4, 5, 8, 7, 6, 9, 10, 11. This establishes durable state and correct loop behavior before skills or visual polish, then proves native UI before extending device and optional capabilities. No phase starts until preceding exit proof is recorded.



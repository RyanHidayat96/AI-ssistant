# Codex Integration Phase 0 Baseline

Date: 2026-10-25

## Scope

This baseline freezes the repository state before new Codex-informed runtime work. It records only AI-ssistant source structure and reproducible local checks. It contains no Codex credential, Codex session message, provider key, or private device data.

## Verified checks

`tests/run-reliability.ps1` passed on this baseline. Passing suites:

- `ProviderRecoveryTest`
- `DeterministicModelLoopTest`
- `ToolContractAndSandboxTest`
- `EvidenceDisciplineTest`
- `ContextCompactionAndBoundaryTest`
- `InspectionAndReviewWorkflowsTest`
- `PlanEngineAndActivityUxTest`
- `CapabilityAdaptersTest`
- REA registry, ledger, Android, binary, Frida, managed, artifact/network, and tool-loop suites
- UI theme, bubble layout, session drawer, composer, writing style, floating bubble, and agent reliability suites

`build.cmd` also passed with JDK 21 and the configured Causentry Android SDK. It built signed version `v1.131.0`; the release output directory was locked, so the verified deploy artifact was written to `%TEMP%\AI-ssistant-artifacts\AI-ssistant-v1.131.0.apk` at 682.3 KB.

## Existing runtime baseline

| Concern | Current owner | Baseline behavior |
|---|---|---|
| Active run coordination | `runtime/AgentRunCoordinator` | Tracks active run, steps, activity, tool attempts, evidence, recovery, and terminal activity. |
| Durable run persistence | `data/run/DurableRunRepository` | Atomic temp-write/rename, backup restore, bounded retained runs, legacy bubble migration. |
| Run model | `data/run/TaskRun`, `RunRecord`, `RunEvent`, `Plan`, `PlanStep`, `Evidence`, `RecoveryState` | Ordered structured data exists, but event contract remains smaller than planned canonical ledger. |
| Action guard | `runtime/TaskStepController`, `OutcomeEffectLedger`, `RunGuard`, `TaskRunPolicy` | Bounded step loop, duplicate-effect prevention, recovery and guard behavior. |
| Provider recovery | `AiClient`, `ProviderRetryPolicy`, `data/ProviderCooldownStore` | Serial recovery state and persisted cooldown/backoff behavior. |
| Tool/workspace | `AgentTools`, `ToolPolicy`, `execution/ToolWorkspace`, `ToolMemory`, `ToolSourceRegistry` | Tool discovery, source policy, reusable tool paths, scratch workspace, command output caps. |
| Sessions | `data/SessionStore`, `SessionLog`, `SessionRepository`, `SessionExport` | Durable chat/session storage, history and export paths. |
| Activity and transcript | `runtime/RunActivityTracker`, `RunActivitySummary`, `PlanCardRenderer`, `MainActivity` | Live run card plus transcript rendering and older-history loading. |
| UI components | `ui/*`, `MainActivity` | Native bubble, code/table/thinking cards, drawer, composer, model selector, mention UI, theme helpers. |
| Target operation | `AgentA11y`, `AgentWindowFilter`, `AgentBorder`, `OverlayHub`, `OverlayView` | Accessibility target filter, operation border, and overlay ownership are present. |
| Agent instructions | `assets/agent`, `AgentDocuments`, `AgentPrompt`, `AgentSkills`, `AgentMemory` | Asset-backed instruction package and task-routed skill catalog. |

## Metrics to collect before each later default rollout

The current JVM suite proves correctness properties, not device performance. Later phases must record a device fixture result for:

1. time to first committed activity milestone;
2. active-card survival across rotation, process recreation, provider reconnect, and manual stop;
3. duplicate external-effect attempts prevented and any duplicate completed effect;
4. session newest-window hydration and older-page latency;
5. rendered event count, frame time, heap pressure, and scroll-anchor preservation;
6. model context bytes, compacted bytes, and evidence/blob bytes;
7. retry count, wait duration, provider error classification, and manual-resume result;
8. shared tool reuse, per-run artifact size, cleanup result, and storage quota result;
9. target-operation border duration, overlay exclusion result, and target-input routing result;
10. APK size, install/upgrade result, and durable-store migration/rollback result.

## Known baseline limitations

- `RunEvent` currently carries sequence/timestamp/type/source/summary/evidence/redaction fields; planned event identity, epoch, correlation, causation, payload version, and blob references are not yet implemented.
- `MainActivity` still owns substantial transcript and composition behavior. Later work must extract ownership behind tested controllers rather than add another state machine there.
- Existing test results are host-JVM checks. They do not replace on-device Android lifecycle, Doze, low-storage, root/non-root, or Accessibility matrix verification.
- This phase makes no runtime behavior change. It only establishes contracts and measured gates for subsequent phases.

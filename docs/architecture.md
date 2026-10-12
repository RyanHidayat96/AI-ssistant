# Architecture

AI-ssistant uses one Android application module and keeps its source in `app-src/` through the
source-set mapping in `app/build.gradle`. This is an intentional layout choice; no source file is
duplicated under `app/`.

## Module boundaries

| Area | Ownership | May depend on |
| --- | --- | --- |
| `com.aissistant.app` | Android entry points, UI composition, feature orchestration | all application boundaries through their public APIs |
| `com.aissistant.app.data` | local storage contracts, provider/model records, session journal, data migration | Android storage only in concrete stores; repositories depend on interfaces |
| `com.aissistant.app.security` | local password derivation and verification | Java cryptography only |
| `AgentPrompt`, `AgentMemory` | model context and durable evidence | plain Java and data contracts |
| `com.aissistant.app.runtime` | command parsing/presentation, agent-run policy, guardrails, transcript activity tracking/summaries | plain Java and data contracts |
| `AiClient` | provider transport and streaming lifecycle | model request/response types only |
| com.aissistant.app.execution | shell workspace bootstrap and portable tool resolution | pure Java; execution remains in RootShell |
| `RootShell`, `AgentA11y`, `AgentTools` | device execution and automation | Android/platform APIs; never views from `MainActivity` |
| `AgentBorder`, `OverlayView`, `OverlayHub` | application-level operation feedback | application context and explicit runtime state |

## Rules for new code

1. `MainActivity` composes screens and forwards user events. It must not own preference keys,
   provider/model selection, migration logic, or shell transport details.
2. Repositories depend on narrow storage interfaces. This allows deterministic JVM tests without an
   Android device or `SharedPreferences`.
3. Platform execution code reports results through small values or callbacks. It must not mutate
   chat views directly.
4. A feature gets its own class when it owns state, persistence, retries, or lifecycle. Do not add
   another independent state machine to `MainActivity`.
5. Public APIs are used only across package boundaries. Keep implementation classes and mutable
   state package-private whenever possible.

## Incremental refactor path

The project is intentionally migrated in small behavior-preserving boundaries:

1. `data/Store`, `ModelStore`, and `ModelRepository` own provider/model persistence and migration.
2. `SessionStore`, `SessionLog`, and `SessionRepository` own session metadata, recovery, journal
   replay, ordering, and persistence.
3. `runtime/CommandText`, `RunGuard`, `TaskRunPolicy`, `RunActivityTracker`, and `RunActivitySummary` own pure per-run rules and are JVM-tested without Android.
4. Agent-run lifecycle should move behind an `AgentRunCoordinator`; the activity should observe state rather than create long-running worker threads itself.
5. Screen rendering should be extracted by feature only after its controller boundary is covered by a regression test.

Each step must keep the Android build and `tests/run-reliability.ps1` passing.

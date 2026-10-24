# Codex-brain Behavior Map

## Purpose

This map is the behavior-level companion to `codex-brain-inventory.json`. It records what is observed, what may be adapted as an original AI-ssistant behavior, and what remains desktop-only reference material. It is not a source-code port list.

## Status values

- `reference`: inspected only; never shipped.
- `planned`: accepted target behavior; no implementation claim yet.
- `existing`: behavior already has a named AI-ssistant implementation and test.
- `optional`: isolated adapter, disabled until its capability is available and tested.
- `excluded`: no Android product role.

## Behavior matrix

| Source evidence | Observed behavior | AI-ssistant route | Status | Owner | Acceptance proof | ADR |
|---|---|---|---|---|---|---|
| `codex`, `codex.exe` inventory records | Agent request, tool, and task orchestration | Durable serial run loop, typed plan/event/evidence state | existing | `runtime/AgentRunCoordinator`, `data/run/DurableRunRepository` | `DeterministicModelLoopTest`, `AgentReliabilityTest` | ADR-0001, ADR-0002 |
| `app.asar.extracted/webview/assets/agent-activity-item-*.js` | Thread activity presentation | Native live activity card with expandable history | existing | `MainActivity`, `runtime/PlanCardRenderer`, `RunActivitySummary` | `PlanEngineAndActivityUxTest` | ADR-0006 |
| `app.asar.extracted/webview/assets/command-row-*.js` and `command-messages-*.js` | Collapsible command rows | Grouped command summaries, raw output on demand | existing | `MainActivity`, `runtime/PlanCardRenderer` | `PlanEngineAndActivityUxTest` | ADR-0006 |
| `app.asar.extracted/webview/assets/local-conversation-plan-model-*.js` | Structured plan presentation | Persisted `Plan` and `PlanStep` projection | existing | `data/run/Plan`, `data/run/PlanStep`, `runtime/PlanCardRenderer` | `PlanEngineAndActivityUxTest` | ADR-0001, ADR-0006 |
| `user-agents-skills/plan/SKILL.md` | Explore before implementation; concrete plan | Catalog-routed planning guide and tool schema | existing | `AgentTools`, `AgentSkills`, `data/run/Plan` | `PlanEngineAndActivityUxTest` | ADR-0006 |
| `user-agents-skills/investigate-first/SKILL.md` | Evidence-ranked diagnosis before edits | Investigation ledger and decision-focused stop | existing | `runtime/InvestigationLedger`, `data/run/Evidence` | `EvidenceDisciplineTest` | ADR-0005 |
| `user-agents-skills/lean-build/SKILL.md` | Narrow vertical slice and stop condition | Task scope/acceptance contract and explicit budgets | existing | `runtime/TaskStepController`, `runtime/RunGuard` | `DeterministicModelLoopTest` | ADR-0002 |
| `user-agents-skills/surgical-patch/SKILL.md` | Narrow responsible-layer fix | Patch workflow guide and verification rule | existing | `AgentSkills`, `runtime/TaskRunPolicy` | `AgentReliabilityTest` | ADR-0004 |
| `user-agents-skills/safe-refactor/SKILL.md` | Behavior-preserving structural work | Refactor workflow guide and sandbox bounds | existing | `AgentSkills`, `execution/ToolWorkspace` | `ToolContractAndSandboxTest` | ADR-0004 |
| `user-agents-skills/migration/SKILL.md` | Compatible, rollback-aware migrations | Store schema migration protocol | existing | `data/run/DurableRunRepository` | `AgentReliabilityTest` | ADR-0001 |
| `plugins/openai-bundled/plugins/computer-use` and `cua_node` | Observe, act, refresh UI loop | Android Accessibility native adapter (no Node/Electron) | existing | `runtime/adapter/ComputerUseAdapter`, `runtime/adapter/CapabilityAdapterRegistry` | `CapabilityAdaptersTest` | ADR-0009 |
| `plugins/openai-bundled/plugins/browser` and `chrome` docs | Public reference retrieval and browser automation | Bounded `ReferenceReader` and lightweight CDP adapter | existing | `runtime/adapter/BrowserAdapter`, `ReferenceReader` | `CapabilityAdaptersTest` | ADR-0009 |
| `plugins/openai-bundled/plugins/deep-research` | Scope, source ledger, contradiction and stop rules | Multi-pass MCP research adapter (Exa/Parallel) | existing | `runtime/adapter/DeepResearchAdapter`, `AgentSkills` | `CapabilityAdaptersTest` | ADR-0009 |
| `plugins/openai-bundled/plugins/visualize` and `image-guided-assets` | Decision-useful visual artifact flow | Native VectorDrawable/SVG graphics adapter | existing | `runtime/adapter/VisualizeAdapter` | `CapabilityAdaptersTest` | ADR-0009 |
| `plugins/openai-bundled/plugins/code-review` | Code review and diff analysis | 5-point threshold code review workflow | existing | `runtime/CodeReviewWorkflow` | `InspectionAndReviewWorkflowsTest` | ADR-0007 |
| Binary APK Inspection | Mobile package analysis | Manifest audit, permissions, ABIs, string discovery | existing | `runtime/ApkInspector` | `InspectionAndReviewWorkflowsTest` | ADR-0007 |
| Context Management | Token cache compaction | Handoff checkpoint and sub-turn chatter pruning | existing | `runtime/ContextCompactor` | `ContextCompactionAndBoundaryTest` | ADR-0008 |
| Untrusted Evidence Boundary | Prompt injection prevention | Isolated boundary cards and injection cue stripping | existing | `runtime/UntrustedDataBoundary` | `ContextCompactionAndBoundaryTest` | ADR-0008 |
| `plugins-primary-runtime/{documents,pdf,presentations,spreadsheets}` | Artifact creation and render checks | Optional workspace adapters | optional | `execution/ToolWorkspace` | artifact hash plus render fixture | ADR-004 |
| `plugins-curated-remote` | Remote, optional plugin catalog | Explicit provider-bound discovery only | optional | `AgentSkills` | disabled and capability-discovery tests | ADR-007 |
| `app.asar`, `app.asar.unpacked`, Windows executables | Electron/Windows presentation and native bindings | No direct mobile runtime role | excluded | none | build-size inventory gate | ADR-0001, ADR-0006 |

## Rules

1. New behavior enters this file before implementation with source evidence, disposition, owner, and acceptance proof.
2. `existing` requires a source path and executable test; guide text alone is not enough.
3. `planned` never counts toward Phase completion.
4. A behavior from proprietary desktop material is recreated from documented behavior, not copied into AI-ssistant source or APK assets.
5. Any behavior handling credentials, private data, external actions, or target-app UI must include a data-flow and recovery note before implementation.

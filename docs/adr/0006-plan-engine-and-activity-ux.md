# ADR-0006: Plan Engine Invariants and Mobile Activity UI

## Status
Accepted

## Context
Model-generated plans become unclear when multiple steps claim to be active simultaneously. Mobile screens also need a compact progress view rather than streaming raw command dumps inline.

## Decision
- Enforce the single-active-step invariant: zero or one step `in_progress` while running, and zero on terminal state.
- Render live run progress via `PlanCardRenderer.renderLiveProgress` (status line, completed steps, active callout, elapsed time), supporting both OLED dark and light palettes.
- Switch to `renderFinalReport` on completion while keeping full transcript history intact and command details inspectable on demand.

## Consequences
- Compact progress display suited to mobile viewports across light and dark themes.
- Full command input/output inspection without losing transcript readability.

## Evidence
- Unit test: `PlanEngineAndActivityUxTest`

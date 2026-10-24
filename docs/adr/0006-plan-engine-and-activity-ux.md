# ADR-0006: Plan Engine Invariants, Step Protocol, and Mobile Dark Activity UX

## Status
Accepted — Implemented and verified in Phase 6.

## Context
Model-generated plans can become chaotic if multiple steps are marked active simultaneously. Mobile users need a concise, dark-theme progress display that does not clutter the screen with raw shell dumps.

## Decision
- Enforce the single-active-step invariant: exactly zero or one step `in_progress`.
- Ensure terminal runs have exactly zero active steps.
- Require 5–7 word step descriptions with measurable outcomes.
- Render active runs via `PlanCardRenderer.renderLiveProgress`: status line, collapsible completed steps, active step callout, and elapsed time.
- On completion, seamlessly replace the live progress card with `renderFinalReport`, keeping raw transcript bubbles intact underneath.

## Consequences
- Crisp mobile UI optimized for small screens and dark mode.
- Complete transparency with zero lost history.

## Evidence
- Unit test: `PlanEngineAndActivityUxTest`

# ADR-006: Electron Activity UI vs. Native Android Run Projection

## Status

Accepted — Phase 0 architecture decision.

## Context

Codex Electron assets include activity, command, plan, and thread UI bundles. Their visual behavior is useful reference, but Electron renderer state cannot be reused as Android app state. Earlier AI-ssistant bubbles could disappear because they were presentation state rather than durable run events.

## Decision

Persist `RunEvent`, plan, tool result, and final outcome before rendering. `MainActivity` renders one live activity card per task from this event ledger. Tool details, commands, files, evidence, and diffs are expandable projections. Stop preserves the card as `Stopped`; completion converts it to final summary while retaining expandable history.

## Consequences

UI recreation, scrolling, stop, and process recovery do not delete agent activity. Mobile UI tests validate card count, retained updates, expansion, paging, and terminal replacement.

## Evidence

- `codex-brain/app.asar.extracted/webview/assets/agent-activity-item-*.js`
- `codex-brain/app.asar.extracted/webview/assets/command-row-*.js`
- `app-src/src/com/aissistant/app/runtime/RunActivityTracker.java`
- `app-src/src/com/aissistant/app/runtime/RunActivitySummary.java`

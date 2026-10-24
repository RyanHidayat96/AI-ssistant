# ADR-0001: Durable Runs, State Schema, and Atomic Persistence

## Status
Accepted — Implemented and verified in Phase 1.

## Context
Mobile apps are subject to sudden process termination, screen rotation, and low-memory recreation by Android. Storing agent run state purely in volatile in-memory variables risks lost plan state, duplicated side-effects, and corrupted sessions.

## Decision
- Implement event-sourced durable state via `com.aissistant.app.data.run.*` (`TaskRun`, `Plan`, `PlanStep`, `RunEvent`, `ToolInvocation`, `Evidence`, `RecoveryState`, `RunRecord`).
- Enforce atomic persistence via `DurableRunRepository`: write to `.tmp`, `sync()`, atomic rename to `.json`, with automatic `.bak` backup creation.
- Guarantee transparent corruption recovery from `.bak` if the primary file is incomplete.
- Prevent duplicate tool executions across process restarts via `hasExecutedIdempotentTool(key)`.

## Consequences
- Process recreation restores the exact run history, plan step, and evidence handles.
- Zero duplicate side effects on resume.
- Bounded retention prunes old runs automatically, preserving device storage.

## Evidence
- Unit test: `AgentReliabilityTest.testDurableRunModelAndMigration`

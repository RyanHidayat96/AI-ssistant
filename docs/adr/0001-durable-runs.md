# ADR-0001: Durable Runs, State Schema, and Atomic Persistence

## Status
Accepted

## Context
Android can terminate background activities or recreate views on rotation and memory pressure. Keeping agent run state only in memory loses active plans and risks replaying side effects on resume.

## Decision
- Store event-sourced run state (`TaskRun`, `Plan`, `PlanStep`, `RunEvent`, `ToolInvocation`, `Evidence`, `RecoveryState`, `RunRecord`) backed by `DurableRunRepository` and `aissistant-data`.
- Enforce atomic persistence via `DurableRunRepository`: write to `.tmp`, `sync()`, atomic rename to `.json`, with automatic `.bak` backup creation.
- Guarantee transparent corruption recovery from `.bak` if the primary file is incomplete.
- Prevent duplicate tool executions across process restarts via `hasExecutedIdempotentTool(key)`.

## Consequences
- Process recreation restores the exact run history, plan step, and evidence handles.
- Zero duplicate side effects on resume.
- Bounded retention prunes old runs automatically, preserving device storage.

## Evidence
- Unit test: `AgentReliabilityTest.testDurableRunModelAndMigration`

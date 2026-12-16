# On-device task lifecycle

AI-ssistant implements a deterministic task lifecycle tailored for a single-device Android agent.

## Runtime flow

1. A run advances through `BASELINE`, `INSPECT`, `PREPARE`, `ACT`, and `VERIFY`.
2. Tool calls that can affect the same target execute sequentially. The next model request
   sees the previous result plus one bounded step note.
3. State-changing and unknown tools are journaled before execution. If Android or the
   process stops in that window, the next run receives recovery metadata and must observe
   current state before replaying the action.
4. A successful action keeps a recovery marker until an independent verification result
   clears it. A failed effect stays uncertain until a fresh observation reconciles it.
5. New user tasks clear the previous task's recovery marker. A continuation keeps it so the
   model can resume safely.

## Boundaries

`TaskStepController` records lifecycle facts only: phase, step counters, and recovery
flags. It does not infer application-specific success, store tool output, or override the
model's choice of action. Policy gates, **Plan (`PLAN_READONLY`) vs. Build** permissions,
teamwork delegation, evidence tracking, and provider recovery remain responsible for
their own limits.

Unbounded parallel mutation across external apps or root shells is avoided because Android
UI trees and shell commands share mutable device state; sequential execution with bounded
batches stays predictable under Stop and process recovery.

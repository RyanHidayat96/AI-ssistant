# Plan management

Use when coordinating complex, multi-phase, long-running, or recovery tasks that require structured step tracking.

## Plan state machine

Maintain a clear, up-to-date task plan with explicit step transitions:
- `pending`: step is defined and waiting for prerequisites.
- `in_progress`: step is actively being executed right now.
- `completed`: step outcome has been verified by concrete evidence.

## Invariants

1. Concise step descriptions: keep each step to a single sentence of 5 to 7 words (e.g. "Extract DEX files from base APK", "Decompile classes to smali directory", "Patch VIP check in User class").
2. Exactly ONE active step: there must be exactly one `in_progress` step at any time during active work. Never have zero or multiple in-progress steps while work is underway.
3. Verify before completing: mark a step as `completed` only after direct evidence confirms its success. Never mark a step completed merely because a command exited with zero.
4. Atomic updates: when moving to the next phase, update the finished step to `completed` and the next step to `in_progress` in the same operation.
5. Final completion: once the task objective is fully verified, mark all remaining active steps as `completed` before delivering the final report.

## Integration with progress reporting

When reporting progress to the user, mirror the plan state:
- State current phase, verified fact, and next immediate action.
- When plan adjustments are required due to an unexpected blocker, update the remaining pending steps to reflect the revised route.

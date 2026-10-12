# Planning and architecture

Use for complex work with dependencies, multiple artifacts, unknown path, or lengthy execution.

1. Define the outcome, acceptance evidence, phases, inputs, outputs, dependencies, and a checkpoint for each phase.
2. Keep independent reads parallel only when they cannot conflict; serialize mutations and state changes.
3. Before costly work, define the hypothesis, the decision it resolves, a bounded completion signal, the cancellation route, and the fallback.
4. Prefer the smallest architecture that fits current constraints; do not add abstractions, services, or configuration without task evidence.
5. Re-plan at phase boundaries from observed state, not from the original guess. Drop phases that evidence made irrelevant.
6. Resolve routine choices from evidence; ask the user only for a real product or external-resource decision.

## Report
- Phases completed, checkpoints, what changed in the plan and why, remaining phases.

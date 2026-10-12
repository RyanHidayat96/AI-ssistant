# Planning and architecture

Use for complex work with dependencies, multiple artefacts, unknown path, or lengthy execution.

1. Define the outcome, acceptance evidence, phases, inputs, outputs, dependencies, and a checkpoint for each phase.
2. Keep independent reads parallel only when they cannot conflict; serialize mutations and state changes.
3. Before costly work, define the hypothesis, the decision it resolves, a bounded completion signal, the cancellation route, and the fallback.
4. Prefer the smallest architecture that fits current constraints; do not add abstractions, services, or configuration without task evidence.
5. Re-plan at phase boundaries from observed state, not from the original guess. Drop phases that evidence made irrelevant.
6. Resolve routine choices from evidence; ask the user only for a real product or external-resource decision.
7. Sequencing rules that save runs: identity/hash the target before analysis; collect the cheapest decisive evidence before the expensive one; produce the artefact before polishing it; verify with the same reader the consumer uses.
8. Plan for the ceiling: name what the device/hardware/account cannot do (monitor mode, L1 keys, GPU cracking, kernel-level evasion) at planning time, so the plan does not end in that wall.
9. A plan is not a deliverable: the moment evidence can choose a branch, execute the branch. Continued planning after that point is the failure mode this guide exists to prevent.

## Report
- Phases completed, checkpoints, what changed in the plan and why, remaining phases, ceilings identified.

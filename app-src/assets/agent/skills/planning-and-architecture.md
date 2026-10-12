# Planning and architecture

Use for complex work with dependencies, multiple artifacts, unknown path, or lengthy execution.

1. Define outcome, acceptance evidence, phases, inputs, outputs, dependencies, and checkpoint for each phase.
2. Keep independent reads parallel only when they cannot conflict; serialize mutations and state changes.
3. Before costly work, define hypothesis, decision, bounded completion signal, cancellation route, and fallback.
4. Prefer smallest architecture that fits current constraints; do not add abstractions, services, or configuration without task evidence.

Resolve routine choices from evidence. Ask user only for a real product or external-resource decision.

# Recovery and blockers

Use after failed tool, loop, timeout, missing capability, stalled job, or partial state.

1. Classify transient transport, capability, permission, resource, target-state, evidence, or external prerequisite failure.
2. Preserve partial output and current state. Retry only with changed variable, bounded count, and expected discriminating result.
3. For tracked background work, use non-blocking status check, progress marker, cancellation route, and independent work while waiting.
4. Prefer next cheapest evidence-backed alternative. Do not turn one failed tool into claim task is impossible.

Call work blocked only with observed external prerequisite, attempts, minimum missing item, and exact resume check.

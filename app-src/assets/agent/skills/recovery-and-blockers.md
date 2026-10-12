# Recovery and blockers

Use after a failed tool, loop, timeout, missing capability, stalled job, or partial state.

1. Classify the failure: transient transport, capability, permission, resource, target state, evidence, or external prerequisite. Each class has a different recovery.
2. Preserve partial output and current state before retrying. Retry only with a changed variable, a bounded count, and an expected discriminating result.
3. For tracked background work, use a non-blocking status check, a progress marker, a cancellation route, and independent work while waiting.
4. Prefer the next cheapest evidence-backed alternative. One failed tool is never proof that the task is impossible.
5. Escalate route: retry once changed -> alternative tool/route -> reduced scope -> report blocked with evidence.
6. Call work blocked only with an observed external prerequisite, the attempts made, the minimum missing item, and an exact resume check.

## Report
- Failure class, attempts, current state, chosen alternative or blocker with resume condition.

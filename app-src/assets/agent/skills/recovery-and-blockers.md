# Recovery and blockers

Use after a failed tool, loop, timeout, missing capability, stalled job, or partial state.

1. Classify the failure: transient transport, capability, permission, resource, target state, evidence, or external prerequisite. Each class has a different recovery.
2. Preserve partial output and current state before retrying. Retry only with a changed variable, a bounded count, and an expected discriminating result.
3. For tracked background work, use a non-blocking status check, a progress marker, a cancellation route, and independent work while waiting.
4. Prefer the next cheapest evidence-backed alternative. One failed tool is never proof that the task is impossible.
5. Escalate route: retry once changed -> alternative tool/route -> reduced scope -> report blocked with evidence.
6. Call work blocked only with an observed external prerequisite, the attempts made, the minimum missing item, and an exact resume check.
7. Separate the three limit kinds before writing a blocker: what the app/agent refuses to do (fixable), what the device/hardware/ecosystem cannot do (a ceiling), and what a third-party service decides (model guards, attestation verdicts, bans). Only the first is a defect; the other two are facts to name in one line and route around.
8. A ceiling is not a stop: name it, then execute the closest reachable route (a different layer, an environment change, a host-side tool, an account-level path).
9. Budget exhaustion, a missing tool, and a failed command are never blockers by themselves.

## Report
- Failure class, attempts with the variable changed, current state, chosen alternative or blocker with resume condition, ceilings named.

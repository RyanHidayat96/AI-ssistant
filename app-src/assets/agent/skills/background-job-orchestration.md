# Background job orchestration

Use for detached, long-running, parallel, or resumable work that must not freeze the agent session.

1. Before launch, record objective, input/output paths, PID or job identity, progress marker, completion signal, cancellation route, and deadline.
2. Start only after a checkpoint identifies evidence, hypothesis, decision, and reason smaller work cannot answer it.
3. Poll with immediate non-blocking status checks. Never hold a model turn with `sleep`, blocking `wait`, follow-mode output, or an unbounded loop.
4. Reset polling only on material progress. If marker stalls, preserve partial output, cancel tracked job only when justified, then choose smaller route or report exact state.

Finish by checking completion artifact and requested behavior, then remove only task-owned temporary output.

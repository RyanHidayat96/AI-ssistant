# Background job orchestration

Use for detached, long-running, parallel, or resumable work that must not freeze the agent session.

1. Before launch: objective, input/output paths, PID or job identity, progress marker, completion signal, cancellation route, and deadline.
2. Start only after a checkpoint identifies the evidence, the hypothesis, the decision, and why smaller work cannot answer it.
3. Launch detached with output captured to a file: `nohup <cmd> > <log> 2>&1 & echo $! > <pid>` — record both paths.
4. Poll with immediate non-blocking status checks (`kill -0 $(cat <pid>)`, `tail -c 2000 <log>`, marker file). Never hold a model turn with `sleep`, blocking waits, follow-mode output, or an unbounded loop.
5. Reset the polling budget only on material progress. If the marker stalls across samples over a real interval, preserve partial output, cancel only the tracked job when justified, then choose a smaller route or report the exact state.
6. Finish by checking the completion artifact and the requested behavior, then remove only task-owned temporary output.

## Report
- Job identity, progress timeline, final artifact, behavior verification, cleanup.

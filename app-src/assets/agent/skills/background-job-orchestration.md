# Background job orchestration

Use for detached, long-running, parallel, or resumable work that must not freeze the agent session.

1. Before launch: objective, input/output paths, PID or job identity, progress marker, completion signal, cancellation route, and deadline.
2. Start only after a checkpoint identifies the evidence, the hypothesis, the decision, and why smaller work cannot answer it.
3. Launch detached with output captured to a file: `nohup <cmd> > <log> 2>&1 & echo $! > <pid>` - record both paths.
4. Poll with immediate non-blocking status checks (`kill -0 $(cat <pid>)`, `tail -c 2000 <log>`, marker file). Never hold a model turn with `sleep`, blocking waits, follow-mode output, or an unbounded loop.
5. Reset the polling budget only on material progress. If the marker stalls across samples over a real interval, preserve partial output, cancel only the tracked job when justified, then choose a smaller route or report the exact state.
6. Finish by checking the completion artefact and the requested behaviour, then remove only task-owned temporary output.
7. Progress markers are what make a job observable: a tool with a `--progress`, `-v`, or percentage output should always be run with output redirected so the marker can be read later. A job without a marker is a job you cannot monitor or trust.
8. Parallelism on a phone is limited by cores and heat: two heavy jobs will both slow down and can be killed by the low-memory killer. Cap concurrency explicitly and say why.
9. A job whose output file is empty after a genuine interval is not "still starting" - check the process, the log, and the pid file in one command, and report which of the three disagrees.
10. Cancellation is a first-class step: kill the process GROUP (children included), confirm with `kill -0`, and remove the pid file only after confirming.

## Report
- Job identity, progress timeline, final artefact + hash, behaviour verification, cleanup, cancellation proof.

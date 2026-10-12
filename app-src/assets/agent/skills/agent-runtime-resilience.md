# Agent runtime resilience

Use when model/provider stream, token budget, response lifecycle, fallback selection, or task-loop state affects completion.

1. Separate provider reachability, credential/quota state, HTTP/transport state, stream progress, context limit, and model output validity — each has a different response.
2. Surface waiting only after absence of a usable response. Show the countdown, current provider/model, and the retry or fallback decision without pretending work completed.
3. Preserve the task checkpoint, latest evidence, pending operation, and exact state before any provider retry/fallback. Never replay a mutation merely because the model response failed.
4. Use bounded retry with a changed cause or the selected fallback model; stop transport waiting at the configured deadline and return a durable status.
5. Distinguish "waiting on provider" from "command still running": a shell step in flight is not a stalled model.
6. When the same task route keeps failing across providers, treat it as a task-level blocker and report the evidence, not another retry.

## Report
- Provider state, attempted route, preserved task state, fallback result, safe resume point.

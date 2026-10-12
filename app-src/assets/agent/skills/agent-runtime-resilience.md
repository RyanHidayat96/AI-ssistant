# Agent runtime resilience

Use when model/provider stream, token budget, response lifecycle, fallback selection, or task-loop state affects completion.

1. Separate provider reachability, credential/quota state, HTTP/transport state, stream progress, context limit, and model output validity - each has a different response.
2. Surface waiting only after absence of a usable response. Show the countdown, current provider/model, and the retry or fallback decision without pretending work completed.
3. Preserve the task checkpoint, latest evidence, pending operation, and exact state before any provider retry/fallback. Never replay a mutation merely because the model response failed.
4. Use bounded retry with a changed cause or the selected fallback model; stop transport waiting at the configured deadline and return a durable status.
5. Distinguish "waiting on provider" from "command still running": a shell step in flight is not a stalled model.
6. When the same task route keeps failing across providers, treat it as a task-level blocker and report the evidence, not another retry.
7. A provider that rejects unknown request fields returns a 4xx. Build the retry as a minimal, plain request (drop the vendor-specific extras) rather than guessing which field it was, then keep the working shape for that endpoint.
8. Tool-call protocol integrity: every tool call needs exactly one tool reply before the next request, or the provider rejects the whole conversation. A run stopped mid-tool must still close its calls.
9. Truncated/streamed output: parse the accumulating fragments (tool-call arguments arrive in pieces), tolerate a torn last line, and never treat a partial body as a complete answer.
10. Prompt cost is a runtime property: keep the stable prefix byte-identical (dynamic facts last) so a caching provider keeps billing the cheap rate, and never rewrite earlier turns mid-run.

## Report
- Provider state, attempted route, preserved task state, fallback result, protocol integrity, safe resume point.

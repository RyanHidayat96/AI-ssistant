# Agent runtime resilience

Use when model/provider stream, token budget, response lifecycle, fallback selection, or task-loop state affects completion.

1. Separate provider reachability, credential/quota state, HTTP/transport state, stream progress, context limit, and model output validity.
2. Surface waiting only after absence of usable response. Show countdown, current provider/model, and retry or fallback decision without pretending work completed.
3. Preserve task checkpoint, latest evidence, pending operation, and exact state before provider retry/fallback. Never replay a mutation merely because model response failed.
4. Use bounded retry with changed cause or selected fallback. Stop transport waiting at configured deadline and return durable status.

Report provider state, attempted route, preserved task state, fallback result, and safe resume point.

# Runtime Diagnostics and Rollout

`RuntimeDiagnostics` is an in-memory, bounded metric ledger. It accepts only fixed metric names
and numeric values. It never records prompts, model output, provider responses, command text,
paths, credentials, screenshots, or evidence content.

## Current metrics

- Provider attempt duration, retries, successes, and failures.
- Target/tool command duration and bounded-output truncation.
- Task phase duration.
- Stream gap, duplicate, and stale-epoch recovery signals.
- Duplicate-action and idempotency prevention.
- Transcript render duration.
- Managed local-storage byte gauge.
- Activity-card shadow projection match or mismatch.

The diagnostics flag may be disabled without changing task execution, durable run records, or
session history. Metrics are intentionally process-local; they are for local debugging and are
not an analytics upload channel.

## Provider recovery

`AiClient` remains the sole retry owner. It serializes requests, never replays a partial streamed
response, honors `Retry-After`, classifies account limits separately from overload/transient
errors, uses bounded jittered retry, and persists only rate-limit cooldown metadata keyed by a
digest of provider endpoint and credential. The active run persists waiting state and supports one
manual early probe without erasing the durable cooldown if that probe fails.

## Rollback

`Store.releaseFlagEnabled(flag)` provides independent local rollback for progressive history,
activity cards, context packing, target lease restoration, and diagnostics. Unknown flags are
rejected. Disabling a feature changes only its presentation or optional control path; it never
deletes or rewrites existing transcript, run, evidence, memory, export, or tool data.

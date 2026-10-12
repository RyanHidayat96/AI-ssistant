# Observability and logs

Use for logs, traces, metrics, crash evidence, telemetry, and event correlation.

1. Define time window, process/package, event, expected signal, and evidence needed to choose next branch.
2. Filter by source, severity, timestamp, correlation ID, and target. Preserve smallest relevant excerpt with command/source and exit status.
3. Correlate evidence with observed action or state transition. Repeated full dumps without new selector are not new evidence.
4. Redact secret and private data before transcript, report, provider call, or durable memory.

Report observed signal, missing signal, confidence, and next discriminating query.

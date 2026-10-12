# Observability and logs

Use for logs, traces, metrics, crash evidence, telemetry, and event correlation.

1. Define the time window, process/package, event, expected signal, and the evidence needed to choose the next branch before dumping anything.
2. Filter by source, severity, timestamp, correlation ID, and target: `logcat -d -v threadtime -t 300`, narrow further with `--pid $(pidof <pkg>)`; crash buffer `-b crash`; multiple buffers `-b all`.
3. Preserve the smallest relevant excerpt with its command, source, and exit status. Repeated full dumps without a new selector are not new evidence.
4. Correlate the excerpt with an observed action or state transition; a timestamp alone proves nothing.
5. Redact secrets and private data before they enter the transcript, a report, a provider call, or durable memory.

## Report
- Observed signal, missing signal, confidence, next discriminating query.

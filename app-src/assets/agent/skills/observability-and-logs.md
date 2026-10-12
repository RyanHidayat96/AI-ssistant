# Observability and logs

Use for logs, traces, metrics, crash evidence, telemetry, and event correlation.

1. Define the time window, process/package, event, expected signal, and the evidence needed to choose the next branch before dumping anything.
2. Filter by source, severity, timestamp, correlation ID, and target: `logcat -d -v threadtime -t 300`, narrow further with `--pid $(pidof <pkg>)`; crash buffer `-b crash`; multiple buffers `-b all`; per-tag `-s <TAG>`.
3. Preserve the smallest relevant excerpt with its command, source, and exit status. Repeated full dumps without a new selector are not new evidence.
4. Correlate the excerpt with an observed action or state transition; a timestamp alone proves nothing.
5. Redact secrets and private data before they enter the transcript, a report, a provider call, or durable memory. Mask in the same command that prints (`sed` the value).
6. Sources beyond logcat that answer Android questions: `dumpsys dropbox --print` (system crash reports), `/data/anr/` (ANR traces), `/data/tombstones/` (native crashes), `dumpsys activity exit-info <pkg>` (why a process died), `dmesg` (kernel-level denials), `/sys/fs/selinux/`-driven `logcat | grep avc` (SELinux denials), and a module's own `/data/adb/modules/*/` scripts.
7. Live monitoring must be bounded: `logcat -d` for a snapshot, `timeout N logcat | grep --line-buffered <pattern>` for a windowed capture, and never an unbounded follow that holds the model turn.
8. When the interesting event is rare, reproduce it while capturing, then stop the capture immediately - the log you keep should be the log you can cite.

## Report
- Observed signal, missing signal, confidence, decisive excerpt with its command, next discriminating query.

# Performance and resources

Use for latency, CPU, memory, battery, storage, thermal, throughput, or responsiveness problems.

1. Define the operation, workload, baseline, target metric, device state, timestamp, and success threshold before measuring.
2. Measure one resource at a time: CPU (`dumpsys cpuinfo`, `top -n 1`), memory (`dumpsys meminfo <pkg>`, `/proc/meminfo`, `dumpsys meminfo --oom`), I/O and storage (`df -h`, `/proc/<pid>/io`, `iostat` when available), battery/thermal (`dumpsys battery`, `dumpsys thermalservice`, `/sys/class/thermal/`), wakeups (`dumpsys batterystats --charged <pkg>`), network (`dumpsys netstats detail`).
3. Separate warm-up, network, I/O, rendering, scheduling, and computation effects. Change one variable, rerun the same workload, and compare a repeated sample or distribution - not one lucky run.
4. Timing method matters: measure the app's own reported time when it has one, otherwise bracket the operation with `date +%s%N` at both ends of the exact same command pair, and repeat. On-device `time` is toybox-limited; prefer explicit timestamps.
5. For latency inside a process, the useful evidence is a trace: `atrace`/`perfetto` (where available), the app's own logs with timestamps, or `/proc/<pid>/stack` when it is stuck rather than slow.
6. Resource ceilings are real: a decode/decompile that needs 2 GB will be killed on a 6 GB device before it fails cleanly. Recognise OOM-kill evidence (`dumpsys activity exit-info`, `lowmemorykiller` lines) and move the work to a host instead of retrying on-device.
7. Preserve the raw metric source and note the tradeoff involved: memory vs latency, battery vs reliability, throughput vs quality.
8. Stop when the requested threshold or the decision tradeoff is demonstrated.

## Report
- Before/after measurement, sampling method, confidence, the command that produced the numbers, and the ceiling hit if any.

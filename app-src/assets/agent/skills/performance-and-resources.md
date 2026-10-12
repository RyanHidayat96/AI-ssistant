# Performance and resources

Use for latency, CPU, memory, battery, storage, thermal, throughput, or responsiveness problems.

1. Define the operation, workload, baseline, target metric, device state, timestamp, and success threshold before measuring.
2. Measure one resource at a time: CPU (`dumpsys cpuinfo`, `top -n 1`), memory (`dumpsys meminfo <pkg>`, `/proc/meminfo`), I/O and storage (`df -h`, `iostat` when available), battery/thermal (`dumpsys battery`, `dumpsys thermalservice` when available).
3. Separate warm-up, network, I/O, rendering, scheduling, and computation effects. Change one variable, rerun the same workload, and compare a repeated sample or distribution — not one lucky run.
4. Preserve the raw metric source and note the tradeoff involved: memory vs latency, battery vs reliability, throughput vs quality.
5. Stop when the requested threshold or the decision tradeoff is demonstrated.

## Report
- Before/after measurement, sampling method, confidence, and the artifact or command that produced the numbers.

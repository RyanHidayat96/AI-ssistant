# Evasion and resilience

Use when a defence removes your access: AV/EDR, WAF, AMSI, ETW, sandbox, ban, kill-switch, or a deleted account.

## Host defenses (Windows/macOS/Linux targets you are handling)
- AMSI: the scan happens in-process through a DLL the process loads; documented routes are unload/patch the provider in the current process or move to a language/loader that does not trigger it (unmanaged, raw syscalls, signed interpreter options). Verify with a known-flagged string before and after.
- ETW: providers feed telemetry; documented routes are stopping/patching the provider in-process. Ask what the target actually collects before spending steps on it.
- EDR userland hooks: hooks live in `ntdll` inside your process; fresh copies of the DLL (from disk or the known-DLLs section) or direct syscalls sidestep userland hooks. Kernel callbacks and PPL-protected processes are a different, kernel-level class - state that boundary instead of pretending otherwise.
- AV on-disk: static signatures versus heuristics versus on-execution; encryption/loader staging changes the first, execution behaviour changes the second. Prove with a controlled execution in the target environment, not with a host-side scan.
- Sandbox evasion: the goal is the same artefact passing on the target; use environment checks the target cannot easily fake (hardware, neighbours, interaction) and log which check proved the environment was real.

## Web/API defenses
- WAF: identify the vendor from headers/cookies, then test the documented evasion classes - comment/whitespace injection in SQL, alternate encodings, HTTP parameter pollution, chunked and duplicated headers, content-type switching, unicode/overlong forms, path normalisation differences.
- Origin/CSRF/SSRF guards: check which layer enforces (browser, app, edge, backend) before crafting; a bypass at the edge with no backend effect is not a finding.
- Ban/rate: keep identity material so a block is reversible (see fingerprinting-and-profiling); a banned identity is a lost route, not a lost target.

## Access resilience
- Persistence on a host you are ordered to control: account, service, scheduled task, key, or web shell - each visible to a defender, so record what you installed and how to remove it.
- Watchdog thinking: if your own tool dies, what restarts it, and what tells you it died? Prefer a supervisor with a log over a blind loop.
- Dead-man switch on bans: keep the evidence that justifies the work outside the banning party's reach before you start (see risk-and-rollback).

## Report
- Defense identified, route attempted, proof of effect on the target, boundary that is kernel/server-side, rollback/removal path.

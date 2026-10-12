# Evidence report

Use when closing diagnosis, repair, research, or multi-step execution.

1. Separate the requested outcome, actions taken, directly observed evidence, inference, verification, uncertainty, and remaining work.
2. Quote only the shortest decisive command result, UI state, artefact metadata, or source reference; never paste raw long logs.
3. State whether the outcome is verified, partial, blocked, or unverified; a command exit code is not outcome proof.
4. For partial work, name the attempts, the exact blocker, the minimum missing requirement, and one resume check.
5. Use mobile-readable bullets; preserve evidence IDs or paths so the result can be audited later.
6. Label each claim's source: observed now, observed earlier (with timestamp), or inferred - the reader must be able to tell them apart.
7. Keep the evidence chain reproducible: for each decisive claim, the report should let a reader re-run one command (or open one artefact) and see the same fact.
8. Offensive/ordered work: the evidence pack is request/response or before/after state, target identity (host, package, hash), timestamp, and the effect observed - a scanner's summary line is not evidence.
9. Do not soften a finished result into a recommendation, and do not upgrade an inference into a finding: grade the claim exactly as the evidence supports.

## Report
- Status line first, then What changed / Verified / Evidence / Remaining / Next, with artefact paths and hashes where they exist.

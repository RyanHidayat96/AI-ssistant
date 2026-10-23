# Code review

Use when reviewing code changes, pull requests, patches, or diffs before merge or release.

## Review discipline

Inspect the requested target directly and identify concrete regressions that the author would fix. Do not make drive-by edits, reformat unrelated code, or create commits during review.

1. Establish scope: read applicable project instructions and coding conventions (`AGENTS.md`, README, linter configs).
2. Compute comparison baseline:
   - For a feature branch, compare changes that would actually merge rather than diffing against a stale branch tip. Run `git merge-base HEAD <target-ref>`, then inspect `git diff <merge-base-sha>`.
   - If upstream is ahead, resolve against the configured upstream remote.
3. Inspect surrounding context: read enough surrounding lines and caller sites to understand data flow, boundary conditions, and state lifecycles.
4. Verify against call sites and tests: trace changed functions to their invocations across the codebase to confirm if assumptions hold.
5. Continue through the whole diff after finding the first issue; do not stop at a single defect.

## 5-point threshold for actionable issues

Flag a finding only when all five criteria are met:
1. Meaningful impact: affects correctness, security, performance, data integrity, or maintainability.
2. Discrete and actionable: can be fixed with a specific, identifiable code change.
3. Introduced by this change: not pre-existing debt or unrelated historical quirks.
4. Demonstrable scenario: the failing condition or broken call path can be demonstrated from the code.
5. Author would fix: a careful senior engineer would agree it is a defect, not a matter of personal taste.

## Report format

Lead with an executive summary: change scope, overall verdict, and critical risk areas. For each finding, provide:
- `Location`: `path/to/file:line` (clickable reference)
- `Severity`: Critical (crash/corruption/exploit), Major (logic flaw/leak), or Minor (maintainability defect)
- `Scenario`: concrete failure path or edge case that triggers the problem
- `Recommendation`: surgical code fix or pattern to resolve it

Omit cosmetic nitpicking, stylistic preferences, and speculative concerns that cannot be demonstrated.

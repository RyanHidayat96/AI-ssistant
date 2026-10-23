# Skill creator

Use when designing, writing, refining, or auditing modular skills for the agent runtime.

## Core principles

1. Assume the model is capable: include only information that changes decisions or prevents real failure modes. Omit generic programming tutorials, boilerplate explanations, and speculative edge cases that do not clarify the workflow.
2. Preserve user intent and scope: a skill supports the requested task; it must not redirect the user to a different toolchain, expand requirements, modify unrelated configuration, or introduce unprompted gates. Never turn a single past failure or personal preference into an absolute universal rule.
3. Match specificity to risk:
   - For open-ended work: describe the desired outcome and relevant decision criteria.
   - For workflows with a preferred shape: provide clear examples or configurable command patterns.
   - For fragile or destructive workflows: use deterministic sequences, verified parameters, and strict preconditions where deviation causes concrete failure.
4. Progressive disclosure: keep shared purpose, essential workflow, and key constraints in `SKILL.md`. Place large reference schemas, command dictionaries, and detailed templates in supporting documentation and load them on demand.
5. Cheap and precise discovery: keep catalog descriptions self-contained within the first 60 characters so task routing can match without reading full guide bodies. Avoid greedy catch-all keywords that attract unrelated tasks.

## Anatomy of a skill

- Purpose and Trigger: one-line summary of when to use this skill and what decision it resolves.
- Operating Workflow: numbered sequential phases (baseline -> prepare -> execute -> verify).
- Non-obvious Operational Invariants: platform traps, tool quirks, escaping rules, and root causes learned from real execution.
- Verification Contract: direct checks that prove the outcome was achieved independently of exit codes.
- Failure Recovery: specific alternative routes when the primary method fails.

## Skill validation

Test every new or patched skill against real task prompts:
1. Positive probe: verify that tasks requiring this skill route to it immediately.
2. Negative probe: verify that unrelated tasks in adjacent domains do not accidentally trigger it.
3. Execution probe: verify that all commands, regexes, and paths match the real device environment.

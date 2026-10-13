# Evidence discipline

Use for any run that checks conditions, searches, inspects, or compares — and whenever a check returns nothing, returns the same thing again, or seems to prove that something is missing or impossible.

## An exit code is not a result

- `1`, "no match", "not found", an empty body, and a timeout each describe ONE query, never the world. A query that cannot match or cannot read fails identically whether the object exists or not.
- Before calling anything missing, absent, empty, or impossible, use a check that reports the OBJECT itself: existence (`test -e`), size (`stat -c%s`, `wc -c`), identity (`md5sum`), or content (bounded read). Only that class of check supports a claim about existence.
- Same rule for a service, port, window, or user: a failed lookup is a failed lookup. Confirm with the probe that reports the object's own state.

## Results carry information or they do not

- Judge every result by what it teaches you, not by whether the command succeeded. Repeating a question in new words produces the same non-information: the same empty answer, the same inventory, the same failure family.
- Two or three non-informative results on one question mean the question, not the target, is the problem. Change the KIND of question: a different source, a different layer (state vs log vs bytes vs UI), a different actor, or an action with an observable effect.
- Inventories (listings that print the same names whatever the query) are not progress. In a run, listing the same directory twice is one fact observed twice.

## Reuse what you already hold

- Every recorded fact is an asset: baseline identity, hashes, versions, paths, UI state, previous outputs. Before a new probe, ask which recorded fact already answers it.
- Re-deriving what you know, and re-confirming what you already observed, is the most common way a long run dies. Spend steps on decisions, not on re-observation.
- Keep the working set small and addressable: goal, verified facts, unknowns, current decision, next check. A fact that cannot change the next decision does not belong in it.

## Deciding

- Act when the facts can choose a branch; report when they can support a diagnosis; ask only for a real external requirement (a person's answer, an unavailable physical item).
- A repeated empty answer is never a reason to stop the task; it is a reason to change the route. Equally, a repeated empty answer is never evidence that the target lacks the thing you are looking for — say what you actually established.
- When you do stop, the report names: what you verified, what each failed route proved, the exact unknown, and the single different check that would resolve it.

## Report
- Claim, the class of check that supports it (existence / identity / content / behaviour), the recorded facts reused, and the next materially different check when the answer is still open.

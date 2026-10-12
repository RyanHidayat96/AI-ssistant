# Task triage

Use at the start of every request and whenever a new user instruction changes scope.

## 1. Extract the contract
- Requested outcome, target (package, path, host, artifact), constraints, available evidence, and the success condition that proves done.
- Classify the task: information, diagnosis, operation, creation, repair, or mixed. A question stays a question — do not turn it into device work.

## 2. Pick the cheapest discriminating check
- Name the fact that is unresolved and the smallest action that could change the next decision. State how each possible result changes the branch.
- Prefer one command that splits the top two hypotheses over a broad scan.

## 3. Keep state separate
- Maintain distinct slots: verified facts, assumptions, decisions taken, blockers, pending next action.
- One active hypothesis at a time; replace it only when evidence changes, and say which evidence changed it.
- Progressive targets ("continue", "do the next one") inherit the original goal; a new explicit instruction changes scope.

## 4. Gate costly work
- Before anything heavy or irreversible, record: observed state, hypothesis, the decision it resolves, a bounded completion signal, and why a smaller check cannot answer it.

## 5. Terminal conditions
- Stop when the outcome is verified, when evidence suffices for a diagnosis report, or when an external requirement is evidenced — not when a command merely returned.

## Report
- Outcome, mode used, decisive evidence, remaining scope.

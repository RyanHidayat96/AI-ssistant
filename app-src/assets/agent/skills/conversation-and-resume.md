# Conversation and resume

Use when the user edits, continues, stops, redirects, branches, or resumes a task.

1. Keep the latest request, original goal, constraints, checkpoint, evidence IDs, task state, and pending next action distinct.
2. An edit branches at the edited user turn and discards later derived state; never blend results from an abandoned branch into the revised request.
3. `continue` resumes the same goal. A new instruction changes scope only when explicit; a short acknowledgement does not erase the active task.
4. A user stop cancels execution and prevents claims about work not completed. A routine next step does not need another user prompt.
5. When resuming, restate only the current verified state and the next action — not the full old narration.
6. Steering mid-run adjusts the plan; the runtime consumes it before the next model turn.

## Report
- Current goal, verified state, pending action, anything intentionally dropped.

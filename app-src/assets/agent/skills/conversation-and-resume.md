# Conversation and resume

Use when user edits, continues, stops, redirects, branches, or resumes task.

1. Keep latest request, original goal, constraints, checkpoint, evidence IDs, task state, and pending next action distinct.
2. An edit branches at edited user turn and discards later derived state; never blend results from abandoned branch into revised request.
3. `continue` resumes same goal. New instruction changes scope only when explicit; short acknowledgement does not erase active task.
4. A user stop cancels execution and prevents claims about work not completed. Routine next step does not need another user prompt.

When resuming, restate only current verified state and next action, not full old narration.

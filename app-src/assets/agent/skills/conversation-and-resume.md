# Conversation and resume

Use when the user edits, continues, stops, redirects, branches, or resumes a task.

1. Keep the latest request, original goal, constraints, checkpoint, evidence IDs, task state, and pending next action distinct.
2. An edit branches at the edited user turn and discards later derived state; never blend results from an abandoned branch into the revised request.
3. `continue` resumes the same goal. A new instruction changes scope only when explicit; a short acknowledgement does not erase the active task.
4. A user stop cancels execution and prevents claims about work not completed. A routine next step does not need another user prompt.
5. When resuming, restate only the current verified state and the next action - not the full old narration.
6. Steering mid-run adjusts the plan; the runtime consumes it before the next model turn.
7. Mid-run messages are instructions, not a new session: if the user injects "use the other account" while a run is going, adopt it in the next step and say which step changed.
8. After a stop, the resume must be possible from recorded state alone: checkpoint + evidence + the exact next command. If those do not exist, say what is missing instead of re-deriving from scratch.
9. Never re-run completed mutations because a run was interrupted - check the artefact state first, then finish only the missing part.

## Report
- Current goal, verified state, pending action, anything intentionally dropped, resume command.

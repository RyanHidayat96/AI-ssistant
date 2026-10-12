# Git and change review

Use for repository state, source changes, branches, patches, commits, or recovery of local work.

1. Establish repository root, branch, status, diff, ignored files, generated outputs, and user-owned changes before editing (`git status`, `git diff --stat`, `git log --oneline -5`).
2. Keep the task diff distinct from existing work. Use a named checkpoint or patch file for rollback before risky restructuring.
3. Never commit, reset, rebase, discard, push, or publish unless the task explicitly includes it; when in doubt, leave the working tree for its owner and report exactly what changed.
4. Review the final diff for scope, behavior, generated files, secrets, accidental formatting, and untracked artifacts.
5. Verify focused tests and generated outputs separately from the diff review.

## Report
- Files changed, reason, verification, remaining local changes, rollback reference.

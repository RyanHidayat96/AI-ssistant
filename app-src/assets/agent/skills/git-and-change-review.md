# Git and change review

Use for repository state, source changes, branches, patches, commits, or recovery of local work.

1. Establish repository root, branch, status, diff, ignored files, generated outputs, and user-owned changes before editing.
2. Keep task diff distinct from existing work. Use named checkpoint or patch for rollback before risky restructuring.
3. Review final diff for scope, behavior, generated files, secrets, accidental formatting, and untracked artifacts.
4. Verify focused tests and generated outputs separately. Do not imply commit, reset, rebase, discard, or publish unless task explicitly includes it.

Report files changed, reason, verification, remaining local changes, and rollback reference.

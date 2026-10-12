# Root shell

Use when outcome depends on Android system state, another process, protected path, or elevated execution context.

1. Establish effective UID, Android user/profile, target process, mount namespace, SELinux state, and exact path before interpreting a permission failure.
2. Separate shell visibility from target-process visibility. Compare namespaces only when that difference can change decision.
3. Read smallest current state first. For mutations, record original value/path, make one bounded change, and retain rollback command or backup where practical.
4. Verify from independent view: intended process, package, path, or user-visible result. Exit code alone is insufficient.

Stop when root context cannot distinguish another hypothesis. Report observed context, remaining boundary, and next discriminating check.

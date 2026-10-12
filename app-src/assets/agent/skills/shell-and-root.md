# Shell and root

Use for shell-driven work across ordinary Android shell, Termux, and root-manager contexts.

1. Detect effective UID, root manager, shell, mount namespace, SELinux mode, Android user, PATH, and runtime libraries.
2. Quote paths, use explicit working directory, bound output, and make reruns idempotent or safely detectable.
3. Keep session artifacts distinct from shared tools. Record command, exit status, relevant output, and affected path.
4. Verify mutations from independent process, package, or filesystem view; do not assume one root manager or path model.

For failure, classify command syntax, missing runtime, permission, namespace, resource, or target-state before retrying.

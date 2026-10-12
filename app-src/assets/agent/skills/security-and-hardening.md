# Security and hardening

Use for security posture review, configuration hardening, secret exposure, permission analysis, or remediation.

1. Define the asset, current threat model, scope, observable success condition, and evidence retention before changing state.
2. Start with the smallest configuration, permission, log, version, or behaviour check that distinguishes a finding from an assumption.
3. Minimize sensitive output and preserve decisive evidence. Separate finding, precondition, impact, and verification state.
4. Apply a focused hardening change with rollback, then run a regression check for the affected behaviour and exposure.
5. Reproduce a suspected exposure with the minimum necessary proof and redact what is not required to demonstrate it.
6. Distinguish a configuration weakness from an exploitability claim; only demonstrated impact supports the latter.

## Review checklist that actually finds things
- Secrets in reachable places: app prefs, build outputs, repo history (`git log -p -- <path>`, `git grep`), CI configs, Docker layers, logs, crash dumps, backups, and shared scratch directories.
- Permission surface: exported activities/services/receivers/providers, `android:debuggable`, `allowBackup`, cleartext traffic, weak file modes, and AppOps grants.
- Storage: world-readable files (`ls -l` under app dirs), unencrypted DBs, keystores with weak protection, backups left on shared storage.
- Transport: certificate pinning presence/absence, custom trust managers, HTTP endpoints, and credentials in URLs.
- Local attack surface on a rooted device: which apps hold root, what modules run at boot, what listens on a port, and what a deny-list does and does not hide.
- Hardening levers on this platform are the root manager's own (deny-list, mount namespace, module scope) plus app-level changes; say which layer you changed.

## Report
- Finding, precondition, impact, evidence (with path), remediation applied, verification, rollback, residual exposure.

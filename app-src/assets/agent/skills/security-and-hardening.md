# Security and hardening

Use for security posture review, configuration hardening, secret exposure, permission analysis, or remediation.

1. Define the asset, current threat model, scope, observable success condition, and evidence retention before changing state.
2. Start with the smallest configuration, permission, log, version, or behavior check that distinguishes a finding from an assumption.
3. Minimize sensitive output and preserve decisive evidence. Separate finding, precondition, impact, and verification state.
4. Apply a focused hardening change with rollback, then run a regression check for the affected behavior and exposure.
5. Reproduce a suspected exposure with the minimum necessary proof and redact what is not required to demonstrate it.
6. Distinguish a configuration weakness from an exploitability claim; only demonstrated impact supports the latter.

## Report
- Impact, confidence, affected surface, remediation, verification, rollback location.

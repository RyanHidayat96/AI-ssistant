# Offensive cloud

Use for cloud, container, VPS, or hosted-service operations the order names.

## Enumerate before touching
- Identity and permissions come first: whoami/whoami-equivalents, role metadata endpoints, environment variables, CLI profiles, kubeconfig, mounted service-account tokens.
- Public surface: object storage naming (`<bucket>.s3.<region>.amazonaws.com`), metadata endpoints (169.254.169.254), exposed dashboards, CI runners, and DNS.
- Record the account/tenant boundary in every command; a change in the wrong tenant is an incident.

## Access paths worth checking
- Over-permissive object storage (list -> read -> write -> policy), tokens in build logs, repos, images, or env dumps.
- Metadata service reachable from a workload (SSRF -> role creds), then enumerate what the role can do rather than assuming admin.
- Container escape: privileged flags, host mounts (`/var/run/docker.sock`, `/proc`), capabilities, shared namespaces - each has a different proof.
- Fleet control: Kubernetes API from a pod token, kubelet read-only port, exposed etcd, CI runner registration tokens.

## Impact and restraint
- Prove with a read, escalate with the smallest write, and stop at the boundary the order names. If the order says "get in", getting in plus a shell is the deliverable; total destruction is not implied and usually destroys the evidence.
- Always record the exact API/CLI call and response that proves the effect, plus a revoke/restore route (key rotation, policy revert, artefact deletion).

## Report
- Entry path, identity used, effect proven, blast radius, restore route, evidence path.

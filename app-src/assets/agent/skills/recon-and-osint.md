# Recon and OSINT

Use before any action whose success depends on knowing the target's real shape.

## Target classes
- Host/domain: DNS (A/AAAA/MX/TXT/NS, zone transfer attempt), certificates (CT logs -> subdomains), ASN/range, reverse DNS, history (Wayback/CDX), tech fingerprint from headers and error pages.
- Person/org: public profiles, usernames across platforms, email format, phone, employer, roles, schedules, leaked-corpus presence (only where the order covers it).
- Mobile app: package ids, fitness/theme category, permissions, signer history, embedded hosts and keys, store metadata.
- Cloud/tenant: tenant name, SSO endpoints, object storage names, CI endpoints, exposed dashboards.
- Physical: address, access hours, staff patterns, delivery routes.

## Collection discipline
- Query one source per decision; record source URL/name, timestamp, and the exact fact extracted. A remembered "fact" is a lead, never evidence.
- Prefer primary sources (CT logs, DNS, the target's own endpoints) over aggregators; aggregators are for pivoting, not proof.
- Passive first: CT logs, DNS history, caches, public archives. Active probing (port scan, directory brute) only after the order names the target and only as bounded as the decision needs.
- Deduplicate into one working set (a TSV in `$WD`): asset, type, source, first seen, confidence, next action.

## From candidates to targets
- A recon result is a candidate, not a stop. Rank candidates by (a) likelihood of the ordered outcome, (b) cost of the check, then execute the top one.
- Pivot on every concrete artefact you obtain: a token, an internal hostname, a key, a repo url, a CI job id. Each is a new target.
- Keep an asset list that survives the session: it is the input to the next run and the evidence that the target set was correct.

## Report
- Asset list path, sources with timestamps, candidates chosen and why, the next executable check per candidate.

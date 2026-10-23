# Deep research

Use for multi-pass, source-backed investigations, competitive surveys, technical architecture evaluations, and reconciling conflicting claims.

## Scope contract

Before starting deep research, establish:
1. Decision question: the exact problem or architectural decision this research supports.
2. Audience and expertise: who will evaluate the report and what domain background they possess.
3. Constraints and bounds: time period, geographic scope, technical stack version, exclusions.
4. Evidence standard: requirement for primary documentation, RFC specifications, official source code, or direct measurement.
5. Success criteria: what constitutes an actionable, complete answer.

## Two-pass discovery method

### Pass 1: Broad mapping
- Scan across diverse source classes (official documentation, source code repositories, technical standards, community Q&A).
- Identify key terminology, claim families, major architectural alternatives, and known trade-offs.
- Build a Gap & Contradiction List: note where sources conflict, where version discrepancies exist, and where data is missing.

### Pass 2: Targeted follow-up
- Focus searches specifically on the items in the Gap & Contradiction List.
- Seek out authoritative primary evidence to resolve conflicting claims.
- Track version recency: verify whether older recommendations have been deprecated by newer software releases.

## Diminishing-return stopping rule

Stop research passes when a new search query returns predominantly known evidence, duplicates already-recorded facts, or yields only weaker secondary commentary. Pivot immediately to synthesis and artifact production.

## Claim-to-source ledger

Every substantive factual claim must be backed by a clear citation in the final deliverable:
- `Claim`: concise factual statement.
- `Source`: official title, author/organization, publication date, and exact URL.
- `Evidence tier`: Primary (spec/source code/official docs), Secondary (curated technical writeup), or Empirical (direct local measurement).
- `Status`: Verified, Contested (with conflicting source noted), or Inferred.

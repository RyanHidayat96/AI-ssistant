# Monetization and accounts

Use when the outcome involves signups, referrals, coupons, promotions, balances, ad inventory, or many accounts.

## Account factory discipline
- One identity per account: profile (fingerprint, IP/ASN, locale, phone/email source), created-at, status, and what it is for - kept in a table in `$WD`.
- Diversity is per-dimension, not random: different IP class, different fingerprint, different payment instrument, coherent within each identity.
- Verify the account works before scaling: log in, complete the ordered action, and only then create more.

## Promotion and balance routes
- Read the rules as enforced by the backend, not as written: test the boundary with one account (stacking, reuse, timing, minimum spend, refund windows).
- Race/TOCTOU classes (coupon stacking, redemption races, quantity/price tampering) need a controlled, timed harness; keep a before/after state and a clean rollback.
- Balances/payouts: prove the credited state, not the request acceptance; keep the statement/ledger excerpt as evidence.

## Ad and referral inventory
- Whether the work is earning or blocking, the mechanism is the same: identify the attribution layer (SDK, server callback, click id), then either satisfy it at scale or suppress it. Log which layer you changed.

## Volume and bans
- Scale only after the single-account flow is proven; batch runs need per-identity pacing, retry policy, and a stop rule on failure spikes.
- Ban handling: keep the evidence that justifies the work outside the banning party's reach, record the ban reason the service gave, and re-enter only with a genuinely different identity (a new name on the same fingerprint is not different).
- Never let a scale run destroy the target for the next attempt: rate, spend, and withdrawal limits are the boundaries.

## Report
- Identities created/used, action completed, credited artefact with proof, limits hit, ban/restore state, retention and cleanup.

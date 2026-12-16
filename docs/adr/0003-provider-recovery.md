# ADR-0003: Provider Recovery, Cooldown Persistence, and Outage Classification

## Status
Accepted

## Context
Upstream LLM providers experience rate limits (HTTP 429), gateway overloads (HTTP 503), timeouts (HTTP 408), and transient network outages (DNS/TLS/socket). Without persistent tracking, app restarts can turn a rate limit into a request storm.

## Decision
- Classify DNS/TLS outages, HTTP 401/403, 408, 429, 5xx, stream corruption, context limits, and output limits in `aissistant-platform` (`ProviderRetryPolicy` facade).
- Support HTTP-date and body `Retry-After` parsing with bounded exponential backoff and jitter.
- Persist provider cooldown timestamps and streaks in `ProviderCooldownStore` across process recreation.
- Never discard task conversation state on provider failure.

## Consequences
- Cooldowns survive process death, preventing API bans.
- Providers recover with controlled probe timing instead of parallel request churn.

## Evidence
- Unit test: `ProviderRecoveryTest`

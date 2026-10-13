# Provider request recovery

AI-ssistant applies the recovery patterns inspected in the locally installed Hermes source
(agent/retry_utils.py, agent/turn_recovery.py, and agent/fallback_cooldown.py).
The implementation is independent Java code with no Hermes dependency.

## Request lifecycle

AiClient.complete owns the retry loop. One completion has at most three HTTP attempts
(initial request plus two retries), including a compatibility retry for a rejected optional
request parameter. No recursive completion calls are used. The caller can separately retry
once after removing rejected image input, or select another enabled model from the same
configured provider when connection fallback is enabled.

Errors are classified before recovery:

- Temporary rate limits retry with an explicit countdown.
- Overload/server errors and unstarted connection resets receive bounded backoff.
- Authentication, exhausted billing balance, and oversized context do not consume automatic retries.
- Partial streamed text/tool calls are never replayed automatically.
- A silent connection retains the existing 20-second timeout, or 5 seconds when model fallback is enabled.

Retry-After accepts seconds (including decimals) and HTTP dates. Explicit delay hints in
error bodies are also recognized. Without a hint, the first rate-limit wait is 20 seconds.
Repeated rate limits double the delay with up to 25% jitter, capped at 10 minutes.
A server hint longer than 10 minutes is retained as a cooldown and ends the automatic attempt;
the client never shortens that hint and retries early.

## Durable cooldown and provider boundary

Cooldown deadline and consecutive failure count live in private preferences through
ProviderCooldownStore. They are recorded before waiting, including the final rejected
attempt, and survive Stop, Activity recreation, and process restart. Successful completion
clears them; mere expiry does not erase the failure streak.

The key is a SHA-256 digest of normalized endpoint plus credential. Different model cards
using that endpoint and credential share the cooldown. A new credential gets a separate key.
The preference key contains neither the raw URL nor the API key.

Automatic model fallback stays inside the original configured provider. Provider throttling,
billing/authentication failures, and context-size errors do not rotate through its model cards.
No fallback sends the conversation to a different provider.

Waiting appears in the working status with a live countdown. Starting the next request
clears the retry status. Stop interrupts waiting without discarding cooldown or conversation.
An old request watchdog cannot disconnect a later request.

## Verification

tests/run-reliability.ps1 includes ProviderRecoveryTest, which runs against local mock HTTP
servers. It covers 429 recovery and exhaustion, durable cooldown, cancellation, compatibility
retry budgets, HTTP-200 error envelopes, 503 delay hints, partial streams, and watchdog ownership.
No real provider credentials or paid requests are required. Device UI/provider behavior still
requires a deployed-device check.

# Provider request recovery

AI-ssistant applies the recovery patterns inspected in the locally installed Hermes source
(agent/retry_utils.py, agent/turn_recovery.py, and agent/fallback_cooldown.py).
The implementation is independent Java code with no Hermes dependency.

## Request lifecycle

AiClient.complete owns the retry loop. One completion has at most three HTTP attempts
(initial request plus two retries), including request-shape recovery for rejected optional
parameters or rejected image content. No caller performs a second completion retry after
AiClient returns. Another enabled model can be selected only from the same configured provider
when connection fallback is enabled.

Errors are classified before recovery:

- Account rate limits create a durable provider cooldown and do not issue another request while it is active.
- Upstream overload/server errors and unstarted connection resets receive bounded backoff.
- Authentication, exhausted billing balance, and oversized context do not consume automatic retries.
- Partial streamed text/tool calls are never replayed automatically.
- A silent connection retains the existing 20-second timeout, or 5 seconds when model fallback is enabled.

Retry-After accepts seconds (including decimals) and HTTP dates. Explicit delay hints in
error bodies are also recognized. An account limit starts a persistent cooldown at 60 seconds,
then doubles through 2 minutes, 4 minutes, and onward to a four-hour calculated cap. Each
unhinted cooldown includes up to 25% jitter, including the first one. A provider hint can extend
the deadline. Ordinary transport waits stop at 20 seconds. One account-rate-limit cooldown of up
to two minutes stays in the same completion, then retries the exact same provider and request
once. Stop cancels this wait. A second account rate limit, a longer server deadline, or a partial
stream stops the current request path while retaining the durable cooldown and conversation.

## Durable cooldown and provider boundary

Cooldown deadline and consecutive account-limit count live in private preferences through
ProviderCooldownStore. They are recorded before waiting and survive Stop, Activity recreation,
and process restart. Successful completion clears them; mere expiry does not erase the failure
streak. Overload and transport failures do not create a durable account cooldown.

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
servers. It covers account-limit cooldown persistence, account versus upstream-overload routing,
cancellation, shared compatibility/image retry budgets, HTTP-200 error envelopes, 503 delay hints,
partial streams, and watchdog ownership.
No real provider credentials or paid requests are required. Device UI/provider behavior still
requires a deployed-device check.

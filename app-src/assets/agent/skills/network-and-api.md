# Network and API

Use for provider, HTTP, protocol, connectivity, or remote-service failures.

1. Confirm base URL, method, request shape, authentication form, DNS, TLS, status, headers, timeout, and response schema separately — each failure class needs a different fix.
2. Redact keys and personal data from command previews, progress, evidence, and durable memory.
3. Use one minimal request, classify the result, then change one variable: `curl -sS -m 30 -D- -o /dev/null <url>` separates reachability from payload; `-w '%{http_code} %{time_total}'` gives timing and status.
4. Distinguish client error, network, credential, quota, provider, and server failure. HTTP 403 with a model list often means account/model entitlement, not bad syntax; 400 usually means schema.
5. Preserve correlation ID, timestamp, status, bounded response excerpt, and the retry/fallback decision.
6. Timeout, empty body, or transport success is not application success — verify the expected semantic response.

## Report
- Endpoint, request shape, status, decisive excerpt, diagnosis, next step.

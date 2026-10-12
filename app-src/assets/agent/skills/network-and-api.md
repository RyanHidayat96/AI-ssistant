# Network and API

Use for provider, HTTP, protocol, connectivity, or remote-service failures.

1. Confirm base URL, method, request shape, authentication form, DNS, TLS, status, headers, timeout, and response schema separately - each failure class needs a different fix.
2. Redact keys and personal data from command previews, progress, evidence, and durable memory.
3. Use one minimal request, classify the result, then change one variable: `curl -sS -m 30 -D- -o /dev/null <url>` separates reachability from payload; `-w '%{http_code} %{time_total}'` gives timing and status.
4. Distinguish client error, network, credential, quota, provider, and server failure. HTTP 403 with a model list often means account/model entitlement, not bad syntax; 400 usually means schema (an unknown field is the most common single cause); 401 is the credential; 429 is the budget.
5. Preserve correlation ID, timestamp, status, bounded response excerpt, and the retry/fallback decision.
6. Timeout, empty body, or transport success is not application success - verify the expected semantic response.
7. Reproduce the client's exact request when diagnosing a 4xx: build the same body shape (same fields, same nesting) and bisect by dropping one optional field at a time. That is the difference between "the API rejects us" and "the API rejects field X".
8. Streaming: a stream that opens and then dies is not a schema error; check the terminator (`data: [DONE]`), the last complete chunk, and whether the server ignored the stream flag entirely (a JSON body where SSE was expected).
9. Environment mismatches that look like app bugs: proxy/VPN on the device, private DNS resolvers, IPv6-only paths, and captive portals. Verify with one raw request before touching the app.

## Report
- Endpoint, request shape, status, decisive excerpt, diagnosis, retry/fallback decision, next step.

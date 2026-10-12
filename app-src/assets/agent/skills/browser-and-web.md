# Browser and web

Use for website navigation, forms, downloads, uploads, redirects, browser state, or web-flow diagnosis.

1. Identify the origin, current URL, page state, login/session state, intended outcome, and the expected final URL or artifact.
2. Prefer semantic controls and stable selectors. Capture state after each transition; do not infer form submission from a click dispatch.
3. Keep downloads in the session workspace and verify filename, source URL, size, type, and content hash when relevant.
4. Separate hypotheses: rendering, account/session, browser storage (cookies/localStorage), network, and server failure.
5. For a login or checkout form, use the vault flow for credentials; never type a password or one-time code from the conversation.
6. When a page blocks scripted access, check the raw HTTP response first (`curl -sS -D- <url> -o /dev/null`) before changing the browser side — the difference between a 403 body and a JS-driven block decides the next route.

## Report
- Final page/artifact evidence, current URL/state, and the exact transition that remains unresolved.

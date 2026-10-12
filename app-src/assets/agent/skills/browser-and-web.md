# Browser and web

Use for website navigation, forms, downloads, uploads, redirects, browser state, or web-flow diagnosis.

1. Identify the origin, current URL, page state, login/session state, intended outcome, and the expected final URL or artefact.
2. Prefer semantic controls and stable selectors. Capture state after each transition; do not infer form submission from a click dispatch.
3. Keep downloads in the session workspace and verify filename, source URL, size, type, and content hash when relevant.
4. Separate hypotheses: rendering, account/session, browser storage (cookies/localStorage), network, and server failure.
5. For a login or checkout form, use the vault flow for credentials; never type a password or one-time code from the conversation.
6. When a page blocks scripted access, check the raw HTTP response first (`curl -sS -D- <url> -o /dev/null`) before changing the browser side - the difference between a 403 body and a JS-driven block decides the next route.

## Reading and driving a page without vision
- Text-first extraction: get the rendered DOM as text (page source after JS, `innerText`, or an accessibility tree) and search it; screenshots are evidence, not the primary interface.
- Stable selectors in order of preference: `id`, `name`, `data-*` attributes, label text, role+accessible name, then CSS paths, and coordinates last.
- Wait for CONDITIONS, not seconds: a node that appears only after the transition is the proof the transition happened. Fixed sleeps are the main cause of flaky automation.
- Frames and shadow DOM: a missing element is usually a frame or a shadow root, not a missing page. Check both before concluding the selector is wrong.
- SPA targets: the URL does not change with the view, so route state lives in the DOM and in `history.state`; navigate with the UI or with the app's own navigation API instead of assuming a fresh document.

## Blocked or defended pages
- Classify the block: HTTP status, challenge header/cookie (WAF/CDN vendor), a JS challenge that resolves after a few seconds, a hard IP ban, or a login wall. See captcha-and-bot-defense for the defeat routes.
- Session material is the asset: cookies, storage state, and refresh tokens belong in `$WD`, reusable for the rest of the task; a session you let expire costs a fresh login.
- Downloads that never start are usually a JS-driven URL or a POST: capture the real request (devtools protocol, or the page's own network calls) instead of re-clicking.

## Using a browser you do not own
- For an app's embedded WebView/Chrome Custom Tab, the page is still reachable via the same URL and session; the app's own cookies may be the login, so check app data before re-authenticating.
- A remote/headless browser on a host you control is the right tool for heavy scraping; the device is for sessions the device legitimately has.

## Report
- Final page/artefact evidence, current URL/state, cookies/session retained, the exact transition that remains unresolved.

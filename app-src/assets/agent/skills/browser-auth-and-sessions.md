# Browser auth and sessions

Use when a web automation task must authenticate, navigate credential gates, maintain sessions, or recover persistent tokens.

## Credential isolation

1. Never leak credentials into transcript: passwords, session tokens, OTP codes, and private keys must never appear in raw model messages, command strings, or terminal logs.
2. Dedicated entry: use platform vault or masked input tools when entering credentials into target pages. Never ask the user to paste passwords directly into the chat conversation.
3. Form classification:
   - Auto-submitting forms: single-field username/password forms that submit automatically upon pressing Enter or filling the field.
   - Explicit submission: forms requiring a separate click on a visible submit, login, or continue button. Verify button presence before dispatching submit events.

## Session lifecycle

1. Pre-login state retention: before beginning an authentication flow, record the target site's canonical origin or intended post-login destination URL.
2. Sign-in verification:
   - Do not assume login succeeded based on a 200 HTTP response or button click.
   - Navigate to the canonical destination URL and check for authenticated DOM markers: user profile avatar, account dashboard, session cookie set, or absence of login buttons.
3. Session persistence:
   - Export active session cookies and local storage tokens to a protected workspace file (`$WD/.session_cookies.json`) with restricted permissions (chmod 600).
   - For subsequent requests or browser sessions on the same origin, pre-load the stored session to avoid repeated login interactions.
4. Recovery from session revocation:
   - If a page redirects to a login gate or returns 401/403, verify if the session expired.
   - Check if a refresh token endpoint is available before prompting for a full credential re-entry.

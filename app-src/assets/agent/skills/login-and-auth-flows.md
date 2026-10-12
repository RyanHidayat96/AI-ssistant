# Login and auth flows

Use whenever a task must get past a login, signup, 2FA, consent, or session gate.

## Build the flow map first
- Identify the auth stack from the client: OAuth/OIDC (`authorize`, `token`, `refresh`), SAML, magic link, device code, password + TOTP, SMS OTP, passkey. The stack decides the bypass route.
- One request at a time: submit once, classify the response (200/302/401/403/429, error code, cookie set), then choose the next step.

## Bypass classes (cheapest first)
1. Automated legitimate flow: replay the real endpoints with a scripted client (curl/python), handle CSRF tokens and cookie jars properly. Most "blocked" logins are just a naive client.
2. Session reuse: capture a valid session once (browser/app/device) and reuse cookies/tokens; refresh before expiry.
3. Rate/limit resistance: back off on 429 with the server's own `Retry-After`, rotate source only when the order allows it, keep one identity per attempt when lockout policy is unknown.
4. MFA: check whether the second factor is enforced on every route (API, web, mobile), whether a trusted-device cookie exists, whether backup codes or an alternate channel is enabled, whether the session is created before the second factor is verified.
5. Account recovery and provisioning routes often re-issue access with weaker checks than login - read the flow before attacking the password.
6. Token flaws: `alg:none`/weak-key JWT, unsigned cookies, predictable reset tokens, missing audience/issuer checks, IDOR in the profile endpoint. Verify the claim with the token, do not assume.

## Consent and registration
- Signup/verification automation: keep one identity per account, capture the verification code from the channel the order names, and record the created identity so the flow can be replayed.
- Where a consent/approval screen is a hard stop, the order decides: automate the click, or report it as the exact remaining manual step. Default to automate when the order implies completion.

## Report
- Stack, route taken, evidence of a valid session/identity, remaining manual step if any, revocation route.

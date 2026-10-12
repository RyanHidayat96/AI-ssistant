# Captcha and bot defense

Use when a target enforces captcha, bot scoring, or fingerprinting that blocks the ordered task.

## Identify the mechanism before defeating it
- Look for the vendor markers: Cloudflare (`cf-ray`, `__cf_bm`, `cf_clearance`, Turnstile widget), Akamai (`akamai-*` cookies), Imperva/Incapsula (`incap_ses`, `visid_incap`), DataDome (`datadome` cookie, 403 with `x-dd-b`), PerimeterX/HUMAN, hCaptcha, reCAPTCHA (`grecaptcha`, `rc::`), friendly-captcha and image grids from custom stacks.
- Decide the class: challenge-response puzzle, proof-of-work, behavioural scoring, fingerprint block, rate/IP reputation, or a TLS/JA3 block. Each has a different route.

## Routes
1. Real browser with a clean fingerprint: camoufox/undetected-class automation, persistent profile, real fonts/locale/timezone/WebGL, human-paced input. Defeat behavioural scoring by behaving like a session that has history, not by looping.
2. Puzzle solving: image grids and text challenges go to an OCR/vision pass; audio challenges are usually weaker; slider/rotate challenges need geometry, not guessing. Log the solve rate so a route is proven or dropped quickly.
3. Turnstile/reCAPTCHA/hCaptcha: automated solving needs the site key and a solver path (headless-solver service or manual token handoff). One valid token is reusable only for its bound origin and short window - request it at use time, not in advance.
4. Fingerprint stability: keep one identity (profile, UA, IP/ASN, viewport, canvas/audio noise) for the whole flow. Changing fingerprints mid-flow is what converts a soft block into a hard ban.
5. Rate/IP reputation: slow down, respect the server's own retry hints, and prefer a route that does not need many fresh identities unless the order asks for scale.

## Etiquette that keeps the run effective
- Never burn a target with brute-force retries while learning the mechanism: probe once, classify, then solve. A blocked IP is a lost target, not a metric.
- Keep the solved artefact: token, cookie set, or the proven automation script, so the ordered action finishes in the same session.

## Report
- Mechanism, route, solve rate, artefact retained, remaining block if any.

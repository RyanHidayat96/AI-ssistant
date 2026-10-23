# Bot detection and barriers

Use when target websites or endpoints employ automated bot detection, WAF challenges, or fingerprint defenses.

## Detection classification

Distinguish actual bot challenges from ordinary operational and network errors:
- Bot defenses: Cloudflare Turnstile / Waiting Room (`cf-ray`, `__cf_bm`, 403/503 with challenge HTML), Akamai Bot Manager (`akamai-*`), DataDome (`datadome` cookie, 403 with `x-dd-b`), PerimeterX / HUMAN, AWS WAF challenge, hCaptcha, reCAPTCHA.
- Network/infra errors: proxy connection drop, DNS failure, TLS handshake timeout, server 502/504 gateway error. Do not treat network failures as bot blocks.

## Defense evasion methodology

1. Fingerprint consistency:
   - Maintain a stable profile throughout the entire task: identical User-Agent, platform architecture, screen resolution, viewport geometry, WebGL vendor/renderer, and timezone.
   - Switching fingerprints mid-flow is the primary trigger that escalates a soft challenge into a permanent IP ban.
2. Human-paced interaction:
   - Avoid instant zero-millisecond sequential clicks and text fills. Insert natural micro-delays (50ms - 250ms) between focus, typing, and submission actions.
   - Dispatch mouse movements and focus events prior to clicks when interacting with challenge-protected elements.
3. Challenge recovery:
   - JavaScript proof-of-work: allow the page 3-8 seconds of idle processing time to compute hashes and refresh cookies before attempting further navigation.
   - Challenge loops: if the same challenge page renders three consecutive times despite successful puzzle completion, the IP or browser fingerprint is flagged. Pivot to an alternative proxy, mobile gateway, or clean user session.
4. Content extraction alternatives:
   - If HTML routes are blocked by active anti-bot systems, inspect network traffic for open JSON endpoints, mobile API routes, or syndication feeds (RSS/Atom) that do not enforce the same browser challenges.

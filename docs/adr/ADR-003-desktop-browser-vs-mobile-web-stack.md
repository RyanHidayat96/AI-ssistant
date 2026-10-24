# ADR-003: Desktop Browser Plugins vs. Mobile Web Capability Adapters

## Status

Accepted — Phase 0 architecture decision.

## Context

Codex browser/Chrome plugins assume desktop browser channels, extensions, and desktop process resources. AI-ssistant currently has bounded public-reference retrieval through `ReferenceReader`; it does not ship a desktop Chromium, Playwright, or a complete Chrome DevTools Protocol implementation.

## Decision

- Treat public reference retrieval as a bounded HTTPS capability with allowed-host, output-size, and untrusted-content controls.
- Treat interactive browser, DOM, CDP, and session workflows as optional adapters. They remain unavailable until a concrete Android-compatible backend, storage model, resource budget, and tests exist.
- Keep credentials, cookies, and tokens out of bubbles, logs, ordinary memory, and model-visible tool results.
- Do not implement anti-bot, CAPTCHA, paywall, credential-extraction, or protection-bypass capabilities.

## Consequences

Reference retrieval works independently of browser automation. Unsupported interactive flows fail explicitly with capability status, preserving task state for later resume rather than claiming a desktop browser exists.

## Evidence

- `docs/codex-brain-inventory.json`
- `app-src/src/com/aissistant/app/ReferenceReader.java`
- `app-src/assets/agent/skills/browser-and-web.md`

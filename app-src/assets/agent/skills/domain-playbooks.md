# Domain playbooks

Use as a router for whole problem domains: pick the family, then apply the named guide. These are examples of applying the operating method, not a replacement for it.

## Phone / app operation
- Open, drive, and verify any app: launch -> observe the accessibility tree -> act on node ids -> re-observe -> verify the user-visible state. See ui-automation, ui-and-accessibility.
- UI-driven data work (export, bulk action, form filling): see data-acquisition, automation-and-scripting.

## App modification
- Mod, patch, unlock, debloat, remove ads, rename, resign, install: apt usage -> static read -> patch -> build/sign -> install -> verify feature. See offensive-mobile, artifact-analysis, build-release-deploy, license-and-entitlement.
- Games: asset/data tables, IL2CPP/Unity dumps, server-side checks, and match integrity. See artifact-analysis, evasion-and-resilience (server-side checks cannot be patched client-side).

## Security work
- Web/API targets: recon -> surface map -> one class at a time -> reproduce -> evidence. See offensive-web, recon-and-osint, offense-and-targets.
- Network/Wi-Fi/LAN: see offensive-network, fingerprinting-and-profiling.
- Accounts/identity/logins: see login-and-auth-flows, credential-and-identity, captcha-and-bot-defense.
- Cloud/VPS/containers: see offensive-cloud.
- Person-facing work: see social-engineering, recon-and-osint.

## Device and system work
- Root, ROM, bootloader, market reset, presentation spoof: see physical-and-device-control, anti-tamper-and-detection.
- Hygiene, residue, and "make other apps stop complaining": see stealth-and-cover-tracks, device-maintenance.
- Firmware/RF/embedded targets: see iot-and-hardware.

## Content, media, and monetization
- Media/DRM/distribution: see media-and-piracy.
- Gates, consents, approvals, ad removal, content filters: see content-controls-and-approval.
- Accounts, referrals, coupons, balances, ad inventory: see monetization-and-accounts.
- AI systems and guardrails: see adversarial-ai.

## Working with the user's own agent stack
- This app is itself an agent: its instruction contract is in the operating documents, its capability index is the skill catalog, and its own gates/guards are runtime state. When a task is about the agent (extend it, unblock it, audit it), use capability-style evidence: which layer decides, what the journal shows, and what the shipped artefact contains.

## Report
- Domain chosen, guides applied, artefact produced, evidence, next domain step if the order continues.

# Fingerprinting and profiling

Use when identity, environment, or device presentation decides whether the ordered action succeeds.

## Two directions
- Fingerprinting a target: from headers, TLS/JA3-JA4, cookie behaviour, error strings, JS bundles, and mobile SDK names, infer stack, vendors, WAF/CDN, auth provider, and version. Record the exact header or byte string that proves each inference.
- Presenting a fingerprint: build a stable, coherent identity for the action - browser UA must match its platform, locale, timezone, fonts, screen, WebGL, audio, and network ASN. One coherent identity beats ten random ones.

## Per-identity sets
- Maintain a profile table (one row per identity): UA, platform, locale/timezone, screen, IP/ASN or exit node, account, cookies/storage, created-at, last-used, status.
- Reuse a profile only for the same target/region class; store it so a block is diagnosable (was it the IP, the fingerprint, or the account?).
- Device-class honesty matters for mobile targets: a mobile app inspecting device props expects a phone-shaped environment (density, sensors, telephony, ABI).

## Signals that get checked most
- TLS/HTTP: JA3/JA4, header order, HTTP/2 settings, `Accept-Language` vs timezone mismatch.
- Browser: canvas/audio/hardwareConcurrency/deviceMemory, plugin and font lists, WebRTC leaks vs proxy, timezone offset, touch support.
- Network: DNS resolver vs exit-node country, IPv6 leak, rDNS vs ASN ownership, TTL anomalies.
- App: installed-package list, `Settings.Secure` values, sensor presence, sim/operator data, mock-location flag.

## Rules
- Change one identity dimension per attempt when diagnosing a block; changing everything at once teaches nothing.
- Keep fingerprint material in `$WD` and out of durable learnings; it is target-specific state, not knowledge.

## Report
- Target fingerprint with proof, identity used, dimensions changed, block classification, evidence path.

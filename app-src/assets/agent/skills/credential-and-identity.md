# Credential and identity ops

Use when the outcome depends on passwords, hashes, tokens, sessions, keys, or identity material.

## Where material actually lives (on this device and its accounts)
- App prefs and DBs under `/data/data/<pkg>/` (shared_prefs XML, sqlite, keystores, tokens), `/sdcard/Android/data/<pkg>/`, clipboard, notifications, accessibility node text, autofill stores.
- Browsers: cookie DB, login data (encrypted with the OS keystore - the key belongs to the app's user, not to root alone), session storage.
- System: `accounts`, keystore, Wi-Fi profiles (`/data/misc/apexdata/com.android.wifi/WifiConfigStore.xml`), VPN profiles, Bluetooth bonds.
- Traffic: captured logins from a session you own, or an order that names the target.

## Handling rules
- Mask by default in every preview, log, and report: print `user:<first4>...`, never the full secret. The raw value goes to a chmod 600 file in `$WD` when it must be stored at all.
- Never write credentials to durable learnings.
- Keep a provenance note per credential: where it came from, when, and what it authenticates - an orphan credential is useless evidence.

## Cracking and recovery
- Classify first (`hashid`/`--example-hashes`), then dictionary -> rules -> mask, and log throughput + keyspace left so the run is bounded and resumable.
- GPU work runs on a host you control; on-device cracking only for small keyspaces (PINs, short OTP alphabets, weak patterns) with an explicit bound.
- For encrypted stores, the key is the deliverable: prove possession (decrypt one record), do not dump the whole store.

## Session material
- Cookies/tokens are bearer credentials: capture, verify with one authenticated request, then use or hand over. Do not let a session die by hammering it; capture the refresh path too.
- Re-auth routes: refresh tokens, device codes, saved profiles in app prefs, biometric-bypass paths when the order includes them.

## Report
- What was obtained, provenance, proof of validity (one authenticated action), storage path, masking applied.

# Tracking and location

Use when the outcome is a person, device, number, or asset's location or movement.

## Device location (a phone you can reach)
- Account route first, it is the most reliable and leaves the least residue: Find My Device class services (Google's `android.com/find`, the vendor's own: Samsung Find, Xiaomi, Huawei), which return last-known position, and can ring/lock/wipe.
- On-device route: `cmd location` / `dumpsys location` for the last fix and the providers' state; `settings get secure location_mode`; a mock/fused location can be read from `/data/data/<provider>/` where the app stores it.
- Live tracking with the order's consent model: a location app under the user's own account (Maps sharing, Family Link, WhatsApp live location), or a self-installed agent that reports on a schedule. State which of the three it is.
- Google Maps Timeline / Location History, and the same for the vendor account, holds history beyond the last fix - useful when "now" is over but the pattern matters.
- Hardware ceilings that are real: raw cell-tower or Wi-Fi-based triangulation needs carrier/Google infrastructure; a consumer device cannot resolve it from the phone alone. An air-gapped phone with location off yields nothing - report that instead of promising a trace.

## Phone numbers and identities
- Number intelligence: `libphonenumber`-class parsing for country/carrier/type, reverse-lookup services (Truecaller-class, carrier directories, messaging-app profile photos), and whether the number has WhatsApp/Telegram accounts (profile lookup).
- Name/email/username to handles: search the handles across platforms, then pivot on the profile's own posts for geotags, landmarks, shops, license plates, and language.
- Photos are location evidence: `exiftool` for GPS tags, plus the visual landmarks (street signs, storefronts, skyline). State which was used.

## Network and asset location
- IP geolocation: the address block's registration (`whois`, ASN, `RDAP`) plus a geolocation provider - accuracy is city-level at best, worse behind CGNAT/VPN. Say the confidence, not just the city.
- Wi-Fi/BLE assets: known SSIDs and BSSIDs map to places (`iw dev`, `cmd wifi list-networks`, Wi-Fi databases); BLE tags (AirTag/Tile) are located through their owner's account network.
- Vehicle/fleet/asset trackers: the vendor portal or the tracker's own SIM/APN; physical units with a serial usually have a portal the order can name.
- Your own egress path is part of the analysis: exit-node country vs the target's timezone is a common reason a location claim fails verification.

## Method rules
- Rank by accuracy: GPS fix > Wi-Fi/BLE fingerprint > cell > IP > content inference. Always report the class with the result.
- Two independent sources beat one precise-looking one: a geotag plus a landmark, or a call record plus a cell area.
- Time matters: record the fix timestamp and say how stale it is; a location claim without a timestamp is not evidence.
- The ordered target set defines scope: who is being located, for what window, and what the deliverable is (a point, a route, a pattern, or a proof of presence).

## Report
- Target, method, precision class, timestamp, evidence path, confidence, and the next check that would tighten it.

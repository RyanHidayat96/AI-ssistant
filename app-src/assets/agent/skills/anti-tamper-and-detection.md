# Anti-tamper, integrity and detection

Use when an app or service refuses because it detects root, hooks, emulators, debuggers, patched binaries, unusual environments, or automation.

## Triage before patching anything
- Read the app's own verdict: `logcat -d | grep -iE '<pkg>|integrity|root|tamper|attest|play integrity|signature|emulator|debug'`, plus its on-screen message. A licence/attestation library name (PairIP, Zimperium, SafetyNet/Play Integrity, DexGuard, Guardsquare, Promon, LIAPP, AppSealing) tells you in one line whether in-process patching is even viable.
- `dumpsys package <pkg> | grep -E 'installerPackageName|lastUpdateTime'` proves whether your own earlier run reinstalled it - rule that out before blaming the detector.

## Detection surfaces and their levers
| Detector | What it reads | Lever |
| --- | --- | --- |
| root/su | `su` in PATH, `/data/adb`, KSU/Magisk paths, mount props | module deny-list, mount-namespace scope, hide `su`, rename binaries |
| mount/namespace | overlay or odd mount table | app-scoped namespace, unmount before launch |
| hooking | frida ports 27042/27043, process list, /proc maps, memory patterns | kill+delete hooking servers after use, rename server, unix socket instead of TCP |
| signature | APK signer vs expected digest | resign with the original key material or patch the check; expect broken updates |
| integrity/attestation | Play Integrity verdict, Server-side licence check | spoof a passing environment (props, GMS, keybox) or accept it cannot be satisfied in-process |
| emulator/VM | props, sensors, GPU, telephony | property spoof set, sensor stubs, real device preferred |
| debugger | ptrace, JDWP, `/proc/self/status` | detach, disable `debuggable`, patch the check |
| environment | VPN/proxy/Tor, mock location, dev options, timezone, screen size mismatch | match the expected environment for that app/region |
| automation | accessibility service list, input timing, uiautomator residue | disable leftovers, human-paced input, avoid `input` where a semantic action exists |
| device farm | identical fingerprints across accounts | per-identity fingerprint sets (see fingerprinting-and-profiling) |

## Rules that keep detection defeated
- Defeat the check that fires, not every check: patching a call site is reversible; rewriting the whole integrity framework is a rabbit hole.
- Keep the environment clean at run end (see stealth-and-cover-tracks) - a leftover hooking server is what turns "works now" into "broken tomorrow".
- When the detector is server-side (attestation, licence check), the in-process route is dead: name that in one line and choose the environment-spoof or account-level route instead.
- Honest limit: root itself cannot be hidden from a detector that reads privileged state correctly; the working levers are environment presentation, per-app deny-lists, and the user's own root-manager modules.

## Report
- Detector identified, surface, patch/environment change applied, observed verdict before/after, what cannot be satisfied.

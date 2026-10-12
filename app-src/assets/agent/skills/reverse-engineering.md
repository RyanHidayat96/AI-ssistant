# Runtime and artifact analysis

Use when behaviour must be understood from an executable artefact, runtime state, native library, bytecode, or instrumentation evidence.

1. Preserve the source artefact; record version, split/ABI layout, signing state, runtime entry point, and the observed behaviour anchor. Canonical working copy: `pm path <pkg>` -> `cp` -> `md5sum` -> `$WD/<pkg>-base.apk`.
2. Start from a concrete discriminator: visible state, resource ID, stack frame, symbol, protocol field, or controlled input. A string hit alone is only a lead.
3. Use the smallest materialization or trace that can answer the current hypothesis; keep output in `$WD` and record the tool and version (`jadx -d`, `baksmali d`, `strings -n 6`, `readelf -d`).
4. Read bounded, line-numbered slices. Separate static inference from runtime observation and independently verify claimed behaviour before relying on it.
5. When a decoder branch fails repeatedly, pivot to a different evidence source (logcat, UI state, a second tool) rather than expanding bulk output.

## Static map
- Java/Kotlin logic: jadx (`-d` output dir, `--no-res` for speed on huge APKs) or baksmali for exact bytecode; read the smali when the Java view loses a construct.
- Manifest/policy: `aapt2 dump xmltree --file AndroidManifest.xml`, `dump badging` for permissions/features/SDK, resources for strings and ints that encode gates.
- Native: `readelf -h` (arch), `-d` (deps), `-s` (symbols), `nm -D`, then forward all the imports you care about; strings for endpoints, keys, and library names. Symbol-heavy obfuscation means the logic is in a packed/protected region - detect that (`libpairipcore.so`, `libjiagu`, `libDexHelper`, `libmobisec`) instead of grinding it.
- Packed/VM-protected apps: the real DEX is produced at runtime. The route is dynamic (dump after unpack via frida/root, or app-level analysis), not deeper static reads.
- Cross-platform runtimes: Flutter (`libapp.so` snapshot - needs a snapshot dumper), Unity IL2CPP (`global-metadata.dat` + `libil2cpp.so` -> Il2CppDumper), React Native (`assets/index.android.bundle` JS), Cordova/WebView (HTML/JS assets), Xamarin (`assemblies/` DLLs).
- Obfuscated identifiers: use behaviour anchors (strings, resource ids, API calls, UI text) to locate the class, then reason about control flow instead of trying to recover names.

## Dynamic
- frida-server matching the ABI, started without a listener where possible; `frida -U -f <pkg> -l hook.js`, or `-n <process>` for an already-running app. Hook returns, arguments, and constructors; log to a file in `$WD`.
- Objection for scripted flows (`objection -g <pkg> explore`), including root/pinning bypass classes; any hooking server must be killed and deleted at run end.
- Notifications/intents/sockets/deep links are evidence too: an intent extra can reveal the internal call the UI makes without any disassembly.

## Report
- Anchor, hypothesis, evidence, verification route, artefact path, what remains static-inference vs runtime-proven.

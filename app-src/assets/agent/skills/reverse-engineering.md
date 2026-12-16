# Runtime and artifact analysis

Use when behaviour must be understood from an executable artefact, runtime state, native library, bytecode, or instrumentation evidence.

1. Preserve the source artefact; record version, split/ABI layout, signing state, runtime entry point, and the observed behaviour anchor. Canonical working copy: `pm path <pkg>` -> `cp` -> `md5sum` -> `$WD/<pkg>-base.apk`.
2. Start from a concrete discriminator: visible state, resource ID, stack frame, symbol, protocol field, or controlled input. A string hit alone is only a lead.
3. Use the smallest materialization or trace that can answer the current hypothesis; keep output in `$WD` and record the tool and version (`jadx -d`, `baksmali d`, `strings -n 6`, `readelf -d`).
4. Read bounded, line-numbered slices. Separate static inference from runtime observation and independently verify claimed behaviour before relying on it.
5. When a decoder branch fails repeatedly, pivot to a different evidence source (logcat, UI state, a second tool) rather than expanding bulk output.

## Fast On-Device Inspection Engine (`inspect_dispatch`)
The primary on-device analysis capability is `inspect_dispatch`. It runs natively inside AI-ssistant without external dependencies:
- Android & DEX: `inspect_android_package`, `search_android_classes` (scans all DEX files for keywords like `Vip`, `License`, `Auth`), `inspect_android_class`, `inspect_android_method`.
- Native & Binary: `inspect_macho`, `inspect_binary_layout`, `read_function_instructions`, `inspect_with_objdump`.
- Dynamic Hooking: `inspect_dispatch` with `instrument_with_frida` (built-in SSL unpinning, keystore dump, root audit templates).
- Managed Runtimes: `inspect_dart_aot`, `inspect_go_binary`, `inspect_rust_binary`, `inspect_wasm_artifact`, `inspect_sqlite_database`.
- Network: `inspect_pcap_capture`, `inspect_packet_fields`.
Use `inspect_dispatch` first for rapid reconnaissance and symbol discovery, then use shell tools (`apktool`, `smali_patch_boolean`, `apksigner`) when repacking or patching bytecode.

## Static map
- Java/Kotlin logic: jadx (`-d` output dir, `--no-res` for speed on huge APKs) or baksmali for exact bytecode; read the smali when the Java view loses a construct.
- Manifest/policy: `aapt2 dump xmltree --file AndroidManifest.xml`, `dump badging` for permissions/features/SDK, resources for strings and ints that encode gates.
- Native: `readelf -h` (arch), `-d` (deps), `-s` (symbols), `nm -D`, then forward all the imports you care about; strings for endpoints, keys, and library names. Symbol-heavy obfuscation means the logic is in a packed/protected region - detect that (`libpairipcore.so`, `libjiagu`, `libDexHelper`, `libmobisec`) instead of grinding it.
- Packed/VM-protected apps: the real DEX is produced at runtime. The route is dynamic (dump after unpack via frida/root, or app-level analysis), not deeper static reads.
- Hybrid Android + Native/Unity apps: if DEX classes contain billing/VIP/entitlement managers (`VipManager`, `BillingClient`), do not chase Il2CppDumper or native metadata; patch Java smali or attach a Java Frida hook directly.
- Cross-platform runtimes: Flutter (`libapp.so` snapshot - needs a snapshot dumper), Unity IL2CPP standalone (`global-metadata.dat` + `libil2cpp.so` -> Il2CppDumper or export hooking), React Native (`assets/index.android.bundle` JS), Cordova/WebView (HTML/JS assets), Xamarin (`assemblies/` DLLs).
- Obfuscated identifiers: use behaviour anchors (strings, resource ids, API calls, UI text) to locate the class, then reason about control flow instead of trying to recover names.

## Dynamic
- frida-server matching the ABI, started without a listener where possible; `frida -U -f <pkg> -l hook.js`, or `-n <process>` for an already-running app. Hook returns, arguments, and constructors; log to a file in `$WD`.
- Objection for scripted flows (`objection -g <pkg> explore`), including root/pinning bypass classes; any hooking server must be killed and deleted at run end.
- Notifications/intents/sockets/deep links are evidence too: an intent extra can reveal the internal call the UI makes without any disassembly.

## Report
- Anchor, hypothesis, evidence, verification route, artefact path, what remains static-inference vs runtime-proven.

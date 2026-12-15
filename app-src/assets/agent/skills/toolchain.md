# Toolchain

Use when a task needs a command, runtime, SDK component, interpreter, or binary capability.

1. Read the live inventory and `$TOOLS/tool-index.tsv` first. A remembered path is historical evidence, never proof of availability: confirm with `command -v <tool>` or `test -x <path>`.
2. Test the closest candidate with `--version`, `--help`, or a harmless sample - in the same execution context (root vs app, namespace, ABI) that will run the real task.
3. JVM tools (jadx, apktool, smali/baksmali, uber-apk-signer, apksigner) run through the available JDK wrapper: check `java -version` first, then `java -jar <path> ...`. Native tools must match the device ABI (`getprop ro.product.cpu.abi`; when unsure, inspect the ELF header with `readelf -h`).
4. Reuse verified shared tools under `$TOOLS/shared/<name>/<version>/<abi>/`; `lifecycleExtensions` automatically prepends `$TOOLS/jdk/bin` and `$TOOLS/bin` to `PATH` across every future session. Task-only helpers belong in `$WD/.tools/`.
5. When acquiring JDK/CLI tools on Android without Termux, desktop Linux `glibc` binaries will fail with missing loader: pick **Android Bionic** (e.g. `itsaky/openjdk-17-android`, `PojavLauncherTeam/android-openjdk-build-multiarch`), **static-musl**, or JAR builds matching `getprop ro.product.cpu.abi`, and prefer `.tar.gz`/`.zip`/standalone binaries when `xz` is unavailable.
6. Record the tested executable, version, ABI, source, SHA-256, and purpose; `agent_tool_setup` handles linking `$TOOLS/bin` / `$TOOLS/jdk` and registering in `tool-index.tsv` + `tool-sources.tsv`.
7. If acquisition fails, classify: missing runtime, ABI mismatch, glibc vs bionic mismatch, `xz` missing, SELinux denial, or unavailable source - then pick one evidence-backed alternative.

## Practical inventory notes for Android
- Base system: `toybox` tools (`ls`, `cp`, `mv`, `rm`, `sed`, `grep`, `find`, `strings`, `xxd`, `timeout`), `unzip`, `curl`, `ping`, `getprop`, `setprop`, `pm`, `am`, `cmd`, `dumpsys`, `logcat`, `uiautomator`, `input`, `screencap`, `monkey`.
- Not present by default, and worth acquiring once into the shared cache: `python3`, `java`/JDK, `apktool`, `jadx`, `baksmali`, `apksigner`/`uber-apk-signer`, `zip`, `sqlite3`, `jq`, `nmap`, `tcpdump`, `frida-server`, `ghidra` (host-side).
- A Termux install can supply most of the above as user-space binaries reachable from the root shell with an explicit `PREFIX`/`PATH` (see shell-and-root). Prefer a Termux prefix over downloading duplicate binaries when it already has the tool.
- Big tools (JDK, jadx, ghidra) belong in a cache that survives sessions; a per-session copy wastes minutes per run.
- Pin versions in the shared path (`.../jadx/1.5.1/arm64-v8a`), because a prompt or script that hardcodes one version breaks the moment the cache changes - verify the actual jar/list before invoking.
- When a jar needs a library path (`LD_LIBRARY_PATH`, `java.io.tmpdir`), write the wrapper once and reuse it; ad-hoc invocations fail on exactly those two.

## Report
- Actual executable path, version, one verification result, and where it is registered - not an assumption that installation succeeded.

package com.aissistant.app.execution;

import rustanything.AissistantCoreNative;

/** Shared shell workspace bootstrap and portable tool-resolution contract. */
public final class ToolWorkspace {
    private ToolWorkspace() { }
    /** Make known JADX invocations use the tested CLI entry point even when the model spells a bare or absolute Java path. */
    public static String normalizeKnownToolInvocation(String command) {
        if (command == null || command.isEmpty()) return command == null ? "" : command;
        return AissistantCoreNative.callString("execution-rs", "normalizeKnownToolInvocation", command);
    }

    /** Shell prologue that gives every agent command one strict location per tool scope. */
    public static String bootstrap(String wd, String tools) {
        return AissistantCoreNative.callString(
                "execution-rs", "bootstrap",
                wd == null ? "" : wd,
                tools == null ? "" : tools);
    }

    /**
     * Definitions appended after the bootstrap replace only resolver helpers. `command -v` reports
     * shell functions too; accepting that result made wrappers resolve to themselves and recurse.
     * These helpers accept executable paths or registered archives, then try ordinary aliases before
     * cache/download work.
     */
    public static String resolverOverrides() {
        return AissistantCoreNative.callString("execution-rs", "resolverOverrides");
    }


    // --- Phase 4 Helpers: Sandbox containment, truncation, job tracking, preflight ---

    public static final int HEAD_TRUNCATION_LIMIT = 1500;
    public static final int TAIL_TRUNCATION_LIMIT = 2500;

    /** Truncates large tool output with 1.5k head + omission notice + 2.5k tail. */
    public static String truncateOutput(String text) {
        if (text == null) return "";
        return AissistantCoreNative.callString("execution-rs", "truncateOutput", text);
    }

    public static String truncateOutputWithLimits(String text, int headLimit, int tailLimit) {
        if (text == null) return "";
        return AissistantCoreNative.callString(
                "execution-rs", "truncateOutputWithLimits", text, headLimit, tailLimit);
    }

    /** Preflight validation for shell commands before execution. */
    public static final class PreflightResult {
        public final boolean allowed;
        public final String reason;

        public PreflightResult(boolean allowed, String reason) {
            this.allowed = allowed;
            this.reason = reason == null ? "" : reason;
        }

        public static PreflightResult allow() { return new PreflightResult(true, ""); }
        public static PreflightResult block(String reason) { return new PreflightResult(false, reason); }
    }

    public static PreflightResult validateShellPreflight(String command) {
        if (command == null || command.trim().isEmpty()) {
            return PreflightResult.block("Empty command");
        }
        String trimmed = command.trim();
        if (trimmed.indexOf('\0') >= 0) {
            return PreflightResult.block("Null byte in command string");
        }
        if (trimmed.matches("(?s).*\\brm\\s+-[a-zA-Z]*r[a-zA-Z]*f?\\s+/(?:\\s*|\\s*\\*).*")
                || trimmed.matches("(?s).*\\brm\\s+-[a-zA-Z]*f[a-zA-Z]*r?\\s+/(?:\\s*|\\s*\\*).*")) {
            return PreflightResult.block("Unbounded root wipe command rejected");
        }
        if (trimmed.contains(":(){ :|:& };:")) {
            return PreflightResult.block("Fork bomb pattern rejected");
        }
        return PreflightResult.allow();
    }

    /** Formats a uniform structured error message. */
    public static String formatToolError(String code, String message, String recoveryHint) {
        return AissistantCoreNative.callString(
                "execution-rs", "formatToolError",
                code == null ? "" : code,
                message == null ? "" : message,
                recoveryHint == null ? "" : recoveryHint);
    }

    /** Validates that candidate path is contained within root directory (prevents path traversal escapes). */
    public static boolean isPathContained(java.io.File root, java.io.File candidate) {
        if (root == null || candidate == null) return false;
        try {
            String rootPath = root.getCanonicalPath();
            String candidatePath = candidate.getCanonicalPath();
            if (candidatePath.equals(rootPath)) return true;
            String prefix = rootPath.endsWith(java.io.File.separator) ? rootPath : rootPath + java.io.File.separator;
            return candidatePath.startsWith(prefix);
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /** Creates an isolated scratch workspace for a run. */
    public static java.io.File createScratchDirectory(java.io.File baseDir, String runId) throws java.io.IOException {
        if (baseDir == null || runId == null) throw new IllegalArgumentException("baseDir and runId must not be null");
        String safeId = runId.replaceAll("[^a-zA-Z0-9_.-]", "_");
        java.io.File scratch = new java.io.File(baseDir, "scratch/" + safeId);
        if (!scratch.exists() && !scratch.mkdirs()) {
            throw new java.io.IOException("Failed to create scratch directory: " + scratch.getAbsolutePath());
        }
        java.io.File tmp = new java.io.File(scratch, "tmp");
        if (!tmp.exists()) tmp.mkdirs();
        return scratch;
    }

    /** Safely resolves a relative path within root. Throws SecurityException on escape. */
    public static java.io.File safeResolve(java.io.File root, String relativePath) throws java.io.IOException {
        if (root == null || relativePath == null) throw new IllegalArgumentException("root and relativePath must not be null");
        java.io.File resolved = new java.io.File(root, relativePath);
        if (!isPathContained(root, resolved)) {
            throw new SecurityException("Path traversal rejected: " + relativePath + " escapes workspace root " + root.getAbsolutePath());
        }
        return resolved;
    }

    public static byte[] safeReadFile(java.io.File root, String relativePath, int maxBytes) throws java.io.IOException {
        java.io.File target = safeResolve(root, relativePath);
        if (!target.exists() || !target.isFile()) throw new java.io.FileNotFoundException("File not found: " + relativePath);
        long len = target.length();
        if (len > maxBytes) {
            throw new java.io.IOException("File size " + len + " exceeds maximum allowed bytes " + maxBytes);
        }
        return java.nio.file.Files.readAllBytes(target.toPath());
    }

    public static void safeWriteFile(java.io.File root, String relativePath, byte[] content) throws java.io.IOException {
        java.io.File target = safeResolve(root, relativePath);
        java.io.File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        java.nio.file.Files.write(target.toPath(), content != null ? content : new byte[0]);
    }

    public static boolean safeDelete(java.io.File root, String relativePath) throws java.io.IOException {
        java.io.File target = safeResolve(root, relativePath);
        if (!target.exists()) return false;
        return target.delete();
    }

    /** Managed background job tracking. */
    public static final class BackgroundJob {
        public final int pid;
        public final String tag;
        public final long startedAtMs;
        public final String logPath;
        private volatile boolean active;

        public BackgroundJob(int pid, String tag, long startedAtMs, String logPath, boolean active) {
            this.pid = pid;
            this.tag = tag == null ? "" : tag;
            this.startedAtMs = startedAtMs;
            this.logPath = logPath == null ? "" : logPath;
            this.active = active;
        }

        public boolean isActive() { return active; }
        public void markTerminated() { this.active = false; }
    }

    private static final java.util.concurrent.ConcurrentHashMap<Integer, BackgroundJob> activeJobs =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static BackgroundJob registerJob(int pid, String tag, String logPath) {
        BackgroundJob job = new BackgroundJob(pid, tag, System.currentTimeMillis(), logPath, true);
        activeJobs.put(pid, job);
        return job;
    }

    public static BackgroundJob getJob(int pid) {
        return activeJobs.get(pid);
    }

    public static boolean isJobActive(int pid) {
        BackgroundJob job = activeJobs.get(pid);
        return job != null && job.isActive();
    }

    public static void markJobTerminated(int pid) {
        BackgroundJob job = activeJobs.get(pid);
        if (job != null) job.markTerminated();
    }

    public static java.util.List<BackgroundJob> listJobs() {
        return new java.util.ArrayList<>(activeJobs.values());
    }

    public static void clearJobs() {
        activeJobs.clear();
    }

    /**
     * Appends persistent lifecycle upgrades after {@link #resolverOverrides()} without altering
     * the Rust-backed {@code bootstrap()} or {@code resolverOverrides()} strings:
     * deduplicates shared registrations, returns the newest registered route, supports
     * {@code auto} digest computation on trusted public release hosts, and adds package-manager
     * plus third-party APK discovery/install helpers.
     */
    public static String lifecycleExtensions() {
        return "\n[ -d \"$TOOLS/py/bin\" ] && PATH=\"$TOOLS/py/bin:$PATH\"\n"
                + "[ -d \"$TOOLS/py\" ] && export PYTHONPATH=\"$TOOLS/py${PYTHONPATH:+:$PYTHONPATH}\"\n"
                + "[ -d \"$TOOLS/npm/node_modules/.bin\" ] && PATH=\"$TOOLS/npm/node_modules/.bin:$PATH\"\n"
                + "export PATH\n"
                + "tool_index_route() {\n"
                + "  N=\"$1\"; [ -s \"$TOOLS/tool-index.tsv\" ] || return 1\n"
                + "  awk -F '\\t' -v n=\"$1\" 'tolower($1)==tolower(n) { r=$4 } END { if (r != \"\") print r }' \"$TOOLS/tool-index.tsv\" 2>/dev/null\n"
                + "}\n"
                + "agent_tool_register_shared() {\n"
                + "  [ \"$#\" -eq 5 ] || { echo 'usage: agent_tool_register_shared name version abi executable context' >&2; return 2; }\n"
                + "  agent_tool_part \"$1\" && agent_tool_part \"$2\" && agent_tool_part \"$3\" && agent_tool_part \"$5\" || return $?\n"
                + "  case \"$4\" in *.jar|*.apk) [ -f \"$4\" ] || { echo 'tool register: artifact file not found' >&2; return 1; } ;; *) [ -x \"$4\" ] || { echo 'tool register: executable test failed' >&2; return 1; } ;; esac\n"
                + "  if [ -f \"$TOOLS/tool-index.tsv\" ]; then\n"
                + "    TMP_IDX=\"$TOOLS/.tool-index.tmp.$$\"\n"
                + "    awk -F '\\t' -v n=\"$1\" 'tolower($1)!=tolower(n)' \"$TOOLS/tool-index.tsv\" > \"$TMP_IDX\" 2>/dev/null && mv \"$TMP_IDX\" \"$TOOLS/tool-index.tsv\" || rm -f \"$TMP_IDX\"\n"
                + "  fi\n"
                + "  if [ -f \"$TOOLS/agent-tools.md\" ]; then\n"
                + "    TMP_MD=\"$TOOLS/.agent-tools.tmp.$$\"\n"
                + "    awk -v n=\"$1\" '{k=$0; sub(/[ \\t]*\\|.*$/, \"\", k); if (tolower(k)!=tolower(n)) print}' \"$TOOLS/agent-tools.md\" > \"$TMP_MD\" 2>/dev/null && mv \"$TMP_MD\" \"$TOOLS/agent-tools.md\" || rm -f \"$TMP_MD\"\n"
                + "  fi\n"
                + "  printf '%s\\t%s\\t%s\\t%s\\t%s\\n' \"$1\" \"$2\" \"$3\" \"$4\" \"$5\" >> \"$TOOLS/tool-index.tsv\"\n"
                + "  printf '%s | %s | %s | %s | %s\\n' \"$1\" \"$2\" \"$3\" \"$4\" \"$5\" >> \"$TOOLS/agent-tools.md\"\n"
                + "}\n"
                + "agent_tool_trusted_host() {\n"
                + "  case \"$1\" in\n"
                + "    github.com|objects.githubusercontent.com|release-assets.githubusercontent.com|raw.githubusercontent.com|repo1.maven.org|f-droid.org|files.pythonhosted.org|registry.npmjs.org|gitlab.com|deb.debian.org|packages.termux.dev|packages-cf.termux.dev) return 0 ;;\n"
                + "    *) return 1 ;;\n"
                + "  esac\n"
                + "}\n"
                + "agent_tool_validate_source() {\n"
                + "  URL=\"$1\"; SUM=\"$2\"\n"
                + "  case \"$URL\" in https://*) ;; *) echo '[TOOL ERROR: UNTRUSTED_SOURCE - tool URL must use public HTTPS]' >&2; return 2 ;; esac\n"
                + "  HOST=\"${URL#https://}\"; HOST=\"${HOST%%/*}\"\n"
                + "  case \"$HOST\" in ''|*@*) echo '[TOOL ERROR: UNTRUSTED_SOURCE - local or credentialed source rejected]' >&2; return 2 ;; esac\n"
                + "  HOST_CLEAN=\"${HOST%%:*}\"\n"
                + "  case \"$HOST_CLEAN\" in ''|localhost|*.localhost|127.*|10.*|192.168.*|169.254.*) echo '[TOOL ERROR: UNTRUSTED_SOURCE - local or credentialed source rejected]' >&2; return 2 ;; esac\n"
                + "  SUM_LC=$(printf '%s' \"$SUM\" | tr 'A-F' 'a-f')\n"
                + "  if [ \"$SUM_LC\" = auto ]; then\n"
                + "    agent_tool_trusted_host \"$HOST_CLEAN\" || { echo '[TOOL ERROR: INTEGRITY_REQUIRED - auto digest only allowed on trusted release hosts; provide 64-character SHA-256]' >&2; return 2; }\n"
                + "    return 0\n"
                + "  fi\n"
                + "  [ \"${#SUM}\" -eq 64 ] && case \"$SUM\" in *[!A-Fa-f0-9]*) false ;; *) true ;; esac || { echo '[TOOL ERROR: INTEGRITY_REQUIRED - provide official 64-character SHA-256 (or auto on trusted hosts)]' >&2; return 2; }\n"
                + "}\n"
                + "agent_tool_acquire() {\n"
                + "  [ \"$#\" -ge 5 ] && [ \"$#\" -le 6 ] || { echo 'usage: agent_tool_acquire name version abi url <sha256|auto> [filename]' >&2; return 2; }\n"
                + "  agent_tool_part \"$1\" && agent_tool_part \"$2\" && agent_tool_part \"$3\" || return $?\n"
                + "  agent_tool_validate_source \"$4\" \"$5\" || return $?\n"
                + "  N=\"$1\"; V=\"$2\"; ABI=\"$3\"; URL=\"$4\"; SUM_LC=$(printf '%s' \"$5\" | tr 'A-F' 'a-f')\n"
                + "  D=$(agent_tool_shared \"$N\" \"$V\" \"$ABI\") || return $?\n"
                + "  mkdir -p \"$D/_downloads\" || return $?\n"
                + "  F=${6:-${URL##*/}}; F=${F%%\\?*}; [ -n \"$F\" ] || F=\"$N-$V.download\"\n"
                + "  agent_tool_part \"$F\" || return $?; OUT=\"$D/_downloads/$F\"\n"
                + "  if [ -s \"$OUT\" ]; then\n"
                + "    ACT=$(agent_tool_sha256 \"$OUT\" | tr 'A-F' 'a-f')\n"
                + "    if [ \"$SUM_LC\" = auto ]; then\n"
                + "      agent_tool_verify_artifact \"$OUT\" >/dev/null 2>&1 && { echo \"cached_download=$OUT\"; echo \"sha256=$ACT\"; echo \"dir=$D\"; return 0; }\n"
                + "    elif [ \"$ACT\" = \"$SUM_LC\" ]; then\n"
                + "      echo \"cached_download=$OUT\"; echo \"sha256=$ACT\"; echo \"dir=$D\"; return 0\n"
                + "    fi\n"
                + "    rm -f \"$OUT\"\n"
                + "  fi\n"
                + "  TMP=\"$OUT.tmp.$$\"; rm -f \"$TMP\"\n"
                + "  if command -v curl >/dev/null 2>&1; then curl -L --fail --retry 2 -o \"$TMP\" \"$URL\"; elif command -v wget >/dev/null 2>&1; then wget -O \"$TMP\" \"$URL\"; else echo '[TOOL ERROR: DOWNLOADER_MISSING - curl/wget unavailable]' >&2; return 127; fi\n"
                + "  RC=$?; [ \"$RC\" -eq 0 ] || { rm -f \"$TMP\"; return \"$RC\"; }\n"
                + "  ACT=$(agent_tool_sha256 \"$TMP\" | tr 'A-F' 'a-f')\n"
                + "  if [ \"$SUM_LC\" = auto ]; then\n"
                + "    agent_tool_verify_artifact \"$TMP\" >/dev/null || { rm -f \"$TMP\"; return 1; }\n"
                + "  else\n"
                + "    [ \"$ACT\" = \"$SUM_LC\" ] || { rm -f \"$TMP\"; echo '[TOOL ERROR: INTEGRITY_MISMATCH - downloaded SHA-256 differs from expected official digest]' >&2; return 1; }\n"
                + "  fi\n"
                + "  mv \"$TMP\" \"$OUT\" && chmod 600 \"$OUT\"\n"
                + "  echo \"downloaded=$OUT\"; echo \"sha256=$ACT\"; echo \"dir=$D\"\n"
                + "}\n"
                + "agent_tool_acquire_known() {\n"
                + "  N=\"$1\"; V=\"${2:-}\"; ABI=\"${3:-$(getprop ro.product.cpu.abi 2>/dev/null || echo unknown)}\"; SUM=\"${4:-}\"\n"
                + "  agent_tool_part \"$N\" || return $?\n"
                + "  if [ -z \"$V\" ]; then case \"$N\" in jadx) V=1.5.1 ;; smali|baksmali) V=2.5.2 ;; apktool) V=2.9.3 ;; uber-apk-signer) V=1.3.0 ;; *) V=1.0.0 ;; esac; fi\n"
                + "  agent_tool_part \"$V\" && agent_tool_part \"$ABI\" || return $?\n"
                + "  P=$(agent_tool_find \"$N\" 2>/dev/null); case \"$P\" in /*) echo \"cached_route=$P\"; return 0 ;; esac\n"
                + "  URL=$(agent_tool_known_source \"$N\" \"$V\") || { echo \"[TOOL ERROR: NO_CURATED_SOURCE - research official source and SHA-256, then use agent_tool_setup]\" >&2; return 2; }\n"
                + "  [ -n \"$SUM\" ] || { echo \"[TOOL ERROR: INTEGRITY_REQUIRED - curated URL found; pass <sha256|auto>: agent_tool_acquire_known $N $V $ABI auto]\" >&2; return 2; }\n"
                + "  agent_tool_setup \"$N\" \"$V\" \"$ABI\" \"$URL\" \"$SUM\"\n"
                + "}\n"
                + "agent_tool_setup() {\n"
                + "  [ \"$#\" -ge 5 ] && [ \"$#\" -le 6 ] || { echo 'usage: agent_tool_setup name version abi url <sha256|auto> [entry]' >&2; return 2; }\n"
                + "  N=\"$1\"; V=\"$2\"; ABI=\"$3\"; URL=\"$4\"; SUM=\"$5\"; ENTRY=\"${6:-$N}\"\n"
                + "  agent_tool_part \"$N\" && agent_tool_part \"$V\" && agent_tool_part \"$ABI\" && agent_tool_part \"$ENTRY\" || return $?\n"
                + "  agent_tool_validate_source \"$URL\" \"$SUM\" || return $?\n"
                + "  P=$(agent_tool_find \"$N\" 2>/dev/null); case \"$P\" in /*) echo \"cached_route=$P\"; return 0 ;; esac\n"
                + "  agent_tool_acquire \"$N\" \"$V\" \"$ABI\" \"$URL\" \"$SUM\" || return $?\n"
                + "  D=\"$TOOLS/shared/$N/$V/$ABI\"; F=\"${URL##*/}\"; F=\"${F%%\\?*}\"; [ -n \"$F\" ] || F=\"$N-$V.download\"\n"
                + "  IN=\"$D/_downloads/$F\"; [ -s \"$IN\" ] || { echo 'tool setup: downloaded file missing' >&2; return 1; }\n"
                + "  ACT=$(agent_tool_sha256 \"$IN\" | tr 'A-F' 'a-f'); SUM_LC=$(printf '%s' \"$SUM\" | tr 'A-F' 'a-f')\n"
                + "  if [ \"$SUM_LC\" != auto ] && [ \"$ACT\" != \"$SUM_LC\" ]; then echo '[TOOL ERROR: INTEGRITY_MISMATCH - cached artifact changed]' >&2; return 1; fi\n"
                + "  case \"$F\" in\n"
                + "    *.jar) OUT=\"$D/$N.jar\"; cp \"$IN\" \"$OUT\" ;;\n"
                + "    *.zip) command -v unzip >/dev/null 2>&1 || { echo 'tool setup: unzip unavailable' >&2; return 127; }; unzip -oq \"$IN\" -d \"$D\" ;;\n"
                + "    *.tar.gz|*.tgz) command -v tar >/dev/null 2>&1 || { echo 'tool setup: tar unavailable' >&2; return 127; }; tar -xzf \"$IN\" -C \"$D\" ;;\n"
                + "    *.tar.xz|*.txz) command -v tar >/dev/null 2>&1 || { echo 'tool setup: tar unavailable' >&2; return 127; }; tar -xJf \"$IN\" -C \"$D\" ;;\n"
                + "    *.tar.bz2|*.tbz2) command -v tar >/dev/null 2>&1 || { echo 'tool setup: tar unavailable' >&2; return 127; }; tar -xjf \"$IN\" -C \"$D\" ;;\n"
                + "    *.tar) command -v tar >/dev/null 2>&1 || { echo 'tool setup: tar unavailable' >&2; return 127; }; tar -xf \"$IN\" -C \"$D\" ;;\n"
                + "    *) cp \"$IN\" \"$D/$ENTRY\" ;;\n"
                + "  esac\n"
                + "  J=$(find \"$D\" -type f -name '*.jar' 2>/dev/null | head -1)\n"
                + "  if [ -f \"$J\" ] && { [ \"$F\" = *.jar ] || [ ! -f \"$D/$ENTRY\" ]; }; then\n"
                + "    chmod 600 \"$J\"; agent_tool_verify_artifact \"$J\" >/dev/null || { rm -f \"$J\"; echo \"tool setup: downloaded archive failed verification\" >&2; return 1; }\n"
                + "    agent_tool_register_shared \"$N\" \"$V\" \"$ABI\" \"$J\" java-jar; RC=$?; [ \"$RC\" -eq 0 ] && agent_tool_record_provenance \"$N\" \"$V\" \"$ABI\" \"$URL\" \"$ACT\"; return \"$RC\"\n"
                + "  fi\n"
                + "  X=$(find \"$D\" -type f \\( -name \"$ENTRY\" -o -name \"$N\" -o -name \"$N.sh\" \\) 2>/dev/null | head -1)\n"
                + "  [ -n \"$X\" ] && [ -f \"$X\" ] || { echo \"tool setup: entry $ENTRY not found under $D\" >&2; return 1; }\n"
                + "  agent_tool_verify_artifact \"$X\" || return 1; chmod 700 \"$X\"\n"
                + "  agent_tool_register_shared \"$N\" \"$V\" \"$ABI\" \"$X\" executable; RC=$?; [ \"$RC\" -eq 0 ] && agent_tool_record_provenance \"$N\" \"$V\" \"$ABI\" \"$URL\" \"$ACT\"; return \"$RC\"\n"
                + "}\n"
                + "agent_tool_find() {\n"
                + "  N=\"$1\"; [ \"$N\" = python ] && N=python3\n"
                + "  case \"$N\" in python3) CANDIDATES='python3 python' ;; node) CANDIDATES='node nodejs' ;; pip3) CANDIDATES='pip3 pip' ;; *) CANDIDATES=\"$N\" ;; esac\n"
                + "  [ \"$N\" = java ] && [ -x \"$TOOLS/jdk/bin/java\" ] && { printf '%s\\n' \"$TOOLS/jdk/bin/java\"; return 0; }\n"
                + "  P=$(tool_index_route \"$N\"); case \"$P\" in /*) { [ -x \"$P\" ] || [ -f \"$P\" ]; } && { printf '%s\\n' \"$P\"; return 0; } ;; esac\n"
                + "  for A in $CANDIDATES; do\n"
                + "    for F in \"$TOOLS/bin/$A\" \"$TOOLS/py/bin/$A\" \"$TOOLS/npm/node_modules/.bin/$A\" \"$TOOLS/shared/\"*/*/*/\"$A\" \"$TERMUX_BIN/$A\" /system/bin/\"$A\" /system/xbin/\"$A\" /vendor/bin/\"$A\"; do\n"
                + "      [ -x \"$F\" ] && { printf '%s\\n' \"$F\"; return 0; }\n"
                + "    done\n"
                + "    P=$(command -v \"$A\" 2>/dev/null)\n"
                + "    case \"$P\" in /*) [ -x \"$P\" ] && { printf '%s\\n' \"$P\"; return 0; } ;; esac\n"
                + "  done\n"
                + "  if [ -d \"$TOOLS/shared\" ] && [ -n \"$(ls -A \"$TOOLS/shared\" 2>/dev/null)\" ]; then\n"
                + "    U=$(find \"$TOOLS/shared\" -maxdepth 5 -type f \\( -name \"$N-*.jar\" -o -name \"$N.jar\" -o -name \"${N}_*.jar\" \\) 2>/dev/null | head -1)\n"
                + "    [ -n \"$U\" ] && [ -f \"$U\" ] && { echo \"unregistered_artifact=$U (run agent_tool_register_shared after a harmless check)\" >&2; printf '%s\\n' \"$U\"; return 0; }\n"
                + "  fi\n"
                + "  rt_find \"$N\"\n"
                + "}\n"
                + "agent_tool_resolve() {\n"
                + "  N=\"$1\"; [ -n \"$N\" ] || { echo 'usage: agent_tool_resolve name' >&2; return 2; }\n"
                + "  P=$(agent_tool_find \"$N\")\n"
                + "  if [ -n \"$P\" ]; then\n"
                + "    case \"$P\" in *.jar) echo \"tool=$N kind=java-archive path=$P invoke=agent_tool_exec $N\" ;; *) echo \"tool=$N kind=executable path=$P invoke=$P\" ;; esac\n"
                + "    return 0\n"
                + "  fi\n"
                + "  echo \"tool=$N missing; install via 'agent_tool_pkg_install <pkg|pip|npm> <package> [bin]' (when runtime exists) OR research official HTTPS release then run: agent_tool_setup $N <version> <abi> <https-url> <sha256|auto> [entry].\"\n"
                + "  return 127\n"
                + "}\n"
                + "agent_tool_pkg_install() {\n"
                + "  [ \"$#\" -ge 2 ] && [ \"$#\" -le 3 ] || { echo 'usage: agent_tool_pkg_install <pkg|pip|npm> <package> [binary]' >&2; return 2; }\n"
                + "  MGR=\"$1\"; PKG=\"$2\"; BIN=\"${3:-$2}\"\n"
                + "  agent_tool_part \"$PKG\" && agent_tool_part \"$BIN\" || return $?\n"
                + "  case \"$MGR\" in\n"
                + "    pip)\n"
                + "      PY=$(agent_tool_find python3 2>/dev/null) || { echo '[TOOL ERROR: RUNTIME_MISSING - python3 unavailable for pip]' >&2; return 127; }\n"
                + "      mkdir -p \"$TOOLS/py\" || return $?\n"
                + "      \"$PY\" -m pip install --no-input --upgrade --target \"$TOOLS/py\" \"$PKG\" 2>&1 || return $?\n"
                + "      chmod 700 \"$TOOLS/py/bin/\"* 2>/dev/null || true\n"
                + "      export PATH=\"$TOOLS/py/bin:$PATH\" PYTHONPATH=\"$TOOLS/py${PYTHONPATH:+:$PYTHONPATH}\"\n"
                + "      X=$(agent_tool_find \"$BIN\" 2>/dev/null)\n"
                + "      if [ -n \"$X\" ] && [ -x \"$X\" ]; then agent_tool_register_shared \"$BIN\" pip noarch \"$X\" pip-tool && { echo \"installed=$X\"; return 0; }; fi\n"
                + "      \"$PY\" -c \"import importlib.util, sys; sys.exit(0 if importlib.util.find_spec('$PKG') else 1)\" 2>/dev/null && { echo \"installed_module=$PKG target=$TOOLS/py\"; return 0; }\n"
                + "      echo \"pkg_install: $PKG installed under $TOOLS/py but $BIN missing\" >&2; return 1 ;;\n"
                + "    npm)\n"
                + "      NPM=$(agent_tool_find npm 2>/dev/null) || { echo '[TOOL ERROR: RUNTIME_MISSING - npm unavailable]' >&2; return 127; }\n"
                + "      mkdir -p \"$TOOLS/npm\" || return $?\n"
                + "      \"$NPM\" install --prefix \"$TOOLS/npm\" \"$PKG\" 2>&1 || return $?\n"
                + "      export PATH=\"$TOOLS/npm/node_modules/.bin:$PATH\"\n"
                + "      X=$(agent_tool_find \"$BIN\" 2>/dev/null)\n"
                + "      [ -n \"$X\" ] && [ -x \"$X\" ] && { agent_tool_register_shared \"$BIN\" npm noarch \"$X\" npm-tool; echo \"installed=$X\"; return 0; }\n"
                + "      echo \"pkg_install: $PKG installed under $TOOLS/npm\" >&2; return 0 ;;\n"
                + "    pkg)\n"
                + "      [ -n \"$RT\" ] && { [ -x \"$RT/bin/pkg\" ] || [ -x \"$RT/bin/apt-get\" ]; } || { echo '[TOOL ERROR: TERMUX_MISSING - Termux pkg/apt unavailable on device]' >&2; return 127; }\n"
                + "      if [ -x \"$RT/bin/pkg\" ]; then PREFIX=\"$RT\" PATH=\"$RT/bin:$PATH\" \"$RT/bin/pkg\" install -y \"$PKG\" 2>&1 || return $?; else PREFIX=\"$RT\" PATH=\"$RT/bin:$PATH\" DEBIAN_FRONTEND=noninteractive \"$RT/bin/apt-get\" install -y \"$PKG\" 2>&1 || return $?; fi\n"
                + "      ABI=$(getprop ro.product.cpu.abi 2>/dev/null || echo unknown)\n"
                + "      X=$(agent_tool_find \"$BIN\" 2>/dev/null)\n"
                + "      [ -n \"$X\" ] && [ -x \"$X\" ] && { agent_tool_register_shared \"$BIN\" termux \"$ABI\" \"$X\" termux-pkg; echo \"installed=$X\"; return 0; }\n"
                + "      echo \"pkg_install: $PKG installed in Termux\" >&2; return 0 ;;\n"
                + "    *) echo 'usage: agent_tool_pkg_install <pkg|pip|npm> <package> [binary]' >&2; return 2 ;;\n"
                + "  esac\n"
                + "}\n"
                + "agent_app_resolve() {\n"
                + "  [ \"$#\" -eq 1 ] && [ -n \"$1\" ] || { echo 'usage: agent_app_resolve <package_or_keyword>' >&2; return 2; }\n"
                + "  Q=\"$1\"\n"
                + "  case \"$Q\" in *.*)\n"
                + "    P=$(pm path \"$Q\" 2>/dev/null | head -1)\n"
                + "    if [ -n \"$P\" ]; then echo \"app=$Q status=installed path=${P#package:}\"; return 0; fi ;;\n"
                + "  esac\n"
                + "  M=$(pm list packages 2>/dev/null | grep -iF \"$Q\" | head -10)\n"
                + "  if [ -n \"$M\" ]; then echo \"app_query=$Q status=installed\"; printf '%s\\n' \"$M\"; return 0; fi\n"
                + "  echo \"app=$Q status=missing; research official HTTPS APK release (F-Droid / GitHub) then run: agent_app_install <name_or_pkg> <https-url> <sha256|auto>\"\n"
                + "  return 127\n"
                + "}\n"
                + "agent_app_install() {\n"
                + "  [ \"$#\" -eq 3 ] || { echo 'usage: agent_app_install <name_or_pkg> <https-url> <sha256|auto>' >&2; return 2; }\n"
                + "  N=\"$1\"; URL=\"$2\"; SUM=\"$3\"\n"
                + "  agent_tool_part \"$N\" || return $?\n"
                + "  agent_tool_validate_source \"$URL\" \"$SUM\" || return $?\n"
                + "  case \"$N\" in *.*) P=$(pm path \"$N\" 2>/dev/null | head -1); [ -n \"$P\" ] && { echo \"app=$N status=already_installed path=${P#package:}\"; return 0; } ;; esac\n"
                + "  mkdir -p \"$TOOLS/apks\" || return $?\n"
                + "  APK=\"$TOOLS/apks/$N.apk\"; SUM_LC=$(printf '%s' \"$SUM\" | tr 'A-F' 'a-f')\n"
                + "  if [ -s \"$APK\" ]; then\n"
                + "    ACT=$(agent_tool_sha256 \"$APK\" | tr 'A-F' 'a-f')\n"
                + "    if { [ \"$SUM_LC\" != auto ] && [ \"$ACT\" != \"$SUM_LC\" ]; } || ! agent_tool_verify_artifact \"$APK\" >/dev/null 2>&1; then rm -f \"$APK\"; fi\n"
                + "  fi\n"
                + "  if [ ! -s \"$APK\" ]; then\n"
                + "    TMP=\"$APK.tmp.$$\"; rm -f \"$TMP\"\n"
                + "    if command -v curl >/dev/null 2>&1; then curl -L --fail --retry 2 -o \"$TMP\" \"$URL\"; elif command -v wget >/dev/null 2>&1; then wget -O \"$TMP\" \"$URL\"; else echo '[TOOL ERROR: DOWNLOADER_MISSING - curl/wget unavailable]' >&2; return 127; fi\n"
                + "    RC=$?; [ \"$RC\" -eq 0 ] || { rm -f \"$TMP\"; return \"$RC\"; }\n"
                + "    ACT=$(agent_tool_sha256 \"$TMP\" | tr 'A-F' 'a-f')\n"
                + "    if [ \"$SUM_LC\" != auto ] && [ \"$ACT\" != \"$SUM_LC\" ]; then rm -f \"$TMP\"; echo '[TOOL ERROR: INTEGRITY_MISMATCH - downloaded SHA-256 differs from expected official digest]' >&2; return 1; fi\n"
                + "    agent_tool_verify_artifact \"$TMP\" >/dev/null || { rm -f \"$TMP\"; return 1; }\n"
                + "    if command -v unzip >/dev/null 2>&1; then unzip -l \"$TMP\" 2>/dev/null | grep -q 'AndroidManifest\\.xml' || { rm -f \"$TMP\"; echo '[TOOL ERROR: INVALID_APK - AndroidManifest.xml missing]' >&2; return 1; }; fi\n"
                + "    mv \"$TMP\" \"$APK\" && chmod 644 \"$APK\"\n"
                + "  fi\n"
                + "  ACT=$(agent_tool_sha256 \"$APK\" | tr 'A-F' 'a-f')\n"
                + "  agent_tool_record_provenance \"$N\" apk noarch \"$URL\" \"$ACT\"\n"
                + "  agent_tool_register_shared \"$N\" apk noarch \"$APK\" android-apk || true\n"
                + "  if [ \"$(id -u 2>/dev/null)\" = 0 ]; then\n"
                + "    OUT=$(pm install -r -g \"$APK\" 2>&1 || pm install -r \"$APK\" 2>&1)\n"
                + "    echo \"$OUT\"; echo \"apk_cached=$APK sha256=$ACT\"\n"
                + "    case \"$OUT\" in *Success*) return 0 ;; *) return 1 ;; esac\n"
                + "  fi\n"
                + "  echo \"apk_cached=$APK sha256=$ACT status=pending_user_install\"\n"
                + "  am start -a android.intent.action.VIEW -d \"file://$APK\" -t application/vnd.android.package-archive 2>/dev/null || true\n"
                + "  return 0\n"
                + "}\n"
                + "for _T in java python3 python node jadx apktool smali baksmali apksigner zipalign; do\n"
                + "  agent_tool_find \"$_T\" >/dev/null 2>&1 || unset -f \"$_T\" 2>/dev/null\n"
                + "done\n"
                + "agent_tool_find java >/dev/null 2>&1 || unset -f jadx_jar jvm_run rt_java 2>/dev/null\n"
                + "{ agent_tool_find smali >/dev/null 2>&1 || agent_tool_find baksmali >/dev/null 2>&1; } || unset -f smali_patch_boolean smali_list_methods 2>/dev/null\n"
                + "unset _T\n";
    }
}

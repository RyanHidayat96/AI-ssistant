package com.aissistant.app.execution;

/** Shared shell workspace bootstrap and portable tool-resolution contract. */
public final class ToolWorkspace {
    private ToolWorkspace() { }
    /** Make known JADX invocations use the tested CLI entry point even when the model spells a bare or absolute Java path. */
    public static String normalizeKnownToolInvocation(String command) {
        if (command == null || command.isEmpty()) return command == null ? "" : command;
        java.util.regex.Matcher sharedRunner = java.util.regex.Pattern.compile(
                "(?i)(?<![A-Za-z0-9_.-])(?:[^\\s;|&]*/)?jadx-run(?=\\s|$)").matcher(command);
        if (sharedRunner.find()) {
            command = sharedRunner.replaceAll(java.util.regex.Matcher.quoteReplacement("java -jar \"$(jadx_jar)\""));
        }
        java.util.regex.Matcher bareJadx = java.util.regex.Pattern.compile("(?i)(^|[;&|]\\s*)jadx(?=\\s)").matcher(command);
        if (bareJadx.find()) {
            String replacement = bareJadx.group(1) + "java -jar \"$(jadx_jar)\"";
            command = command.substring(0, bareJadx.start()) + replacement + command.substring(bareJadx.end());
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(
                "(?i)([A-Za-z0-9_./$-]*java)\\s+(?:-jar\\s+([^\\s;]*jadx[^\\s;]*-all\\.jar)|-cp\\s+([^\\s;]*jadx[^\\s;]*-all\\.jar)\\s+jadx\\.cli\\.JadxCLI)")
                .matcher(command);
        if (!matcher.find()) return command;
        String jar = matcher.group(2) == null ? matcher.group(3) : matcher.group(2);
        String replacement = "mkdir -p \"$WD/tmp\"; export LD_LIBRARY_PATH=\"$TOOLS/tlib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}\"; "
                + matcher.group(1) + " -Djava.io.tmpdir=\"$WD/tmp\" -cp " + jar + " jadx.cli.JadxCLI";
        return command.substring(0, matcher.start()) + replacement + command.substring(matcher.end());
    }

    /** Shell prologue that gives every agent command one strict location per tool scope. */
    public static String bootstrap(String wd, String tools) {
        String qWd = shellQuote(wd);
        String qTools = shellQuote(tools);
        return "cd " + qWd + " 2>/dev/null; export WD=" + qWd + "; export TOOLS=" + qTools + "\nrt_prefix() {\n  for R in /data/data /data/user/0 /data_mirror/data_ce/null/0 /data_mirror/data_ce/default/0 /data_mirror/data_ce/0 /mnt/user/0; do\n    for D in \"$R\"/*/files/usr; do\n      { [ -x \"$D/bin/sh\" ] || [ -x \"$D/bin/bash\" ]; } || continue\n      case \"$D\" in *aissistant*) continue ;; esac\n      printf '%s\\n' \"$D\"\n      return 0\n    done\n  done\n  return 1\n}\nRT=$(rt_prefix)\nexport RT\nrt_java() {\n  if [ -x \"$TOOLS/jdk/bin/java\" ]; then printf '%s\\n' \"$TOOLS/jdk/bin/java\"; return 0; fi\n  for J in \"$RT\"/lib/jvm/*/bin/java \"$RT\"/bin/java; do\n    if [ -x \"$J\" ]; then printf '%s\\n' \"$J\"; return 0; fi\n  done\n  return 1\n}\nrt_find() {\n  N=\"$1\"\n  P=$(command -v \"$N\" 2>/dev/null)\n  if [ -n \"$P\" ]; then printf '%s\\n' \"$P\"; return 0; fi\n  if [ \"$N\" = java ]; then\n    P=$(rt_java)\n    if [ -n \"$P\" ]; then printf '%s\\n' \"$P\"; return 0; fi\n  fi\n  for F in \"$TOOLS/bin/$N\" \"$TOOLS/shared/\"*/*/*/\"$N\" \"$RT\"/bin/\"$N\" \"$RT\"/lib/jvm/*/bin/\"$N\" /system/bin/\"$N\" /vendor/bin/\"$N\"; do\n    if [ -x \"$F\" ]; then printf '%s\\n' \"$F\"; return 0; fi\n  done\n  return 1\n}\nrt_list() {\n  echo \"runtime_prefix=${RT:-none}\"\n  for B in \"$RT\"/bin/* \"$RT\"/lib/jvm/*/bin/*; do\n    [ -x \"$B\" ] && [ ! -d \"$B\" ] && printf '%s\\n' \"${B##*/}\"\n  done 2>/dev/null | sort -u | head -40\n  echo \"TOOLING THAT ALREADY COVERS COMMON NEEDS (a JVM alone covers archive create/extract, signing and keystores):\"\n  J=$(rt_java)\n  [ -n \"$J\" ] && echo \"  jvm=$J\"\n}\njadx_jar() { ls \"$TOOLS\"/lib/jadx-*-all.jar \"$TOOLS\"/shared/jadx/*/*/lib/jadx-*-all.jar 2>/dev/null | head -1; }\nexport TOOL_SESSION=\"$WD/.tools\"\nmkdir -p \"$TOOL_SESSION\" \"$TOOLS/shared\"\nTERMUX_BIN=\"$RT/bin\"\nBASE_PATH=\"$PATH\"\nPATH=\"$TOOLS/bin:$TOOLS/jdk/bin\"\nfor D in \"$TOOLS/shared/\"*/*/* \"$TOOLS/shared/\"*/*/*/bin \"$TOOLS/shared/\"*/*; do\n  [ -d \"$D\" ] && PATH=\"$PATH:$D\"\ndone\nPATH=\"$PATH:$BASE_PATH\"\n[ -d \"$TERMUX_BIN\" ] && PATH=\"$PATH:$TERMUX_BIN\"\nfor D in \"$RT\"/lib/jvm/*/bin; do\n  [ -d \"$D\" ] && PATH=\"$PATH:$D\"\ndone\nexport PATH TERMUX_BIN\nagent_tool_find() {\n  N=\"$1\"\n  [ \"$N\" = python ] && N=python3\n  if [ \"$N\" = java ] && [ -x \"$TOOLS/jdk/bin/java\" ]; then printf '%s\\n' \"$TOOLS/jdk/bin/java\"; return 0; fi\n  for F in \"$TOOLS/bin/$N\" \"$TOOLS/shared/\"*/*/*/\"$N\" \"$TERMUX_BIN/$N\" /system/bin/\"$N\" /system/xbin/\"$N\" /vendor/bin/\"$N\"; do\n    if [ -x \"$F\" ]; then printf '%s\\n' \"$F\"; return 0; fi\n  done\n  rt_find \"$N\"\n}\nagent_tool_require() {\n  P=$(agent_tool_find \"$1\") || { echo \"$1: not found. Run agent_tool_list before acquisition.\" >&2; return 127; }\n  printf '%s\\n' \"$P\"\n}\njava() {\n  J=\"$(rt_java)\"\n  if [ ! -x \"$J\" ]; then command java \"$@\"; return; fi\n  mkdir -p \"$WD/tmp\"\n  case \"$1:$2\" in\n    -jar:*jadx*-all.jar)\n      shift 2\n      LD_LIBRARY_PATH=\"$TOOLS/tlib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}\" \"$J\" -Djava.io.tmpdir=\"$WD/tmp\" -cp \"$(jadx_jar)\" jadx.cli.JadxCLI \"$@\"\n      ;;\n    *)\n      LD_LIBRARY_PATH=\"$TOOLS/tlib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}\" \"$J\" -Djava.io.tmpdir=\"$WD/tmp\" \"$@\"\n      ;;\n  esac\n}\npython3() { P=$(agent_tool_find python3) || { echo 'python3: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; \"$P\" \"$@\"; }\npython() { python3 \"$@\"; }\nnode() { P=$(agent_tool_find node) || { echo 'node: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; \"$P\" \"$@\"; }\napktool() { P=$(agent_tool_find apktool) || { echo 'apktool: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; \"$P\" \"$@\"; }\nsmali() { P=$(agent_tool_find smali) || { echo 'smali: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; \"$P\" \"$@\"; }\nbaksmali() { P=$(agent_tool_find baksmali) || { echo 'baksmali: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; \"$P\" \"$@\"; }\napksigner() { P=$(agent_tool_find apksigner) || { echo 'apksigner: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; \"$P\" \"$@\"; }\nzipalign() { P=$(agent_tool_find zipalign) || { echo 'zipalign: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; \"$P\" \"$@\"; }\nagent_tool_list() {\n  echo 'REGISTERED TOOLS:'\n  cat \"$TOOLS/tool-index.tsv\" 2>/dev/null\n  echo 'LOCAL CANDIDATES (verify selected candidate once):'\n  cat \"$TOOLS/tool-candidates.tsv\" 2>/dev/null\n  echo 'PLATFORM RUNTIME (discovered live; prefer these over downloading or writing anything):'\n  rt_list\n}\nagent_tool_part() { case \"$1\" in ''|*[!A-Za-z0-9._+-]*) echo 'tool scope: invalid name/version/ABI' >&2; return 2 ;; esac; }\nagent_tool_shared() {\n  [ \"$#\" -eq 3 ] || { echo 'usage: agent_tool_shared name version abi' >&2; return 2; }\n  agent_tool_part \"$1\" && agent_tool_part \"$2\" && agent_tool_part \"$3\" || return $?\n  D=\"$TOOLS/shared/$1/$2/$3\"\n  mkdir -p \"$D\" && chmod 700 \"$D\" && printf '%s\\n' \"$D\"\n}\nagent_tool_session() {\n  [ \"$#\" -eq 1 ] || { echo 'usage: agent_tool_session name' >&2; return 2; }\n  agent_tool_part \"$1\" || return $?\n  D=\"$TOOL_SESSION/$1\"\n  mkdir -p \"$D\" && chmod 700 \"$D\" && printf '%s\\n' \"$D\"\n}\nagent_tool_acquire() {\n  [ \"$#\" -ge 4 ] && [ \"$#\" -le 5 ] || { echo 'usage: agent_tool_acquire name version abi url [filename]' >&2; return 2; }\n  agent_tool_part \"$1\" && agent_tool_part \"$2\" && agent_tool_part \"$3\" || return $?\n  case \"$4\" in http://*|https://*) ;; *) echo 'tool acquire: url must be http(s)' >&2; return 2 ;; esac\n  D=$(agent_tool_shared \"$1\" \"$2\" \"$3\") || return $?\n  mkdir -p \"$D/_downloads\" || return $?\n  F=${5:-${4##*/}}\n  F=${F%%\\?*}\n  [ -n \"$F\" ] || F=\"$1-$2.download\"\n  agent_tool_part \"$F\" || return $?\n  OUT=\"$D/_downloads/$F\"\n  if [ -s \"$OUT\" ]; then echo \"cached_download=$OUT\"; echo \"dir=$D\"; return 0; fi\n  TMP=\"$OUT.tmp.$$\"\n  rm -f \"$TMP\"\n  if command -v curl >/dev/null 2>&1; then\n    curl -L --fail --retry 2 -o \"$TMP\" \"$4\"\n  elif command -v wget >/dev/null 2>&1; then\n    wget -O \"$TMP\" \"$4\"\n  else\n    echo 'tool acquire: curl/wget missing; install a downloader through the smallest compatible path first' >&2\n    return 127\n  fi\n  RC=$?\n  [ \"$RC\" -eq 0 ] || { rm -f \"$TMP\"; return \"$RC\"; }\n  mv \"$TMP\" \"$OUT\" && chmod 600 \"$OUT\"\n  echo \"downloaded=$OUT\"\n  echo \"dir=$D\"\n  echo 'next: unpack/install only inside dir, run harmless --help/--version or sample test, then agent_tool_register_shared name version abi executable context'\n}\nagent_tool_register_shared() {\n  [ \"$#\" -eq 5 ] || { echo 'usage: agent_tool_register_shared name version abi executable context' >&2; return 2; }\n  agent_tool_part \"$1\" && agent_tool_part \"$2\" && agent_tool_part \"$3\" && agent_tool_part \"$5\" || return $?\n  [ -x \"$4\" ] || { echo 'tool register: executable test failed' >&2; return 1; }\n  printf '%s\\t%s\\t%s\\t%s\\t%s\\n' \"$1\" \"$2\" \"$3\" \"$4\" \"$5\" >> \"$TOOLS/tool-index.tsv\"\n  printf '%s | %s | %s | %s | %s\\n' \"$1\" \"$2\" \"$3\" \"$4\" \"$5\" >> \"$TOOLS/agent-tools.md\"\n}\n";
    }

    /**
     * Definitions appended after the bootstrap replace only resolver helpers. `command -v` reports
     * shell functions too; accepting that result made wrappers resolve to themselves and recurse.
     * These helpers accept executable paths only, then try ordinary aliases before cache/download work.
     */
    public static String resolverOverrides() {
        return "\nrt_find() {\n"
                + "  N=\"$1\"\n"
                + "  P=$(command -v \"$N\" 2>/dev/null)\n"
                + "  case \"$P\" in /*) [ -x \"$P\" ] && { printf '%s\\n' \"$P\"; return 0; } ;; esac\n"
                + "  if [ \"$N\" = java ]; then P=$(rt_java); [ -n \"$P\" ] && { printf '%s\\n' \"$P\"; return 0; }; fi\n"
                + "  for F in \"$TOOLS/bin/$N\" \"$TOOLS/shared/\"*/*/*/\"$N\" \"$RT\"/bin/\"$N\" \"$RT\"/lib/jvm/*/bin/\"$N\" /system/bin/\"$N\" /vendor/bin/\"$N\"; do\n"
                + "    [ -x \"$F\" ] && { printf '%s\\n' \"$F\"; return 0; }\n"
                + "  done\n"
                + "  return 1\n"
                + "}\n"
                + "agent_tool_find() {\n"
                + "  N=\"$1\"; [ \"$N\" = python ] && N=python3\n"
                + "  case \"$N\" in python3) CANDIDATES='python3 python' ;; node) CANDIDATES='node nodejs' ;; pip3) CANDIDATES='pip3 pip' ;; *) CANDIDATES=\"$N\" ;; esac\n"
                + "  [ \"$N\" = java ] && [ -x \"$TOOLS/jdk/bin/java\" ] && { printf '%s\\n' \"$TOOLS/jdk/bin/java\"; return 0; }\n"
                + "  for A in $CANDIDATES; do\n"
                + "    for F in \"$TOOLS/bin/$A\" \"$TOOLS/shared/\"*/*/*/\"$A\" \"$TERMUX_BIN/$A\" /system/bin/\"$A\" /system/xbin/\"$A\" /vendor/bin/\"$A\"; do\n"
                + "      [ -x \"$F\" ] && { printf '%s\\n' \"$F\"; return 0; }\n"
                + "    done\n"
                + "    P=$(command -v \"$A\" 2>/dev/null)\n"
                + "    case \"$P\" in /*) [ -x \"$P\" ] && { printf '%s\\n' \"$P\"; return 0; } ;; esac\n"
                + "  done\n"
                + "  rt_find \"$N\"\n"
                + "}\n";
    }

    private static String shellQuote(String value) {
        if (value == null || value.isEmpty()) return "''";
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}
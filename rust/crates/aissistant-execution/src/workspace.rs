//! Shell command shaping, output truncation, and background job tracking.

use serde_json::Value;

use fancy_regex::Regex as FancyRegex;
use regex::Regex;
use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};

const HEAD_TRUNCATION_LIMIT: i32 = 1500;
const TAIL_TRUNCATION_LIMIT: i32 = 2500;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn bg_keyword_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?s).*\b(?:nohup|setsid|disown)\b.*")
            .expect("INFALLIBLE: constant background keyword regex")
    })
}

fn shared_runner_re() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        FancyRegex::new(
            r"(?i)(?<![A-Za-z0-9_.-])(?:[^ \t\n\x0B\f\r;|&]*/)?jadx-run(?=[ \t\n\x0B\f\r]|$)",
        )
        .expect("INFALLIBLE: constant shared_runner regex")
    })
}

fn bare_jadx_re() -> &'static FancyRegex {
    static RE: OnceLock<FancyRegex> = OnceLock::new();
    RE.get_or_init(|| {
        FancyRegex::new(r"(?i)(^|[;&|][ \t\n\x0B\f\r]*)jadx(?=[ \t\n\x0B\f\r])")
            .expect("INFALLIBLE: constant bare_jadx regex")
    })
}

fn java_jadx_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)([A-Za-z0-9_./$-]*java)[ \t\n\x0B\f\r]+(?:-jar[ \t\n\x0B\f\r]+([^ \t\n\x0B\f\r;]*jadx[^ \t\n\x0B\f\r;]*-all\.jar)|-cp[ \t\n\x0B\f\r]+([^ \t\n\x0B\f\r;]*jadx[^ \t\n\x0B\f\r;]*-all\.jar)[ \t\n\x0B\f\r]+jadx\.cli\.JadxCLI)",
        )
        .expect("INFALLIBLE: constant java_jadx regex")
    })
}

fn is_java_whitespace(u: u16) -> bool {
    if let Some(ch) = char::from_u32(u32::from(u)) {
        if matches!(ch, '\u{00A0}' | '\u{2007}' | '\u{202F}') {
            return false;
        }
        ch.is_whitespace() || matches!(u, 0x001C..=0x001F)
    } else {
        false
    }
}

fn active_jobs() -> &'static Mutex<HashMap<i64, bool>> {
    static JOBS: OnceLock<Mutex<HashMap<i64, bool>>> = OnceLock::new();
    JOBS.get_or_init(|| Mutex::new(HashMap::new()))
}

fn shell_quote(value: Option<&str>) -> String {
    match value {
        None | Some("") => "''".to_string(),
        Some(v) => format!("'{}'", v.replace('\'', "'\"'\"'")),
    }
}

/// Port of `hasBackgroundProcess` (`app-src/src/com/aissistant/app/execution/ShellCommandShape.java:11`).
pub fn has_background_process(command: Option<String>) -> Result<bool, String> {
    let Some(text) = command else {
        return Ok(false);
    };
    if java_trim(&text).is_empty() {
        return Ok(false);
    }
    let low = text.to_ascii_lowercase();
    if bg_keyword_re().is_match(&low) {
        return Ok(true);
    }

    let units: Vec<u16> = text.encode_utf16().collect();
    let mut single_quote = false;
    let mut double_quote = false;
    let mut escaped = false;
    for (i, &c) in units.iter().enumerate() {
        if escaped {
            escaped = false;
            continue;
        }
        if c == b'\\' as u16 && !single_quote {
            escaped = true;
            continue;
        }
        if c == b'\'' as u16 && !double_quote {
            single_quote = !single_quote;
            continue;
        }
        if c == b'"' as u16 && !single_quote {
            double_quote = !double_quote;
            continue;
        }
        if single_quote || double_quote || c != b'&' as u16 {
            continue;
        }
        let prev_ok = i == 0 || is_java_whitespace(units[i - 1]);
        let next_ok = i + 1 >= units.len() || is_java_whitespace(units[i + 1]);
        if prev_ok && next_ok {
            return Ok(true);
        }
    }
    Ok(false)
}

/// Port of `normalizeKnownToolInvocation` (`app-src/src/com/aissistant/app/execution/ToolWorkspace.java:7`).
pub fn normalize_known_tool_invocation(command: Option<String>) -> Result<String, String> {
    let Some(mut cmd) = command else {
        return Ok(String::new());
    };
    if cmd.is_empty() {
        return Ok(cmd);
    }
    if shared_runner_re().is_match(&cmd).unwrap_or(false) {
        cmd = shared_runner_re()
            .replace_all(&cmd, fancy_regex::NoExpand(r#"java -jar "$(jadx_jar)""#))
            .into_owned();
    }
    if let Ok(Some(caps)) = bare_jadx_re().captures(&cmd)
        && let (Some(full), Some(g1)) = (caps.get(0), caps.get(1))
    {
        let replacement = format!(r#"{}java -jar "$(jadx_jar)""#, g1.as_str());
        cmd = format!(
            "{}{}{}",
            &cmd[..full.start()],
            replacement,
            &cmd[full.end()..]
        );
    }
    if let Some(caps) = java_jadx_re().captures(&cmd)
        && let (Some(full), Some(g1)) = (caps.get(0), caps.get(1))
    {
        let jar = caps
            .get(2)
            .or_else(|| caps.get(3))
            .map(|m| m.as_str())
            .unwrap_or("");
        let replacement = format!(
            "mkdir -p \"$WD/tmp\"; export LD_LIBRARY_PATH=\"$RT/lib:$TOOLS/tlib${{LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}}\"; {} -Djava.io.tmpdir=\"$WD/tmp\" -cp \"{}:$(dirname \"{}\")/*\" jadx.cli.JadxCLI",
            g1.as_str(),
            jar,
            jar
        );
        cmd = format!(
            "{}{}{}",
            &cmd[..full.start()],
            replacement,
            &cmd[full.end()..]
        );
    }
    Ok(cmd)
}

/// Port of `bootstrap` (`app-src/src/com/aissistant/app/execution/ToolWorkspace.java:30`).
pub fn bootstrap(wd: Option<String>, tools: Option<String>) -> Result<String, String> {
    let q_wd = shell_quote(wd.as_deref());
    let q_tools = shell_quote(tools.as_deref());
    Ok(format!(
        "cd {q_wd} 2>/dev/null; umask 022; export WD={q_wd}; export TOOLS={q_tools}\n{}",
        BOOTSTRAP_BODY
    ))
}

const BOOTSTRAP_BODY: &str = r#"rt_prefix() {
  for R in /data/data /data/user/0 /data_mirror/data_ce/null/0 /data_mirror/data_ce/default/0 /data_mirror/data_ce/0 /mnt/user/0; do
    for D in "$R"/*/files/usr; do
      { [ -x "$D/bin/sh" ] || [ -x "$D/bin/bash" ]; } || continue
      case "$D" in *aissistant*) continue ;; esac
      printf '%s\n' "$D"
      return 0
    done
  done
  return 1
}
RT=$(rt_prefix)
export RT
for J in "$TOOLS/jdk" "$RT"/lib/jvm/* "$RT"; do
  if [ -x "$J/bin/java" ]; then export JAVA_HOME="$J"; export PATH="$J/bin:$PATH"; break; fi
done
export LD_LIBRARY_PATH="$RT/lib:$TOOLS/tlib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
rt_java() {
  if [ -x "$TOOLS/jdk/bin/java" ]; then printf '%s\n' "$TOOLS/jdk/bin/java"; return 0; fi
  for J in "$RT"/lib/jvm/*/bin/java "$RT"/bin/java; do
    if [ -x "$J" ]; then printf '%s\n' "$J"; return 0; fi
  done
  return 1
}
rt_find() {
  N="$1"
  P=$(command -v "$N" 2>/dev/null)
  if [ -n "$P" ]; then printf '%s\n' "$P"; return 0; fi
  if [ "$N" = java ]; then
    P=$(rt_java)
    if [ -n "$P" ]; then printf '%s\n' "$P"; return 0; fi
  fi
  for F in "$TOOLS/bin/$N" "$TOOLS/shared/"*/*/*/"$N" "$RT"/bin/"$N" "$RT"/lib/jvm/*/bin/"$N" /system/bin/"$N" /vendor/bin/"$N"; do
    if [ -x "$F" ]; then printf '%s\n' "$F"; return 0; fi
  done
  return 1
}
rt_list() {
  echo "runtime_prefix=${RT:-none}"
  for B in "$RT"/bin/* "$RT"/lib/jvm/*/bin/*; do
    [ -x "$B" ] && [ ! -d "$B" ] && printf '%s\n' "${B##*/}"
  done 2>/dev/null | sort -u | head -40
  echo "TOOLING THAT ALREADY COVERS COMMON NEEDS (a JVM alone covers archive create/extract, signing and keystores):"
  J=$(rt_java)
  [ -n "$J" ] && echo "  jvm=$J"
}
jadx_jar() { ls "$TOOLS"/lib/jadx-*-all.jar "$TOOLS"/shared/jadx/*/*/lib/jadx-*-all.jar 2>/dev/null | head -1; }
export TOOL_SESSION="$WD/.tools"
mkdir -p "$TOOL_SESSION" "$TOOLS/shared"
TERMUX_BIN="$RT/bin"
BASE_PATH="$PATH"
PATH="$TOOLS/bin:$TOOLS/jdk/bin"
for D in "$TOOLS/shared/"*/*/* "$TOOLS/shared/"*/*/*/bin "$TOOLS/shared/"*/*; do
  [ -d "$D" ] && PATH="$PATH:$D"
done
PATH="$PATH:$BASE_PATH"
[ -d "$TERMUX_BIN" ] && PATH="$PATH:$TERMUX_BIN"
for D in "$RT"/lib/jvm/*/bin; do
  [ -d "$D" ] && PATH="$PATH:$D"
done
export PATH TERMUX_BIN
agent_tool_find() {
  N="$1"
  [ "$N" = python ] && N=python3
  if [ "$N" = java ] && [ -x "$TOOLS/jdk/bin/java" ]; then printf '%s\n' "$TOOLS/jdk/bin/java"; return 0; fi
  for F in "$TOOLS/bin/$N" "$TOOLS/shared/"*/*/*/"$N" "$TERMUX_BIN/$N" /system/bin/"$N" /system/xbin/"$N" /vendor/bin/"$N"; do
    if [ -x "$F" ]; then printf '%s\n' "$F"; return 0; fi
  done
  rt_find "$N"
}
agent_tool_require() {
  P=$(agent_tool_find "$1") || { echo "$1: not found. Run agent_tool_list before acquisition." >&2; return 127; }
  printf '%s\n' "$P"
}
java() {
  J="$(rt_java)"
  if [ ! -x "$J" ]; then command java "$@"; return; fi
  mkdir -p "$WD/tmp"
  jvm_run "$@"
}
jvm_run() {
  PRE=""
  while [ "$#" -gt 0 ]; do
    case "$1" in
      -jar)
        JAR="$2"; shift 2
        J="$(rt_java)"
        [ -x "$J" ] || { echo 'jvm_run: java runtime unavailable' >&2; return 127; }
        [ -n "$JAR" ] || { echo 'jvm_run: -jar needs an archive path' >&2; return 2; }
        case "$JAR" in *jadx*-all.jar)
          LD_LIBRARY_PATH="$RT/lib:$TOOLS/tlib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" "$J" $PRE -Djava.io.tmpdir="$WD/tmp" -cp "$JAR:$(dirname "$JAR")/*" jadx.cli.JadxCLI "$@"
          return $? ;;
        esac
        LD_LIBRARY_PATH="$TOOLS/tlib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" "$J" $PRE -Djava.io.tmpdir="$WD/tmp" -jar "$JAR" "$@"
        return $? ;;
      *)
        PRE="$PRE $1"; shift ;;
    esac
  done
  J="$(rt_java)"
  [ -x "$J" ] || { echo 'jvm_run: java runtime unavailable' >&2; return 127; }
  LD_LIBRARY_PATH="$TOOLS/tlib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" "$J" $PRE -Djava.io.tmpdir="$WD/tmp"
}
python3() { P=$(agent_tool_find python3) || { echo 'python3: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; "$P" "$@"; }
python() { python3 "$@"; }
node() { P=$(agent_tool_find node) || { echo 'node: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; "$P" "$@"; }
apktool() { P=$(agent_tool_find apktool) || { echo 'apktool: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; "$P" "$@"; }
smali() { P=$(agent_tool_find smali) || { echo 'smali: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; "$P" "$@"; }
baksmali() { P=$(agent_tool_find baksmali) || { echo 'baksmali: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; "$P" "$@"; }
apksigner() { P=$(agent_tool_find apksigner) || { echo 'apksigner: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; "$P" "$@"; }
zipalign() { P=$(agent_tool_find zipalign) || { echo 'zipalign: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; "$P" "$@"; }
agent_tool_list() {
  echo 'REGISTERED TOOLS:'
  cat "$TOOLS/tool-index.tsv" 2>/dev/null
  echo 'LOCAL CANDIDATES (verify selected candidate once):'
  cat "$TOOLS/tool-candidates.tsv" 2>/dev/null
  echo 'PLATFORM RUNTIME (discovered live; prefer these over downloading or writing anything):'
  rt_list
}
agent_tool_part() { case "$1" in ''|*[!A-Za-z0-9._+-]*) echo 'tool scope: invalid name/version/ABI' >&2; return 2 ;; esac; }
agent_tool_shared() {
  [ "$#" -eq 3 ] || { echo 'usage: agent_tool_shared name version abi' >&2; return 2; }
  agent_tool_part "$1" && agent_tool_part "$2" && agent_tool_part "$3" || return $?
  D="$TOOLS/shared/$1/$2/$3"
  mkdir -p "$D" && chmod 700 "$D" && printf '%s\n' "$D"
}
agent_tool_session() {
  [ "$#" -eq 1 ] || { echo 'usage: agent_tool_session name' >&2; return 2; }
  agent_tool_part "$1" || return $?
  D="$TOOL_SESSION/$1"
  mkdir -p "$D" && chmod 700 "$D" && printf '%s\n' "$D"
}
agent_tool_acquire() {
  [ "$#" -ge 4 ] && [ "$#" -le 5 ] || { echo 'usage: agent_tool_acquire name version abi url [filename]' >&2; return 2; }
  agent_tool_part "$1" && agent_tool_part "$2" && agent_tool_part "$3" || return $?
  case "$4" in http://*|https://*) ;; *) echo 'tool acquire: url must be http(s)' >&2; return 2 ;; esac
  D=$(agent_tool_shared "$1" "$2" "$3") || return $?
  mkdir -p "$D/_downloads" || return $?
  F=${5:-${4##*/}}
  F=${F%%\?*}
  [ -n "$F" ] || F="$1-$2.download"
  agent_tool_part "$F" || return $?
  OUT="$D/_downloads/$F"
  if [ -s "$OUT" ]; then echo "cached_download=$OUT"; echo "dir=$D"; return 0; fi
  TMP="$OUT.tmp.$$"
  rm -f "$TMP"
  if command -v curl >/dev/null 2>&1; then
    curl -L --fail --retry 2 -o "$TMP" "$4"
  elif command -v wget >/dev/null 2>&1; then
    wget -O "$TMP" "$4"
  else
    echo 'tool acquire: curl/wget missing; install a downloader through the smallest compatible path first' >&2
    return 127
  fi
  RC=$?
  [ "$RC" -eq 0 ] || { rm -f "$TMP"; return "$RC"; }
  mv "$TMP" "$OUT" && chmod 600 "$OUT"
  echo "downloaded=$OUT"
  echo "dir=$D"
  echo 'next: unpack/install only inside dir, run harmless --help/--version or sample test, then agent_tool_register_shared name version abi executable context'
}
agent_tool_register_shared() {
  [ "$#" -eq 5 ] || { echo 'usage: agent_tool_register_shared name version abi executable context' >&2; return 2; }
  agent_tool_part "$1" && agent_tool_part "$2" && agent_tool_part "$3" && agent_tool_part "$5" || return $?
  [ -x "$4" ] || { echo 'tool register: executable test failed' >&2; return 1; }
  printf '%s\t%s\t%s\t%s\t%s\n' "$1" "$2" "$3" "$4" "$5" >> "$TOOLS/tool-index.tsv"
  printf '%s | %s | %s | %s | %s\n' "$1" "$2" "$3" "$4" "$5" >> "$TOOLS/agent-tools.md"
}
"#;

/// Port of `resolverOverrides` (`app-src/src/com/aissistant/app/execution/ToolWorkspace.java:42`).
pub fn resolver_overrides() -> Result<String, String> {
    Ok(concat!(
        "\ntool_index_route() { N=\"$1\"; [ -s \"$TOOLS/tool-index.tsv\" ] || return 1; awk -F '\\t' -v n=\"$1\" 'tolower($1)==tolower(n) { print $4; exit }' \"$TOOLS/tool-index.tsv\" 2>/dev/null; }\n",
        "agent_tool_sha256() { sha256sum \"$1\" 2>/dev/null | cut -c1-64; }\n",
        "agent_tool_validate_source() {\n",
        "  URL=\"$1\"; SUM=\"$2\"; case \"$URL\" in https://*) ;; *) echo '[TOOL ERROR: UNTRUSTED_SOURCE - tool URL must use public HTTPS]' >&2; return 2 ;; esac\n",
        "  [ \"${#SUM}\" -eq 64 ] && case \"$SUM\" in *[!A-Fa-f0-9]*) false ;; *) true ;; esac || { echo '[TOOL ERROR: INTEGRITY_REQUIRED - provide official 64-character SHA-256]' >&2; return 2; }\n",
        "  HOST=\"${URL#https://}\"; HOST=\"${HOST%%/*}\"; case \"$HOST\" in ''|*@*|localhost|*.localhost|127.*|10.*|192.168.*|169.254.*) echo '[TOOL ERROR: UNTRUSTED_SOURCE - local or credentialed source rejected]' >&2; return 2 ;; esac\n",
        "}\n",
        "agent_tool_acquire() {\n",
        "  [ \"$#\" -ge 5 ] && [ \"$#\" -le 6 ] || { echo 'usage: agent_tool_acquire name version abi url sha256 [filename]' >&2; return 2; }; agent_tool_part \"$1\" && agent_tool_part \"$2\" && agent_tool_part \"$3\" || return $?; agent_tool_validate_source \"$4\" \"$5\" || return $?\n",
        "  N=\"$1\"; V=\"$2\"; ABI=\"$3\"; URL=\"$4\"; SUM=\"$5\"; D=$(agent_tool_shared \"$N\" \"$V\" \"$ABI\") || return $?; mkdir -p \"$D/_downloads\" || return $?; F=${6:-${URL##*/}}; F=${F%%\\?*}; [ -n \"$F\" ] || F=\"$N-$V.download\"; agent_tool_part \"$F\" || return $?; OUT=\"$D/_downloads/$F\"\n",
        "  if [ -s \"$OUT\" ]; then ACT=$(agent_tool_sha256 \"$OUT\"); [ \"$ACT\" = \"$SUM\" ] && { echo \"cached_download=$OUT\"; echo \"dir=$D\"; return 0; }; rm -f \"$OUT\"; fi\n",
        "  TMP=\"$OUT.tmp.$$\"; rm -f \"$TMP\"; if command -v curl >/dev/null 2>&1; then curl -L --fail --retry 2 -o \"$TMP\" \"$URL\"; elif command -v wget >/dev/null 2>&1; then wget -O \"$TMP\" \"$URL\"; else echo '[TOOL ERROR: DOWNLOADER_MISSING - curl/wget unavailable]' >&2; return 127; fi; RC=$?; [ \"$RC\" -eq 0 ] || { rm -f \"$TMP\"; return \"$RC\"; }\n",
        "  ACT=$(agent_tool_sha256 \"$TMP\"); [ \"$ACT\" = \"$SUM\" ] || { rm -f \"$TMP\"; echo '[TOOL ERROR: INTEGRITY_MISMATCH - downloaded SHA-256 differs from expected official digest]' >&2; return 1; }; mv \"$TMP\" \"$OUT\" && chmod 600 \"$OUT\"; echo \"downloaded=$OUT\"; echo \"sha256=$ACT\"; echo \"dir=$D\"\n",
        "}\n",
        "tool_shared_jar() {\n",
        "  N=\"$1\"; P=$(tool_index_route \"$N\"); case \"$P\" in *.jar) [ -f \"$P\" ] && { printf '%s\\n' \"$P\"; return 0; } ;; esac\n",
        "  for J in \"$TOOLS\"/lib/\"$N\"-*.jar \"$TOOLS\"/shared/\"$N\"/*/*/*.jar \"$TOOLS\"/shared/\"$N\"/*/*/lib/*.jar; do [ -f \"$J\" ] && { printf '%s\\n' \"$J\"; return 0; }; done; return 1\n",
        "}\n",
        "jadx_jar() { tool_shared_jar jadx; }\n",
        "rt_find() {\n",
        "  N=\"$1\"\n",
        "  P=$(command -v \"$N\" 2>/dev/null)\n",
        "  case \"$P\" in /*) [ -x \"$P\" ] && { printf '%s\\n' \"$P\"; return 0; } ;; esac\n",
        "  if [ \"$N\" = java ]; then P=$(rt_java); [ -n \"$P\" ] && { printf '%s\\n' \"$P\"; return 0; }; fi\n",
        "  for F in \"$TOOLS/bin/$N\" \"$TOOLS/shared/\"*/*/*/\"$N\" \"$RT\"/bin/\"$N\" \"$RT\"/lib/jvm/*/bin/\"$N\" /system/bin/\"$N\" /vendor/bin/\"$N\"; do\n",
        "    [ -x \"$F\" ] && { printf '%s\\n' \"$F\"; return 0; }\n",
        "  done\n",
        "  return 1\n",
        "}\n",
        "agent_tool_find() {\n",
        "  N=\"$1\"; [ \"$N\" = python ] && N=python3\n",
        "  case \"$N\" in python3) CANDIDATES='python3 python' ;; node) CANDIDATES='node nodejs' ;; pip3) CANDIDATES='pip3 pip' ;; *) CANDIDATES=\"$N\" ;; esac\n",
        "  [ \"$N\" = java ] && [ -x \"$TOOLS/jdk/bin/java\" ] && { printf '%s\\n' \"$TOOLS/jdk/bin/java\"; return 0; }\n",
        "  P=$(tool_index_route \"$N\"); case \"$P\" in /*) { [ -x \"$P\" ] || [ -f \"$P\" ]; } && { printf '%s\\n' \"$P\"; return 0; } ;; esac\n",
        "  for A in $CANDIDATES; do\n",
        "    for F in \"$TOOLS/bin/$A\" \"$TOOLS/shared/\"*/*/*/\"$A\" \"$TERMUX_BIN/$A\" /system/bin/\"$A\" /system/xbin/\"$A\" /vendor/bin/\"$A\"; do\n",
        "      [ -x \"$F\" ] && { printf '%s\\n' \"$F\"; return 0; }\n",
        "    done\n",
        "    P=$(command -v \"$A\" 2>/dev/null)\n",
        "    case \"$P\" in /*) [ -x \"$P\" ] && { printf '%s\\n' \"$P\"; return 0; } ;; esac\n",
        "  done\n",
        "  U=$(find \"$TOOLS/shared\" -maxdepth 5 -type f \\( -name \"$N-*.jar\" -o -name \"$N.jar\" -o -name \"${N}_*.jar\" \\) 2>/dev/null | head -1); [ -n \"$U\" ] && [ -f \"$U\" ] && { echo \"unregistered_artifact=$U (run agent_tool_register_shared after a harmless check)\" >&2; printf '%s\\n' \"$U\"; return 0; }\n",
        "  rt_find \"$N\"\n",
        "}\n",
        "agent_tool_resolve() {\n",
        "  N=\"$1\"; [ -n \"$N\" ] || { echo 'usage: agent_tool_resolve name' >&2; return 2; }; P=$(agent_tool_find \"$N\")\n",
        "  if [ -n \"$P\" ]; then case \"$P\" in *.jar) echo \"tool=$N kind=java-archive path=$P invoke=agent_tool_exec $N\" ;; *) echo \"tool=$N kind=executable path=$P invoke=$P\" ;; esac; return 0; fi\n",
        "  echo \"tool=$N missing; research official release plus published SHA-256, then run: agent_tool_setup $N <version> <abi> <https-url> <sha256> [entry]. Never download without a digest.\"; return 127\n",
        "}\n",
        "agent_tool_known_source() {\n",
        "  N=\"$1\"; V=\"$2\"; case \"$N\" in\n",
        "    jadx) echo \"https://github.com/skylot/jadx/releases/download/v${V:-1.5.1}/jadx-${V:-1.5.1}.zip\" ;;\n",
        "    smali) echo \"https://repo1.maven.org/maven2/org/smali/smali/${V:-2.5.2}/smali-${V:-2.5.2}.jar\" ;;\n",
        "    baksmali) echo \"https://repo1.maven.org/maven2/org/smali/baksmali/${V:-2.5.2}/baksmali-${V:-2.5.2}.jar\" ;;\n",
        "    apktool) echo \"https://github.com/iBotPeaches/Apktool/releases/download/v${V:-2.9.3}/apktool_${V:-2.9.3}.jar\" ;;\n",
        "    uber-apk-signer) echo \"https://github.com/patrickfav/uber-apk-signer/releases/download/v${V:-1.3.0}/uber-apk-signer-${V:-1.3.0}.jar\" ;;\n",
        "    *) return 1 ;;\n",
        "  esac\n",
        "}\n",
        "agent_tool_acquire_known() {\n",
        "  N=\"$1\"; V=\"${2:-}\"; ABI=\"${3:-$(getprop ro.product.cpu.abi 2>/dev/null || echo unknown)}\"; SUM=\"${4:-}\"; agent_tool_part \"$N\" || return $?; if [ -z \"$V\" ]; then case \"$N\" in jadx) V=1.5.1 ;; smali|baksmali) V=2.5.2 ;; apktool) V=2.9.3 ;; uber-apk-signer) V=1.3.0 ;; *) V=1.0.0 ;; esac; fi; agent_tool_part \"$V\" && agent_tool_part \"$ABI\" || return $?\n",
        "  P=$(agent_tool_find \"$N\" 2>/dev/null); case \"$P\" in /*) echo \"cached_route=$P\"; return 0 ;; esac\n",
        "  URL=$(agent_tool_known_source \"$N\" \"$V\") || { echo \"[TOOL ERROR: NO_CURATED_SOURCE - research official source and SHA-256, then use agent_tool_setup]\" >&2; return 2; }; [ -n \"$SUM\" ] || { echo \"[TOOL ERROR: INTEGRITY_REQUIRED - curated URL found; fetch its official SHA-256 then run agent_tool_acquire_known $N $V $ABI <sha256>]\" >&2; return 2; }; agent_tool_setup \"$N\" \"$V\" \"$ABI\" \"$URL\" \"$SUM\"\n",
        "}\n",
        "agent_tool_verify_artifact() {\n",
        "  [ -f \"$1\" ] && [ -s \"$1\" ] || { echo 'artifact verify: missing or empty file' >&2; return 1; }\n",
        "  SZ=$(wc -c < \"$1\" 2>/dev/null || echo 0)\n",
        "  [ \"$SZ\" -ge 64 ] || { echo \"artifact verify: too small ($SZ bytes) to be a tool\" >&2; return 1; }\n",
        "  M=$(dd if=\"$1\" bs=4 count=1 2>/dev/null | od -An -tx1 | tr -d ' \\n')\n",
        "  case \"$M\" in\n",
        "    7f454c46) echo 'kind=elf' ;;\n",
        "    504b0304|504b0506|504b0708) echo 'kind=zip' ;;\n",
        "    213c6172) echo 'kind=ar' ;;\n",
        "    1f8b0800|1f8b0808|1f8b0800*) echo 'kind=gzip' ;;\n",
        "    425a6839) echo 'kind=bzip2' ;;\n",
        "    4d5a9000|4d5a0000) echo 'artifact verify: Windows/PE binary - not executable on Android' >&2; return 1 ;;\n",
        "    *)\n",
        "      case \"$1\" in\n",
        "        *.sh|*.txt|*.md|*.json|*.csv|*.tsv)\n",
        "          head -c 2048 \"$1\" | grep -qiE '<!doctype|<html|<head|<body' && { echo 'artifact verify: HTML/error page, not a tool' >&2; return 1; }\n",
        "          echo 'kind=text' ;;\n",
        "        *) echo \"artifact verify: unrecognised magic 0x$M (HTML page, truncated download, or unsupported format)\" >&2; return 1 ;;\n",
        "      esac ;;\n",
        "  esac\n",
        "  if head -c 2048 \"$1\" | grep -qiE '^(<\\?xml|<!doctype|<html)|<title>.*(404|not found|forbidden|error)' ; then\n",
        "    echo 'artifact verify: looks like an HTML/error document' >&2; return 1\n",
        "  fi\n",
        "  echo \"artifact_size=$SZ\"\n",
        "}\n",
        "agent_tool_record_provenance() {\n",
        "  [ \"$#\" -eq 5 ] || { echo 'usage: agent_tool_record_provenance name version abi source-url sha256' >&2; return 2; }\n",
        "  printf '%s\\t%s\\t%s\\t%s\\t%s\\n' \"$1\" \"$2\" \"$3\" \"$4\" \"$5\" >> \"$TOOLS/tool-sources.tsv\"\n",
        "}\n",
        "agent_tool_setup() {\n",
        "  [ \"$#\" -ge 5 ] && [ \"$#\" -le 6 ] || { echo 'usage: agent_tool_setup name version abi url sha256 [entry]' >&2; return 2; }\n",
        "  N=\"$1\"; V=\"$2\"; ABI=\"$3\"; URL=\"$4\"; SUM=\"$5\"; ENTRY=\"${6:-$N}\"; agent_tool_part \"$N\" && agent_tool_part \"$V\" && agent_tool_part \"$ABI\" && agent_tool_part \"$ENTRY\" || return $?; agent_tool_validate_source \"$URL\" \"$SUM\" || return $?\n",
        "  P=$(agent_tool_find \"$N\" 2>/dev/null); case \"$P\" in /*) echo \"cached_route=$P\"; return 0 ;; esac\n",
        "  agent_tool_acquire \"$N\" \"$V\" \"$ABI\" \"$URL\" \"$SUM\" || return $?; D=\"$TOOLS/shared/$N/$V/$ABI\"; F=\"${URL##*/}\"; F=\"${F%%\\?*}\"; IN=\"$D/_downloads/$F\"; [ -s \"$IN\" ] || { echo 'tool setup: downloaded file missing' >&2; return 1; }; [ \"$(agent_tool_sha256 \"$IN\")\" = \"$SUM\" ] || { echo '[TOOL ERROR: INTEGRITY_MISMATCH - cached artifact changed]' >&2; return 1; }\n",
        "  case \"$F\" in *.jar) OUT=\"$D/$N.jar\"; cp \"$IN\" \"$OUT\" ;; *.zip) command -v unzip >/dev/null 2>&1 || { echo 'tool setup: unzip unavailable' >&2; return 127; }; unzip -oq \"$IN\" -d \"$D\" ;; *.tar.gz|*.tgz) command -v tar >/dev/null 2>&1 || { echo 'tool setup: tar unavailable' >&2; return 127; }; tar -xzf \"$IN\" -C \"$D\" ;; *.tar) command -v tar >/dev/null 2>&1 || { echo 'tool setup: tar unavailable' >&2; return 127; }; tar -xf \"$IN\" -C \"$D\" ;; *) cp \"$IN\" \"$D/$ENTRY\" ;; esac\n",
        "  J=$(find \"$D\" -type f -name '*.jar' 2>/dev/null | head -1); if [ -f \"$J\" ] && { [ \"$F\" = *.jar ] || [ ! -f \"$D/$ENTRY\" ]; }; then chmod 600 \"$J\"; agent_tool_verify_artifact \"$J\" >/dev/null || { rm -f \"$J\"; echo \"tool setup: downloaded archive failed verification\" >&2; return 1; }; agent_tool_register_shared \"$N\" \"$V\" \"$ABI\" \"$J\" java-jar; RC=$?; [ \"$RC\" -eq 0 ] && agent_tool_record_provenance \"$N\" \"$V\" \"$ABI\" \"$URL\" \"$SUM\"; return \"$RC\"; fi\n",
        "  X=$(find \"$D\" -type f \\( -name \"$ENTRY\" -o -name \"$N\" -o -name \"$N.sh\" \\) 2>/dev/null | head -1); [ -n \"$X\" ] && [ -f \"$X\" ] || { echo \"tool setup: entry $ENTRY not found under $D\" >&2; return 1; }; agent_tool_verify_artifact \"$X\" || return 1; chmod 700 \"$X\"; agent_tool_register_shared \"$N\" \"$V\" \"$ABI\" \"$X\" executable; RC=$?; [ \"$RC\" -eq 0 ] && agent_tool_record_provenance \"$N\" \"$V\" \"$ABI\" \"$URL\" \"$SUM\"; return \"$RC\"\n",
        "}\n",
        "agent_tool_exec() {\n",
        "  N=\"$1\"; shift; P=$(agent_tool_find \"$N\") || { echo \"$N: unavailable; run agent_tool_resolve $N\" >&2; return 127; }; case \"$P\" in *.jar) J=\"$(rt_java)\"; [ -x \"$J\" ] || { echo 'java runtime unavailable for archive tool' >&2; return 127; }; mkdir -p \"$WD/tmp\"; LD_LIBRARY_PATH=\"$TOOLS/tlib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}\" \"$J\" -Djava.io.tmpdir=\"$WD/tmp\" -jar \"$P\" \"$@\" ;; *) \"$P\" \"$@\" ;; esac\n",
        "}\n",
        "jadx() { agent_tool_exec jadx \"$@\"; }\n",
        "apktool() { agent_tool_exec apktool \"$@\"; }\n",
        "smali() { agent_tool_exec smali \"$@\"; }\n",
        "baksmali() { agent_tool_exec baksmali \"$@\"; }\n",
        "apksigner() { agent_tool_exec apksigner \"$@\"; }\n",
        "zipalign() { agent_tool_exec zipalign \"$@\"; }\n",
        "smali_patch_boolean() {\n",
        "  F=\"$1\"; M=\"$2\"; V=\"${3:-0x1}\"\n",
        "  [ -f \"$F\" ] || { echo \"smali_patch_boolean: file not found: $F\" >&2; return 1; }\n",
        "  [ -f \"$F.bak\" ] || cp -p \"$F\" \"$F.bak\"\n",
        "  case \"$V\" in *[3-9a-fA-F][0-9a-fA-F]*) C=\"const/16 v0, $V\" ;; *) C=\"const/4 v0, $V\" ;; esac\n",
        "  awk -v m=\"$M\" -v c=\"$C\" '\n",
        "  index($0, \".method \") && index($0, \" \" m \"(\") { in_m=1; print; print \"    .locals 1\\n    \" c \"\\n    return v0\"; next }\n",
        "  in_m && index($0, \".end method\") { print; in_m=0; next }\n",
        "  in_m { next }\n",
        "  { print }\n",
        "  ' \"$F.bak\" > \"$F\"\n",
        "  if cmp -s \"$F\" \"$F.bak\"; then echo \"smali_patch_boolean: NO MATCH for method $M in $F\" >&2; return 1; fi\n",
        "  echo \"smali_patch_boolean: patched $M in $F with return $V\"\n",
        "}\n",
        "smali_list_methods() { grep -n '^\\.method' \"$1\" 2>/dev/null; }\n",
        "agent_tool_register_shared() {\n",
        "  [ \"$#\" -eq 5 ] || { echo 'usage: agent_tool_register_shared name version abi executable context' >&2; return 2; }; agent_tool_part \"$1\" && agent_tool_part \"$2\" && agent_tool_part \"$3\" && agent_tool_part \"$5\" || return $?\n",
        "  case \"$4\" in *.jar) [ -f \"$4\" ] || { echo 'tool register: JAR not found' >&2; return 1; } ;; *) [ -x \"$4\" ] || { echo 'tool register: executable test failed' >&2; return 1; } ;; esac\n",
        "  printf '%s\\t%s\\t%s\\t%s\\t%s\\n' \"$1\" \"$2\" \"$3\" \"$4\" \"$5\" >> \"$TOOLS/tool-index.tsv\"; printf '%s | %s | %s | %s | %s\\n' \"$1\" \"$2\" \"$3\" \"$4\" \"$5\" >> \"$TOOLS/agent-tools.md\"\n",
        "}\n",
    ).to_string())
}

/// Port of `truncateOutput` (`app-src/src/com/aissistant/app/execution/ToolWorkspace.java:183`).
pub fn truncate_output(text: Option<String>) -> Result<String, String> {
    truncate_output_with_limits(
        text,
        i64::from(HEAD_TRUNCATION_LIMIT),
        i64::from(TAIL_TRUNCATION_LIMIT),
    )
}

/// Port of `truncateOutputWithLimits` (`app-src/src/com/aissistant/app/execution/ToolWorkspace.java:187`).
pub fn truncate_output_with_limits(
    text: Option<String>,
    head_limit: i64,
    tail_limit: i64,
) -> Result<String, String> {
    let Some(t) = text else {
        return Ok(String::new());
    };
    let units: Vec<u16> = t.encode_utf16().collect();
    let len = i32::try_from(units.len()).unwrap_or(i32::MAX);
    let head_i = head_limit as i32;
    let tail_i = tail_limit as i32;
    let total = head_i.wrapping_add(tail_i);
    if len <= total {
        return Ok(t);
    }
    let omitted = len.wrapping_sub(head_i).wrapping_sub(tail_i);
    let Ok(h_usize) = usize::try_from(head_i) else {
        return Err(format!(
            "StringIndexOutOfBoundsException: Range [0, {head_i}) out of bounds for length {len}"
        ));
    };
    if h_usize > units.len() {
        return Err(format!(
            "StringIndexOutOfBoundsException: Range [0, {head_i}) out of bounds for length {len}"
        ));
    }
    let tail_start_i = len.wrapping_sub(tail_i);
    let Ok(t_start) = usize::try_from(tail_start_i) else {
        return Err(format!(
            "StringIndexOutOfBoundsException: begin {tail_start_i}, end {len}, length {len}"
        ));
    };
    if t_start > units.len() {
        return Err(format!(
            "StringIndexOutOfBoundsException: begin {tail_start_i}, end {len}, length {len}"
        ));
    }
    let head = String::from_utf16_lossy(&units[..h_usize]);
    let tail = String::from_utf16_lossy(&units[t_start..]);
    Ok(format!(
        "{head}\n... [omitted {omitted} characters; full output preserved in workspace] ...\n{tail}"
    ))
}

/// Port of `formatToolError` (`app-src/src/com/aissistant/app/execution/ToolWorkspace.java:229`).
pub fn format_tool_error(
    code: Option<String>,
    message: Option<String>,
    recovery_hint: Option<String>,
) -> Result<String, String> {
    let c = match code.as_deref() {
        None | Some("") => "TOOL_ERROR",
        Some(v) => v,
    };
    let m = message.as_deref().unwrap_or("");
    let h = recovery_hint.as_deref().unwrap_or("");
    if h.is_empty() {
        Ok(format!("[TOOL ERROR: {c} - {m}]"))
    } else {
        Ok(format!("[TOOL ERROR: {c} - {m}; {h}]"))
    }
}

/// Port of `isJobActive` (`app-src/src/com/aissistant/app/execution/ToolWorkspace.java:329`).
pub fn is_job_active(pid: i64) -> Result<bool, String> {
    let jobs = active_jobs().lock().unwrap_or_else(|e| e.into_inner());
    Ok(jobs.get(&pid).copied().unwrap_or(false))
}

/// Port of `markJobTerminated` (`app-src/src/com/aissistant/app/execution/ToolWorkspace.java:334`).
pub fn mark_job_terminated(pid: i64) -> Result<(), String> {
    let mut jobs = active_jobs().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(active) = jobs.get_mut(&pid) {
        *active = false;
    }
    Ok(())
}

/// Port of `clearJobs` (`app-src/src/com/aissistant/app/execution/ToolWorkspace.java:343`).
pub fn clear_jobs() -> Result<(), String> {
    let mut jobs = active_jobs().lock().unwrap_or_else(|e| e.into_inner());
    jobs.clear();
    Ok(())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "hasBackgroundProcess" => {
            let out = has_background_process(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "normalizeKnownToolInvocation" => {
            let out = normalize_known_tool_invocation(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "bootstrap" => {
            let out = bootstrap(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "resolverOverrides" => {
            let out = resolver_overrides()?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "truncateOutput" => {
            let out = truncate_output(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "truncateOutputWithLimits" => {
            let out = truncate_output_with_limits(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "formatToolError" => {
            let out = format_tool_error(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isJobActive" => {
            let out = is_job_active(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "markJobTerminated" => {
            let () = mark_job_terminated(crate::codec::arg(args, 0)?)?;
            Ok(Value::Null)
        }
        "clearJobs" => {
            let () = clear_jobs()?;
            Ok(Value::Null)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn background_process_cases() {
        assert!(!has_background_process(None).unwrap());
        assert!(!has_background_process(Some("a && b".to_string())).unwrap());
        assert!(!has_background_process(Some("cmd 2>&1".to_string())).unwrap());
        assert!(!has_background_process(Some(r#"echo "a & b""#.to_string())).unwrap());
        assert!(has_background_process(Some("sleep 10 &".to_string())).unwrap());
        assert!(has_background_process(Some("nohup python3 x.py".to_string())).unwrap());
    }

    #[test]
    fn jadx_normalization_cases() {
        let out = normalize_known_tool_invocation(Some("jadx -d out app.apk".to_string())).unwrap();
        assert_eq!(out, r#"java -jar "$(jadx_jar)" -d out app.apk"#);
        let out2 =
            normalize_known_tool_invocation(Some("/tools/jadx-run -d out app.apk".to_string()))
                .unwrap();
        assert_eq!(out2, r#"java -jar "$(jadx_jar)" -d out app.apk"#);
    }

    #[test]
    fn truncate_utf16_preserves_counts() {
        let s = "🚀".repeat(10); // 20 UTF-16 units
        let out = truncate_output_with_limits(Some(s), 4, 4).unwrap();
        assert!(out.contains("omitted 12 characters"));
        assert!(truncate_output_with_limits(Some("abc".to_string()), -1, 1).is_err());
    }
}

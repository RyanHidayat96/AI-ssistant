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

#[derive(Debug, Clone)]
pub struct BackgroundJobRecord {
    pub pid: i64,
    pub tag: String,
    pub started_at_ms: i64,
    pub log_path: String,
    pub active: bool,
}

impl BackgroundJobRecord {
    fn to_json_value(&self) -> Value {
        serde_json::json!({
            "pid": self.pid,
            "tag": self.tag,
            "startedAtMs": self.started_at_ms,
            "logPath": self.log_path,
            "active": self.active,
        })
    }
}

fn active_jobs() -> &'static Mutex<HashMap<i64, BackgroundJobRecord>> {
    static JOBS: OnceLock<Mutex<HashMap<i64, BackgroundJobRecord>>> = OnceLock::new();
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
            "mkdir -p \"$WD/tmp\"; rt_exec {} -Djava.io.tmpdir=\"$WD/tmp\" -cp \"{}:$(dirname \"{}\")/*\" jadx.cli.JadxCLI",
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
        "set +e; {{ [ -d {q_wd} ] || mkdir -p {q_wd} 2>/dev/null; }} && cd {q_wd} || echo \"[workspace cd failed: {q_wd}]\" >&2; umask 022; export WD={q_wd}; export TOOLS={q_tools}; export _AISS_TOOLS={q_tools}\n{}",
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
RT=$(rt_prefix 2>/dev/null || true)
export RT
for J in "$TOOLS/jdk" "$RT"/lib/jvm/* "$RT"; do
  if [ -x "$J/bin/java" ]; then export JAVA_HOME="$J"; export PATH="$J/bin:$PATH"; break; fi
done
rt_lib_path() {
  L=""
  [ -n "$RT" ] && [ -d "$RT/lib" ] && L="$RT/lib"
  _T="${_AISS_TOOLS:-$TOOLS}"
  [ -d "$_T/tlib" ] && L="${L:+$L:}$_T/tlib"
  [ "$_T" != "$TOOLS" ] && [ -d "$TOOLS/tlib" ] && L="${L:+$L:}$TOOLS/tlib"
  [ -n "$LD_LIBRARY_PATH" ] && L="${L:+$L:}$LD_LIBRARY_PATH"
  printf '%s' "$L"
}
rt_exec() {
  P="$1"; shift
  case "$P" in
    "$RT"/*|"$TOOLS"/*)
      L="$(rt_lib_path)"
      if [ -n "$L" ]; then LD_LIBRARY_PATH="$L" "$P" "$@"; else "$P" "$@"; fi ;;
    *) "$P" "$@" ;;
  esac
}
rt_java() {
  if [ -x "$TOOLS/jdk/bin/java" ]; then printf '%s\n' "$TOOLS/jdk/bin/java"; return 0; fi
  for J in "$RT"/lib/jvm/*/bin/java "$RT"/bin/java; do
    if [ -x "$J" ]; then printf '%s\n' "$J"; return 0; fi
  done
  return 1
}
rt_find() {
  N="$1"
  _T="${_AISS_TOOLS:-$TOOLS}"
  P=$(command -v "$N" 2>/dev/null || true)
  if [ -n "$P" ]; then printf '%s\n' "$P"; return 0; fi
  if [ "$N" = java ]; then
    P=$(rt_java 2>/dev/null || true)
    if [ -n "$P" ]; then printf '%s\n' "$P"; return 0; fi
  fi
  for F in "$_T/bin/$N" "$_T/shared/"*/*/*/"$N" "$TOOLS/bin/$N" "$TOOLS/shared/"*/*/*/"$N" "$RT"/bin/"$N" "$RT"/lib/jvm/*/bin/"$N" /system/bin/"$N" /vendor/bin/"$N"; do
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
  J=$(rt_java 2>/dev/null)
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
if [ -z "$TESSDATA_PREFIX" ]; then
  for TD in "$TOOLS/share/tessdata" "$TOOLS/shared/tessdata" "$RT/share/tessdata" /data/data/com.termux/files/usr/share/tessdata /data_mirror/data_ce/null/0/com.termux/files/usr/share/tessdata; do
    [ -d "$TD" ] && ls "$TD"/*.traineddata >/dev/null 2>&1 && { export TESSDATA_PREFIX="$TD"; break; }
  done
fi
agent_tool_find() {
  N="$1"
  _T="${_AISS_TOOLS:-$TOOLS}"
  [ "$N" = python ] && N=python3 || true
  if [ "$N" = java ] && [ -x "$_T/jdk/bin/java" ]; then printf '%s\n' "$_T/jdk/bin/java"; return 0; fi
  for F in "$_T/bin/$N" "$_T/shared/"*/*/*/"$N" "$TOOLS/bin/$N" "$TOOLS/shared/"*/*/*/"$N" "$TERMUX_BIN/$N" /system/bin/"$N" /system/xbin/"$N" /vendor/bin/"$N"; do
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
          rt_exec "$J" $PRE -Djava.io.tmpdir="$WD/tmp" -cp "$JAR:$(dirname "$JAR")/*" jadx.cli.JadxCLI "$@"
          return $? ;;
        esac
        rt_exec "$J" $PRE -Djava.io.tmpdir="$WD/tmp" -jar "$JAR" "$@"
        return $? ;;
      *)
        PRE="$PRE $1"; shift ;;
    esac
  done
  J="$(rt_java)"
  [ -x "$J" ] || { echo 'jvm_run: java runtime unavailable' >&2; return 127; }
  rt_exec "$J" $PRE -Djava.io.tmpdir="$WD/tmp"
}
python3() { P=$(agent_tool_find python3) || { echo 'python3: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; rt_exec "$P" "$@"; }
python() { python3 "$@"; }
node() { P=$(agent_tool_find node) || { echo 'node: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; rt_exec "$P" "$@"; }
apktool() { P=$(agent_tool_find apktool) || { echo 'apktool: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; rt_exec "$P" "$@"; }
smali() { P=$(agent_tool_find smali) || { echo 'smali: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; rt_exec "$P" "$@"; }
baksmali() { P=$(agent_tool_find baksmali) || { echo 'baksmali: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; rt_exec "$P" "$@"; }
apksigner() { P=$(agent_tool_find apksigner) || { echo 'apksigner: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; rt_exec "$P" "$@"; }
zipalign() { P=$(agent_tool_find zipalign) || { echo 'zipalign: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; rt_exec "$P" "$@"; }
tesseract() { P=$(agent_tool_find tesseract) || { echo 'tesseract: not found. Run agent_tool_list before acquisition.' >&2; return 127; }; rt_exec "$P" "$@"; }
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
        "\ntool_index_route() { N=\"$1\"; _T=\"${_AISS_TOOLS:-$TOOLS}\"; [ -s \"$_T/tool-index.tsv\" ] || return 1; awk -F '\\t' -v n=\"$1\" 'tolower($1)==tolower(n) { print $4; exit }' \"$_T/tool-index.tsv\" 2>/dev/null; }\n",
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
        "  N=\"$1\"; _T=\"${_AISS_TOOLS:-$TOOLS}\"; P=$(tool_index_route \"$N\" 2>/dev/null || true); case \"$P\" in *.jar) [ -f \"$P\" ] && { printf '%s\\n' \"$P\"; return 0; } ;; esac\n",
        "  for J in \"$_T\"/lib/\"$N\"-*.jar \"$_T\"/shared/\"$N\"/*/*/*.jar \"$_T\"/shared/\"$N\"/*/*/lib/*.jar \"$TOOLS\"/lib/\"$N\"-*.jar \"$TOOLS\"/shared/\"$N\"/*/*/*.jar \"$TOOLS\"/shared/\"$N\"/*/*/lib/*.jar; do [ -f \"$J\" ] && { printf '%s\\n' \"$J\"; return 0; }; done; return 1\n",
        "}\n",
        "jadx_jar() { tool_shared_jar jadx; }\n",
        "rt_find() {\n",
        "  N=\"$1\"; _T=\"${_AISS_TOOLS:-$TOOLS}\"\n",
        "  P=$(command -v \"$N\" 2>/dev/null || true)\n",
        "  case \"$P\" in /*) [ -x \"$P\" ] && { printf '%s\\n' \"$P\"; return 0; } ;; esac\n",
        "  if [ \"$N\" = java ]; then P=$(rt_java 2>/dev/null || true); [ -n \"$P\" ] && { printf '%s\\n' \"$P\"; return 0; }; fi\n",
        "  for F in \"$_T/bin/$N\" \"$_T/shared/\"*/*/*/\"$N\" \"$TOOLS/bin/$N\" \"$TOOLS/shared/\"*/*/*/\"$N\" \"$RT\"/bin/\"$N\" \"$RT\"/lib/jvm/*/bin/\"$N\" /system/bin/\"$N\" /vendor/bin/\"$N\"; do\n",
        "    [ -x \"$F\" ] && { printf '%s\\n' \"$F\"; return 0; }\n",
        "  done\n",
        "  return 1\n",
        "}\n",
        "agent_tool_find() {\n",
        "  N=\"$1\"; _T=\"${_AISS_TOOLS:-$TOOLS}\"; [ \"$N\" = python ] && N=python3 || true\n",
        "  case \"$N\" in python3) CANDIDATES='python3 python' ;; node) CANDIDATES='node nodejs' ;; pip3) CANDIDATES='pip3 pip' ;; *) CANDIDATES=\"$N\" ;; esac\n",
        "  [ \"$N\" = java ] && [ -x \"$_T/jdk/bin/java\" ] && { printf '%s\\n' \"$_T/jdk/bin/java\"; return 0; }\n",
        "  P=$(tool_index_route \"$N\" 2>/dev/null || true); case \"$P\" in /*) { [ -x \"$P\" ] || [ -f \"$P\" ]; } && { printf '%s\\n' \"$P\"; return 0; } ;; esac\n",
        "  for A in $CANDIDATES; do\n",
        "    for F in \"$_T/bin/$A\" \"$_T/shared/\"*/*/*/\"$A\" \"$TOOLS/bin/$A\" \"$TOOLS/shared/\"*/*/*/\"$A\" \"$TERMUX_BIN/$A\" /system/bin/\"$A\" /system/xbin/\"$A\" /vendor/bin/\"$A\"; do\n",
        "      [ -x \"$F\" ] && { printf '%s\\n' \"$F\"; return 0; }\n",
        "    done\n",
        "    P=$(command -v \"$A\" 2>/dev/null || true)\n",
        "    case \"$P\" in /*) [ -x \"$P\" ] && { printf '%s\\n' \"$P\"; return 0; } ;; esac\n",
        "  done\n",
        "  U=$(find \"$_T/shared\" -maxdepth 5 -type f \\( -name \"$N-*.jar\" -o -name \"$N.jar\" -o -name \"${N}_*.jar\" \\) 2>/dev/null | head -1 || true); [ -n \"$U\" ] && [ -f \"$U\" ] && { echo \"unregistered_artifact=$U (run agent_tool_register_shared after a harmless check)\" >&2; printf '%s\\n' \"$U\"; return 0; }\n",
        "  rt_find \"$N\"\n",
        "}\n",
        "_agent_tool_resolve_one() {\n",
        "  N=\"$1\"; [ -n \"$N\" ] || return 2; P=$(agent_tool_find \"$N\" 2>/dev/null || true)\n",
        "  if [ -n \"$P\" ]; then case \"$P\" in *.jar) echo \"tool=$N kind=java-archive path=$P invoke=agent_tool_exec $N\" ;; *) echo \"tool=$N kind=executable path=$P invoke=$P\" ;; esac; return 0; fi\n",
        "  echo \"tool=$N missing; research official release plus published SHA-256, then run: agent_tool_setup $N <version> <abi> <https-url> <sha256> [entry]. Never download without a digest.\"; return 127\n",
        "}\n",
        "agent_tool_resolve() {\n",
        "  [ \"$#\" -gt 0 ] || { echo 'usage: agent_tool_resolve name [name ...]' >&2; return 2; }\n",
        "  RC=0\n",
        "  for _AN in \"$@\"; do\n",
        "    [ -n \"$_AN\" ] || continue\n",
        "    _agent_tool_resolve_one \"$_AN\" || RC=127\n",
        "  done\n",
        "  return \"$RC\"\n",
        "}\n",
        "agent_tool_known_source() {\n",
        "  N=\"$1\"; V=\"$2\"; case \"$N\" in\n",
        "    jadx) echo \"https://github.com/skylot/jadx/releases/download/v${V:-1.5.1}/jadx-${V:-1.5.1}.zip\" ;;\n",
        "    smali) echo \"https://repo1.maven.org/maven2/org/smali/smali/${V:-2.5.2}/smali-${V:-2.5.2}.jar\" ;;\n",
        "    baksmali) echo \"https://repo1.maven.org/maven2/org/smali/baksmali/${V:-2.5.2}/baksmali-${V:-2.5.2}.jar\" ;;\n",
        "    apktool) echo \"https://github.com/iBotPeaches/Apktool/releases/download/v${V:-2.9.3}/apktool_${V:-2.9.3}.jar\" ;;\n",
        "    uber-apk-signer) echo \"https://github.com/patrickfav/uber-apk-signer/releases/download/v${V:-1.3.0}/uber-apk-signer-${V:-1.3.0}.jar\" ;;\n",
        "    ecj) echo \"https://repo1.maven.org/maven2/org/eclipse/jdt/ecj/${V:-3.39.0}/ecj-${V:-3.39.0}.jar\" ;;\n",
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
        "    fd377a58) echo 'kind=xz' ;;\n",
        "    28b52ffd) echo 'kind=zstd' ;;\n",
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
        "  N=\"$1\"; shift; P=$(agent_tool_find \"$N\") || { echo \"$N: unavailable; run agent_tool_resolve $N\" >&2; return 127; }; case \"$P\" in *.jar) J=\"$(rt_java)\"; [ -x \"$J\" ] || { echo 'java runtime unavailable for archive tool' >&2; return 127; }; mkdir -p \"$WD/tmp\"; rt_exec \"$J\" -Djava.io.tmpdir=\"$WD/tmp\" -jar \"$P\" \"$@\" ;; *) rt_exec \"$P\" \"$@\" ;; esac\n",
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

/// Returns shared persistent lifecycle shell helpers for tool resolution and install.
pub fn lifecycle_extensions() -> Result<String, String> {
    Ok(r####"
[ -d "$TOOLS/jdk/bin" ] && PATH="$TOOLS/jdk/bin:$PATH"
[ -d "$TOOLS/bin" ] && PATH="$TOOLS/bin:$PATH"
[ -d "$TOOLS/py/bin" ] && PATH="$TOOLS/py/bin:$PATH"
[ -d "$TOOLS/py" ] && export PYTHONPATH="$TOOLS/py${PYTHONPATH:+:$PYTHONPATH}"
[ -d "$TOOLS/npm/node_modules/.bin" ] && PATH="$TOOLS/npm/node_modules/.bin:$PATH"
export PATH
tool_index_route() {
  N="$1"; [ -s "$TOOLS/tool-index.tsv" ] || return 1
  awk -F '\t' -v n="$1" 'tolower($1)==tolower(n) { r=$4 } END { if (r != "") print r }' "$TOOLS/tool-index.tsv" 2>/dev/null
}
agent_tool_register_shared() {
  [ "$#" -eq 5 ] || { echo 'usage: agent_tool_register_shared name version abi executable context' >&2; return 2; }
  agent_tool_part "$1" && agent_tool_part "$2" && agent_tool_part "$3" && agent_tool_part "$5" || return $?
  case "$4" in *.jar|*.apk) [ -f "$4" ] || { echo 'tool register: artifact file not found' >&2; return 1; } ;; *) [ -x "$4" ] || { echo 'tool register: executable test failed' >&2; return 1; } ;; esac
  if [ -f "$TOOLS/tool-index.tsv" ]; then
    TMP_IDX="$TOOLS/.tool-index.tmp.$$"
    awk -F '\t' -v n="$1" 'tolower($1)!=tolower(n)' "$TOOLS/tool-index.tsv" > "$TMP_IDX" 2>/dev/null && mv "$TMP_IDX" "$TOOLS/tool-index.tsv" || rm -f "$TMP_IDX"
  fi
  if [ -f "$TOOLS/agent-tools.md" ]; then
    TMP_MD="$TOOLS/.agent-tools.tmp.$$"
    awk -v n="$1" '{k=$0; sub(/[ \t]*\|.*$/, "", k); if (tolower(k)!=tolower(n)) print}' "$TOOLS/agent-tools.md" > "$TMP_MD" 2>/dev/null && mv "$TMP_MD" "$TOOLS/agent-tools.md" || rm -f "$TMP_MD"
  fi
  printf '%s\t%s\t%s\t%s\t%s\n' "$1" "$2" "$3" "$4" "$5" >> "$TOOLS/tool-index.tsv"
  printf '%s | %s | %s | %s | %s\n' "$1" "$2" "$3" "$4" "$5" >> "$TOOLS/agent-tools.md"
}
agent_tool_trusted_host() {
  case "$1" in
    github.com|api.github.com|objects.githubusercontent.com|release-assets.githubusercontent.com|raw.githubusercontent.com|repo1.maven.org|f-droid.org|files.pythonhosted.org|registry.npmjs.org|gitlab.com|deb.debian.org|packages.termux.dev|packages-cf.termux.dev|api.adoptium.net|cdn.azul.com|download.java.net|dl-cdn.alpinelinux.org|busybox.net|sourceforge.net) return 0 ;;
    *) return 1 ;;
  esac
}
agent_tool_validate_source() {
  URL="$1"; SUM="$2"
  case "$URL" in https://*) ;; *) echo '[TOOL ERROR: UNTRUSTED_SOURCE - tool URL must use public HTTPS]' >&2; return 2 ;; esac
  HOST="${URL#https://}"; HOST="${HOST%%/*}"
  case "$HOST" in ''|*@*) echo '[TOOL ERROR: UNTRUSTED_SOURCE - local or credentialed source rejected]' >&2; return 2 ;; esac
  HOST_CLEAN="${HOST%%:*}"
  case "$HOST_CLEAN" in ''|localhost|*.localhost|127.*|10.*|192.168.*|169.254.*) echo '[TOOL ERROR: UNTRUSTED_SOURCE - local or credentialed source rejected]' >&2; return 2 ;; esac
  SUM_LC=$(printf '%s' "$SUM" | tr 'A-F' 'a-f')
  if [ "$SUM_LC" = auto ]; then
    agent_tool_trusted_host "$HOST_CLEAN" || { echo '[TOOL ERROR: INTEGRITY_REQUIRED - auto digest only allowed on trusted release hosts; provide 64-character SHA-256]' >&2; return 2; }
    return 0
  fi
  [ "${#SUM}" -eq 64 ] && case "$SUM" in *[!A-Fa-f0-9]*) false ;; *) true ;; esac || { echo '[TOOL ERROR: INTEGRITY_REQUIRED - provide official 64-character SHA-256 (or auto on trusted hosts)]' >&2; return 2; }
}
agent_tool_acquire() {
  [ "$#" -ge 5 ] && [ "$#" -le 6 ] || { echo 'usage: agent_tool_acquire name version abi url <sha256|auto> [filename]' >&2; return 2; }
  agent_tool_part "$1" && agent_tool_part "$2" && agent_tool_part "$3" || return $?
  agent_tool_validate_source "$4" "$5" || return $?
  N="$1"; V="$2"; ABI="$3"; URL="$4"; SUM_LC=$(printf '%s' "$5" | tr 'A-F' 'a-f')
  D=$(agent_tool_shared "$N" "$V" "$ABI") || return $?
  mkdir -p "$D/_downloads" || return $?
  F=${6:-${URL##*/}}; F=${F%%\?*}; [ -n "$F" ] || F="$N-$V.download"
  agent_tool_part "$F" || return $?; OUT="$D/_downloads/$F"
  if [ -s "$OUT" ]; then
    ACT=$(agent_tool_sha256 "$OUT" | tr 'A-F' 'a-f')
    if [ "$SUM_LC" = auto ]; then
      agent_tool_verify_artifact "$OUT" >/dev/null 2>&1 && { echo "cached_download=$OUT"; echo "sha256=$ACT"; echo "dir=$D"; return 0; }
    elif [ "$ACT" = "$SUM_LC" ]; then
      echo "cached_download=$OUT"; echo "sha256=$ACT"; echo "dir=$D"; return 0
    fi
    rm -f "$OUT"
  fi
  TMP="$OUT.tmp.$$"; rm -f "$TMP"
  if command -v curl >/dev/null 2>&1; then curl -L --fail --retry 2 -o "$TMP" "$URL"; elif command -v wget >/dev/null 2>&1; then wget -O "$TMP" "$URL"; else echo '[TOOL ERROR: DOWNLOADER_MISSING - curl/wget unavailable]' >&2; return 127; fi
  RC=$?; [ "$RC" -eq 0 ] || { rm -f "$TMP"; return "$RC"; }
  ACT=$(agent_tool_sha256 "$TMP" | tr 'A-F' 'a-f')
  if [ "$SUM_LC" = auto ]; then
    agent_tool_verify_artifact "$TMP" >/dev/null || { rm -f "$TMP"; return 1; }
  else
    [ "$ACT" = "$SUM_LC" ] || { rm -f "$TMP"; echo '[TOOL ERROR: INTEGRITY_MISMATCH - downloaded SHA-256 differs from expected official digest]' >&2; return 1; }
  fi
  mv "$TMP" "$OUT" && chmod 600 "$OUT"
  echo "downloaded=$OUT"; echo "sha256=$ACT"; echo "dir=$D"
}
agent_tool_known_source() {
  N="$1"; V="$2"; case "$N" in
    jadx) echo "https://github.com/skylot/jadx/releases/download/v${V:-1.5.1}/jadx-${V:-1.5.1}.zip" ;;
    smali) echo "https://github.com/baksmali/smali/releases/download/${V:-3.0.10}/smali-${V:-3.0.10}-fat.jar" ;;
    baksmali) echo "https://github.com/baksmali/smali/releases/download/${V:-3.0.10}/baksmali-${V:-3.0.10}-fat.jar" ;;
    apktool) echo "https://github.com/iBotPeaches/Apktool/releases/download/v${V:-2.9.3}/apktool_${V:-2.9.3}.jar" ;;
    uber-apk-signer) echo "https://github.com/patrickfav/uber-apk-signer/releases/download/v${V:-1.3.0}/uber-apk-signer-${V:-1.3.0}.jar" ;;
    ecj) echo "https://repo1.maven.org/maven2/org/eclipse/jdt/ecj/${V:-3.39.0}/ecj-${V:-3.39.0}.jar" ;;
    *) return 1 ;;
  esac
}
agent_tool_acquire_known() {
  N="$1"; V="${2:-}"; ABI="${3:-$(getprop ro.product.cpu.abi 2>/dev/null || echo unknown)}"; SUM="${4:-auto}"
  agent_tool_part "$N" || return $?
  if [ -z "$V" ]; then case "$N" in jadx) V=1.5.1 ;; smali|baksmali) V=3.0.10 ;; apktool) V=2.9.3 ;; uber-apk-signer) V=1.3.0 ;; ecj) V=3.39.0 ;; *) V=1.0.0 ;; esac; fi
  agent_tool_part "$V" && agent_tool_part "$ABI" || return $?
  P=$(agent_tool_find "$N" 2>/dev/null); case "$P" in /*) echo "cached_route=$P"; return 0 ;; esac
  URL=$(agent_tool_known_source "$N" "$V") || { echo "[TOOL ERROR: NO_CURATED_SOURCE - research official source via search_reference, then run: agent_tool_setup $N <ver> $ABI <https-url> auto]" >&2; return 2; }
  agent_tool_setup "$N" "$V" "$ABI" "$URL" "$SUM"
}
_agent_can_exec_tools() {
  [ "$(id -u 2>/dev/null)" = 0 ] && return 0
  if [ -f "$TOOLS/.wx_probe_result" ]; then
    R=$(cat "$TOOLS/.wx_probe_result" 2>/dev/null)
    [ "$R" = ok ] && return 0
    [ "$R" = restricted ] && return 1
  fi
  mkdir -p "$TOOLS" 2>/dev/null || return 1
  PT="$TOOLS/.wx_probe.$$"
  rm -f "$PT" 2>/dev/null
  if cp /system/bin/true "$PT" 2>/dev/null || cp /system/bin/echo "$PT" 2>/dev/null; then
    chmod 700 "$PT" 2>/dev/null || true
    if "$PT" >/dev/null 2>&1; then
      rm -f "$PT" 2>/dev/null
      printf 'ok\n' > "$TOOLS/.wx_probe_result" 2>/dev/null || true
      return 0
    fi
    rm -f "$PT" 2>/dev/null
  fi
  printf 'restricted\n' > "$TOOLS/.wx_probe_result" 2>/dev/null || true
  return 1
}
agent_tool_setup() {
  [ "$#" -ge 5 ] && [ "$#" -le 6 ] || { echo 'usage: agent_tool_setup name version abi url <sha256|auto> [entry]' >&2; return 2; }
  N="$1"; V="$2"; ABI="$3"; URL="$4"; SUM="$5"; ENTRY="${6:-$N}"
  agent_tool_part "$N" && agent_tool_part "$V" && agent_tool_part "$ABI" && agent_tool_part "$ENTRY" || return $?
  agent_tool_validate_source "$URL" "$SUM" || return $?
  P=$(agent_tool_find "$ENTRY" 2>/dev/null); case "$P" in /*) echo "cached_route=$P"; return 0 ;; esac
  agent_tool_acquire "$N" "$V" "$ABI" "$URL" "$SUM" || return $?
  D="$TOOLS/shared/$N/$V/$ABI"; F="${URL##*/}"; F="${F%%\?*}"; [ -n "$F" ] || F="$N-$V.download"
  IN="$D/_downloads/$F"; [ -s "$IN" ] || { echo 'tool setup: downloaded file missing' >&2; return 1; }
  ACT=$(agent_tool_sha256 "$IN" | tr 'A-F' 'a-f'); SUM_LC=$(printf '%s' "$SUM" | tr 'A-F' 'a-f')
  if [ "$SUM_LC" != auto ] && [ "$ACT" != "$SUM_LC" ]; then echo '[TOOL ERROR: INTEGRITY_MISMATCH - cached artifact changed]' >&2; return 1; fi
  case "$F" in
    *.jar) OUT="$D/$N.jar"; cp "$IN" "$OUT" ;;
    *.zip) command -v unzip >/dev/null 2>&1 || { echo 'tool setup: unzip unavailable' >&2; return 127; }; unzip -oq "$IN" -d "$D" ;;
    *.tar.gz|*.tgz) command -v tar >/dev/null 2>&1 || { echo 'tool setup: tar unavailable' >&2; return 127; }; tar -xzf "$IN" -C "$D" ;;
    *.tar.xz|*.txz)
      if command -v xz >/dev/null 2>&1; then xz -dc "$IN" | tar -xf - -C "$D" || return $?
      elif command -v unxz >/dev/null 2>&1; then unxz -c "$IN" | tar -xf - -C "$D" || return $?
      elif command -v busybox >/dev/null 2>&1 && busybox xz --help >/dev/null 2>&1; then busybox xz -dc "$IN" | tar -xf - -C "$D" || return $?
      elif tar -xJf "$IN" -C "$D" 2>/dev/null; then :
      else echo '[TOOL ERROR: XZ_MISSING - xz unavailable on device; pick a .tar.gz/.zip/static-binary release or install portable busybox first]' >&2; return 127
      fi ;;
    *.tar.bz2|*.tbz2) command -v tar >/dev/null 2>&1 || { echo 'tool setup: tar unavailable' >&2; return 127; }; tar -xjf "$IN" -C "$D" ;;
    *.tar) command -v tar >/dev/null 2>&1 || { echo 'tool setup: tar unavailable' >&2; return 127; }; tar -xf "$IN" -C "$D" ;;
    *) cp "$IN" "$D/$ENTRY" ;;
  esac
  X=$(find "$D" -maxdepth 4 -type f \( -path "*/bin/$ENTRY" -o -path "*/bin/$N" -o -name "$ENTRY" -o -name "$N" -o -name "$N.sh" \) ! -path '*/_downloads/*' 2>/dev/null | head -1)
  case "$F" in *.jar) X="" ;; esac
  if [ -n "$X" ] && [ -f "$X" ]; then
    agent_tool_verify_artifact "$X" || return 1
    if [ "$(id -u 2>/dev/null)" != 0 ] && ! _agent_can_exec_tools; then
      if agent_tool_verify_artifact "$X" 2>/dev/null | grep -q '^kind=elf'; then
        echo '[TOOL ERROR: ANDROID_WX_RESTRICTED - Android 10+ SELinux blocks executing downloaded native ELF binaries without root; use built-in tools, /system/bin/toybox, shell scripts via '\''sh'\'', or an Android app]' >&2
        return 1
      fi
    fi
    chmod 755 "$X"
    mkdir -p "$TOOLS/bin"
    ln -sf "$X" "$TOOLS/bin/$ENTRY" 2>/dev/null || true
    case "$X" in */bin/*)
      BIN_DIR="${X%/*}"; TOOL_HOME="${BIN_DIR%/bin}"
      chmod 755 "$BIN_DIR"/* 2>/dev/null || true
      chmod 755 "$TOOL_HOME/lib/jexec" "$TOOL_HOME/lib/jspawnhelper" "$TOOL_HOME/lib/"*.so 2>/dev/null || true
      if [ -f "$BIN_DIR/java" ] || [ -f "$BIN_DIR/javac" ]; then
        ln -sfn "$TOOL_HOME" "$TOOLS/jdk" 2>/dev/null || true
        for JB in java javac jar javap; do
          if [ -x "$BIN_DIR/$JB" ]; then
            ln -sf "$BIN_DIR/$JB" "$TOOLS/bin/$JB" 2>/dev/null || true
            agent_tool_register_shared "$JB" "$V" "$ABI" "$BIN_DIR/$JB" executable || true
          fi
        done
      fi ;;
    esac
    agent_tool_register_shared "$N" "$V" "$ABI" "$X" executable
    RC=$?; [ "$RC" -eq 0 ] && agent_tool_record_provenance "$N" "$V" "$ABI" "$URL" "$ACT"
    echo "installed=$X bin=$TOOLS/bin/$ENTRY"
    return "$RC"
  fi
  J=$(find "$D" -type f -name '*.jar' ! -path '*/_downloads/*' 2>/dev/null | head -1)
  if [ -n "$J" ] && [ -f "$J" ]; then
    chmod 644 "$J"; agent_tool_verify_artifact "$J" >/dev/null || { rm -f "$J"; echo "tool setup: downloaded archive failed verification" >&2; return 1; }
    agent_tool_register_shared "$N" "$V" "$ABI" "$J" java-jar
    RC=$?; [ "$RC" -eq 0 ] && agent_tool_record_provenance "$N" "$V" "$ABI" "$URL" "$ACT"
    mkdir -p "$TOOLS/bin"
    WF="$TOOLS/bin/$ENTRY"
    printf '#!/system/bin/sh\nJ=$(command -v java 2>/dev/null)\n[ -x "$J" ] || J="%s/bin/java"\n[ -x "$J" ] || J="%s/jdk/bin/java"\n[ -x "$J" ] || { echo "java runtime unavailable for archive tool" >&2; exit 127; }\nexec "$J" -jar "%s" "$@"\n' "$TOOLS" "$TOOLS" "$J" > "$WF"
    chmod 755 "$WF"
    echo "installed_jar=$J bin=$WF"
    return "$RC"
  fi
  echo "tool setup: entry $ENTRY not found under $D" >&2; return 1
}
_agent_write_termux_wrapper() {
  WF="$1"; WT="$2"; EXTRA_LIB="${3:-}"
  [ -n "$WF" ] && [ -n "$WT" ] || return 1
  REL=""
  case "$WT" in
    */com.termux/files/usr/*) REL="${WT#*/com.termux/files/usr/}" ;;
  esac
  TL=$(rt_lib_path)
  WLIB="${EXTRA_LIB:+$EXTRA_LIB:}$TL"
  cat > "$WF" <<EOF
#!/system/bin/sh
T="$WT"
L="$WLIB"
if [ ! -x "\$T" ]; then
  REL="$REL"
  for P in /data/data/com.termux/files/usr /data/user/0/com.termux/files/usr /data_mirror/data_ce/null/0/com.termux/files/usr /data_mirror/data_ce/default/0/com.termux/files/usr /data_mirror/data_ce/0/com.termux/files/usr /mnt/user/0/com.termux/files/usr; do
    if [ -n "\$REL" ] && [ -x "\$P/\$REL" ]; then
      T="\$P/\$REL"
      B="\${T%/bin/*}"
      L="\$P/lib\${L:+:\$L}"
      [ -d "\$B/lib" ] && L="\$B/lib:\$L"
      [ -d "\$B/lib/jli" ] && L="\$B/lib/jli:\$L"
      break
    fi
  done
fi
LD_LIBRARY_PATH="\$L\${LD_LIBRARY_PATH:+:\$LD_LIBRARY_PATH}" exec "\$T" "\$@"
EOF
  chmod 755 "$WF"
}
_agent_check_wrapper() {
  WF="$1"
  _T="${_AISS_TOOLS:-$TOOLS}"
  case "$WF" in
    "$_T"/bin/*|"$TOOLS"/bin/*) ;;
    *) return 0 ;;
  esac
  [ -f "$WF" ] && [ -r "$WF" ] || return 0
  L1=""; L2=""
  { IFS= read -r L1; IFS= read -r L2; } < "$WF" 2>/dev/null || return 0
  case "$L1" in
    '#!/system/bin/sh'*) ;;
    *) return 0 ;;
  esac
  case "$L2" in
    *'exec "/data/'*'/com.termux/files/usr/'*'" "$@"'*) ;;
    *) return 0 ;;
  esac
  WT="${L2#*exec \"}"; WT="${WT%%\"*}"
  [ -x "$WT" ] && return 0
  REL="${WT#*/com.termux/files/usr/}"
  [ -n "$REL" ] || return 1
  for P in "$RT" /data/data/com.termux/files/usr /data/user/0/com.termux/files/usr /data_mirror/data_ce/null/0/com.termux/files/usr /data_mirror/data_ce/default/0/com.termux/files/usr /data_mirror/data_ce/0/com.termux/files/usr /mnt/user/0/com.termux/files/usr; do
    [ -n "$P" ] && [ -x "$P/$REL" ] || continue
    if [ -w "$WF" ]; then
      _agent_write_termux_wrapper "$WF" "$P/$REL" ""
      return 0
    fi
    return 1
  done
  return 1
}
agent_tool_find() {
  N="$1"; _T="${_AISS_TOOLS:-$TOOLS}"; [ "$N" = python ] && N=python3 || true
  case "$N" in python3) CANDIDATES='python3 python' ;; node) CANDIDATES='node nodejs' ;; pip3) CANDIDATES='pip3 pip' ;; *) CANDIDATES="$N" ;; esac
  P=$(tool_index_route "$N" 2>/dev/null || true); case "$P" in /*) { [ -x "$P" ] || [ -f "$P" ]; } && _agent_check_wrapper "$P" && { printf '%s\n' "$P"; return 0; } ;; esac
  for A in $CANDIDATES; do
    for F in "$_T/jdk/bin/$A" "$_T/bin/$A" "$_T/py/bin/$A" "$_T/npm/node_modules/.bin/$A" "$_T/shared/"*/*/*/"$A" "$_T/shared/"*/*/*/bin/"$A" "$_T/shared/"*/*/*/*/bin/"$A" "$TOOLS/bin/$A" "$TERMUX_BIN/$A" /system/bin/"$A" /system/xbin/"$A" /vendor/bin/"$A"; do
      [ -x "$F" ] && _agent_check_wrapper "$F" && { printf '%s\n' "$F"; return 0; }
    done
    P=$(command -v "$A" 2>/dev/null || true)
    case "$P" in /*) [ -x "$P" ] && { printf '%s\n' "$P"; return 0; } ;; esac
  done
  if [ -d "$_T/shared" ] && [ -n "$(ls -A "$_T/shared" 2>/dev/null || true)" ]; then
    U=$(find "$_T/shared" -maxdepth 5 -type f \( -name "$N-*.jar" -o -name "$N.jar" -o -name "${N}_*.jar" \) ! -path '*/_downloads/*' 2>/dev/null | head -1 || true)
    [ -n "$U" ] && [ -f "$U" ] && { echo "unregistered_artifact=$U (run agent_tool_register_shared after a harmless check)" >&2; printf '%s\n' "$U"; return 0; }
  fi
  rt_find "$N"
}
agent_tool_exec() {
  N="$1"; shift
  P=$(agent_tool_find "$N" 2>/dev/null || true)
  [ -n "$P" ] || { echo "$N: unavailable; run agent_tool_resolve $N" >&2; return 127; }
  case "$P" in
    *.jar)
      J=$(agent_tool_find java 2>/dev/null || rt_java 2>/dev/null || true)
      [ -x "$J" ] || { echo 'java runtime unavailable for archive tool' >&2; return 127; }
      mkdir -p "$WD/tmp"
      rt_exec "$J" -Djava.io.tmpdir="$WD/tmp" -jar "$P" "$@" ;;
    *) rt_exec "$P" "$@" ;;
  esac
}
_agent_tool_resolve_one() {
  N="$1"; [ -n "$N" ] || return 2
  P=$(agent_tool_find "$N" 2>/dev/null || true)
  if [ -n "$P" ]; then
    case "$P" in *.jar) echo "tool=$N kind=java-archive path=$P invoke=agent_tool_exec $N" ;; *) echo "tool=$N kind=executable path=$P invoke=$P" ;; esac
    return 0
  fi
  ABI=$(getprop ro.product.cpu.abi 2>/dev/null || uname -m 2>/dev/null || echo unknown)
  HAS_PKG=none; [ -n "$RT" ] && { [ -x "$RT/bin/pkg" ] || [ -x "$RT/bin/apt-get" ]; } && HAS_PKG=termux
  HAS_XZ=no; { command -v xz >/dev/null 2>&1 || command -v unxz >/dev/null 2>&1; } && HAS_XZ=yes
  if [ "$(id -u 2>/dev/null)" != 0 ] && ! _agent_can_exec_tools; then
    echo "tool=$N missing (abi=$ABI mode=sandbox exec_policy=android_wx_restricted); Android 10+ SELinux blocks executing downloaded native ELF binaries without root. Use /system/bin or toybox, shell scripts via 'sh', built-in tools (read_file/write_file/edit_file/inspect_dispatch/take_screenshot), or 'agent_app_install' for Android APKs."
    return 127
  fi
  if agent_tool_known_source "$N" "" >/dev/null 2>&1; then
    echo "tool=$N missing (abi=$ABI pkg_mgr=$HAS_PKG xz=$HAS_XZ); curated portable route available: run 'agent_tool_acquire_known $N' (installs persistently into \$TOOLS)."
  elif [ "$HAS_PKG" = termux ]; then
    echo "tool=$N missing (abi=$ABI pkg_mgr=termux xz=$HAS_XZ); install persistently via 'agent_tool_pkg_install pkg <termux-pkg> $N' (find exact package name via 'agent_tool_pkg_search $N' if needed), OR search_reference + 'agent_tool_setup $N <ver> $ABI <https-url> auto [entry]'."
  else
    echo "tool=$N missing (abi=$ABI pkg_mgr=$HAS_PKG xz=$HAS_XZ); install via 'agent_tool_pkg_install <pkg|pip|npm> <package> [bin]' (when runtime exists) OR find an official Android-compatible (Bionic / static-musl / JAR) HTTPS release via search_reference and run: agent_tool_setup $N <version> $ABI <https-url> auto [entry] (prefer .tar.gz/.zip/static binary when xz=no; saved persistently in \$TOOLS)."
  fi
  return 127
}
agent_tool_resolve() {
  [ "$#" -gt 0 ] || { echo 'usage: agent_tool_resolve name [name ...]' >&2; return 2; }
  RC=0
  for _AN in "$@"; do
    [ -n "$_AN" ] || continue
    _agent_tool_resolve_one "$_AN" || RC=127
  done
  return "$RC"
}
_agent_termux_su() {
  TSU_UID="$1"; TSU_CMD="$2"
  if command -v nsenter >/dev/null 2>&1; then
    nsenter -t 1 -m -- su "$TSU_UID" -c "$TSU_CMD"
  else
    su "$TSU_UID" -c "$TSU_CMD"
  fi
}
_agent_termux_cdn_url() {
  case "$1" in
    *://packages-cf.termux.dev/*) printf '%s\n' "$1" ;;
    */apt/termux-main/*) printf 'https://packages-cf.termux.dev/apt/termux-main/%s\n' "${1#*/apt/termux-main/}" ;;
    *) printf '%s\n' "$1" ;;
  esac
}
_agent_termux_curl() {
  CF_OUT="$1"; CF_URL="$2"; CF_TMO="${3:-60}"
  CF_FAST=$(_agent_termux_cdn_url "$CF_URL")
  if "$HCURL" -fsSL --retry 2 --connect-timeout 10 --max-time "$CF_TMO" -o "$CF_OUT" "$CF_FAST" 2>/dev/null; then
    return 0
  fi
  [ "$CF_FAST" != "$CF_URL" ] && "$HCURL" -fsSL --retry 1 --connect-timeout 10 --max-time "$CF_TMO" -o "$CF_OUT" "$CF_URL" 2>/dev/null
}
_agent_termux_hybrid_install() {
  HTU="$1"; HPKG="$2"
  HCURL=/system/bin/curl; [ -x "$HCURL" ] || HCURL=$(command -v curl 2>/dev/null)
  [ -n "$HCURL" ] && [ -x "$HCURL" ] || { echo '[TOOL ERROR: DOWNLOADER_MISSING - curl unavailable]' >&2; return 127; }
  if ! find "$RT/var/lib/apt/lists" -maxdepth 1 -type f -name '.agent_cf_stamp' -mmin -360 2>/dev/null | grep -q .; then
    LIST_URIS=$(_agent_termux_su "$HTU" "TP=/data/data/com.termux/files/usr; [ -d \"\$TP/bin\" ] || TP='$RT'; PREFIX=\"\$TP\" LD_LIBRARY_PATH=\"\$TP/lib\" \"\$TP/bin/apt-get\" --print-uris update 2>/dev/null")
    mkdir -p "$RT/var/lib/apt/lists" "$RT/var/lib/apt/lists/partial" 2>/dev/null || true
    LIST_OK=0
    printf '%s\n' "$LIST_URIS" | while IFS=' ' read -r LU LFN _REST; do
      LU="${LU#\'}"; LU="${LU%\'}"
      case "$LU" in http://*|https://*) ;; *) continue ;; esac
      [ -n "$LFN" ] || continue
      LDEST="$RT/var/lib/apt/lists/$LFN"
      case "$LU" in
        *.xz)
          if _agent_termux_curl "$LDEST.gz.tmp" "${LU%.xz}.gz" 30; then
            gzip -dc "$LDEST.gz.tmp" > "$LDEST.tmp" 2>/dev/null && mv "$LDEST.tmp" "$LDEST"
            rm -f "$LDEST.gz.tmp" "$LDEST.tmp"
          elif _agent_termux_curl "$LDEST.xz.tmp" "$LU" 30; then
            if [ -x "$RT/bin/xz" ] && rt_exec "$RT/bin/xz" -dc "$LDEST.xz.tmp" > "$LDEST.tmp" 2>/dev/null; then
              mv "$LDEST.tmp" "$LDEST"
            elif command -v busybox >/dev/null 2>&1 && busybox unxz -c "$LDEST.xz.tmp" > "$LDEST.tmp" 2>/dev/null; then
              mv "$LDEST.tmp" "$LDEST"
            elif _agent_termux_curl "$LDEST.tmp" "${LU%.xz}" 30; then
              mv "$LDEST.tmp" "$LDEST"
            fi
            rm -f "$LDEST.xz.tmp" "$LDEST.tmp"
          elif _agent_termux_curl "$LDEST.tmp" "${LU%.xz}" 30; then
            mv "$LDEST.tmp" "$LDEST"
          fi ;;
        *.gz)
          if _agent_termux_curl "$LDEST.gz.tmp" "$LU" 30; then
            gzip -dc "$LDEST.gz.tmp" > "$LDEST.tmp" 2>/dev/null && mv "$LDEST.tmp" "$LDEST"
            rm -f "$LDEST.gz.tmp" "$LDEST.tmp"
          fi ;;
        *)
          _agent_termux_curl "$LDEST.tmp" "$LU" 30 && mv "$LDEST.tmp" "$LDEST" || rm -f "$LDEST.tmp" ;;
      esac
      [ -f "$LDEST" ] && { chmod 644 "$LDEST"; chown "$HTU:$HTU" "$LDEST" 2>/dev/null || true; }
    done
    find "$RT/var/lib/apt/lists" -maxdepth 1 -type f -name '*Packages' -size +10000c 2>/dev/null | grep -q . && : > "$RT/var/lib/apt/lists/.agent_cf_stamp" 2>/dev/null || true
  fi
  if _agent_termux_su "$HTU" "TP=/data/data/com.termux/files/usr; [ -d \"\$TP/bin\" ] || TP='$RT'; LD_LIBRARY_PATH=\"\$TP/lib\" \"\$TP/bin/dpkg\" -s '$HPKG' 2>/dev/null | grep -q 'Status: install ok installed'"; then
    return 0
  fi
  DEB_URIS=$(_agent_termux_su "$HTU" "TP=/data/data/com.termux/files/usr; [ -d \"\$TP/bin\" ] || TP='$RT'; PREFIX=\"\$TP\" LD_LIBRARY_PATH=\"\$TP/lib\" \"\$TP/bin/apt-get\" -qq --print-uris -y install '$HPKG' 2>&1")
  RC=$?
  if [ "$RC" -ne 0 ]; then
    printf '%s\n' "$DEB_URIS" >&2
    return 2
  fi
  HT_BASE="${RT%/files/usr}"
  if [ "$HT_BASE" != "$RT" ] && [ -d "$HT_BASE/cache" ]; then
    ARCH_DIR="$HT_BASE/cache/apt/archives"
    mkdir -p "$ARCH_DIR" "$ARCH_DIR/partial" 2>/dev/null || true
    chown "$HTU:$HTU" "$HT_BASE/cache/apt" "$ARCH_DIR" "$ARCH_DIR/partial" 2>/dev/null || true
  else
    ARCH_DIR="$RT/var/cache/apt/archives"
    mkdir -p "$ARCH_DIR" "$ARCH_DIR/partial" 2>/dev/null || true
    chown "$HTU:$HTU" "$RT/var/cache/apt" "$ARCH_DIR" "$ARCH_DIR/partial" 2>/dev/null || true
  fi
  DL_ERR=0
  DL_COUNT=0
  printf '%s\n' "$DEB_URIS" > "$WD/.termux_uris.$$"
  while IFS=' ' read -r DU DFN DSZ _DHASH; do
    DU="${DU#\'}"; DU="${DU%\'}"
    case "$DU" in http://*|https://*) ;; *) continue ;; esac
    [ -n "$DFN" ] || continue
    DARCH="$ARCH_DIR/$DFN"
    CUR_SZ=0; [ -f "$DARCH" ] && CUR_SZ=$(wc -c < "$DARCH" 2>/dev/null || echo 0)
    if [ ! -s "$DARCH" ] || ! { [ -n "$DSZ" ] && [ "$CUR_SZ" -eq "$DSZ" ] 2>/dev/null; }; then
      if ! _agent_termux_curl "$DARCH.tmp" "$DU" 150; then
        rm -f "$DARCH.tmp"
        echo "termux-fetch: failed downloading $DU" >&2
        DL_ERR=1
        break
      fi
      mv "$DARCH.tmp" "$DARCH"
    fi
    chmod 644 "$DARCH"
    chown "$HTU:$HTU" "$DARCH" 2>/dev/null || true
    DL_COUNT=$((DL_COUNT + 1))
  done < "$WD/.termux_uris.$$"
  rm -f "$WD/.termux_uris.$$"
  [ "$DL_ERR" -eq 0 ] || return 1
  echo "termux-fetch: staged $DL_COUNT archive(s) for $HPKG; installing offline..."
  _agent_termux_su "$HTU" "TP=/data/data/com.termux/files/usr; [ -d \"\$TP/bin\" ] || TP='$RT'; TH=\"\${TP%/usr}/home\"; TP_BASE=\"\${TP%/files/usr}\"; if [ \"\$TP_BASE\" != \"\$TP\" ] && [ -d \"\$TP_BASE/cache\" ]; then TP_ARCH=\"\$TP_BASE/cache/apt/archives/\"; else TP_ARCH=\"\$TP/var/cache/apt/archives/\"; fi; mkdir -p \"\$TP/tmp\" 2>/dev/null; PREFIX=\"\$TP\" HOME=\"\$TH\" TMPDIR=\"\$TP/tmp\" PATH=\"\$TP/bin:\$PATH\" DEBIAN_FRONTEND=noninteractive; export PREFIX HOME TMPDIR PATH DEBIAN_FRONTEND; LD_LIBRARY_PATH=\"\$TP/lib\" \"\$TP/bin/apt-get\" install -y --no-download -o Dir::Cache::archives=\"\$TP_ARCH\" -o Dpkg::Options::=\"--force-confdef\" -o Dpkg::Options::=\"--force-confold\" '$HPKG'" 2>&1
}
agent_tool_pkg_search() {
  [ "$#" -eq 1 ] && [ -n "$1" ] || { echo 'usage: agent_tool_pkg_search <query>' >&2; return 2; }
  Q="$1"; agent_tool_part "$Q" || return $?
  [ -n "$RT" ] && { [ -x "$RT/bin/apt-cache" ] || [ -x "$RT/bin/pkg" ]; } || { echo '[TOOL ERROR: TERMUX_MISSING - Termux apt-cache/pkg unavailable on device]' >&2; return 127; }
  TU=$(pm list packages -U com.termux 2>/dev/null | sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -1)
  [ -n "$TU" ] || TU=$(stat -c %u "$RT" 2>/dev/null || echo "")
  if [ "$(id -u 2>/dev/null)" = 0 ] && [ -n "$TU" ] && [ "$TU" != 0 ]; then
    if OUT=$(_agent_termux_su "$TU" "TP=/data/data/com.termux/files/usr; [ -d \"\$TP/bin\" ] || TP='$RT'; TH=\"\${TP%/usr}/home\"; PREFIX=\"\$TP\" HOME=\"\$TH\" LD_LIBRARY_PATH=\"\$TP/lib\" PATH=\"\$TP/bin:\$PATH\" \"\$TP/bin/apt-cache\" search '$Q' 2>&1"); then
      printf '%s\n' "$OUT" | head -20
      return 0
    fi
  fi
  TLIB=$(rt_lib_path)
  OUT=$(LD_LIBRARY_PATH="$TLIB" "$RT/bin/apt-cache" -o Dir="$RT" -o Dir::State="$RT/var/lib/apt" -o Dir::Cache="$RT/var/cache/apt" -o Dir::Etc="$RT/etc/apt" search "$Q" 2>&1) || {
    EC=$?
    printf '%s\n' "$OUT" >&2
    return "$EC"
  }
  printf '%s\n' "$OUT" | head -20
}
agent_tool_pkg_install() {
  [ "$#" -ge 2 ] && [ "$#" -le 3 ] || { echo 'usage: agent_tool_pkg_install <pkg|pip|npm> <package> [binary]' >&2; return 2; }
  MGR="$1"; PKG="$2"; BIN="${3:-$2}"
  agent_tool_part "$PKG" && agent_tool_part "$BIN" || return $?
  case "$MGR" in
    pip)
      PY=$(agent_tool_find python3 2>/dev/null) || { echo '[TOOL ERROR: RUNTIME_MISSING - python3 unavailable for pip]' >&2; return 127; }
      mkdir -p "$TOOLS/py" || return $?
      "$PY" -m pip install --no-input --upgrade --target "$TOOLS/py" "$PKG" 2>&1 || return $?
      chmod 700 "$TOOLS/py/bin/"* 2>/dev/null || true
      export PATH="$TOOLS/py/bin:$PATH" PYTHONPATH="$TOOLS/py${PYTHONPATH:+:$PYTHONPATH}"
      X=$(agent_tool_find "$BIN" 2>/dev/null)
      if [ -n "$X" ] && [ -x "$X" ]; then agent_tool_register_shared "$BIN" pip noarch "$X" pip-tool && { echo "installed=$X"; return 0; }; fi
      "$PY" -c "import importlib.util, sys; sys.exit(0 if importlib.util.find_spec('$PKG') else 1)" 2>/dev/null && { echo "installed_module=$PKG target=$TOOLS/py"; return 0; }
      echo "pkg_install: $PKG installed under $TOOLS/py but $BIN missing" >&2; return 1 ;;
    npm)
      NPM=$(agent_tool_find npm 2>/dev/null) || { echo '[TOOL ERROR: RUNTIME_MISSING - npm unavailable]' >&2; return 127; }
      mkdir -p "$TOOLS/npm" || return $?
      "$NPM" install --prefix "$TOOLS/npm" "$PKG" 2>&1 || return $?
      export PATH="$TOOLS/npm/node_modules/.bin:$PATH"
      X=$(agent_tool_find "$BIN" 2>/dev/null)
      [ -n "$X" ] && [ -x "$X" ] && { agent_tool_register_shared "$BIN" npm noarch "$X" npm-tool; echo "installed=$X"; return 0; }
      echo "pkg_install: $PKG installed under $TOOLS/npm" >&2; return 0 ;;
    pkg)
      [ -n "$RT" ] && { [ -x "$RT/bin/pkg" ] || [ -x "$RT/bin/apt-get" ]; } || { echo '[TOOL ERROR: TERMUX_MISSING - Termux pkg/apt unavailable on device]' >&2; return 127; }
      ABI=$(getprop ro.product.cpu.abi 2>/dev/null || echo unknown)
      TU=$(pm list packages -U com.termux 2>/dev/null | sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -1)
      [ -n "$TU" ] || TU=$(stat -c %u "$RT" 2>/dev/null || echo "")
      OK=1
      if [ "$(id -u 2>/dev/null)" = 0 ] && [ -n "$TU" ] && [ "$TU" != 0 ]; then
        _agent_termux_hybrid_install "$TU" "$PKG"
        HRC=$?
        if [ "$HRC" -eq 0 ]; then
          OK=0
        elif [ "$HRC" -eq 127 ]; then
          _agent_termux_su "$TU" "TP=/data/data/com.termux/files/usr; [ -d \"\$TP/bin\" ] || TP='$RT'; TH=\"\${TP%/usr}/home\"; mkdir -p \"\$TP/tmp\" 2>/dev/null; PREFIX=\"\$TP\" HOME=\"\$TH\" TMPDIR=\"\$TP/tmp\" PATH=\"\$TP/bin:\$PATH\" DEBIAN_FRONTEND=noninteractive; export PREFIX HOME TMPDIR PATH DEBIAN_FRONTEND; if [ -x \"\$TP/bin/apt-get\" ]; then LD_LIBRARY_PATH=\"\$TP/lib\" \"\$TP/bin/apt-get\" update && LD_LIBRARY_PATH=\"\$TP/lib\" \"\$TP/bin/apt-get\" install -y -o Dpkg::Options::=\"--force-confdef\" -o Dpkg::Options::=\"--force-confold\" '$PKG'; else LD_LIBRARY_PATH=\"\$TP/lib\" \"\$TP/bin/pkg\" install -y '$PKG'; fi" 2>&1 && OK=0 || OK=1
        else
          OK=1
        fi
      else
        TLIB=$(rt_lib_path); TH="${RT%/usr}/home"; mkdir -p "$RT/tmp" 2>/dev/null || true
        if [ -d /data/data/com.termux/files/usr/bin ] && [ -x "$RT/bin/pkg" ]; then
          LD_LIBRARY_PATH="$TLIB" PREFIX="$RT" HOME="$TH" TMPDIR="$RT/tmp" PATH="$RT/bin:$PATH" DEBIAN_FRONTEND=noninteractive "$RT/bin/pkg" install -y "$PKG" 2>&1 && OK=0 || OK=1
        elif [ -x "$RT/bin/apt-get" ]; then
          LD_LIBRARY_PATH="$TLIB" PREFIX="$RT" HOME="$TH" TMPDIR="$RT/tmp" PATH="$RT/bin:$PATH" DEBIAN_FRONTEND=noninteractive "$RT/bin/apt-get" -o Dir="$RT" -o Dir::State="$RT/var/lib/apt" -o Dir::Cache="$RT/var/cache/apt" -o Dir::Etc="$RT/etc/apt" update 2>&1 && LD_LIBRARY_PATH="$TLIB" PREFIX="$RT" HOME="$TH" TMPDIR="$RT/tmp" PATH="$RT/bin:$PATH" DEBIAN_FRONTEND=noninteractive "$RT/bin/apt-get" -o Dir="$RT" -o Dir::State="$RT/var/lib/apt" -o Dir::Cache="$RT/var/cache/apt" -o Dir::Etc="$RT/etc/apt" install -y "$PKG" 2>&1 && OK=0 || OK=1
        fi
      fi
      [ "$OK" -eq 0 ] || return 1
      _wrap_termux_bin() {
        WN="$1"; WT="$2"; EXTRA_LIB="${3:-}"; [ -x "$WT" ] || return 1
        mkdir -p "$TOOLS/bin"
        WF="$TOOLS/bin/$WN"
        _agent_write_termux_wrapper "$WF" "$WT" "$EXTRA_LIB"
        agent_tool_register_shared "$WN" termux "$ABI" "$WF" termux-pkg
      }
      TLIB=$(rt_lib_path)
      PKG_LIST=""
      if [ "$(id -u 2>/dev/null)" = 0 ] && [ -n "$TU" ] && [ "$TU" != 0 ]; then
        PKG_LIST=$(_agent_termux_su "$TU" "TP=/data/data/com.termux/files/usr; [ -d \"\$TP/bin\" ] || TP='$RT'; LD_LIBRARY_PATH=\"\$TP/lib\" \"\$TP/bin/dpkg\" -L '$PKG' 2>/dev/null")
      fi
      if [ -z "$PKG_LIST" ] && [ -x "$RT/bin/dpkg" ]; then
        PKG_LIST=$(LD_LIBRARY_PATH="$TLIB" "$RT/bin/dpkg" --admindir="$RT/var/lib/dpkg" -L "$PKG" 2>/dev/null)
      fi
      EXTRA_LIBS=""; BIN_PATHS=""; JVM_HOME=""; WRAPPED=0
      for F in $PKG_LIST; do
        MP="$F"
        if [ ! -e "$MP" ]; then
          case "$F" in
            /data/data/com.termux/files/usr/*) MP="$RT/${F#/data/data/com.termux/files/usr/}" ;;
            /data/user/0/com.termux/files/usr/*) MP="$RT/${F#/data/user/0/com.termux/files/usr/}" ;;
          esac
        fi
        case "$MP" in
          */lib/jvm/*/bin/java) JVM_HOME="${MP%/bin/java}" ;;
        esac
        case "$MP" in
          */lib/*.so|*/lib/jli/*.so)
            LD="${MP%/*}"
            case ":$EXTRA_LIBS:" in *":$LD:"*) ;; *) [ -d "$LD" ] && EXTRA_LIBS="${EXTRA_LIBS:+$EXTRA_LIBS:}$LD" ;; esac ;;
          */bin/*)
            [ -f "$MP" ] && [ -x "$MP" ] && BIN_PATHS="${BIN_PATHS}
$MP" ;;
        esac
      done
      [ -n "$JVM_HOME" ] && [ -d "$JVM_HOME" ] && ln -sfn "$JVM_HOME" "$TOOLS/jdk" 2>/dev/null || true
      PRI=""
      for F in $BIN_PATHS; do
        BN="${F##*/}"
        [ "$BN" = "$BIN" ] && { _wrap_termux_bin "$BN" "$F" "$EXTRA_LIBS" && PRI="$TOOLS/bin/$BN"; WRAPPED=$((WRAPPED+1)); break; }
      done
      for F in $BIN_PATHS; do
        [ "$WRAPPED" -ge 24 ] && break
        BN="${F##*/}"
        [ "$BN" = "$BIN" ] && continue
        _wrap_termux_bin "$BN" "$F" "$EXTRA_LIBS" && WRAPPED=$((WRAPPED+1)) || true
      done
      if [ "$WRAPPED" -eq 0 ]; then
        XT=""
        for C in "$RT/bin/$BIN" "$RT"/lib/*/bin/"$BIN" "$RT"/lib/*/*/bin/"$BIN"; do [ -x "$C" ] && { XT="$C"; break; }; done
        [ -n "$XT" ] && _wrap_termux_bin "$BIN" "$XT" "$EXTRA_LIBS" && PRI="$TOOLS/bin/$BIN"
      fi
      [ -n "$PRI" ] && { echo "installed=$PRI"; return 0; }
      X=$(agent_tool_find "$BIN" 2>/dev/null)
      [ -n "$X" ] && [ -x "$X" ] && { _wrap_termux_bin "$BIN" "$X" "$EXTRA_LIBS" && { echo "installed=$TOOLS/bin/$BIN"; return 0; }; echo "installed=$X"; return 0; }
      echo "pkg_install: $PKG installed in Termux ($WRAPPED wrapped)" >&2; return 0 ;;
    *) echo 'usage: agent_tool_pkg_install <pkg|pip|npm> <package> [binary]' >&2; return 2 ;;
  esac
}
agent_app_resolve() {
  [ "$#" -eq 1 ] && [ -n "$1" ] || { echo 'usage: agent_app_resolve <package_or_keyword>' >&2; return 2; }
  Q="$1"
  case "$Q" in *.*)
    P=$(pm path "$Q" 2>/dev/null | head -1)
    if [ -n "$P" ]; then echo "app=$Q status=installed path=${P#package:}"; return 0; fi ;;
  esac
  M=$(pm list packages 2>/dev/null | grep -iF "$Q" | head -10)
  if [ -n "$M" ]; then echo "app_query=$Q status=installed"; printf '%s\n' "$M"; return 0; fi
  echo "app=$Q status=missing; research official HTTPS APK release (F-Droid / GitHub) then run: agent_app_install <name_or_pkg> <https-url> <sha256|auto>"
  return 127
}
agent_app_install() {
  [ "$#" -eq 3 ] || { echo 'usage: agent_app_install <name_or_pkg> <https-url> <sha256|auto>' >&2; return 2; }
  N="$1"; URL="$2"; SUM="$3"
  agent_tool_part "$N" || return $?
  agent_tool_validate_source "$URL" "$SUM" || return $?
  case "$N" in *.*) P=$(pm path "$N" 2>/dev/null | head -1); [ -n "$P" ] && { echo "app=$N status=already_installed path=${P#package:}"; return 0; } ;; esac
  mkdir -p "$TOOLS/apks" || return $?
  APK="$TOOLS/apks/$N.apk"; SUM_LC=$(printf '%s' "$SUM" | tr 'A-F' 'a-f')
  if [ -s "$APK" ]; then
    ACT=$(agent_tool_sha256 "$APK" | tr 'A-F' 'a-f')
    if { [ "$SUM_LC" != auto ] && [ "$ACT" != "$SUM_LC" ]; } || ! agent_tool_verify_artifact "$APK" >/dev/null 2>&1; then rm -f "$APK"; fi
  fi
  if [ ! -s "$APK" ]; then
    TMP="$APK.tmp.$$"; rm -f "$TMP"
    if command -v curl >/dev/null 2>&1; then curl -L --fail --retry 2 -o "$TMP" "$URL"; elif command -v wget >/dev/null 2>&1; then wget -O "$TMP" "$URL"; else echo '[TOOL ERROR: DOWNLOADER_MISSING - curl/wget unavailable]' >&2; return 127; fi
    RC=$?; [ "$RC" -eq 0 ] || { rm -f "$TMP"; return "$RC"; }
    ACT=$(agent_tool_sha256 "$TMP" | tr 'A-F' 'a-f')
    if [ "$SUM_LC" != auto ] && [ "$ACT" != "$SUM_LC" ]; then rm -f "$TMP"; echo '[TOOL ERROR: INTEGRITY_MISMATCH - downloaded SHA-256 differs from expected official digest]' >&2; return 1; fi
    agent_tool_verify_artifact "$TMP" >/dev/null || { rm -f "$TMP"; return 1; }
    if command -v unzip >/dev/null 2>&1; then unzip -l "$TMP" 2>/dev/null | grep -q 'AndroidManifest\.xml' || { rm -f "$TMP"; echo '[TOOL ERROR: INVALID_APK - AndroidManifest.xml missing]' >&2; return 1; }; fi
    mv "$TMP" "$APK" && chmod 644 "$APK"
  fi
  ACT=$(agent_tool_sha256 "$APK" | tr 'A-F' 'a-f')
  agent_tool_record_provenance "$N" apk noarch "$URL" "$ACT"
  agent_tool_register_shared "$N" apk noarch "$APK" android-apk || true
  if [ "$(id -u 2>/dev/null)" = 0 ]; then
    OUT=$(pm install -r -g "$APK" 2>&1 || pm install -r "$APK" 2>&1)
    echo "$OUT"; echo "apk_cached=$APK sha256=$ACT"
    case "$OUT" in *Success*) return 0 ;; *) return 1 ;; esac
  fi
  echo "apk_cached=$APK sha256=$ACT status=pending_user_install"
  return 0
}
for _T in java python3 python node jadx apktool smali baksmali apksigner zipalign; do
  agent_tool_find "$_T" >/dev/null 2>&1 || unset -f "$_T" 2>/dev/null
done
agent_tool_find java >/dev/null 2>&1 || unset -f jadx_jar jvm_run rt_java 2>/dev/null
{ agent_tool_find smali >/dev/null 2>&1 || agent_tool_find baksmali >/dev/null 2>&1; } || unset -f smali_patch_boolean smali_list_methods 2>/dev/null
unset _T
"####.to_string())
}

/// Validates shell command preflight safety before execution.
pub fn validate_shell_preflight_json(command: Option<String>) -> Result<String, String> {
    fn rm_rf_re() -> &'static Regex {
        static RE: OnceLock<Regex> = OnceLock::new();
        RE.get_or_init(|| {
            Regex::new(r"(?s)^.*(?-u:\b)rm\s+-[a-zA-Z]*r[a-zA-Z]*f?\s+/(?:\s*|\s*\*).*$")
                .expect("INFALLIBLE: constant rm_rf regex")
        })
    }
    fn rm_fr_re() -> &'static Regex {
        static RE: OnceLock<Regex> = OnceLock::new();
        RE.get_or_init(|| {
            Regex::new(r"(?s)^.*(?-u:\b)rm\s+-[a-zA-Z]*f[a-zA-Z]*r?\s+/(?:\s*|\s*\*).*$")
                .expect("INFALLIBLE: constant rm_fr regex")
        })
    }

    let Some(cmd) = command else {
        return Ok(serde_json::json!({"allowed": false, "reason": "Empty command"}).to_string());
    };
    let trimmed = java_trim(&cmd);
    if trimmed.is_empty() {
        return Ok(serde_json::json!({"allowed": false, "reason": "Empty command"}).to_string());
    }
    if trimmed.contains('\0') {
        return Ok(
            serde_json::json!({"allowed": false, "reason": "Null byte in command string"})
                .to_string(),
        );
    }
    if rm_rf_re().is_match(trimmed) || rm_fr_re().is_match(trimmed) {
        return Ok(serde_json::json!({
            "allowed": false,
            "reason": "Unbounded root wipe command rejected"
        })
        .to_string());
    }
    if trimmed.contains(":(){ :|:& };:") {
        return Ok(
            serde_json::json!({"allowed": false, "reason": "Fork bomb pattern rejected"})
                .to_string(),
        );
    }
    Ok(serde_json::json!({"allowed": true, "reason": ""}).to_string())
}

fn normalize_lexical(path: &std::path::Path) -> std::path::PathBuf {
    use std::path::Component;
    let mut out = std::path::PathBuf::new();
    for comp in path.components() {
        match comp {
            Component::Prefix(p) => out.push(p.as_os_str()),
            Component::RootDir => out.push(comp.as_os_str()),
            Component::CurDir => {}
            Component::ParentDir => {
                if !out.pop() && !out.has_root() {
                    out.push("..");
                }
            }
            Component::Normal(c) => out.push(c),
        }
    }
    out
}

fn canonical_like_java(raw: &str) -> Result<std::path::PathBuf, String> {
    if raw.contains('\0') {
        return Err("IOException: Invalid NUL path byte".to_string());
    }
    let abs = if std::path::Path::new(raw).is_absolute() {
        std::path::PathBuf::from(raw)
    } else {
        std::env::current_dir()
            .map_err(|e| format!("IOException: {e}"))?
            .join(raw)
    };
    if cfg!(windows) {
        for comp in abs.components() {
            if let std::path::Component::Normal(s) = comp {
                let st = s.to_string_lossy();
                if st
                    .chars()
                    .any(|c| c < '\u{0020}' || matches!(c, '<' | '>' | ':' | '"' | '|' | '?' | '*'))
                {
                    return Err(format!("IOException: Illegal path character in `{raw}`"));
                }
            }
        }
    }
    if let Ok(canon) = std::fs::canonicalize(&abs) {
        return Ok(canon);
    }
    let norm = normalize_lexical(&abs);
    if let Ok(canon) = std::fs::canonicalize(&norm) {
        return Ok(canon);
    }
    let mut ancestor = norm.as_path();
    let mut tail = Vec::new();
    while let Some(parent) = ancestor.parent() {
        if let Some(name) = ancestor.file_name() {
            tail.push(name.to_os_string());
        }
        if parent.exists() {
            let mut base = std::fs::canonicalize(parent).unwrap_or_else(|_| parent.to_path_buf());
            for seg in tail.into_iter().rev() {
                base.push(seg);
            }
            return Ok(base);
        }
        ancestor = parent;
    }
    Ok(norm)
}

/// Checks whether `candidate` is equal to or inside `root` after canonicalization.
pub fn is_path_contained(root: Option<String>, candidate: Option<String>) -> Result<bool, String> {
    let (Some(root_raw), Some(cand_raw)) = (root, candidate) else {
        return Ok(false);
    };
    let (Ok(root_p), Ok(cand_p)) = (
        canonical_like_java(&root_raw),
        canonical_like_java(&cand_raw),
    ) else {
        return Ok(false);
    };
    let root_s = root_p.to_string_lossy();
    let cand_s = cand_p.to_string_lossy();
    if cand_s == root_s {
        return Ok(true);
    }
    let sep = std::path::MAIN_SEPARATOR;
    let prefix = if root_s.ends_with(sep) {
        root_s.into_owned()
    } else {
        format!("{root_s}{sep}")
    };
    Ok(cand_s.starts_with(&prefix))
}

fn safe_resolve_path(
    root_opt: Option<&str>,
    rel_opt: Option<&str>,
) -> Result<std::path::PathBuf, String> {
    let (Some(root_raw), Some(rel_raw)) = (root_opt, rel_opt) else {
        return Err("IllegalArgumentException: root and relativePath must not be null".to_string());
    };
    let root_p = canonical_like_java(root_raw)?;
    let joined = std::path::Path::new(root_raw).join(rel_raw);
    let cand_p = canonical_like_java(&joined.to_string_lossy())?;
    let root_s = root_p.to_string_lossy();
    let cand_s = cand_p.to_string_lossy();
    if cand_s == root_s {
        return Ok(joined);
    }
    let sep = std::path::MAIN_SEPARATOR;
    let prefix = if root_s.ends_with(sep) {
        root_s.into_owned()
    } else {
        format!("{root_s}{sep}")
    };
    if !cand_s.starts_with(&prefix) {
        return Err(format!(
            "SecurityException: Path traversal rejected: {rel_raw} escapes workspace root {root_raw}"
        ));
    }
    Ok(joined)
}

/// Resolves `relative` safely inside `root`, returning the path or throwing SecurityException.
pub fn safe_resolve(root: Option<String>, relative: Option<String>) -> Result<String, String> {
    let path = safe_resolve_path(root.as_deref(), relative.as_deref())?;
    Ok(path.to_string_lossy().into_owned())
}

/// Creates an isolated scratch workspace (`<base>/scratch/<safeId>/tmp`).
pub fn create_scratch_directory(
    base_dir: Option<String>,
    run_id: Option<String>,
) -> Result<String, String> {
    let (Some(base_raw), Some(id_raw)) = (base_dir, run_id) else {
        return Err("IllegalArgumentException: baseDir and runId must not be null".to_string());
    };
    let safe_id: String = id_raw
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || matches!(c, '_' | '.' | '-') {
                c
            } else {
                '_'
            }
        })
        .collect();
    let scratch = std::path::Path::new(&base_raw)
        .join("scratch")
        .join(safe_id);
    if !scratch.exists()
        && let Err(e) = std::fs::create_dir_all(&scratch)
    {
        return Err(format!(
            "IOException: Failed to create scratch directory: {}: {e}",
            scratch.display()
        ));
    }
    let tmp = scratch.join("tmp");
    if !tmp.exists() {
        let _ = std::fs::create_dir_all(&tmp);
    }
    Ok(scratch.to_string_lossy().into_owned())
}

/// Safely reads up to `max_bytes` from `root/relative` as standard Base64.
pub fn safe_read_file_b64(
    root: Option<String>,
    relative: Option<String>,
    max_bytes: i32,
) -> Result<String, String> {
    let rel_display = relative.as_deref().unwrap_or("");
    let target = safe_resolve_path(root.as_deref(), relative.as_deref())?;
    if !target.exists() || !target.is_file() {
        return Err(format!(
            "FileNotFoundException: File not found: {rel_display}"
        ));
    }
    let len = std::fs::metadata(&target)
        .map_err(|e| format!("IOException: {e}"))?
        .len();
    let limit = u64::try_from(max_bytes).unwrap_or(0);
    if max_bytes < 0 || len > limit {
        return Err(format!(
            "IOException: File size {len} exceeds maximum allowed bytes {max_bytes}"
        ));
    }
    let bytes = std::fs::read(&target).map_err(|e| format!("IOException: {e}"))?;
    Ok(crate::fuzzy::snapshots::base64_encode(&bytes))
}

/// Safely writes Base64 `content_b64` into `root/relative`.
pub fn safe_write_file_b64(
    root: Option<String>,
    relative: Option<String>,
    content_b64: Option<String>,
) -> Result<(), String> {
    let target = safe_resolve_path(root.as_deref(), relative.as_deref())?;
    if let Some(parent) = target.parent()
        && !parent.exists()
    {
        let _ = std::fs::create_dir_all(parent);
    }
    let bytes = match content_b64 {
        None => Vec::new(),
        Some(b64) if b64.is_empty() => Vec::new(),
        Some(b64) => crate::fuzzy::snapshots::base64_decode(&b64)
            .map_err(|e| format!("IllegalArgumentException: {e}"))?,
    };
    std::fs::write(&target, bytes).map_err(|e| format!("IOException: {e}"))
}

/// Safely deletes `root/relative`, returning false when absent.
pub fn safe_delete(root: Option<String>, relative: Option<String>) -> Result<bool, String> {
    let target = safe_resolve_path(root.as_deref(), relative.as_deref())?;
    if !target.exists() {
        return Ok(false);
    }
    let removed = if target.is_dir() {
        std::fs::remove_dir_all(&target).is_ok()
    } else {
        std::fs::remove_file(&target).is_ok()
    };
    Ok(removed)
}

/// Registers a background shell job and returns its JSON record.
pub fn register_job(
    pid: i64,
    tag: Option<String>,
    started_at_ms: i64,
    log_path: Option<String>,
) -> Result<String, String> {
    let rec = BackgroundJobRecord {
        pid,
        tag: tag.unwrap_or_default(),
        started_at_ms,
        log_path: log_path.unwrap_or_default(),
        active: true,
    };
    let json = rec.to_json_value().to_string();
    let mut jobs = active_jobs().lock().unwrap_or_else(|e| e.into_inner());
    jobs.insert(pid, rec);
    Ok(json)
}

/// Returns the JSON record for `pid` or an empty string if absent.
pub fn get_job(pid: i64) -> Result<String, String> {
    let jobs = active_jobs().lock().unwrap_or_else(|e| e.into_inner());
    Ok(jobs
        .get(&pid)
        .map(|rec| rec.to_json_value().to_string())
        .unwrap_or_default())
}

/// Returns a JSON array of all tracked background jobs.
pub fn list_jobs() -> Result<String, String> {
    let jobs = active_jobs().lock().unwrap_or_else(|e| e.into_inner());
    let arr: Vec<Value> = jobs
        .values()
        .map(BackgroundJobRecord::to_json_value)
        .collect();
    Ok(Value::Array(arr).to_string())
}

/// Checks whether a background job `pid` is still marked active.
pub fn is_job_active(pid: i64) -> Result<bool, String> {
    let jobs = active_jobs().lock().unwrap_or_else(|e| e.into_inner());
    Ok(jobs.get(&pid).is_some_and(|j| j.active))
}

/// Marks a tracked background job as terminated.
pub fn mark_job_terminated(pid: i64) -> Result<(), String> {
    let mut jobs = active_jobs().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(job) = jobs.get_mut(&pid) {
        job.active = false;
    }
    Ok(())
}

/// Clears all tracked background jobs.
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
        "registerJob" => {
            let out = register_job(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
            )?;
            Ok(Value::String(out))
        }
        "getJob" => Ok(Value::String(get_job(crate::codec::arg(args, 0)?)?)),
        "listJobs" => Ok(Value::String(list_jobs()?)),
        "lifecycleExtensions" => Ok(Value::String(lifecycle_extensions()?)),
        "validateShellPreflight" => Ok(Value::String(validate_shell_preflight_json(
            crate::codec::arg(args, 0)?,
        )?)),
        "isPathContained" => Ok(Value::Bool(is_path_contained(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )?)),
        "safeResolve" => Ok(Value::String(safe_resolve(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )?)),
        "createScratchDirectory" => Ok(Value::String(create_scratch_directory(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )?)),
        "safeReadFileB64" => Ok(Value::String(safe_read_file_b64(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
            crate::codec::arg(args, 2)?,
        )?)),
        "safeWriteFileB64" => {
            safe_write_file_b64(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
            )?;
            Ok(Value::Null)
        }
        "safeDelete" => Ok(Value::Bool(safe_delete(
            crate::codec::arg(args, 0)?,
            crate::codec::arg(args, 1)?,
        )?)),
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

    #[test]
    fn wave10_preflight_sandbox_jobs_and_lifecycle() {
        assert!(
            validate_shell_preflight_json(Some("rm -rf /".into()))
                .unwrap()
                .contains("false")
        );
        assert!(
            validate_shell_preflight_json(Some("pm list packages".into()))
                .unwrap()
                .contains("true")
        );
        let ext = lifecycle_extensions().unwrap();
        assert!(ext.contains("agent_tool_register_shared"));
        assert!(ext.contains("agent_app_install"));
        assert!(ext.contains("$TOOLS/jdk/bin"));
        assert!(ext.contains("$TOOLS/bin"));
        assert!(ext.contains("XZ_MISSING"));
        let ov = resolver_overrides().unwrap();
        assert!(ov.contains("fd377a58"));
        assert!(ov.contains("ecj"));

        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let root = std::env::temp_dir().join(format!("aissistant_ws_test_{nanos}"));
        std::fs::create_dir_all(&root).unwrap();
        let root_s = root.to_string_lossy().into_owned();

        assert!(
            is_path_contained(Some(root_s.clone()), Some(format!("{root_s}/sub/a.txt"))).unwrap()
        );
        assert!(
            !is_path_contained(
                Some(root_s.clone()),
                Some(format!("{root_s}/../../etc/passwd"))
            )
            .unwrap()
        );
        assert!(
            safe_resolve(Some(root_s.clone()), Some("../../escape.txt".into()))
                .unwrap_err()
                .contains("SecurityException")
        );

        let scratch = create_scratch_directory(Some(root_s.clone()), Some("run/1".into())).unwrap();
        assert!(std::path::Path::new(&scratch).join("tmp").is_dir());

        let b64 = crate::fuzzy::snapshots::base64_encode(b"hello-sandbox");
        safe_write_file_b64(Some(root_s.clone()), Some("logs/out.txt".into()), Some(b64)).unwrap();
        let read_b64 =
            safe_read_file_b64(Some(root_s.clone()), Some("logs/out.txt".into()), 1024).unwrap();
        assert_eq!(
            crate::fuzzy::snapshots::base64_decode(&read_b64).unwrap(),
            b"hello-sandbox"
        );
        assert!(safe_delete(Some(root_s.clone()), Some("logs/out.txt".into())).unwrap());
        assert!(!safe_delete(Some(root_s.clone()), Some("logs/out.txt".into())).unwrap());

        clear_jobs().unwrap();
        let job_json =
            register_job(4242, Some("bg".into()), 1000, Some("/tmp/bg.log".into())).unwrap();
        assert!(job_json.contains("4242"));
        assert!(is_job_active(4242).unwrap());
        mark_job_terminated(4242).unwrap();
        assert!(!is_job_active(4242).unwrap());
        clear_jobs().unwrap();

        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn bootstrap_never_exports_global_ld_library_path() {
        let script = bootstrap(Some("/tmp/w".into()), Some("/tmp/t".into())).unwrap();
        assert!(!script.contains("export LD_LIBRARY_PATH"));
        assert!(script.contains("rt_lib_path()"));
        assert!(script.contains("rt_exec()"));
        assert!(script.contains("tesseract()"));
        assert!(script.contains("TESSDATA_PREFIX"));

        let ext = lifecycle_extensions().unwrap();
        assert!(ext.contains("_agent_termux_su()"));
        assert!(ext.contains("_agent_termux_hybrid_install()"));
        assert!(ext.contains("packages-cf.termux.dev"));
        assert!(ext.contains("--no-download"));
        assert!(ext.contains("Dir::Cache::archives="));
        assert!(ext.contains("nsenter -t 1 -m --"));
        assert!(ext.contains("github.com/baksmali/smali/releases/download/"));
        assert!(ext.contains("agent_tool_exec()"));
        assert!(ext.contains("agent_tool_pkg_search()"));
        assert!(ext.contains("agent_tool_pkg_search"));
        assert!(ext.contains("dpkg"));
        assert!(ext.contains("LD_LIBRARY_PATH="));
        assert!(!ext.contains("openjdk-17"));
        assert!(ext.contains("_agent_can_exec_tools()"));
        assert!(ext.contains("ANDROID_WX_RESTRICTED"));
        assert!(ext.contains("exec_policy=android_wx_restricted"));
        assert!(!ext.contains("file://$APK"));
    }

    #[test]
    fn wrappers_survive_set_e_and_tools_override() {
        let boot = bootstrap(Some("/tmp/w".into()), Some("/tmp/t".into())).unwrap();
        assert!(boot.starts_with("set +e;"));
        assert!(boot.contains("export _AISS_TOOLS="));
        assert!(boot.contains("RT=$(rt_prefix 2>/dev/null || true)"));

        let ov = resolver_overrides().unwrap();
        assert!(ov.contains("_AISS_TOOLS"));
        assert!(ov.contains("tool_index_route \"$N\" 2>/dev/null || true"));
        assert!(ov.contains("command -v \"$A\" 2>/dev/null || true"));

        let ext = lifecycle_extensions().unwrap();
        assert!(ext.contains("_T=\"${_AISS_TOOLS:-$TOOLS}\""));
        assert!(ext.contains("tool_index_route \"$N\" 2>/dev/null || true"));
        assert!(ext.contains("[ \"$N\" = python ] && N=python3 || true"));
        assert!(ext.contains("agent_tool_find \"$N\" 2>/dev/null || true"));
        assert!(ov.contains("_agent_tool_resolve_one()"));
        assert!(ov.contains("for _AN in \"$@\""));
        assert!(ext.contains("_agent_tool_resolve_one()"));
        assert!(ext.contains("for _AN in \"$@\""));
        assert!(ext.contains("_agent_write_termux_wrapper()"));
        assert!(ext.contains("_agent_check_wrapper()"));
        assert!(ext.contains("/data_mirror/data_ce/null/0/com.termux/files/usr"));
    }
}

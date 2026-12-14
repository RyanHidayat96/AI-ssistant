//! Device environment hygiene scan and clean scripts.

use serde_json::Value;

use regex::Regex;
use std::sync::OnceLock;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn frida_proses_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?-u)frida-proses:\s*(\d+)\s*->\s*(\d+)").unwrap())
}

/// Port of `cleanCmd` (`app-src/src/com/aissistant/app/Hygiene.java:50`).
pub fn clean_cmd() -> Result<String, String> {
    Ok(concat!(
        r#"before=$(ps -A 2>/dev/null | grep -icE 'frida|re\.frida|objection' || true);"#,
        r#" pkill -9 -f frida-server 2>/dev/null;"#,
        r#" pkill -9 -f re.frida.server 2>/dev/null;"#,
        r#" pkill -9 -f frida-helper 2>/dev/null;"#,
        r#" for p in $(pgrep -f '/data/local/tmp/ai-ssistant/' 2>/dev/null); do kill -9 $p 2>/dev/null; done;"#,
        r#" for p in $(pgrep -f '/data/local/tmp/frida' 2>/dev/null); do kill -9 $p 2>/dev/null; done;"#,
        r#" rm -rf /data/local/tmp/re.frida.server 2>/dev/null;"#,
        r#" find /data/local/tmp -maxdepth 3 -type f -name 'frida-server*' -delete 2>/dev/null;"#,
        r#" find /data/local/tmp -maxdepth 3 -type f -name 'frida-inject*' -delete 2>/dev/null;"#,
        r#" rm -f /data/local/tmp/.frida* 2>/dev/null;"#,
        r#" if [ "$(getenforce 2>/dev/null)" = "Permissive" ]; then setenforce 1; echo 'AISS-SELINUX-RESTORED'; fi;"#,
        r#" sleep 1; after=$(ps -A 2>/dev/null | grep -icE 'frida|re\.frida|objection' || true);"#,
        r#" ports=$(ss -ltn 2>/dev/null | grep -cE '27042|27043' || true);"#,
        r#" if [ "$ports" != 0 ]; then"#,
        r#"   for pid in $(ss -ltnp 2>/dev/null | grep -E '27042|27043' | grep -oE 'pid=[0-9]+' | cut -d= -f2 | sort -u); do"#,
        r#"     exe=$(readlink /proc/$pid/exe 2>/dev/null);"#,
        r#"     pc=$(tr '\0' ' ' < /proc/$pid/cmdline 2>/dev/null);"#,
        r#"     case "$pc" in *causentry*|*ksud*|*magisk*) echo "AISS-SKIP-PID $pid";;"#,
        r#"       *) kill -9 $pid 2>/dev/null; echo "AISS-KILLED-PID $pid $exe";; esac;"#,
        r#"   done; sleep 1; ports=$(ss -ltn 2>/dev/null | grep -cE '27042|27043' || true); fi;"#,
        r#" if [ "$after" != 0 ] || [ "$ports" != 0 ]; then"#,
        r#"   pkill -9 -f frida 2>/dev/null; pkill -9 -f objection 2>/dev/null; sleep 1;"#,
        r#"   find /data/local/tmp -maxdepth 3 -type f -name '*frida*' -delete 2>/dev/null;"#,
        r#"   after=$(ps -A 2>/dev/null | grep -icE 'frida|re\.frida|objection' || true);"#,
        r#"   ports=$(ss -ltn 2>/dev/null | grep -cE '27042|27043' || true); fi;"#,
        r#" echo "frida-proses: $before -> $after"; echo "port-hook: $ports";"#,
        r#" if [ "$after" = 0 ] && [ "$ports" = 0 ]; then echo 'AISS-STATE-CLEAN';"#,
        r#" else echo 'AISS-STATE-RESIDUE'; fi; true"#
    )
    .to_string())
}

/// Port of `cleanFoundSomething` (`app-src/src/com/aissistant/app/Hygiene.java:83`).
pub fn clean_found_something(clean_output: Option<String>) -> Result<bool, String> {
    let Some(raw) = clean_output else {
        return Ok(false);
    };
    if let Some(caps) = frida_proses_re().captures(&raw)
        && let Some(m) = caps.get(1)
        && let Ok(n) = m.as_str().parse::<i32>()
    {
        return Ok(n > 0);
    }
    Ok(raw.contains("AISS-SELINUX-RESTORED"))
}

/// Port of `scanCmd` (`app-src/src/com/aissistant/app/Hygiene.java:141`).
pub fn scan_cmd() -> Result<String, String> {
    Ok(concat!(
        r#"echo '##FRIDA'; (ps -A 2>/dev/null | grep -iE 'frida|re\.frida|objection' | grep -v grep || echo '-');"#,
        r#" echo '##PORTS'; (ss -ltn 2>/dev/null | grep -E '27042|27043' || echo '-');"#,
        r#" echo '##SELINUX'; getenforce;"#,
        r#" echo '##DEVOPTS'; settings get global development_settings_enabled; settings get global adb_enabled;"#,
        r#" echo '##MOCK'; settings get secure mock_location;"#,
        r#" echo '##PROPS'; echo "verified-boot=$(getprop ro.boot.verifiedbootstate) flash-locked=$(getprop ro.boot.flash.locked) debuggable=$(getprop ro.debuggable) build-type=$(getprop ro.build.type) tags=$(getprop ro.build.tags)";"#,
        r#" echo '##SU'; (command -v su || echo '-');"#,
        r#" echo '##BINARIES'; (ls -d /data/local/tmp/*frida* /data/local/tmp/re.frida.server /data/local/tmp/ai-ssistant/*/frida-server 2>/dev/null || echo '-');"#,
        r#" echo '##MOUNT'; (mount | grep -E ' /system | /vendor | /product ' | grep -v ' ro,' | head -4 || echo '-'); true"#
    )
    .to_string())
}

/// Port of `section` (`app-src/src/com/aissistant/app/Hygiene.java:154`).
pub fn section(scan_output: Option<String>, marker: Option<String>) -> Result<String, String> {
    let (Some(scan), Some(mark)) = (scan_output.as_deref(), marker.as_deref()) else {
        return Ok(String::new());
    };
    let Some(at) = scan.find(mark) else {
        return Ok(String::new());
    };
    let rest = &scan[at + mark.len()..];
    let body = rest.find('\n').map(|nl| &rest[nl + 1..]).unwrap_or("");
    let mut value = String::new();
    for line in body.split('\n') {
        let t = java_trim(line);
        if t.is_empty() {
            continue;
        }
        if t.starts_with("##") {
            break;
        }
        if !value.is_empty() {
            value.push('\n');
        }
        value.push_str(t);
    }
    Ok(if value == "-" { String::new() } else { value })
}

/// Port of `firstLine` (`app-src/src/com/aissistant/app/Hygiene.java:230`).
pub fn first_line(value: Option<String>) -> Result<String, String> {
    let Some(raw) = value else {
        return Err("NullPointerException: null".to_string());
    };
    Ok(raw.split('\n').next().unwrap_or(&raw).to_string())
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "cleanCmd" => {
            let out = clean_cmd()?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "cleanFoundSomething" => {
            let out = clean_found_something(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "scanCmd" => {
            let out = scan_cmd()?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "section" => {
            let out = section(crate::codec::arg(args, 0)?, crate::codec::arg(args, 1)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "firstLine" => {
            let out = first_line(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hygiene_sections_and_clean_keep_tools() {
        let cmd = clean_cmd().unwrap();
        assert!(cmd.contains("AISS-STATE-CLEAN"));
        assert!(!cmd.contains("rm -rf $TOOLS"));
        assert!(clean_found_something(Some("frida-proses: 2 -> 0".into())).unwrap());
        assert_eq!(
            section(
                Some("##FRIDA\n-\n##PORTS\n0.0.0.0:27042".into()),
                Some("##FRIDA".into())
            )
            .unwrap(),
            ""
        );
        assert_eq!(
            section(
                Some("##FRIDA\n-\n##PORTS\n0.0.0.0:27042".into()),
                Some("##PORTS".into())
            )
            .unwrap(),
            "0.0.0.0:27042"
        );
    }
}

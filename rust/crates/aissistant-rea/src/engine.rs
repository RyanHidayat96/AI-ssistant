//! Android/Frida inspection script templates and package validators.

use serde_json::Value;

use regex::Regex;
use std::sync::OnceLock;

fn java_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c <= '\u{0020}')
}

fn pkg_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+$")
            .expect("INFALLIBLE: constant package regex")
    })
}

fn class_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"^\.?[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)*$")
            .expect("INFALLIBLE: constant class regex")
    })
}

fn digits_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[0-9]+$").expect("INFALLIBLE: constant digits regex"))
}

/// Port of `isValidPackageName` (`app-src/src/com/aissistant/app/rea/engine/ReaAndroidEngine.java:73`).
pub fn is_valid_package_name(value: Option<String>) -> Result<bool, String> {
    let Some(v) = value else {
        return Ok(false);
    };
    Ok(pkg_re().is_match(java_trim(&v)))
}

/// Port of `isValidProcessTarget` (`app-src/src/com/aissistant/app/rea/engine/ReaAndroidEngine.java:77`).
pub fn is_valid_process_target(value: Option<String>) -> Result<bool, String> {
    let Some(v) = value else {
        return Ok(false);
    };
    let target = java_trim(&v);
    Ok(digits_re().is_match(target) || pkg_re().is_match(target))
}

/// Port of `isValidActivityComponent` (`app-src/src/com/aissistant/app/rea/engine/ReaAndroidEngine.java:83`).
pub fn is_valid_activity_component(value: Option<String>) -> Result<bool, String> {
    let Some(v) = value else {
        return Ok(false);
    };
    let comp = java_trim(&v);
    let Some(slash) = comp.find('/') else {
        return Ok(false);
    };
    let Some(last_slash) = comp.rfind('/') else {
        return Ok(false);
    };
    if slash == 0 || slash != last_slash || slash >= comp.len() - 1 {
        return Ok(false);
    }
    let pkg = &comp[..slash];
    let cls = &comp[slash + 1..];
    Ok(pkg_re().is_match(pkg) && class_re().is_match(cls))
}

/// Port of `commandFailed` (`app-src/src/com/aissistant/app/rea/engine/ReaAndroidEngine.java:93`).
pub fn command_failed(output: Option<String>) -> Result<bool, String> {
    let Some(out) = output else {
        return Ok(false);
    };
    let v = out.to_ascii_lowercase();
    Ok(v.contains("[exit ")
        || v.contains("[timeout")
        || v.contains("[stopped")
        || v.contains("[uncertain delivery")
        || v.contains("root not granted")
        || v.contains("permission denied"))
}

fn is_ascii_digit_u16(u: u16) -> bool {
    (b'0' as u16..=b'9' as u16).contains(&u)
}

fn demangle_cpp(units: &[u16], orig: &str) -> String {
    let mut pos: usize = 2;
    if orig.starts_with("_ZN") || orig.starts_with("_NK") {
        pos = 3;
        let mut parts: Vec<String> = Vec::new();
        while pos < units.len() {
            let c = units[pos];
            if is_ascii_digit_u16(c) {
                let mut len: i32 = 0;
                while pos < units.len() && is_ascii_digit_u16(units[pos]) {
                    len = len
                        .wrapping_mul(10)
                        .wrapping_add(i32::from(units[pos]) - i32::from(b'0'));
                    pos += 1;
                }
                if let Ok(len_u) = usize::try_from(len)
                    && pos.saturating_add(len_u) <= units.len()
                {
                    parts.push(String::from_utf16_lossy(&units[pos..pos + len_u]));
                    pos += len_u;
                } else {
                    break;
                }
            } else if c == b'E' as u16 {
                break;
            } else {
                pos += 1;
            }
        }
        return format!("{}()", parts.join("::"));
    }

    let mut len: i32 = 0;
    while pos < units.len() && is_ascii_digit_u16(units[pos]) {
        len = len
            .wrapping_mul(10)
            .wrapping_add(i32::from(units[pos]) - i32::from(b'0'));
        pos += 1;
    }
    if len > 0
        && let Ok(len_u) = usize::try_from(len)
        && pos.saturating_add(len_u) <= units.len()
    {
        return format!("{}()", String::from_utf16_lossy(&units[pos..pos + len_u]));
    }
    orig.to_string()
}

fn demangle_swift(orig: &str) -> String {
    let clean = orig
        .strip_prefix("$s")
        .or_else(|| orig.strip_prefix("_T"))
        .unwrap_or(orig);
    let units: Vec<u16> = clean.encode_utf16().collect();
    let mut out = String::from("swift::");
    let mut pos: usize = 0;
    while pos < units.len() {
        let c = units[pos];
        if is_ascii_digit_u16(c) {
            let mut len: i32 = 0;
            while pos < units.len() && is_ascii_digit_u16(units[pos]) {
                len = len
                    .wrapping_mul(10)
                    .wrapping_add(i32::from(units[pos]) - i32::from(b'0'));
                pos += 1;
            }
            if let Ok(len_u) = usize::try_from(len)
                && pos.saturating_add(len_u) <= units.len()
            {
                if out.len() > 7 {
                    out.push('.');
                }
                out.push_str(&String::from_utf16_lossy(&units[pos..pos + len_u]));
                pos += len_u;
            } else {
                break;
            }
        } else {
            pos += 1;
        }
    }
    if out.len() > 7 { out } else { orig.to_string() }
}

/// Port of `demangleSymbol` (`app-src/src/com/aissistant/app/rea/engine/ReaBinaryEngine.java:354`).
pub fn demangle_symbol(symbol: Option<String>) -> Result<String, String> {
    let Some(s) = symbol else {
        return Ok(String::new());
    };
    if s.is_empty() {
        return Ok(String::new());
    }
    if s.starts_with("_Z") {
        let units: Vec<u16> = s.encode_utf16().collect();
        Ok(demangle_cpp(&units, &s))
    } else if s.starts_with("$s") || s.starts_with("_T") {
        Ok(demangle_swift(&s))
    } else {
        Ok(s)
    }
}

/// Port of `decodeElfMachineName` (`app-src/src/com/aissistant/app/rea/engine/ReaBinaryEngine.java:475`).
pub fn decode_elf_machine_name(machine: i64) -> Result<String, String> {
    let m = machine as i32;
    Ok(match m {
        0x03 => "x86".to_string(),
        0x28 => "arm".to_string(),
        0x3E => "x86_64".to_string(),
        0xB7 => "aarch64".to_string(),
        _ => format!("unknown_0x{:x}", m as u32),
    })
}

/// Port of `templateScript` (`app-src/src/com/aissistant/app/rea/engine/ReaFridaEngine.java:440`).
pub fn template_script(template_name: Option<String>) -> Result<String, String> {
    let Some(name) = template_name else {
        return Ok(GENERIC_TEMPLATE.to_string());
    };
    if name.eq_ignore_ascii_case("ssl_unpinning") {
        Ok(SSL_UNPINNING_TEMPLATE.to_string())
    } else if name.eq_ignore_ascii_case("keystore_dump") {
        Ok(KEYSTORE_DUMP_TEMPLATE.to_string())
    } else if name.eq_ignore_ascii_case("root_bypass_audit") {
        Ok(ROOT_BYPASS_AUDIT_TEMPLATE.to_string())
    } else {
        Ok(GENERIC_TEMPLATE.to_string())
    }
}

const SSL_UNPINNING_TEMPLATE: &str = concat!(
    "// Universal Android SSL Unpinning\n",
    "Java.perform(function() {\n",
    "  var X509TrustManager = Java.use('javax.net.ssl.X509TrustManager');\n",
    "  var SSLContext = Java.use('javax.net.ssl.SSLContext');\n",
    "  var TrustManager = Java.registerClass({\n",
    "    name: 'com.aissistant.rea.TrustManager',\n",
    "    implements: [X509TrustManager],\n",
    "    methods: {\n",
    "      checkClientTrusted: function(chain, authType) {},\n",
    "      checkServerTrusted: function(chain, authType) {},\n",
    "      getAcceptedIssuers: function() { return []; }\n",
    "    }\n",
    "  });\n",
    "  var TrustManagers = [TrustManager.$new()];\n",
    "  var SSLContext_init = SSLContext.init.overload('[Ljavax.net.ssl.KeyManager;', '[Ljavax.net.ssl.TrustManager;', 'java.security.SecureRandom');\n",
    "  SSLContext_init.implementation = function(km, tm, sr) {\n",
    "    console.log('[SSL_UNPINNING] Overriding SSLContext trust managers');\n",
    "    SSLContext_init.call(this, km, TrustManagers, sr);\n",
    "  };\n",
    "});\n",
);

const KEYSTORE_DUMP_TEMPLATE: &str = concat!(
    "// Android Keystore & Cipher Monitor\n",
    "Java.perform(function() {\n",
    "  var Cipher = Java.use('javax.crypto.Cipher');\n",
    "  Cipher.init.overload('int', 'java.security.Key').implementation = function(mode, key) {\n",
    "    console.log('[CIPHER_INIT] Algorithm: ' + this.getAlgorithm() + ' Mode: ' + mode + ' Key: ' + key.getAlgorithm());\n",
    "    return this.init(mode, key);\n",
    "  };\n",
    "});\n",
);

const ROOT_BYPASS_AUDIT_TEMPLATE: &str = concat!(
    "// Android Root Check Bypass Audit\n",
    "Java.perform(function() {\n",
    "  var File = Java.use('java.io.File');\n",
    "  File.exists.implementation = function() {\n",
    "    var path = this.getAbsolutePath();\n",
    "    if (path.indexOf('su') !== -1 || path.indexOf('magisk') !== -1 || path.indexOf('busybox') !== -1) {\n",
    "      console.log('[ROOT_CHECK_DETECTED] App probed for root binary: ' + path);\n",
    "      return false;\n",
    "    }\n",
    "    return this.exists();\n",
    "  };\n",
    "});\n",
);

const GENERIC_TEMPLATE: &str = "// Generic Hook Template\nJava.perform(function() { console.log('[REA_HOOK] Hook installed'); });\n";

/// Port of `buildNativeTraceScriptStatic` (`app-src/src/com/aissistant/app/rea/engine/ReaFridaEngine.java:493`).
pub fn build_native_trace_script_static(
    symbol: Option<String>,
    limit: i64,
) -> Result<String, String> {
    let sym = symbol.as_deref().unwrap_or("null");
    let lim = limit as i32;
    Ok(format!(
        concat!(
            "// Native function trace for {sym}\n",
            "var target = Module.findExportByName(null, '{sym}');\n",
            "if (target) {{\n",
            "  var count = 0;\n",
            "  Interceptor.attach(target, {{\n",
            "    onEnter: function(args) {{\n",
            "      if (count++ < {lim}) {{\n",
            "        console.log('[TRACE] {sym} called! arg0: ' + args[0] + ' arg1: ' + args[1]);\n",
            "      }}\n",
            "    }},\n",
            "    onLeave: function(retval) {{\n",
            "      console.log('[TRACE] {sym} returned: ' + retval);\n",
            "    }}\n",
            "  }});\n",
            "}}\n",
        ),
        sym = sym,
        lim = lim
    ))
}

fn char_digit_16(u: u16) -> i32 {
    match u {
        0x30..=0x39 => i32::from(u) - 0x30,
        0x41..=0x46 => i32::from(u) - 0x41 + 10,
        0x61..=0x66 => i32::from(u) - 0x61 + 10,
        _ => -1,
    }
}

/// Port of `extractEvmSelectors` (`app-src/src/com/aissistant/app/rea/engine/ReaManagedEngine.java:308`).
pub fn extract_evm_selectors(bytecode_hex: Option<String>) -> Result<Vec<String>, String> {
    let Some(raw) = bytecode_hex else {
        return Ok(Vec::new());
    };
    let trimmed = java_trim(&raw);
    if trimmed.is_empty() {
        return Ok(Vec::new());
    }
    let hex = trimmed
        .strip_prefix("0x")
        .or_else(|| trimmed.strip_prefix("0X"))
        .unwrap_or(trimmed);
    let units: Vec<u16> = hex.encode_utf16().collect();
    let mut code = vec![0u8; units.len() / 2];
    let mut i = 0;
    while i + 1 < units.len() {
        let hi = char_digit_16(units[i]);
        let lo = char_digit_16(units[i + 1]);
        code[i / 2] = ((hi << 4).wrapping_add(lo)) as u8;
        i += 2;
    }

    let mut selectors: Vec<String> = Vec::new();
    if code.len() > 6 {
        for idx in 0..(code.len() - 6) {
            if code[idx] == 0x63 {
                let sel = (u32::from(code[idx + 1]) << 24)
                    | (u32::from(code[idx + 2]) << 16)
                    | (u32::from(code[idx + 3]) << 8)
                    | u32::from(code[idx + 4]);
                if code[idx + 5] == 0x14 || (idx + 6 < code.len() && code[idx + 6] == 0x14) {
                    let sel_hex = format!("0x{sel:08x}");
                    if !selectors.contains(&sel_hex) {
                        selectors.push(sel_hex);
                    }
                }
            }
        }
    }
    Ok(selectors)
}

/// Port of `wasmSectionNameById` (`app-src/src/com/aissistant/app/rea/engine/ReaManagedEngine.java:331`).
pub fn wasm_section_name_by_id(id: i64) -> Result<String, String> {
    let n = id as i32;
    Ok(match n {
        0 => "custom".to_string(),
        1 => "type".to_string(),
        2 => "import".to_string(),
        3 => "function".to_string(),
        4 => "table".to_string(),
        5 => "memory".to_string(),
        6 => "global".to_string(),
        7 => "export".to_string(),
        8 => "start".to_string(),
        9 => "element".to_string(),
        10 => "code".to_string(),
        11 => "data".to_string(),
        _ => format!("unknown_{n}"),
    })
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "isValidPackageName" => {
            let out = is_valid_package_name(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isValidProcessTarget" => {
            let out = is_valid_process_target(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "isValidActivityComponent" => {
            let out = is_valid_activity_component(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "commandFailed" => {
            let out = command_failed(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "demangleSymbol" => {
            let out = demangle_symbol(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "decodeElfMachineName" => {
            let out = decode_elf_machine_name(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "templateScript" => {
            let out = template_script(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "buildNativeTraceScriptStatic" => {
            let out = build_native_trace_script_static(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "extractEvmSelectors" => {
            let out = extract_evm_selectors(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "wasmSectionNameById" => {
            let out = wasm_section_name_by_id(crate::codec::arg(args, 0)?)?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn android_validators_and_demangler() {
        assert!(is_valid_package_name(Some("com.aissistant.app".to_string())).unwrap());
        assert!(!is_valid_package_name(Some("single".to_string())).unwrap());
        assert!(is_valid_process_target(Some("1234".to_string())).unwrap());
        assert!(
            is_valid_activity_component(Some("com.aissistant.app/.MainActivity".to_string()))
                .unwrap()
        );
        assert!(command_failed(Some("[EXIT 1] permission denied".to_string())).unwrap());
        assert_eq!(
            demangle_symbol(Some("_ZN3Foo3barEv".to_string())).unwrap(),
            "Foo::bar()"
        );
        assert_eq!(
            demangle_symbol(Some("$s4Main5hello".to_string())).unwrap(),
            "swift::Main.hello"
        );
        assert_eq!(decode_elf_machine_name(0xB7).unwrap(), "aarch64");
    }

    #[test]
    fn evm_wasm_and_frida_templates() {
        let sels = extract_evm_selectors(Some("0x63a9059cbb146000".to_string())).unwrap();
        assert_eq!(sels, vec!["0xa9059cbb"]);
        assert_eq!(wasm_section_name_by_id(7).unwrap(), "export");
        assert!(
            template_script(Some("ssl_unpinning".to_string()))
                .unwrap()
                .contains("X509TrustManager")
        );
        assert!(
            build_native_trace_script_static(Some("open".to_string()), 5)
                .unwrap()
                .contains("count++ < 5")
        );
    }
}

//! App lock PBKDF2 key derivation and timing-safe checks.

use serde_json::Value;

use hmac::Hmac;
use pbkdf2::pbkdf2;
use sha1::Sha1;
use sha2::Sha256;
use subtle::ConstantTimeEq;

const HASH_BYTES: usize = 32;
const KDF_SHA256: &str = "PBKDF2WithHmacSHA256";
const KDF_SHA1: &str = "PBKDF2WithHmacSHA1";

fn known_kdf(value: &str) -> bool {
    value == KDF_SHA256 || value == KDF_SHA1
}

fn unhex(value: &str) -> Result<Vec<u8>, String> {
    let bytes = value.as_bytes();
    if !bytes.len().is_multiple_of(2) {
        return Err("IllegalArgumentException: bad hex".to_string());
    }
    let mut out = Vec::with_capacity(bytes.len() / 2);
    for pair in bytes.as_chunks::<2>().0 {
        let hi = hex_nibble(pair[0])?;
        let lo = hex_nibble(pair[1])?;
        out.push((hi << 4) | lo);
    }
    Ok(out)
}

fn hex_nibble(b: u8) -> Result<u8, String> {
    match b {
        b'0'..=b'9' => Ok(b - b'0'),
        b'a'..=b'f' => Ok(b - b'a' + 10),
        b'A'..=b'F' => Ok(b - b'A' + 10),
        _ => Err("IllegalArgumentException: bad hex".to_string()),
    }
}

fn to_hex(bytes: &[u8]) -> String {
    const ALPHABET: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(ALPHABET[(b >> 4) as usize] as char);
        out.push(ALPHABET[(b & 0x0f) as usize] as char);
    }
    out
}

fn derive_bytes(
    password: &str,
    salt: &[u8],
    kdf: &str,
    iterations: u32,
) -> Result<[u8; HASH_BYTES], String> {
    let mut out = [0u8; HASH_BYTES];
    let res = match kdf {
        KDF_SHA256 => pbkdf2::<Hmac<Sha256>>(password.as_bytes(), salt, iterations, &mut out),
        KDF_SHA1 => pbkdf2::<Hmac<Sha1>>(password.as_bytes(), salt, iterations, &mut out),
        _ => {
            return Err("IllegalArgumentException: Unsupported KDF or iteration count".to_string());
        }
    };
    res.map_err(|_| "IllegalArgumentException: PBKDF2 derivation failed".to_string())?;
    Ok(out)
}

/// Port of `deriveHex` (`app-src/src/com/aissistant/app/security/AppLock.java:86`).
pub fn derive_hex(
    password: Option<String>,
    salt_hex: Option<String>,
    kdf: Option<String>,
    iterations: i64,
) -> Result<String, String> {
    let Some(pw) = password else {
        return Err("IllegalArgumentException: Password is required".to_string());
    };
    if pw.is_empty() {
        return Err("IllegalArgumentException: Password is required".to_string());
    }
    let Some(kdf_str) = kdf else {
        return Err("IllegalArgumentException: Unsupported KDF or iteration count".to_string());
    };
    let Ok(iters_i32) = i32::try_from(iterations) else {
        return Err("IllegalArgumentException: Unsupported KDF or iteration count".to_string());
    };
    if iters_i32 < 10_000 || !known_kdf(&kdf_str) {
        return Err("IllegalArgumentException: Unsupported KDF or iteration count".to_string());
    }
    let Some(salt_str) = salt_hex else {
        return Err("IllegalArgumentException: bad hex".to_string());
    };
    let mut salt = unhex(&salt_str)?;
    let mut hash = derive_bytes(&pw, &salt, &kdf_str, iters_i32 as u32)?;
    let encoded = to_hex(&hash);
    salt.fill(0);
    hash.fill(0);
    Ok(encoded)
}

/// Port of `verifyPassword` (`app-src/src/com/aissistant/app/security/AppLock.java:110`).
pub fn verify_password(
    password: Option<String>,
    salt_text: Option<String>,
    expected_text: Option<String>,
    kdf: Option<String>,
    iterations: i64,
) -> Result<bool, String> {
    let Some(pw) = password else {
        return Ok(false);
    };
    if pw.is_empty() {
        return Ok(false);
    }
    let Ok(iters_i32) = i32::try_from(iterations) else {
        return Ok(false);
    };
    let Some(kdf_str) = kdf else {
        return Ok(false);
    };
    if iters_i32 < 10_000 || !known_kdf(&kdf_str) {
        return Ok(false);
    }
    let (Some(salt_str), Some(exp_str)) = (salt_text, expected_text) else {
        return Ok(false);
    };
    let Ok(mut salt) = unhex(&salt_str) else {
        return Ok(false);
    };
    let Ok(mut expected) = unhex(&exp_str) else {
        salt.fill(0);
        return Ok(false);
    };
    let Ok(mut actual) = derive_bytes(&pw, &salt, &kdf_str, iters_i32 as u32) else {
        salt.fill(0);
        expected.fill(0);
        return Ok(false);
    };
    let eq = expected.ct_eq(&actual).into();
    salt.fill(0);
    expected.fill(0);
    actual.fill(0);
    Ok(eq)
}

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        "deriveHex" => {
            let out = derive_hex(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        "verifyPassword" => {
            let out = verify_password(
                crate::codec::arg(args, 0)?,
                crate::codec::arg(args, 1)?,
                crate::codec::arg(args, 2)?,
                crate::codec::arg(args, 3)?,
                crate::codec::arg(args, 4)?,
            )?;
            Ok(serde_json::to_value(out).map_err(|e| e.to_string())?)
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pbkdf2_roundtrip_and_errors() {
        let h = derive_hex(
            Some("secret123".to_string()),
            Some("00112233445566778899aabbccddeeff".to_string()),
            Some(KDF_SHA256.to_string()),
            10_000,
        )
        .unwrap();
        assert_eq!(h.len(), 64);
        assert!(
            verify_password(
                Some("secret123".to_string()),
                Some("00112233445566778899aabbccddeeff".to_string()),
                Some(h.clone()),
                Some(KDF_SHA256.to_string()),
                10_000,
            )
            .unwrap()
        );
        assert!(
            !verify_password(
                Some("wrong".to_string()),
                Some("00112233445566778899aabbccddeeff".to_string()),
                Some(h),
                Some(KDF_SHA256.to_string()),
                10_000,
            )
            .unwrap()
        );
        assert!(
            derive_hex(
                None,
                Some("00".to_string()),
                Some(KDF_SHA256.to_string()),
                10_000
            )
            .is_err()
        );
        assert!(
            derive_hex(
                Some("abcd".to_string()),
                Some("0".to_string()),
                Some(KDF_SHA256.to_string()),
                10_000
            )
            .is_err()
        );
    }
}

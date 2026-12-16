use regex::Regex;
use serde_json::json;
use std::sync::OnceLock;

const TRUSTED_RELEASE_HOSTS: &[&str] = &[
    "github.com",
    "api.github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "raw.githubusercontent.com",
    "repo1.maven.org",
    "f-droid.org",
    "files.pythonhosted.org",
    "registry.npmjs.org",
    "gitlab.com",
    "deb.debian.org",
    "packages.termux.dev",
    "packages-cf.termux.dev",
    "api.adoptium.net",
    "cdn.azul.com",
    "download.java.net",
    "dl-cdn.alpinelinux.org",
    "busybox.net",
    "sourceforge.net",
];

fn part_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[A-Za-z0-9._+-]+$").ok())
        .as_ref()
}

fn sha256_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)^[a-f0-9]{64}$").ok())
        .as_ref()
}

pub fn is_trusted_release_host(host: Option<String>) -> bool {
    let Some(h) = host else {
        return false;
    };
    let key = h.trim().to_lowercase();
    TRUSTED_RELEASE_HOSTS.contains(&key.as_str())
}

fn is_part(value: Option<&str>) -> bool {
    value.is_some_and(|v| part_re().is_some_and(|re| re.is_match(v)))
}

fn is_local_host(host: &str) -> bool {
    let stripped = host.trim_start_matches('[').trim_end_matches(']');
    stripped == "localhost"
        || stripped.ends_with(".localhost")
        || stripped.starts_with("127.")
        || stripped == "::1"
        || stripped.starts_with("10.")
        || stripped.starts_with("192.168.")
        || stripped.starts_with("169.254.")
}

struct ParsedUri {
    scheme: String,
    host: String,
    has_userinfo: bool,
    path: String,
}

fn parse_uri(raw: &str) -> Option<ParsedUri> {
    if raw.is_empty() || raw.chars().any(char::is_whitespace) {
        return None;
    }
    let (scheme_raw, rest) = raw.split_once("://")?;
    if scheme_raw.is_empty()
        || !scheme_raw
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'+' | b'-' | b'.'))
    {
        return None;
    }
    let auth_end = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let authority = &rest[..auth_end];
    let after_auth = &rest[auth_end..];
    let path_end = after_auth.find(['?', '#']).unwrap_or(after_auth.len());
    let path = after_auth[..path_end].to_string();

    let (has_userinfo, host_port) = if let Some((_, hp)) = authority.rsplit_once('@') {
        (true, hp)
    } else {
        (false, authority)
    };
    let host = if host_port.starts_with('[') {
        {
            let close = host_port.find(']')?;
            host_port[1..close].to_string()
        }
    } else if let Some((h, _)) = host_port.rsplit_once(':') {
        h.to_string()
    } else {
        host_port.to_string()
    };

    Some(ParsedUri {
        scheme: scheme_raw.to_string(),
        host: host.to_lowercase(),
        has_userinfo,
        path,
    })
}

pub fn is_curated_parts(name: &str, version: &str, host: &str, path: &str) -> bool {
    let h = host.to_lowercase();
    let n = name.to_lowercase();
    match n.as_str() {
        "jadx" => {
            h == "github.com"
                && path == format!("/skylot/jadx/releases/download/v{version}/jadx-{version}.zip")
        }
        "apktool" => {
            h == "github.com"
                && path
                    == format!(
                        "/iBotPeaches/Apktool/releases/download/v{version}/apktool_{version}.jar"
                    )
        }
        "uber-apk-signer" => {
            h == "github.com"
                && path
                    == format!(
                        "/patrickfav/uber-apk-signer/releases/download/v{version}/uber-apk-signer-{version}.jar"
                    )
        }
        "smali" | "baksmali" => {
            (h == "github.com"
                && (path
                    == format!(
                        "/baksmali/smali/releases/download/{version}/{n}-{version}-fat.jar"
                    )
                    || path
                        == format!(
                            "/baksmali/smali/releases/download/{version}/{n}-{version}-fat-release.jar"
                        )))
                || (h == "repo1.maven.org"
                    && path == format!("/maven2/org/smali/{n}/{version}/{n}-{version}.jar"))
        }
        "ecj" => {
            h == "repo1.maven.org"
                && path == format!("/maven2/org/eclipse/jdt/ecj/{version}/ecj-{version}.jar")
        }
        _ => false,
    }
}

pub fn is_curated(
    name: Option<String>,
    version: Option<String>,
    host: Option<String>,
    path: Option<String>,
) -> bool {
    is_curated_parts(
        name.as_deref().unwrap_or(""),
        version.as_deref().unwrap_or(""),
        host.as_deref().unwrap_or(""),
        path.as_deref().unwrap_or(""),
    )
}

fn deny(code: &str, message: &str) -> String {
    json!({
        "allowed": false,
        "curated": false,
        "code": code,
        "message": message
    })
    .to_string()
}

pub fn validate_json(
    name: Option<String>,
    version: Option<String>,
    url: Option<String>,
    sha256: Option<String>,
) -> String {
    if !is_part(name.as_deref()) || !is_part(version.as_deref()) {
        return deny(
            "INVALID_TOOL_ID",
            "Tool name and version must use safe identifier characters.",
        );
    }
    let Some(uri) = parse_uri(url.as_deref().unwrap_or("")) else {
        return deny("INVALID_SOURCE", "Source URL is malformed.");
    };
    if !uri.scheme.eq_ignore_ascii_case("https")
        || uri.host.is_empty()
        || uri.has_userinfo
        || is_local_host(&uri.host)
    {
        return deny(
            "UNTRUSTED_SOURCE",
            "Use a public HTTPS release URL without credentials or local hosts.",
        );
    }
    let digest = sha256.as_deref().unwrap_or("").trim();
    let n = name.as_deref().unwrap_or("");
    let v = version.as_deref().unwrap_or("");
    let curated = is_curated_parts(n, v, &uri.host, &uri.path);

    if digest.eq_ignore_ascii_case("auto") {
        if is_trusted_release_host(Some(uri.host)) {
            return json!({
                "allowed": true,
                "curated": curated,
                "code": "OK_AUTO_VERIFY",
                "message": "Trusted public release host accepted; SHA-256 will be computed and recorded after artifact verification."
            })
            .to_string();
        }
        return deny(
            "INTEGRITY_REQUIRED",
            "External host requires an explicit 64-character SHA-256 digest.",
        );
    }
    if !sha256_re().is_some_and(|re| re.is_match(digest)) {
        return deny(
            "INTEGRITY_REQUIRED",
            "Provide the official 64-character SHA-256 before download.",
        );
    }
    json!({
        "allowed": true,
        "curated": curated,
        "code": "OK",
        "message": if curated {
            "Matches a curated release route."
        } else {
            "External source accepted only with caller-supplied official SHA-256."
        }
    })
    .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    #[test]
    fn validates_curated_trusted_auto_and_blocks_local() {
        let digest = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        let v1: Value = serde_json::from_str(&validate_json(
            Some("jadx".into()),
            Some("1.5.1".into()),
            Some("https://github.com/skylot/jadx/releases/download/v1.5.1/jadx-1.5.1.zip".into()),
            Some(digest.into()),
        ))
        .unwrap();
        assert_eq!(v1["allowed"], true);
        assert_eq!(v1["curated"], true);

        let v2: Value = serde_json::from_str(&validate_json(
            Some("new-tool".into()),
            Some("2.0.0".into()),
            Some("https://127.0.0.1/new-tool.zip".into()),
            Some(digest.into()),
        ))
        .unwrap();
        assert_eq!(v2["allowed"], false);
        assert_eq!(v2["code"], "UNTRUSTED_SOURCE");

        let v3: Value = serde_json::from_str(&validate_json(
            Some("fdroid-cli".into()),
            Some("1.0.0".into()),
            Some("https://github.com/example/repo/releases/download/v1.0.0/tool.tar.gz".into()),
            Some("auto".into()),
        ))
        .unwrap();
        assert_eq!(v3["allowed"], true);
        assert_eq!(v3["code"], "OK_AUTO_VERIFY");

        let v4: Value = serde_json::from_str(&validate_json(
            Some("openjdk".into()),
            Some("17".into()),
            Some("https://api.adoptium.net/v3/binary/latest/17/ga/linux/aarch64/jdk/hotspot/normal/eclipse".into()),
            Some("auto".into()),
        ))
        .unwrap();
        assert_eq!(v4["allowed"], true);
        assert_eq!(v4["code"], "OK_AUTO_VERIFY");

        let v5: Value = serde_json::from_str(&validate_json(
            Some("ecj".into()),
            Some("3.39.0".into()),
            Some("https://repo1.maven.org/maven2/org/eclipse/jdt/ecj/3.39.0/ecj-3.39.0.jar".into()),
            Some(digest.into()),
        ))
        .unwrap();
        assert_eq!(v5["allowed"], true);
        assert_eq!(v5["curated"], true);
    }
}

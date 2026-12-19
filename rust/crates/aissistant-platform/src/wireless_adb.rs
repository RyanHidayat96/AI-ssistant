//! Built-in on-device ADB Wireless Debugging client (Android 11+ TLS pairing & shell_v2).
//!
//! Enables self-contained one-time `pm grant <pkg> android.permission.WRITE_SECURE_SETTINGS`
//! directly on the phone without a PC, root, or third-party companion app.

use std::future::Future;
use std::net::{IpAddr, SocketAddr, TcpStream, ToSocketAddrs};
use std::path::Path;
use std::pin::pin;
use std::sync::Arc;
use std::task::{Context, Poll, Wake, Waker};
use std::thread::{self, Thread};
use std::time::Duration;

use libadb::base::auth::Authenticator;
use libadb::error::{AuthError, Error as AdbError};
use libadb::keys::rsa::rand_core::OsRng;
use libadb::keys::{KeyName, store};
use libadb::pairing::{self, PairingError};
use libadb::shell::v2 as shell_v2;
use libadb::tls::{TlsClientConfig, TlsIdentity};
use libadb::transport::tcp::BlockingTcp;
use libadb::transport::tls::{MaybeTls, StartTls};
use libadb::{Connection, ConnectionConfig, Feature, HostBanner};
use serde_json::{Value, json};

use crate::codec::arg;

const CONNECT_TIMEOUT: Duration = Duration::from_millis(3500);
const IO_TIMEOUT: Duration = Duration::from_secs(12);
const KEY_LABEL: &str = "aissistant@android";
const SHELL_RX_BYTES: usize = 64 * 1024;

struct ThreadWaker(Thread);

impl Wake for ThreadWaker {
    fn wake(self: Arc<Self>) {
        self.0.unpark();
    }

    fn wake_by_ref(self: &Arc<Self>) {
        self.0.unpark();
    }
}

/// Safe synchronous executor for `libadb` futures backed by `BlockingTcp`.
fn block_on<F: Future>(future: F) -> F::Output {
    let waker = Waker::from(Arc::new(ThreadWaker(thread::current())));
    let mut cx = Context::from_waker(&waker);
    let mut fut = pin!(future);
    loop {
        match fut.as_mut().poll(&mut cx) {
            Poll::Ready(out) => return out,
            Poll::Pending => thread::park_timeout(Duration::from_millis(200)),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct ExistingAuth<A>(A);

impl<A: Authenticator> Authenticator for ExistingAuth<A> {
    type Error = A::Error;

    async fn sign(&mut self, token: &[u8]) -> Result<Vec<u8>, Self::Error> {
        self.0.sign(token).await
    }

    fn public_key(&self) -> &[u8] {
        self.0.public_key()
    }

    fn offer_public_key(&self) -> bool {
        // TLS authenticates via the paired certificate; legacy USB prompt is irrelevant here.
        false
    }
}

fn validate_pair_input(code: &str, port: i64) -> Result<(String, u16), String> {
    let trimmed = code.trim();
    if trimmed.is_empty() || trimmed.len() > 32 || !trimmed.bytes().all(|b| b.is_ascii_graphic()) {
        return Err("invalid pairing code".to_string());
    }
    if !(1..=65535).contains(&port) {
        return Err("port out of range (1..65535)".to_string());
    }
    Ok((trimmed.to_string(), port as u16))
}

fn parse_hosts(hosts_arg: &str) -> Vec<String> {
    let trimmed = hosts_arg.trim();
    if trimmed.is_empty() {
        return vec!["127.0.0.1".to_string()];
    }
    if trimmed.starts_with('[')
        && let Ok(list) = serde_json::from_str::<Vec<String>>(trimmed)
    {
        let cleaned: Vec<String> = list
            .into_iter()
            .map(|h| h.trim().trim_matches(['[', ']']).to_string())
            .filter(|h| !h.is_empty())
            .collect();
        if !cleaned.is_empty() {
            return cleaned;
        }
    }
    let split: Vec<String> = trimmed
        .split([',', ' ', '\n', '\r', '\t'])
        .map(|h| h.trim().trim_matches(['[', ']']).to_string())
        .filter(|h| !h.is_empty())
        .collect();
    if split.is_empty() {
        vec!["127.0.0.1".to_string()]
    } else {
        split
    }
}

fn resolve_socket_addrs(host: &str, port: u16) -> Vec<SocketAddr> {
    if let Ok(ip) = host.parse::<IpAddr>() {
        return vec![SocketAddr::new(ip, port)];
    }
    match (host, port).to_socket_addrs() {
        Ok(addrs) => addrs.collect(),
        Err(_) => Vec::new(),
    }
}

fn connect_first_reachable(hosts: &[String], port: u16) -> Result<(TcpStream, String), String> {
    let mut last_err = String::from("no reachable host");
    for host in hosts {
        let addrs = resolve_socket_addrs(host, port);
        if addrs.is_empty() {
            last_err = format!("cannot resolve {host}:{port}");
            continue;
        }
        for addr in addrs {
            match TcpStream::connect_timeout(&addr, CONNECT_TIMEOUT) {
                Ok(stream) => {
                    let _ = stream.set_nodelay(true);
                    let _ = stream.set_read_timeout(Some(IO_TIMEOUT));
                    let _ = stream.set_write_timeout(Some(IO_TIMEOUT));
                    return Ok((stream, addr.ip().to_string()));
                }
                Err(e) => {
                    last_err = format!("{addr}: {e}");
                }
            }
        }
    }
    Err(last_err)
}

fn load_adb_key(key_dir: &str) -> Result<libadb::keys::AdbKey, String> {
    let trimmed = key_dir.trim();
    if trimmed.is_empty() {
        return Err("missing key_dir".to_string());
    }
    let dir = Path::new(trimmed);
    std::fs::create_dir_all(dir).map_err(|e| format!("create key dir: {e}"))?;
    let key_name = KeyName::new(KEY_LABEL).map_err(|e| format!("key name: {e}"))?;
    let priv_path = dir.join("adbkey");
    let pub_path = dir.join("adbkey.pub");
    if priv_path.exists() {
        let key =
            store::load(dir, &mut OsRng, key_name).map_err(|e| format!("adb key load: {e}"))?;
        if !pub_path.exists() {
            std::fs::write(&pub_path, key.public_key_line())
                .map_err(|e| format!("adbkey.pub write: {e}"))?;
        }
        return Ok(key);
    }
    // Generate and persist directly without libadb's create_dir component walk or hard_link,
    // which hit EACCES on Windows drive roots and Android SELinux untrusted_app sandbox.
    let key = libadb::keys::AdbKey::generate(&mut OsRng, key_name)
        .map_err(|e| format!("adb key generate: {e}"))?;
    let pem = key
        .to_pkcs8_pem()
        .map_err(|e| format!("adb key encode: {e}"))?;
    std::fs::write(&priv_path, pem.as_bytes()).map_err(|e| format!("adbkey write: {e}"))?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&priv_path, std::fs::Permissions::from_mode(0o600));
    }
    std::fs::write(&pub_path, key.public_key_line())
        .map_err(|e| format!("adbkey.pub write: {e}"))?;
    Ok(key)
}

fn load_key_and_tls(key_dir: &str) -> Result<(libadb::keys::AdbKey, TlsClientConfig), String> {
    let key = load_adb_key(key_dir)?;
    let identity =
        TlsIdentity::from_key(&key, &mut OsRng).map_err(|e| format!("tls identity: {e}"))?;
    let tls = TlsClientConfig::adb(&identity).map_err(|e| format!("tls config: {e}"))?;
    Ok((key, tls))
}

fn ensure_key(key_dir: &str) -> String {
    if key_dir.trim().is_empty() {
        return json!({"ok": false, "error_kind": "invalid_input", "error": "missing key_dir"})
            .to_string();
    }
    match load_adb_key(key_dir) {
        Ok(_) => json!({"ok": true}).to_string(),
        Err(e) => json!({"ok": false, "error_kind": "key_error", "error": e}).to_string(),
    }
}

fn pair_device(key_dir: &str, hosts_arg: &str, port: i64, code: &str) -> String {
    let (clean_code, port_u16) = match validate_pair_input(code, port) {
        Ok(v) => v,
        Err(e) => {
            return json!({"ok": false, "error_kind": "invalid_input", "error": e}).to_string();
        }
    };
    let (key, tls) = match load_key_and_tls(key_dir) {
        Ok(v) => v,
        Err(e) => {
            return json!({"ok": false, "error_kind": "key_error", "error": e}).to_string();
        }
    };
    let hosts = parse_hosts(hosts_arg);
    let (stream, connected_host) = match connect_first_reachable(&hosts, port_u16) {
        Ok(v) => v,
        Err(e) => {
            return json!({"ok": false, "error_kind": "connect_failed", "error": e}).to_string();
        }
    };
    let mut transport = MaybeTls::plain(BlockingTcp::new(stream));
    let res = block_on(pairing::pair(
        &mut transport,
        &tls,
        &key,
        &clean_code,
        &mut OsRng,
    ));
    let _ = block_on(transport.shutdown());
    match res {
        Ok(paired) => json!({
            "ok": true,
            "host": connected_host,
            "guid": paired.guid
        })
        .to_string(),
        Err(PairingError::WrongCode) => json!({
            "ok": false,
            "error_kind": "wrong_code",
            "error": "Pairing failed: the 6-digit code did not match"
        })
        .to_string(),
        Err(e) => json!({
            "ok": false,
            "error_kind": "pairing_failed",
            "error": format!("{e}")
        })
        .to_string(),
    }
}

fn exec_tls(key_dir: &str, hosts_arg: &str, port: i64, command: &str) -> String {
    if !(1..=65535).contains(&port) {
        return json!({
            "ok": false,
            "error_kind": "invalid_input",
            "error": "connect port out of range (1..65535)"
        })
        .to_string();
    }
    if command.trim().is_empty() {
        return json!({
            "ok": false,
            "error_kind": "invalid_input",
            "error": "empty command"
        })
        .to_string();
    }
    let port_u16 = port as u16;
    let (key, tls) = match load_key_and_tls(key_dir) {
        Ok(v) => v,
        Err(e) => {
            return json!({"ok": false, "error_kind": "key_error", "error": e}).to_string();
        }
    };
    let hosts = parse_hosts(hosts_arg);
    let (stream, connected_host) = match connect_first_reachable(&hosts, port_u16) {
        Ok(v) => v,
        Err(e) => {
            return json!({"ok": false, "error_kind": "connect_failed", "error": e}).to_string();
        }
    };

    let transport = MaybeTls::plain(BlockingTcp::new(stream));
    let mut conn = match block_on(Connection::connect_tls(
        transport,
        ExistingAuth(key),
        HostBanner::Features(&[Feature::ShellV2, Feature::Cmd]),
        ConnectionConfig::new(),
        &tls,
    )) {
        Ok(c) => c,
        Err(AdbError::Auth(
            AuthError::TlsKeyNotTrusted
            | AuthError::TlsClosedBeforeConnect
            | AuthError::KeyNotTrusted
            | AuthError::Rejected,
        )) => {
            return json!({
                "ok": false,
                "error_kind": "not_paired",
                "error": "Device does not trust this app key yet; pair first via Wireless Debugging"
            })
            .to_string();
        }
        Err(AdbError::Io(ref io_err)) if MaybeTls::<BlockingTcp>::is_key_rejected(io_err) => {
            return json!({
                "ok": false,
                "error_kind": "not_paired",
                "error": "Device rejected certificate; pair first via Wireless Debugging"
            })
            .to_string();
        }
        Err(e) => {
            return json!({
                "ok": false,
                "error_kind": "connect_failed",
                "error": format!("{e}")
            })
            .to_string();
        }
    };

    let mut rx = vec![0u8; SHELL_RX_BYTES];
    match block_on(shell_v2::exec(&mut conn, command, &mut rx)) {
        Ok(out) => json!({
            "ok": true,
            "host": connected_host,
            "exit_code": out.exit_code,
            "stdout": String::from_utf8_lossy(&out.stdout),
            "stderr": String::from_utf8_lossy(&out.stderr),
        })
        .to_string(),
        Err(e) => json!({
            "ok": false,
            "error_kind": "exec_failed",
            "error": format!("{e}")
        })
        .to_string(),
    }
}

pub(crate) fn dispatch(fn_name: &str, args: &[Value]) -> Result<Value, String> {
    match fn_name {
        "validatePairInput" => {
            let code: String = arg(args, 0)?;
            let port: i64 = arg(args, 1)?;
            match validate_pair_input(&code, port) {
                Ok((clean, p)) => Ok(Value::String(
                    json!({"ok": true, "code": clean, "port": p}).to_string(),
                )),
                Err(e) => Ok(Value::String(json!({"ok": false, "error": e}).to_string())),
            }
        }
        "ensureKey" => {
            let key_dir: String = arg(args, 0)?;
            Ok(Value::String(ensure_key(&key_dir)))
        }
        "pair" => {
            let key_dir: String = arg(args, 0)?;
            let hosts_arg: String = arg(args, 1)?;
            let port: i64 = arg(args, 2)?;
            let code: String = arg(args, 3)?;
            Ok(Value::String(pair_device(
                &key_dir, &hosts_arg, port, &code,
            )))
        }
        "execTls" => {
            let key_dir: String = arg(args, 0)?;
            let hosts_arg: String = arg(args, 1)?;
            let port: i64 = arg(args, 2)?;
            let command: String = arg(args, 3)?;
            Ok(Value::String(exec_tls(
                &key_dir, &hosts_arg, port, &command,
            )))
        }
        other => Err(format!("unknown wireless_adb fn: {other}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::task::Poll;

    #[test]
    fn validate_pair_input_rejects_bad_ports_and_codes() {
        assert!(validate_pair_input("123456", 37123).is_ok());
        assert!(validate_pair_input(" 654321 ", 1).is_ok());
        assert!(validate_pair_input("", 37123).is_err());
        assert!(validate_pair_input("   ", 37123).is_err());
        assert!(validate_pair_input("123 456", 37123).is_err());
        assert!(validate_pair_input("123456", 0).is_err());
        assert!(validate_pair_input("123456", 70000).is_err());
    }

    #[test]
    fn parse_hosts_supports_json_csv_and_default() {
        assert_eq!(parse_hosts(""), vec!["127.0.0.1"]);
        assert_eq!(
            parse_hosts(r#"["127.0.0.1","[192.168.1.5]"]"#),
            vec!["127.0.0.1", "192.168.1.5"]
        );
        assert_eq!(
            parse_hosts("127.0.0.1, 10.0.0.2"),
            vec!["127.0.0.1", "10.0.0.2"]
        );
    }

    #[test]
    fn block_on_wakes_and_completes_multi_step_future() {
        struct TwoStep(u8);
        impl Future for TwoStep {
            type Output = &'static str;
            fn poll(
                mut self: std::pin::Pin<&mut Self>,
                cx: &mut Context<'_>,
            ) -> Poll<Self::Output> {
                if self.0 == 0 {
                    self.0 = 1;
                    cx.waker().wake_by_ref();
                    Poll::Pending
                } else {
                    Poll::Ready("done")
                }
            }
        }
        assert_eq!(block_on(TwoStep(0)), "done");
    }

    #[test]
    fn ensure_key_persists_and_reloads_cleanly() {
        let dir = std::env::temp_dir().join(format!("aissistant-adb-key-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let first: Value = serde_json::from_str(&ensure_key(&dir.to_string_lossy())).unwrap();
        assert_eq!(first["ok"], Value::Bool(true), "ensure_key failed: {first}");
        assert!(dir.join("adbkey").is_file());
        assert!(dir.join("adbkey.pub").is_file());
        let second: Value = serde_json::from_str(&ensure_key(&dir.to_string_lossy())).unwrap();
        assert_eq!(second["ok"], Value::Bool(true));
        let _ = std::fs::remove_dir_all(&dir);
    }
}

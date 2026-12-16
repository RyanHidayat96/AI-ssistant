use regex::Regex;
use serde_json::{Value, json};
use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

const DIRECTORY: &str = "agent-memory";
const FILE_NAME: &str = "tool-routes.json";
const MAX_ROUTES: usize = 48;

#[derive(Clone)]
struct Route {
    name: String,
    path: String,
    source: String,
    observed_at: i64,
    version: String,
    abi: String,
    source_url: String,
    sha256: String,
    scope: String,
    owner: String,
}

fn assignment_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?:^|\s)([A-Za-z][A-Za-z0-9_.+-]{0,63})=(/[^\s;()]{1,500})").unwrap()
    })
}

fn name_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[a-z][a-z0-9_.+-]{0,63}$").unwrap())
}

fn path_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^/[^\r\n]{1,511}$").unwrap())
}

fn part_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[A-Za-z0-9._+-]{1,80}$").unwrap())
}

fn sha256_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)^[a-f0-9]{64}$").unwrap())
}

fn route_file(files_dir: &str) -> PathBuf {
    Path::new(files_dir).join(DIRECTORY).join(FILE_NAME)
}

pub fn tool_memory_record_probe(files_dir: &str, probe: Option<&str>, now_ms: i64) {
    let Some(raw) = probe.map(str::trim).filter(|s| !s.is_empty()) else {
        return;
    };
    if files_dir.trim().is_empty() {
        return;
    }
    let mut routes = load(files_dir);
    for caps in assignment_re().captures_iter(raw) {
        if let (Some(n), Some(p)) = (caps.get(1), caps.get(2)) {
            put(
                &mut routes,
                n.as_str(),
                p.as_str(),
                "inventory probe",
                now_ms,
                "",
                "",
                "",
                "",
            );
        }
    }
    for line in raw.lines() {
        record_registered_route(&mut routes, line, now_ms);
    }
    for line in raw.lines() {
        record_provenance(&mut routes, line, now_ms);
    }
    while routes.len() > MAX_ROUTES {
        routes.pop_first();
    }
    let _ = write_routes(files_dir, &routes);
}

fn is_root_only_route_path(path: &str) -> bool {
    let p = path.trim();
    p.starts_with("/data/adb/")
        || p.starts_with("/data/local/ai-ssistant/")
        || p.starts_with("/data/data/com.termux/")
        || p.starts_with("/data/user/0/com.termux/")
        || p.starts_with("/data_mirror/")
}

pub fn tool_memory_summary(
    files_dir: &str,
    max_routes: i32,
    max_chars: i32,
    header: &str,
) -> String {
    tool_memory_summary_for_mode(files_dir, max_routes, max_chars, header, true)
}

pub fn tool_memory_summary_for_mode(
    files_dir: &str,
    max_routes: i32,
    max_chars: i32,
    header: &str,
    has_root: bool,
) -> String {
    if files_dir.trim().is_empty() || max_routes <= 0 || max_chars <= 0 {
        return String::new();
    }
    let routes = load(files_dir);
    if routes.is_empty() {
        return String::new();
    }
    let mut ordered: Vec<Route> = routes
        .into_values()
        .filter(|r| has_root || !is_root_only_route_path(&r.path))
        .collect();
    if ordered.is_empty() {
        return String::new();
    }
    ordered.sort_by(|a, b| {
        let a_shared = a.scope == "SHARED";
        let b_shared = b.scope == "SHARED";
        if a_shared != b_shared {
            return if a_shared {
                std::cmp::Ordering::Less
            } else {
                std::cmp::Ordering::Greater
            };
        }
        if a_shared && b_shared {
            let ts = b.observed_at.cmp(&a.observed_at);
            if ts != std::cmp::Ordering::Equal {
                return ts;
            }
        }
        a.name.cmp(&b.name)
    });

    let mut text = String::from(header);
    for (idx, route) in ordered.iter().enumerate() {
        if idx >= max_routes as usize || text.encode_utf16().count() >= max_chars as usize {
            break;
        }
        let lower_path = route.path.to_lowercase();
        let kind_tag = if lower_path.ends_with(".jar") {
            format!(" [JAR; invoke with agent_tool_exec {}]", route.name)
        } else if lower_path.ends_with(".apk") {
            " [APK]".to_string()
        } else {
            String::new()
        };
        let ver_tag = if route.version.is_empty() {
            String::new()
        } else {
            format!(" [v{}, {}]", route.version, route.scope)
        };
        let sha_tag = if route.sha256.is_empty() {
            ""
        } else {
            " [SHA-256 verified]"
        };
        text.push_str(&format!(
            "\n- {}: {}{} [{}]{} [owner={}]{}",
            route.name, route.path, kind_tag, route.source, ver_tag, route.owner, sha_tag
        ));
    }
    let cap = max_chars as usize;
    if text.encode_utf16().count() > cap {
        let units: Vec<u16> = text.encode_utf16().take(cap.saturating_sub(3)).collect();
        return format!("{}...", String::from_utf16_lossy(&units));
    }
    text
}

pub fn tool_memory_list(files_dir: &str, page: i32) -> String {
    if files_dir.trim().is_empty() {
        return "Downloaded tools unavailable.".into();
    }
    let routes = load(files_dir);
    if routes.is_empty() {
        return "Downloaded tools: none registered.".into();
    }
    let page_size = 12usize;
    let pages = routes.len().div_ceil(page_size).max(1) as i32;
    if page < 1 || page > pages {
        return "Downloaded tools unavailable.".into();
    }
    let rows: Vec<Route> = routes.into_values().collect();
    let start = (page as usize - 1) * page_size;
    let end = (start + page_size).min(rows.len());
    let mut out = format!(
        "Downloaded tools {}-{} of {} (page {}/{}):\n",
        start + 1,
        end,
        rows.len(),
        page,
        pages
    );
    for route in &rows[start..end] {
        let ver = if route.version.is_empty() {
            "unknown"
        } else {
            &route.version
        };
        let sha = if route.sha256.is_empty() {
            ""
        } else {
            " [SHA-256 verified]"
        };
        out.push_str(&format!(
            "- {} v{} [{}, owner={}] {}{}\n",
            route.name, ver, route.scope, route.owner, route.path, sha
        ));
    }
    if page < pages {
        out.push_str(&format!(
            "Next page: call list_capabilities with {{\"category\":\"downloaded\",\"page\":{}}}.",
            page + 1
        ));
    }
    out.trim().to_string()
}

pub fn tool_memory_count(files_dir: &str) -> i32 {
    if files_dir.trim().is_empty() {
        return 0;
    }
    load(files_dir).len() as i32
}

pub fn tool_memory_clear(files_dir: &str) {
    if !files_dir.trim().is_empty() {
        let _ = fs::remove_file(route_file(files_dir));
    }
}

fn record_registered_route(routes: &mut BTreeMap<String, Route>, line: &str, observed_at: i64) {
    let fields: Vec<&str> = if line.contains('\t') {
        line.split('\t').collect()
    } else {
        line.split('|').map(str::trim).collect()
    };
    if fields.len() < 5 {
        return;
    }
    let source = format!("shared {}/{}", fields[1].trim(), fields[2].trim());
    put(
        routes,
        fields[0],
        fields[3],
        &source,
        observed_at,
        fields[1],
        fields[2],
        "",
        "",
    );
}

fn record_provenance(routes: &mut BTreeMap<String, Route>, line: &str, observed_at: i64) {
    let fields: Vec<&str> = line.split('\t').collect();
    if fields.len() < 5
        || !fields[3].starts_with("https://")
        || !sha256_re().is_match(fields[4].trim())
    {
        return;
    }
    let name = fields[0].trim().to_lowercase();
    let Some(route) = routes.get(&name).cloned() else {
        return;
    };
    if fields[1].trim() != route.version || fields[2].trim() != route.abi {
        return;
    }
    routes.insert(
        name,
        Route {
            observed_at,
            source_url: fields[3].trim().to_string(),
            sha256: fields[4].trim().to_lowercase(),
            scope: "SHARED".into(),
            owner: "shared-tool-cache".into(),
            ..route
        },
    );
}

#[allow(clippy::too_many_arguments)]
fn put(
    routes: &mut BTreeMap<String, Route>,
    raw_name: &str,
    raw_path: &str,
    raw_source: &str,
    observed_at: i64,
    version: &str,
    abi: &str,
    source_url: &str,
    sha256: &str,
) {
    let name = raw_name.trim().to_lowercase();
    let path = raw_path.trim();
    if !name_re().is_match(&name) || !path_re().is_match(path) {
        return;
    }
    let cleaned_src = raw_source.replace(['\r', '\n', '\t'], " ");
    let trimmed_src = cleaned_src.trim();
    let source = if trimmed_src.is_empty() || trimmed_src.len() > 120 {
        "inventory probe".to_string()
    } else {
        trimmed_src.to_string()
    };
    let prev = routes.get(&name);
    let mut safe_version = safe_part(version);
    if safe_version.is_empty()
        && let Some(p) = prev
    {
        safe_version = p.version.clone();
    }
    let mut safe_abi = safe_part(abi);
    if safe_abi.is_empty()
        && let Some(p) = prev
    {
        safe_abi = p.abi.clone();
    }
    let mut safe_url = safe_https(source_url);
    if safe_url.is_empty()
        && let Some(p) = prev
    {
        safe_url = p.source_url.clone();
    }
    let safe_sha = if sha256_re().is_match(sha256) {
        sha256.to_lowercase()
    } else {
        prev.map(|p| p.sha256.clone()).unwrap_or_default()
    };
    let scope = if path.contains("/shared/")
        || path.contains("/apks/")
        || path.contains("/py/bin/")
        || path.contains("/npm/")
        || source.starts_with("shared ")
    {
        "SHARED"
    } else {
        "DEVICE_RUNTIME"
    };
    let owner = if scope == "SHARED" {
        "shared-tool-cache"
    } else {
        "device-runtime"
    };
    routes.insert(
        name.clone(),
        Route {
            name,
            path: path.to_string(),
            source,
            observed_at,
            version: safe_version,
            abi: safe_abi,
            source_url: safe_url,
            sha256: safe_sha,
            scope: scope.into(),
            owner: owner.into(),
        },
    );
}

fn load(files_dir: &str) -> BTreeMap<String, Route> {
    let mut routes = BTreeMap::new();
    let input = route_file(files_dir);
    let Ok(meta) = fs::metadata(&input) else {
        return routes;
    };
    if !meta.is_file() || meta.len() == 0 || meta.len() > 64 * 1024 {
        return routes;
    }
    let Ok(raw) = fs::read_to_string(&input) else {
        return routes;
    };
    let Ok(Value::Array(rows)) = serde_json::from_str::<Value>(&raw) else {
        return routes;
    };
    for item in rows {
        let Some(obj) = item.as_object() else {
            continue;
        };
        put(
            &mut routes,
            obj.get("name").and_then(Value::as_str).unwrap_or(""),
            obj.get("path").and_then(Value::as_str).unwrap_or(""),
            obj.get("source")
                .and_then(Value::as_str)
                .unwrap_or("inventory probe"),
            obj.get("observedAt").and_then(Value::as_i64).unwrap_or(0),
            obj.get("version").and_then(Value::as_str).unwrap_or(""),
            obj.get("abi").and_then(Value::as_str).unwrap_or(""),
            obj.get("sourceUrl").and_then(Value::as_str).unwrap_or(""),
            obj.get("sha256").and_then(Value::as_str).unwrap_or(""),
        );
    }
    routes
}

fn write_routes(files_dir: &str, routes: &BTreeMap<String, Route>) -> Result<(), String> {
    let dest = route_file(files_dir);
    if let Some(parent) = dest.parent()
        && !parent.is_dir()
    {
        fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let rows: Vec<Value> = routes
        .values()
        .map(|r| {
            json!({
                "name": r.name,
                "path": r.path,
                "source": r.source,
                "observedAt": r.observed_at,
                "version": r.version,
                "abi": r.abi,
                "sourceUrl": r.source_url,
                "sha256": r.sha256,
                "scope": r.scope,
                "owner": r.owner,
            })
        })
        .collect();
    let tmp = dest
        .parent()
        .unwrap_or_else(|| Path::new("."))
        .join(format!("{FILE_NAME}.tmp"));
    {
        let mut f = File::create(&tmp).map_err(|e| e.to_string())?;
        f.write_all(Value::Array(rows).to_string().as_bytes())
            .map_err(|e| e.to_string())?;
        f.sync_all().map_err(|e| e.to_string())?;
    }
    if dest.exists() {
        let _ = fs::remove_file(&dest);
    }
    fs::rename(&tmp, &dest).map_err(|e| e.to_string())
}

fn safe_part(value: &str) -> String {
    let v = value.trim();
    if part_re().is_match(v) {
        v.to_string()
    } else {
        String::new()
    }
}

fn safe_https(value: &str) -> String {
    let v = value.trim();
    if v.starts_with("https://") && v.len() <= 1024 && !v.contains('@') {
        v.to_string()
    } else {
        String::new()
    }
}

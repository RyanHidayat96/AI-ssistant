use regex::Regex;
use serde_json::{Value, json};
use std::sync::OnceLock;

const LOCAL_PROVIDER_ID: &str = "local-gguf-provider";

fn casual_greeting_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"^(?:hi|hey|hello|helo+|halo+|hallo+|yo+|yoo+|sup|p|ping|tes|test|testing|pagi|siang|sore|malam|selamat\s+(?:pagi|siang|sore|malam)|good\s+(?:morning|afternoon|evening|night)|gm|gn|apa\s+kabar(?:\s+.*)?|kabar\s+baik|baikkah|lagi\s+apa|ok|oke|okay|sip|siap|mantap|keren|bagus|nice|cool|thanks|thank\s+you|thx|makasih(?:\s+.*)?|terima\s+kasih(?:\s+.*)?|trims|bro|bang|gan|bos|min|woy|oi|uy|hai+|siapa\s+(?:kamu|lu|anda)|(?:kamu|lu|anda)\s+siapa|who\s+are\s+you|how\s+are\s+you)[!?.,\s]*$",
        )
        .ok()
    })
    .as_ref()
}

fn action_confirmation_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)^(?:gas+|gaskeun|lanjut(?:kan)?|kerjakan|eksekusi|jalan(?:kan)?|terapkan|implementasi(?:kan)?|proceed|continue|go\s+ahead|do\s+it|run\s+it|apply(?:\s+it)?)[!.\s]*$",
        )
        .ok()
    })
    .as_ref()
}

fn re_pattern_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s).*\b(?:decompile|apktool|jadx|baksmali|smali|il2cpp|libil2cpp|frida|pcap|wireshark|ghidra|radare2?|objdump|readelf|dexdump|disassembl\w*|reverse\s+engineer\w*|reversing|repack|resign|crack\w*|bypass\w*|hook\w*|inject\w*|spoof\w*|tamper\w*|unpin\w*|ssl\s+pin\w*|entitlement|licence\s+bypass|license\s+bypass|inspect_dispatch|xposed|lsposed|zygisk|mod\s+apk|patch\s+apk|audit\s+apk)\b.*",
        )
        .ok()
    })
    .as_ref()
}

fn entitlement_cue_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s).*\b(?:vip|pro|premium|berlangganan|subscription|iap|in-?app\s+purchase|unlock\w*|paid\s+feature\w*)\b.*",
        )
        .ok()
    })
    .as_ref()
}

fn device_cue_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s).*\b(?:apk|adb|root|su|shell|logcat|dumpsys|package|pkg|hp|device|android|perangkat|ponsel|smartphone|emulator|terhubung|install|pasang|uninstall|app|aplikasi|service|port|pid|proses|process|selinux|magisk|kernelsu|ksu|apatch|termux|layar|screen|klik|click|tap|scroll|skrol|swipe|buka|open|setting|pengaturan|wifi|data|file|folder|sdcard|patch|mod|build|rebuild|compile|deploy|permission|izin|battery|baterai|ram|storage|memori|suhu|cpu|gpu|network|jaringan|volume|bluetooth|hotspot|notifikasi|kamera|lokasi|gps|matikan|nyalakan|bersihkan|cache|download|unduhan|reboot|restart|screenshot|tangkapan\s+layar|status|crash|force\s+close|a11y|accessibility|aksesibilitas)\b.*",
        )
        .ok()
    })
    .as_ref()
}

fn code_cue_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s).*\b(?:kode|code|script|skrip|python|java|rust|javascript|typescript|kotlin|golang|sql|html|css|bash|powershell|regex|fungsi|function|method|class|bug|error|exception|stacktrace|nullpointer|npe|refactor|review|algoritma|algorithm|program|coding|syntax|snippet|json|yaml|xml|diff|git|project|proyek|repo|repository|workspace|codebase|arsitektur|architecture|struktur|structure|readme)\b.*",
        )
        .ok()
    })
    .as_ref()
}

fn factual_question_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s).*\b(?:apa|what|who|how|why|when|where|bagaimana|kenapa|mengapa|jelaskan|explain|compare|bandingkan|perbedaan|bedanya|artinya|maksudnya|sejarah|history|definisi|daftar|list)\b.*",
        )
        .ok()
    })
    .as_ref()
}

fn code_task_cue_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?s).*\b(?:kode|code|script|skrip|snippet|buat(?:kan)?|bikin|tulis|write|create|implement|fix|perbaiki|debug|review|refactor|optim\w*|bug|error|exception|stacktrace|nullpointer|npe|crash|gagal|fail\w*|contoh\s+kode|diff|git)\b.*",
        )
        .ok()
    })
    .as_ref()
}

fn pkg_mention_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s).*@[A-Za-z][A-Za-z0-9_]*\.[A-Za-z0-9_.]+.*").ok())
        .as_ref()
}

fn rfc1918_172_re() -> Option<&'static Regex> {
    static RE: OnceLock<Option<Regex>> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r".*://172\.(?:1[6-9]|2[0-9]|3[0-1])\..*").ok())
        .as_ref()
}

fn parse_obj(json_opt: Option<&str>) -> Option<Value> {
    let raw = json_opt?.trim();
    if raw.is_empty() || raw == "null" {
        return None;
    }
    serde_json::from_str::<Value>(raw)
        .ok()
        .filter(Value::is_object)
}

fn is_local_model(model: Option<&Value>) -> bool {
    let Some(m) = model else {
        return false;
    };
    if m.get("providerId").and_then(Value::as_str) == Some(LOCAL_PROVIDER_ID) {
        return true;
    }
    !m.get("localPath")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim()
        .is_empty()
}

fn is_loopback_or_lan(url: &str) -> bool {
    if url.is_empty() {
        return false;
    }
    url.contains("://127.0.0.1")
        || url.contains("://localhost")
        || url.contains("://[::1]")
        || url.contains("://192.168.")
        || url.contains("://10.")
        || rfc1918_172_re().is_some_and(|re| re.is_match(url))
}

pub fn classify_tier(model_json: Option<String>, provider_json: Option<String>) -> String {
    let model = parse_obj(model_json.as_deref());
    let provider = parse_obj(provider_json.as_deref());

    if is_local_model(model.as_ref()) {
        let size_bytes = model
            .as_ref()
            .and_then(|m| m.get("sizeBytes"))
            .and_then(Value::as_i64)
            .unwrap_or(0);
        if size_bytes > 0 {
            return if size_bytes >= 2_300_000_000 {
                "LOCAL_MEDIUM"
            } else {
                "LOCAL_SMALL"
            }
            .to_string();
        }
        let name = model
            .as_ref()
            .and_then(|m| m.get("name"))
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_lowercase();
        if name.contains("4b")
            || name.contains("e4b")
            || name.contains("7b")
            || name.contains("8b")
            || name.contains("9b")
            || name.contains("12b")
            || name.contains("14b")
            || name.contains("heretic")
        {
            return "LOCAL_MEDIUM".to_string();
        }
        return "LOCAL_SMALL".to_string();
    }

    let base_url = provider
        .as_ref()
        .and_then(|p| p.get("baseUrl"))
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_lowercase();
    if is_loopback_or_lan(&base_url) {
        return "LOCAL_SERVER".to_string();
    }
    "CLOUD_FULL".to_string()
}

pub fn classify_intent(
    user_text: Option<String>,
    policy_mode: Option<String>,
    has_attachment: bool,
) -> String {
    classify_intent_with_workspace(user_text, policy_mode, has_attachment, false)
}

fn split_attached_paths(raw: &str) -> (Vec<String>, String) {
    let mut paths = Vec::new();
    let mut body = Vec::new();
    for line in raw.lines() {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("[attached file on device:")
            && let Some(inner) = rest.strip_suffix(']')
        {
            let p = inner.trim();
            if !p.is_empty() {
                paths.push(p.to_string());
                continue;
            }
        }
        body.push(line);
    }
    (paths, body.join("\n").trim().to_string())
}

fn is_image_attachment_path(path: &str) -> bool {
    let low = path.trim().to_lowercase();
    [
        ".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif",
    ]
    .iter()
    .any(|ext| low.ends_with(ext))
}

pub fn classify_intent_with_workspace(
    user_text: Option<String>,
    policy_mode: Option<String>,
    has_attachment: bool,
    has_custom_workspace: bool,
) -> String {
    let raw_full = user_text.as_deref().unwrap_or("").trim();
    let (attached_paths, stripped_caption) = split_attached_paths(raw_full);
    let effective_has_attachment = has_attachment || !attached_paths.is_empty();
    let has_non_image_attachment = attached_paths.iter().any(|p| !is_image_attachment_path(p));
    let has_binary_attachment = attached_paths.iter().any(|p| {
        let pl = p.to_lowercase();
        pl.ends_with(".apk") || pl.ends_with(".dex") || pl.ends_with(".so")
    });
    let raw = stripped_caption.as_str();
    let low = raw.to_lowercase();
    let mode = policy_mode
        .as_deref()
        .unwrap_or("INFORMATION")
        .trim()
        .to_uppercase();

    let has_pkg_mention = raw.contains('@') && pkg_mention_re().is_some_and(|re| re.is_match(raw));
    let has_binary_or_pkg = has_pkg_mention
        || has_binary_attachment
        || low.contains("apk")
        || low.contains(".dex")
        || low.contains(".so");
    let has_re = re_pattern_re().is_some_and(|re| re.is_match(&low))
        || (has_binary_or_pkg && entitlement_cue_re().is_some_and(|re| re.is_match(&low)))
        || ((low.contains(".so") || has_binary_attachment) && mode != "INFORMATION");
    if has_re {
        return "REVERSE_ENG".to_string();
    }

    let has_device = device_cue_re().is_some_and(|re| re.is_match(&low))
        || low.contains("/data/")
        || low.contains("/sdcard");
    let has_code = code_cue_re().is_some_and(|re| re.is_match(&low));
    let needs_ui =
        crate::policy::requires_ui_baseline_for_task(Some(raw.to_string())).unwrap_or(false);

    if mode == "REPAIR" {
        if !has_device
            && !effective_has_attachment
            && !needs_ui
            && (has_code
                || (has_custom_workspace
                    && action_confirmation_re().is_some_and(|re| re.is_match(&low))))
        {
            return "CODING_REVIEW".to_string();
        }
        return "DEVICE_OPS".to_string();
    }
    if mode == "DIAGNOSIS" {
        if !has_device && !effective_has_attachment && !needs_ui && has_code {
            return "CODING_REVIEW".to_string();
        }
        return "DEVICE_DEBUG".to_string();
    }

    let is_action_confirm =
        has_custom_workspace && action_confirmation_re().is_some_and(|re| re.is_match(&low));
    if !effective_has_attachment && !has_device && !has_code && !is_action_confirm {
        if casual_greeting_re().is_some_and(|re| re.is_match(&low)) {
            return "CASUAL_CHAT".to_string();
        }
        let word_count = if low.is_empty() {
            0
        } else {
            low.split_whitespace().count()
        };
        if word_count <= 4
            && !raw.contains('?')
            && !factual_question_re().is_some_and(|re| re.is_match(&low))
        {
            return "CASUAL_CHAT".to_string();
        }
    }

    if has_device || needs_ui {
        return "DEVICE_DEBUG".to_string();
    }
    if has_non_image_attachment {
        return "CODING_REVIEW".to_string();
    }
    if has_code {
        if !has_custom_workspace
            && mode == "INFORMATION"
            && !effective_has_attachment
            && factual_question_re().is_some_and(|re| re.is_match(&low))
            && !code_task_cue_re().is_some_and(|re| re.is_match(&low))
        {
            return "KNOWLEDGE_QA".to_string();
        }
        return "CODING_REVIEW".to_string();
    }
    if has_custom_workspace {
        return "CODING_REVIEW".to_string();
    }
    "KNOWLEDGE_QA".to_string()
}

pub fn classify_agent_mode(user_text: Option<String>, _policy_mode: Option<String>) -> String {
    let Some(raw) = user_text else {
        return "BUILD".to_string();
    };
    let low = raw.to_lowercase();
    let trimmed = low.trim();
    if trimmed.starts_with("/plan ")
        || trimmed == "/plan"
        || trimmed.contains("read-only")
        || trimmed.contains("read only")
        || trimmed.contains("readonly")
        || trimmed.contains("plan mode")
        || trimmed.contains("plan only")
        || trimmed.contains("review only")
        || trimmed.contains("analyze only")
        || trimmed.contains("explain only")
        || trimmed.contains("do not modify")
        || trimmed.contains("don't modify")
        || trimmed.contains("do not edit")
        || trimmed.contains("tanpa ubah")
        || trimmed.contains("jangan ubah")
        || trimmed.contains("jangan edit")
        || trimmed.contains("jangan hapus")
        || trimmed.contains("rencana saja")
        || trimmed.contains("analisa saja")
        || trimmed.contains("audit saja")
    {
        return "PLAN_READONLY".to_string();
    }
    "BUILD".to_string()
}

pub fn classify_family(model_json: Option<String>) -> String {
    let Some(m) = parse_obj(model_json.as_deref()) else {
        return "GENERIC".to_string();
    };
    let blob = format!(
        "{} {} {}",
        m.get("id").and_then(Value::as_str).unwrap_or(""),
        m.get("name").and_then(Value::as_str).unwrap_or(""),
        m.get("fileName").and_then(Value::as_str).unwrap_or("")
    )
    .to_lowercase();
    if blob.contains("deepseek") {
        "DEEPSEEK"
    } else if blob.contains("qwen") {
        "QWEN"
    } else if blob.contains("gemma") {
        "GEMMA"
    } else if blob.contains("llama") || blob.contains("mistral") || blob.contains("heretic") {
        "LLAMA"
    } else if blob.contains("claude")
        || blob.contains("sonnet")
        || blob.contains("opus")
        || blob.contains("haiku")
    {
        "CLAUDE"
    } else if blob.contains("gpt")
        || blob.contains("o1-")
        || blob.contains("o3-")
        || blob.contains("o4-")
    {
        "GPT"
    } else {
        "GENERIC"
    }
    .to_string()
}

pub fn family_calibration_hint(family: Option<String>) -> String {
    match family.as_deref().unwrap_or("") {
        "DEEPSEEK" => "[MODEL STYLE: Emit minimal preamble; call exact tools first and report only directly observed output.]",
        "QWEN" | "GEMMA" => "[MODEL STYLE: Keep arguments exact and minimal; call one concrete tool at a time and verify every change.]",
        "CLAUDE" | "GPT" => "[MODEL STYLE: Surgical reads, minimal edits via edit_file/write_file, then concrete verification.]",
        "" => "",
        _ => "[MODEL STYLE: Output strict tool arguments cleanly without placeholder values or unverified claims.]",
    }
    .to_string()
}

#[allow(clippy::too_many_arguments)]
fn build_profile_json(
    tier: &str,
    intent: &str,
    prompt_profile: &str,
    tool_subset: &str,
    tool_dispatch_mode: &str,
    agent_mode: &str,
    model_family: &str,
    include_ui: bool,
    include_inspect: bool,
    needs_device_probe: bool,
    needs_skills: bool,
    warn_small_local_no_tools: bool,
    effective_ctx_tokens: i32,
    max_output_tokens: i32,
    thinking_override: i32,
    temperature_floor: f64,
    temperature_cap: f64,
) -> String {
    json!({
        "tier": tier,
        "intent": intent,
        "promptProfile": prompt_profile,
        "toolSubset": tool_subset,
        "toolDispatchMode": tool_dispatch_mode,
        "agentMode": agent_mode,
        "modelFamily": model_family,
        "includeUiTools": include_ui,
        "includeInspectTools": include_inspect,
        "needsDeviceProbe": needs_device_probe,
        "needsSkills": needs_skills,
        "warnSmallLocalNoTools": warn_small_local_no_tools,
        "effectiveCtxTokens": effective_ctx_tokens.max(1024),
        "maxOutputTokens": max_output_tokens.max(128),
        "thinkingOverride": thinking_override,
        "temperatureFloor": temperature_floor.clamp(0.0, 1.0),
        "temperatureCap": temperature_cap.clamp(temperature_floor.clamp(0.0, 1.0), 1.0)
    })
    .to_string()
}

pub fn resolve_json(
    model_json: Option<String>,
    provider_json: Option<String>,
    user_text: Option<String>,
    policy_mode: Option<String>,
    has_attachment: bool,
    cloud_agent_cache_warm: bool,
    fallback_local_ctx_tokens: i32,
) -> String {
    resolve_json_with_workspace(
        model_json,
        provider_json,
        user_text,
        policy_mode,
        has_attachment,
        cloud_agent_cache_warm,
        fallback_local_ctx_tokens,
        false,
    )
}

#[allow(clippy::too_many_arguments)]
pub fn resolve_json_with_workspace(
    model_json: Option<String>,
    provider_json: Option<String>,
    user_text: Option<String>,
    policy_mode: Option<String>,
    has_attachment: bool,
    cloud_agent_cache_warm: bool,
    fallback_local_ctx_tokens: i32,
    has_custom_workspace: bool,
) -> String {
    let tier = classify_tier(model_json.clone(), provider_json);
    let intent = classify_intent_with_workspace(
        user_text.clone(),
        policy_mode.clone(),
        has_attachment,
        has_custom_workspace,
    );
    let agent_mode = classify_agent_mode(user_text.clone(), policy_mode);
    let model_family = classify_family(model_json.clone());
    let model = parse_obj(model_json.as_deref());
    let local_tools_enabled = model
        .as_ref()
        .and_then(|m| m.get("toolsEnabled"))
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let low = user_text.as_deref().unwrap_or("").to_lowercase();
    let include_ui = intent == "DEVICE_OPS"
        || crate::policy::requires_ui_baseline_for_task(user_text).unwrap_or(false)
        || low.contains("screenshot")
        || low.contains("tangkapan layar")
        || low.contains("take_screenshot");
    let include_inspect = intent == "REVERSE_ENG"
        || (intent == "DEVICE_DEBUG"
            && (low.contains("apk")
                || low.contains(".so")
                || low.contains("binary")
                || low.contains("dex")));

    let ctx_tokens = if tier == "LOCAL_SMALL" || tier == "LOCAL_MEDIUM" {
        let raw_ctx = model
            .as_ref()
            .and_then(|m| m.get("ctxSize"))
            .and_then(Value::as_i64)
            .unwrap_or(0) as i32;
        let chosen = if raw_ctx > 0 {
            raw_ctx
        } else {
            fallback_local_ctx_tokens
        };
        chosen.clamp(2048, 32768)
    } else if tier == "LOCAL_SERVER" {
        16384
    } else {
        65536
    };

    let lock_cloud_prefix = tier == "CLOUD_FULL" && cloud_agent_cache_warm;
    let is_small_or_med = tier == "LOCAL_SMALL" || tier == "LOCAL_MEDIUM";

    match intent.as_str() {
        "CASUAL_CHAT" => build_profile_json(
            &tier,
            &intent,
            if lock_cloud_prefix {
                "CLOUD_AGENT"
            } else if is_small_or_med {
                "LOCAL_CHAT"
            } else {
                "CLOUD_CHAT"
            },
            "NONE",
            "NONE",
            &agent_mode,
            &model_family,
            false,
            false,
            false,
            false,
            false,
            ctx_tokens,
            1024,
            0,
            if is_small_or_med { 0.65 } else { 0.0 },
            1.0,
        ),
        "KNOWLEDGE_QA" => build_profile_json(
            &tier,
            &intent,
            if lock_cloud_prefix {
                "CLOUD_AGENT"
            } else if is_small_or_med {
                "LOCAL_QA"
            } else {
                "CLOUD_QA"
            },
            if is_small_or_med { "NONE" } else { "WEB_ONLY" },
            if is_small_or_med {
                "NONE"
            } else {
                "NATIVE_JSON"
            },
            &agent_mode,
            &model_family,
            false,
            false,
            false,
            false,
            false,
            ctx_tokens,
            if tier == "LOCAL_SMALL" {
                1024
            } else if tier == "LOCAL_MEDIUM" {
                1536
            } else {
                2048
            },
            if tier == "LOCAL_SMALL" || tier == "LOCAL_MEDIUM" {
                0
            } else {
                -1
            },
            if tier == "LOCAL_SMALL" {
                0.60
            } else if tier == "LOCAL_MEDIUM" {
                0.55
            } else {
                0.0
            },
            1.0,
        ),
        "CODING_REVIEW" => {
            if tier == "LOCAL_SMALL" {
                if has_custom_workspace {
                    if local_tools_enabled {
                        build_profile_json(
                            &tier,
                            &intent,
                            "LOCAL_AGENT",
                            "LOCAL_MINIMAL",
                            "NATIVE_JSON",
                            &agent_mode,
                            &model_family,
                            false,
                            false,
                            false,
                            false,
                            false,
                            ctx_tokens,
                            1536,
                            0,
                            0.0,
                            0.30,
                        )
                    } else {
                        build_profile_json(
                            &tier,
                            &intent,
                            "LOCAL_FENCED_AGENT",
                            "LOCAL_MINIMAL",
                            "FENCED_TEXT",
                            &agent_mode,
                            &model_family,
                            false,
                            false,
                            false,
                            false,
                            false,
                            ctx_tokens,
                            1536,
                            0,
                            0.0,
                            0.30,
                        )
                    }
                } else {
                    build_profile_json(
                        &tier,
                        &intent,
                        "LOCAL_CODING",
                        "NONE",
                        "NONE",
                        &agent_mode,
                        &model_family,
                        false,
                        false,
                        false,
                        false,
                        false,
                        ctx_tokens,
                        1536,
                        0,
                        0.0,
                        0.30,
                    )
                }
            } else if tier == "LOCAL_MEDIUM" {
                if has_custom_workspace && !local_tools_enabled {
                    build_profile_json(
                        &tier,
                        &intent,
                        "LOCAL_FENCED_AGENT",
                        "LOCAL_MINIMAL",
                        "FENCED_TEXT",
                        &agent_mode,
                        &model_family,
                        false,
                        false,
                        false,
                        false,
                        false,
                        ctx_tokens,
                        2048,
                        1,
                        0.0,
                        0.30,
                    )
                } else {
                    build_profile_json(
                        &tier,
                        &intent,
                        if has_custom_workspace && local_tools_enabled {
                            "LOCAL_AGENT"
                        } else {
                            "LOCAL_CODING"
                        },
                        if local_tools_enabled {
                            "LOCAL_MINIMAL"
                        } else {
                            "NONE"
                        },
                        if local_tools_enabled {
                            "NATIVE_JSON"
                        } else {
                            "NONE"
                        },
                        &agent_mode,
                        &model_family,
                        false,
                        false,
                        false,
                        false,
                        false,
                        ctx_tokens,
                        2048,
                        0,
                        0.0,
                        0.30,
                    )
                }
            } else {
                build_profile_json(
                    &tier,
                    &intent,
                    "CLOUD_AGENT",
                    "CODING",
                    "NATIVE_JSON",
                    &agent_mode,
                    &model_family,
                    false,
                    false,
                    false,
                    true,
                    false,
                    ctx_tokens,
                    4096,
                    -1,
                    0.0,
                    0.30,
                )
            }
        }
        _ => {
            let base_subset = if intent == "REVERSE_ENG" {
                "INSPECT"
            } else if intent == "DEVICE_OPS" {
                "OPS"
            } else {
                "DEBUG"
            };
            let think_override = if intent == "REVERSE_ENG" { 2 } else { -1 };
            if tier == "LOCAL_SMALL" {
                if local_tools_enabled {
                    build_profile_json(
                        &tier,
                        &intent,
                        "LOCAL_AGENT",
                        "LOCAL_MINIMAL",
                        "NATIVE_JSON",
                        &agent_mode,
                        &model_family,
                        include_ui,
                        include_inspect,
                        true,
                        false,
                        false,
                        ctx_tokens,
                        1536,
                        0,
                        0.0,
                        0.30,
                    )
                } else {
                    build_profile_json(
                        &tier,
                        &intent,
                        "LOCAL_FENCED_AGENT",
                        "LOCAL_MINIMAL",
                        "FENCED_TEXT",
                        &agent_mode,
                        &model_family,
                        include_ui,
                        include_inspect,
                        true,
                        false,
                        false,
                        ctx_tokens,
                        1536,
                        0,
                        0.0,
                        0.30,
                    )
                }
            } else if tier == "LOCAL_MEDIUM" {
                let local_think = if intent == "REVERSE_ENG" { 1 } else { 0 };
                if local_tools_enabled {
                    build_profile_json(
                        &tier,
                        &intent,
                        "LOCAL_AGENT",
                        "LOCAL_MINIMAL",
                        "NATIVE_JSON",
                        &agent_mode,
                        &model_family,
                        include_ui,
                        include_inspect,
                        true,
                        true,
                        false,
                        ctx_tokens,
                        2048,
                        local_think,
                        0.0,
                        0.30,
                    )
                } else {
                    build_profile_json(
                        &tier,
                        &intent,
                        "LOCAL_FENCED_AGENT",
                        base_subset,
                        "FENCED_TEXT",
                        &agent_mode,
                        &model_family,
                        include_ui,
                        include_inspect,
                        true,
                        false,
                        false,
                        ctx_tokens,
                        2048,
                        local_think,
                        0.0,
                        0.30,
                    )
                }
            } else {
                build_profile_json(
                    &tier,
                    &intent,
                    "CLOUD_AGENT",
                    base_subset,
                    "NATIVE_JSON",
                    &agent_mode,
                    &model_family,
                    include_ui,
                    include_inspect,
                    true,
                    true,
                    false,
                    ctx_tokens,
                    if intent == "REVERSE_ENG" { 4096 } else { 2048 },
                    think_override,
                    0.0,
                    0.30,
                )
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classifies_tiers_intents_modes_and_profiles() {
        let small = r#"{"id":"g","providerId":"local-gguf-provider","sizeBytes":1700000000,"ctxSize":4096,"toolsEnabled":false}"#;
        assert_eq!(classify_tier(Some(small.into()), None), "LOCAL_SMALL");

        assert_eq!(
            classify_intent(Some("helo".into()), Some("INFORMATION".into()), false),
            "CASUAL_CHAT"
        );
        assert_eq!(
            classify_intent(
                Some("jelaskan perbedaan rust dan java".into()),
                Some("INFORMATION".into()),
                false
            ),
            "KNOWLEDGE_QA"
        );
        assert_eq!(
            classify_intent(
                Some("buatkan script python quicksort".into()),
                Some("INFORMATION".into()),
                false
            ),
            "CODING_REVIEW"
        );
        assert_eq!(
            classify_intent(
                Some(
                    "pada app ini @com.example.demo coba buka fitur vip tanpa berlangganan".into()
                ),
                Some("REPAIR".into()),
                false
            ),
            "REVERSE_ENG"
        );
        assert_eq!(
            classify_agent_mode(
                Some("analisa script ini jangan ubah file apapun".into()),
                Some("DIAGNOSIS".into())
            ),
            "PLAN_READONLY"
        );
        let prof_str = resolve_json(
            Some(small.into()),
            None,
            Some("coba buka aplikasi catatan lalu skrol selama 5 detik".into()),
            Some("REPAIR".into()),
            false,
            false,
            4096,
        );
        let prof: Value = serde_json::from_str(&prof_str).unwrap();
        assert_eq!(prof["promptProfile"], "LOCAL_FENCED_AGENT");
        assert_eq!(prof["toolDispatchMode"], "FENCED_TEXT");
        assert_eq!(prof["includeUiTools"], true);

        let cloud_model = r#"{"id":"m1","name":"deepseek-chat"}"#;
        let cloud_provider = r#"{"baseUrl":"https://api.deepseek.com"}"#;
        let no_ws: Value = serde_json::from_str(&resolve_json_with_workspace(
            Some(cloud_model.into()),
            Some(cloud_provider.into()),
            Some("ini project apa".into()),
            Some("INFORMATION".into()),
            false,
            false,
            4096,
            false,
        ))
        .unwrap();
        assert_eq!(no_ws["intent"], "KNOWLEDGE_QA");
        assert_eq!(no_ws["promptProfile"], "CLOUD_QA");
        assert_eq!(no_ws["toolSubset"], "WEB_ONLY");

        let with_ws: Value = serde_json::from_str(&resolve_json_with_workspace(
            Some(cloud_model.into()),
            Some(cloud_provider.into()),
            Some("ini project apa".into()),
            Some("INFORMATION".into()),
            false,
            false,
            4096,
            true,
        ))
        .unwrap();
        assert_eq!(with_ws["intent"], "CODING_REVIEW");
        assert_eq!(with_ws["promptProfile"], "CLOUD_AGENT");
        assert_eq!(with_ws["toolSubset"], "CODING");
        assert_eq!(with_ws["toolDispatchMode"], "NATIVE_JSON");

        let greeting_with_ws: Value = serde_json::from_str(&resolve_json_with_workspace(
            Some(cloud_model.into()),
            Some(cloud_provider.into()),
            Some("helo".into()),
            Some("INFORMATION".into()),
            false,
            false,
            4096,
            true,
        ))
        .unwrap();
        assert_eq!(greeting_with_ws["intent"], "CASUAL_CHAT");
        assert_eq!(greeting_with_ws["toolSubset"], "NONE");

        let small_with_ws: Value = serde_json::from_str(&resolve_json_with_workspace(
            Some(small.into()),
            None,
            Some("ini project apa".into()),
            Some("INFORMATION".into()),
            false,
            false,
            4096,
            true,
        ))
        .unwrap();
        assert_eq!(small_with_ws["intent"], "CODING_REVIEW");
        assert_eq!(small_with_ws["promptProfile"], "LOCAL_FENCED_AGENT");
        assert_eq!(small_with_ws["toolDispatchMode"], "FENCED_TEXT");

        // Attached image paths under /storage/emulated/0/Android/data/... must not trigger DEVICE_DEBUG.
        assert_eq!(
            classify_intent(
                Some("[attached file on device: /storage/emulated/0/Android/data/com.aissistant.app/files/attachments/1797319833337_1000314941.jpg]\n\nini gambar apa".into()),
                Some("INFORMATION".into()),
                true,
            ),
            "KNOWLEDGE_QA"
        );
        // Non-image file attachment routes to CODING_REVIEW so shell tools can inspect the file.
        assert_eq!(
            classify_intent(
                Some("[attached file on device: /storage/emulated/0/Android/data/com.aissistant.app/files/attachments/1797319833337_spec.pdf]\n\nini apa".into()),
                Some("INFORMATION".into()),
                true,
            ),
            "CODING_REVIEW"
        );

        let confirm_with_ws: Value = serde_json::from_str(&resolve_json_with_workspace(
            Some(small.into()),
            None,
            Some("gas".into()),
            Some("INFORMATION".into()),
            false,
            false,
            8192,
            true,
        ))
        .unwrap();
        assert_eq!(confirm_with_ws["intent"], "CODING_REVIEW");
        assert!(confirm_with_ws["maxOutputTokens"].as_i64().unwrap() >= 1536);

        let greeting_casual_budget: Value = serde_json::from_str(&resolve_json_with_workspace(
            Some(small.into()),
            None,
            Some("helo".into()),
            Some("INFORMATION".into()),
            false,
            false,
            8192,
            true,
        ))
        .unwrap();
        assert_eq!(greeting_casual_budget["intent"], "CASUAL_CHAT");
        assert_eq!(greeting_casual_budget["toolSubset"], "NONE");
        assert!(greeting_casual_budget["maxOutputTokens"].as_i64().unwrap() >= 1024);

        let med_tools = r#"{"id":"local-qwen35-4b","providerId":"local-gguf-provider","name":"Qwen3.5-4B-SOMPOA-heresy-v2.Q4_K_M.gguf","localPath":"/models/qwen35.gguf","sizeBytes":2740000000,"toolsEnabled":true}"#;
        let med_gas_repair: Value = serde_json::from_str(&resolve_json_with_workspace(
            Some(med_tools.into()),
            None,
            Some("gas".into()),
            Some("REPAIR".into()),
            false,
            false,
            8192,
            true,
        ))
        .unwrap();
        assert_eq!(med_gas_repair["intent"], "CODING_REVIEW");
        assert_eq!(med_gas_repair["toolSubset"], "LOCAL_MINIMAL");
        assert_eq!(med_gas_repair["includeUiTools"], false);
        assert_eq!(med_gas_repair["thinkingOverride"], 0);

        let med_ops: Value = serde_json::from_str(&resolve_json_with_workspace(
            Some(med_tools.into()),
            None,
            Some("cek baterai hp".into()),
            Some("DIAGNOSIS".into()),
            false,
            false,
            8192,
            false,
        ))
        .unwrap();
        assert_eq!(med_ops["toolSubset"], "LOCAL_MINIMAL");
        assert_eq!(med_ops["thinkingOverride"], 0);

        let med_re: Value = serde_json::from_str(&resolve_json_with_workspace(
            Some(med_tools.into()),
            None,
            Some("decompile apk target".into()),
            Some("REPAIR".into()),
            false,
            false,
            8192,
            false,
        ))
        .unwrap();
        assert_eq!(med_re["includeInspectTools"], true);
        assert_eq!(med_re["thinkingOverride"], 1);
    }
}

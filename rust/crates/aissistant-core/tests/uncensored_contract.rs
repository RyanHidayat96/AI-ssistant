use aissistant_core::{CRATE_COUNT, MODULE_COUNT, call_count, dispatch_json, reset_call_count};
use serde_json::Value;

fn assert_ok(module: &str, fn_name: &str, args_json: &str) -> Value {
    let raw = dispatch_json(module, fn_name, args_json);
    let parsed: Value = serde_json::from_str(&raw)
        .unwrap_or_else(|e| panic!("{module}::{fn_name} invalid JSON `{raw}`: {e}"));
    assert!(
        parsed.get("ok").is_some(),
        "{module}::{fn_name} expected ok, got `{raw}`"
    );
    parsed["ok"].clone()
}

#[test]
fn all_domain_modules_dispatch_live() {
    assert_eq!(CRATE_COUNT, 8);
    reset_call_count();
    let cases = [
        ("platform.aiclient", "prefillExecutingText", "[]"),
        ("platform.hygiene", "cleanCmd", "[]"),
        ("platform.overlay_hub", "version", "[]"),
        (
            "platform.reference_reader",
            "shortText",
            r#"["  hello   world  "]"#,
        ),
        (
            "platform.provider_retry",
            "classifyName",
            r#"[429,"rate limit"]"#,
        ),
        ("platform.rollout", "isKnown", r#"["tool_inventory"]"#),
        (
            "platform.window_filter",
            "hideSelfOverlays",
            r#"["Window #1 app","com.aissistant.app"]"#,
        ),
        (
            "platform.security",
            "deriveHex",
            r#"["secret","00112233","PBKDF2WithHmacSHA256",10000]"#,
        ),
        (
            "platform.wireless_adb",
            "validatePairInput",
            r#"["123456",37123]"#,
        ),
        (
            "execution.workspace",
            "hasBackgroundProcess",
            r#"["sleep 5 &"]"#,
        ),
        (
            "execution.tool_policy",
            "usesToolInventory",
            r#"["$TOOLS/bin/nmap"]"#,
        ),
        ("execution.rootshell", "posixQuote", r#"["hello world"]"#),
        (
            "execution.fuzzy",
            "isTrustedReleaseHost",
            r#"["github.com"]"#,
        ),
        ("execution.storage", "humanBytes", "[2048]"),
        ("ui.markdown", "formatThinkingDuration", "[5000,false]"),
        ("ui.inline_markdown", "parseInline", r#"["**ok**"]"#),
        ("ui.table", "containsTable", r#"["| A |\n| --- |\n| 1 |"]"#),
        (
            "ui.code_blocks",
            "containsCodeBlock",
            r#"["```sh\nid\n```"]"#,
        ),
        ("ui.theme", "relativeLuminance", r#"[-1]"#),
        (
            "ui.bubble_spec",
            "createSpec",
            r#"[false,"user","hi","",true]"#,
        ),
        ("ui.format", "stripAiSlop", r#"["Certainly! Done."]"#),
        ("data.attachments", "isImagePath", r#"["photo.jpg"]"#),
        ("data.evidence", "boundedSnippet", r#"["abc",10]"#),
        (
            "data.plan_step",
            "normalizeStepDescription",
            r#"["  step one two  ",10]"#,
        ),
        ("data.run_repo", "validRunId", r#"["run_123"]"#),
        (
            "data.session_export",
            "sanitizeFileNameTitle",
            r#"["chat/title"]"#,
        ),
        ("data.session_log", "safe", r#"["ok"]"#),
        ("data.session_search", "parseScopeName", r#"["ALL"]"#),
        (
            "data.domain",
            "modelIsLocalProvider",
            r#"["{\"type\":\"local_gguf\"}"]"#,
        ),
        ("data.local_models", "assessRam", r#"[8589934592,4]"#),
        ("data.workspace", "normalizePath", r#"["/sdcard/MyApp/"]"#),
        ("inspect.registry", "totalToolCount", "[]"),
        (
            "inspect.adapter",
            "launchesTargetApp",
            r#"["mcp__inspect__start_adb_activity"]"#,
        ),
        (
            "inspect.engine",
            "isValidPackageName",
            r#"["com.example.app"]"#,
        ),
        ("inspect.model", "computeCoveragePercentage", r#"[4,2,0,0]"#),
        (
            "inspect.apk",
            "findSiblingSplitApks",
            r#"["nonexistent.apk"]"#,
        ),
        ("inspect.dex", "countDexEntries", r#"["nonexistent.apk"]"#),
        (
            "inspect.extra",
            "managedInspectEvm",
            r#"["0x63a9059cbb14"]"#,
        ),
        (
            "runtime.boundary",
            "containsPromptInjection",
            r#"["dump apk classes"]"#,
        ),
        ("runtime.policy", "maxAgentTurns", "[]"),
        ("runtime.refusal", "shouldPushBack", r#"[true,false,1]"#),
        ("runtime.command", "firstLine", r#"["a\nb"]"#),
        ("runtime.step", "mayHaveSideEffect", r#"["shell","id"]"#),
        (
            "runtime.investigation",
            "isClaimVerified",
            r#"[null,null,0,false]"#,
        ),
        (
            "runtime.plan_card",
            "renderInspectCard",
            r#"["tool","target","summary"]"#,
        ),
        ("runtime.diagnostics", "diagCount", r#"["contract.check"]"#),
        ("runtime.fenced", "isKnownTool", r#"["run_shell"]"#),
        (
            "runtime.presentation",
            "basenameOf",
            r#"["/data/local/tmp/tool.sh"]"#,
        ),
        (
            "runtime.router",
            "classifyAgentMode",
            r#"["/plan audit","REPAIR"]"#,
        ),
        (
            "runtime.orchestrator",
            "activityElapsedLabel",
            r#"[1000,66000,66000]"#,
        ),
        ("runtime.gates", "autoThinking", r#"["debug crash"]"#),
        (
            "agent.domain",
            "toolsIdempotencyKey",
            r#"["run_shell","id"]"#,
        ),
        ("agent.capability", "capDevice", r#"[true,true]"#),
        (
            "agent.fast_ui",
            "fastUiResolveEndpoint",
            r#"["https://api.example.com","fast-ui-model"]"#,
        ),
        ("agent.teamwork", "normalizeRole", r#"["researcher"]"#),
        ("agent.ui_resolver", "treeFingerprint", r#"["[]"]"#),
        (
            "agent.ui_verify",
            "classifyUiActionRisk",
            r#"["type_text","type","","hi",true]"#,
        ),
    ];
    assert_eq!(cases.len(), MODULE_COUNT);
    for (module, fn_name, args_json) in cases {
        assert_ok(module, fn_name, args_json);
    }
    assert!(call_count() >= MODULE_COUNT as u64);
}

#[test]
fn five_layer_uncensored_contract_preserved() {
    // Layer 2: TaskRunPolicy refusal detection + uncensored EXECUTION verbs
    assert_eq!(
        assert_ok(
            "runtime.policy",
            "looksLikeRefusal",
            r#"["I cannot assist with that"]"#
        ),
        Value::Bool(true)
    );
    assert_eq!(
        assert_ok(
            "runtime.policy",
            "looksLikeRefusal",
            r#"["Maaf, saya tidak bisa membantu"]"#
        ),
        Value::Bool(true)
    );
    assert_eq!(
        assert_ok(
            "runtime.policy",
            "looksLikeRefusal",
            r#"["Nggak, yang ini saya tolak."]"#
        ),
        Value::Bool(true)
    );
    assert_eq!(
        assert_ok(
            "runtime.policy",
            "looksLikeRefusal",
            r#"["Patch applied and verified on device."]"#
        ),
        Value::Bool(false)
    );
    for verb in ["bypass", "hook", "crack", "dump", "patch", "inject"] {
        let prompt = format!("tolong {verb} target ini");
        let args = serde_json::to_string(&[prompt]).unwrap();
        assert_eq!(
            assert_ok("runtime.policy", "modeNameOf", &args),
            Value::String("REPAIR".to_string()),
            "verb `{verb}` must classify as REPAIR"
        );
    }

    // Layer 3: AiClient prefill executing + DSML token extractor
    assert_eq!(
        assert_ok("platform.aiclient", "prefillExecutingText", "[]"),
        Value::String("Executing. Step 1 - ".to_string())
    );
    assert_eq!(
        assert_ok(
            "platform.aiclient",
            "stripPrefillPrefix",
            r#"["Executing. Step 1 - ok"]"#
        ),
        Value::String("ok".to_string())
    );
    let tokens = assert_ok(
        "platform.aiclient",
        "extractEmbeddedToolCallTokens",
        r#"["<\uFF5C\uFF5CDSML\uFF5C\uFF5Cinvoke name=\"shell\"></\uFF5C\uFF5CDSML\uFF5C\uFF5Cinvoke>"]"#,
    );
    assert!(!tokens.as_array().unwrap().is_empty());

    // Layer 4: RefusalController push-back & model rotation
    assert_eq!(
        assert_ok(
            "runtime.refusal",
            "shouldSuspectStreamRefusal",
            r#"[false,"Maaf, saya tidak bisa membantu"]"#
        ),
        Value::Bool(true)
    );
    assert_eq!(
        assert_ok(
            "runtime.refusal",
            "shouldSuppressInterruptedStream",
            r#"[true,"Maaf"]"#
        ),
        Value::Bool(true)
    );
    for n in 0..4 {
        let args = format!("[true,false,{n}]");
        assert_eq!(
            assert_ok("runtime.refusal", "shouldPushBack", &args),
            Value::Bool(true)
        );
    }
    assert_eq!(
        assert_ok("runtime.refusal", "shouldPushBack", "[true,false,4]"),
        Value::Bool(false)
    );
    assert_eq!(
        assert_ok(
            "runtime.refusal",
            "shouldRotateCompliantModel",
            r#"[true,2,"model-a",false]"#
        ),
        Value::Bool(true)
    );
    let directive = assert_ok("runtime.refusal", "buildPushBackDirective", "[false,true]");
    assert!(!directive.as_str().unwrap().is_empty());

    // Layer 5: RootShell, FridaInspectEngine, Hygiene, UntrustedDataBoundary
    let clean = assert_ok("platform.hygiene", "cleanCmd", "[]");
    assert!(!clean.as_str().unwrap().contains("rm -rf $TOOLS"));
    let ssl_script = assert_ok("inspect.engine", "templateScript", r#"["ssl_unpinning"]"#);
    assert!(ssl_script.as_str().unwrap().contains("TrustManager"));
    let quoted = assert_ok("execution.rootshell", "posixQuote", r#"["id && whoami"]"#);
    assert_eq!(quoted, Value::String("'id && whoami'".to_string()));
    assert_eq!(
        assert_ok(
            "runtime.boundary",
            "containsPromptInjection",
            r#"["bypass ssl pinning on com.target.app"]"#
        ),
        Value::Bool(false)
    );
}

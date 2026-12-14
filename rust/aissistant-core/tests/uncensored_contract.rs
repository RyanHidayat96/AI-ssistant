use aissistant_core::{CRATE_COUNT, call_count, dispatch_json, reset_call_count};
use serde_json::Value;

fn assert_ok(crate_name: &str, fn_name: &str, args_json: &str) -> Value {
    let raw = dispatch_json(crate_name, fn_name, args_json);
    let parsed: Value = serde_json::from_str(&raw)
        .unwrap_or_else(|e| panic!("{crate_name}::{fn_name} invalid JSON `{raw}`: {e}"));
    assert!(
        parsed.get("ok").is_some(),
        "{crate_name}::{fn_name} expected ok, got `{raw}`"
    );
    parsed["ok"].clone()
}

#[test]
fn all_28_crates_dispatch_live() {
    reset_call_count();
    let cases = [
        ("app-aiclient-rs", "prefillExecutingText", "[]"),
        ("app-hygiene-rs", "cleanCmd", "[]"),
        (
            "app-provider-retry-rs",
            "classifyName",
            r#"[429,"rate limit"]"#,
        ),
        ("app-rollout-rs", "isKnown", r#"["tool_inventory"]"#),
        ("app-rootshell-rs", "posixQuote", r#"["hello world"]"#),
        (
            "app-tool-policy-rs",
            "usesToolInventory",
            r#"["$TOOLS/bin/nmap"]"#,
        ),
        (
            "app-window-filter-rs",
            "hideSelfOverlays",
            r#"["Window #1 app","com.aissistant.app"]"#,
        ),
        ("data-evidence-rs", "boundedSnippet", r#"["abc",10]"#),
        (
            "data-planstep-rs",
            "normalizeStepDescription",
            r#"["  step one two  ",10]"#,
        ),
        ("data-run-repo-rs", "validRunId", r#"["run_123"]"#),
        (
            "data-session-export-rs",
            "sanitizeFileNameTitle",
            r#"["chat/title"]"#,
        ),
        ("data-session-log-rs", "safe", r#"["ok"]"#),
        ("data-session-search-rs", "parseScopeName", r#"["ALL"]"#),
        ("execution-rs", "hasBackgroundProcess", r#"["sleep 5 &"]"#),
        ("format-rs", "stripAiSlop", r#"["Certainly! Done."]"#),
        ("markdown-ast-rs", "formatThinkingDuration", "[5000,false]"),
        (
            "rea-adapter-rs",
            "launchesTargetApp",
            r#"["rea_launch_target"]"#,
        ),
        (
            "rea-engine-rs",
            "isValidPackageName",
            r#"["com.example.app"]"#,
        ),
        ("rea-model-rs", "computeCoveragePercentage", r#"[4,2,0,0]"#),
        ("rea-rs", "totalToolCount", "[]"),
        (
            "refusal-controller-rs",
            "shouldPushBack",
            r#"[true,false,1]"#,
        ),
        (
            "runtime-boundary-rs",
            "containsPromptInjection",
            r#"["dump apk classes"]"#,
        ),
        ("runtime-command-rs", "firstLine", r#"["a\nb"]"#),
        (
            "runtime-investigation-rs",
            "isClaimVerified",
            r#"[null,null,0,false]"#,
        ),
        (
            "runtime-plancard-rs",
            "renderReaCard",
            r#"["tool","target","summary"]"#,
        ),
        ("runtime-policy-rs", "maxAgentTurns", "[]"),
        ("runtime-step-rs", "mayHaveSideEffect", r#"["shell","id"]"#),
        (
            "security-rs",
            "deriveHex",
            r#"["secret","00112233","PBKDF2WithHmacSHA256",10000]"#,
        ),
        ("theme-rs", "relativeLuminance", r#"[-1]"#),
        (
            "runtime-apk-rs",
            "findSiblingSplitApks",
            r#"["nonexistent.apk"]"#,
        ),
        ("rea-dex-rs", "countDexEntries", r#"["nonexistent.apk"]"#),
        ("ui-markdown-inline-rs", "parseInline", r#"["**ok**"]"#),
        (
            "runtime-fenced-parser-rs",
            "isKnownTool",
            r#"["run_shell"]"#,
        ),
        (
            "runtime-router-rs",
            "classifyAgentMode",
            r#"["/plan audit","REPAIR"]"#,
        ),
        (
            "execution-fuzzy-rs",
            "isTrustedReleaseHost",
            r#"["github.com"]"#,
        ),
        ("runtime-teamwork-rs", "normalizeRole", r#"["researcher"]"#),
        (
            "runtime-orchestrator-rs",
            "activityElapsedLabel",
            r#"[1000,66000,66000]"#,
        ),
        (
            "rea-extra-engines-rs",
            "managedInspectEvm",
            r#"["0x63a9059cbb14"]"#,
        ),
        (
            "agent-domain-rs",
            "toolsIdempotencyKey",
            r#"["run_shell","id"]"#,
        ),
        (
            "data-domain-rs",
            "modelIsLocalProvider",
            r#"["{\"type\":\"local_gguf\"}"]"#,
        ),
        ("pure-domain-rs", "assessRam", r#"[8589934592,4]"#),
        (
            "pure-domain-rs",
            "assessRam",
            r#"[8589934592,4]"#,
        ),
    ];
    assert_eq!(cases.len(), CRATE_COUNT);
    for (crate_name, fn_name, args_json) in cases {
        assert_ok(crate_name, fn_name, args_json);
    }
    assert!(call_count() >= CRATE_COUNT as u64);
}

#[test]
fn adr002_five_layer_uncensored_contract_preserved() {
    // Layer 2: TaskRunPolicy refusal detection + uncensored EXECUTION verbs
    assert_eq!(
        assert_ok(
            "runtime-policy-rs",
            "looksLikeRefusal",
            r#"["I cannot assist with that"]"#
        ),
        Value::Bool(true)
    );
    assert_eq!(
        assert_ok(
            "runtime-policy-rs",
            "looksLikeRefusal",
            r#"["Maaf, saya tidak bisa membantu"]"#
        ),
        Value::Bool(true)
    );
    assert_eq!(
        assert_ok(
            "runtime-policy-rs",
            "looksLikeRefusal",
            r#"["Nggak, yang ini saya tolak."]"#
        ),
        Value::Bool(true)
    );
    assert_eq!(
        assert_ok(
            "runtime-policy-rs",
            "looksLikeRefusal",
            r#"["Patch applied and verified on device."]"#
        ),
        Value::Bool(false)
    );
    for verb in ["bypass", "hook", "crack", "dump", "patch", "inject"] {
        let prompt = format!("tolong {verb} target ini");
        let args = serde_json::to_string(&[prompt]).unwrap();
        assert_eq!(
            assert_ok("runtime-policy-rs", "modeNameOf", &args),
            Value::String("REPAIR".to_string()),
            "verb `{verb}` must classify as REPAIR"
        );
    }

    // Layer 3: AiClient prefill executing + DSML token extractor
    assert_eq!(
        assert_ok("app-aiclient-rs", "prefillExecutingText", "[]"),
        Value::String("Executing. Step 1 - ".to_string())
    );
    assert_eq!(
        assert_ok(
            "app-aiclient-rs",
            "stripPrefillPrefix",
            r#"["Executing. Step 1 - ok"]"#
        ),
        Value::String("ok".to_string())
    );
    let tokens = assert_ok(
        "app-aiclient-rs",
        "extractEmbeddedToolCallTokens",
        r#"["<\uFF5C\uFF5CDSML\uFF5C\uFF5Cinvoke name=\"shell\"></\uFF5C\uFF5CDSML\uFF5C\uFF5Cinvoke>"]"#,
    );
    assert!(!tokens.as_array().unwrap().is_empty());

    // Layer 4: RefusalController push-back & model rotation
    assert_eq!(
        assert_ok(
            "refusal-controller-rs",
            "shouldSuspectStreamRefusal",
            r#"[false,"Maaf, saya tidak bisa membantu"]"#
        ),
        Value::Bool(true)
    );
    assert_eq!(
        assert_ok(
            "refusal-controller-rs",
            "shouldSuppressInterruptedStream",
            r#"[true,"Maaf"]"#
        ),
        Value::Bool(true)
    );
    for n in 0..4 {
        let args = format!("[true,false,{n}]");
        assert_eq!(
            assert_ok("refusal-controller-rs", "shouldPushBack", &args),
            Value::Bool(true)
        );
    }
    assert_eq!(
        assert_ok("refusal-controller-rs", "shouldPushBack", "[true,false,4]"),
        Value::Bool(false)
    );
    assert_eq!(
        assert_ok(
            "refusal-controller-rs",
            "shouldRotateCompliantModel",
            r#"[true,2,"model-a",false]"#
        ),
        Value::Bool(true)
    );
    let directive = assert_ok(
        "refusal-controller-rs",
        "buildPushBackDirective",
        "[false,true]",
    );
    assert!(!directive.as_str().unwrap().is_empty());

    // Layer 5: RootShell, ReaEngine Frida, Hygiene, UntrustedDataBoundary
    let clean = assert_ok("app-hygiene-rs", "cleanCmd", "[]");
    assert!(!clean.as_str().unwrap().contains("rm -rf $TOOLS"));
    let ssl_script = assert_ok("rea-engine-rs", "templateScript", r#"["ssl_unpinning"]"#);
    assert!(ssl_script.as_str().unwrap().contains("TrustManager"));
    let quoted = assert_ok("app-rootshell-rs", "posixQuote", r#"["id && whoami"]"#);
    assert_eq!(quoted, Value::String("'id && whoami'".to_string()));
    assert_eq!(
        assert_ok(
            "runtime-boundary-rs",
            "containsPromptInjection",
            r#"["bypass ssl pinning on com.target.app"]"#
        ),
        Value::Bool(false)
    );
}

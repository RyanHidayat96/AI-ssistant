# Domain Glossary (Java -> Rust)

| Java Symbol / Domain Term | Meaning | Rust Crate / Module / Symbol |
| :--- | :--- | :--- |
| `ResponseStyleFormatter` | Zero-slop markdown/chat response cleaner & actionable report builder | `format-rs::port` (`strip_ai_slop`, `is_zero_slop_compliant`, `format_actionable_report`) |
| `AppTheme` | OLED dark palette tokens, dp/sp scales, WCAG 2.1 luminance & contrast | `theme-rs::port` (`relative_luminance`, `contrast_ratio`, `is_wcag_aa_compliant`) |
| `ShellCommandShape` | Detects background shell operators (`&`, `nohup`, `setsid`, `disown`) | `execution-rs::port` (`has_background_process`) |
| `ToolWorkspace` | Shell workspace bootstrap, resolver overrides, JADX normalization, output truncation | `execution-rs::port` (`normalize_known_tool_invocation`, `bootstrap`, `resolver_overrides`, `truncate_output`, `truncate_output_with_limits`, `format_tool_error`, `is_job_active`, `mark_job_terminated`, `clear_jobs`) |
| `ToolSourceRegistry` | Validates curated/external HTTPS tool sources and required SHA-256 digests | `execution` (`validate`/`curated` kept in Java until JSON facade) |
| `ArtifactInventory` | Classifies shared vs run-ephemeral vs external files | `execution` (kept in Java due to `java.io.File`) |
| `AppLock` | PBKDF2-HMAC-SHA256 / SHA1 password derivation & constant-time verification | `security-rs::port` (`derive_hex`, `verify_password`) |
| `TaskRunPolicy` | Task mode triage, refusal/hedge detection (`looksLikeRefusal`), confirmation-question guard | `runtime-policy-rs::port` (`max_agent_turns`, `mode_name_of`, `is_diagnosis_report`, `requires_ui_baseline_for_task`, `should_route_ui_probe_to_accessibility`, `looks_like_refusal`, `is_continuation`, `is_short_followup`, `looks_like_confirmation_question`, `followup`, `requires_focused_plan`, `focused_plan_details`, `focused_plan_missing`, `was_not_executed`, `failed`, `tool_phase`, `shell_phase`) |
| `UntrustedDataBoundary` | Wraps external data & redacts secrets; never gates user prompts | `runtime-boundary-rs::port` (`contains_prompt_injection`, `sanitize_prompt_injection`, `redact_sensitive_data`, `contains_sensitive_data`, `wrap`) |
| `CommandText` | Shell/DSML/XML command extractor, fence stripper, and transcript display formatter | `runtime-command-rs::port` (`extract_commands`, `strip_fences`, `display`, `first_line`) |
| `InvestigationLedger` | Relation tier transitions, claim verification, bounded evidence records | `runtime-investigation-rs::port` (`transition_tier`, `is_claim_verified`, `model_record`, `historical_record`) |
| `TaskStepController` | Tool side-effect classification (`mayHaveSideEffect`) across REA, shell phases, and read-only tools | `runtime-step-rs::port` (`may_have_side_effect`) |
| `PlanCardRenderer` | Markdown REA progress card formatter | `runtime-plancard-rs::port` (`render_rea_card`) |
| `ReaToolRegistry` | Central 209-tool REA catalog, cluster lookup & effect classes | `rea-rs::port` (`normalize_tool_name`, `total_tool_count`, `has_tool`, `cluster_for`, `effect_class_for`, `description_for`, `tools_for_cluster`) |
| `ReaToolAdapter` | Routes `rea_dispatch` tool calls & activity-launch checks | `rea-adapter-rs::port` (`launches_target_app`) |
| `ReconstructionLedger` | Obligation/unknown coverage math (`round(resolved/total*1000)/10`) | `rea-model-rs::port` (`compute_coverage_percentage`) |
| `ReaAndroidEngine` / `ReaBinaryEngine` / `ReaFridaEngine` / `ReaManagedEngine` | Package/PID/activity validation, C++/Swift demangler, ELF/WASM/EVM helpers, Frida templates (`ssl_unpinning`, `keystore_dump`, `root_bypass_audit`, native trace) | `rea-engine-rs::port` (`is_valid_package_name`, `is_valid_process_target`, `is_valid_activity_component`, `command_failed`, `demangle_symbol`, `decode_elf_machine_name`, `template_script`, `build_native_trace_script_static`, `extract_evm_selectors`, `wasm_section_name_by_id`) |
| `Evidence` (`data/run`) | Content-addressed evidence IDs (`ev_...`) & bounded snippets | `data-evidence-rs::port` (`content_addressed_id`, `bounded_snippet`) |
| `PlanStep` (`data/run`) | Word-bounded plan step checks & normalization | `data-planstep-rs::port` (`is_step_description_word_bounded`, `normalize_step_description`) |
| `DurableRunRepository` | Strict `runId` validation (`[A-Za-z0-9][A-Za-z0-9_.-]{0,127}`) | `data-run-repo-rs::port` (`valid_run_id`) |
| `SessionLog` | Safe session filename sanitizer (`[A-Za-z0-9_.-]`, default `"default"`) | `data-session-log-rs::port` (`safe`) |
| `SessionExport` | Title sanitizer, sensitive export-key matcher & SHA-256 hex digest | `data-session-export-rs::port` (`sanitize_file_name_title`, `is_sensitive_export_key`, `sha256_hex`) |
| `SessionSearch` | Scoped search parser (`USER`, `ASSISTANT`, `PLAN`, `COMMAND`, `ARTIFACT`, `EVIDENCE`) & field matcher | `data-session-search-rs::port` (`parse_scope_name`, `parse_term`, `matches_bubble_fields`) |
| `AgentDocuments` / `AgentPrompt` | Immutable `assets/agent/` (`SOUL.md`, `CORE.md`, `AGENTS.md`) loader & prompt composer | Wave 5 |
| `AiClient` / `PREFILL_EXECUTING` | OpenAI-compatible SSE client & `"Executing. Step 1 - "` execution prefill | Wave 5 |
| `RootShell` | Persistent `su` process runner with timeout, sentinel, and output cap | Wave 5 |
| `RefusalController` | Extracted `MainActivity` non-UI refusal push-back (`REFUSAL_PUSH_LIMIT = 4`) & model rotation state machine | Wave 5 |

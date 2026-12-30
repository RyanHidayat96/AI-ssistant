//! Agent tools, memory, tool memory, skills catalog, prompts, and chat branching.

use serde_json::Value;
#[cfg(test)]
use serde_json::json;

pub mod branch;
pub mod memory;
pub mod prompt;
pub mod skills;
pub mod tool_memory;
pub mod tools;

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        // --- tools.rs ---
        "toolsDefinitions" => {
            let hosts: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(tools::tools_definitions(&hosts).to_string()))
        }
        "toolsDefinitionsFor" => {
            let hosts: String = crate::codec::arg(args, 0)?;
            let subset: Option<String> = crate::codec::arg(args, 1)?;
            let ui: bool = crate::codec::arg(args, 2)?;
            let inspect: bool = crate::codec::arg(args, 3)?;
            let mode: Option<String> = crate::codec::arg(args, 4)?;
            let subagent: bool = crate::codec::arg(args, 5)?;
            let teamwork: bool = crate::codec::arg(args, 6)?;
            let fast_ui = args.get(7).and_then(Value::as_bool).unwrap_or(false);
            Ok(Value::String(
                tools::tools_definitions_for(
                    &hosts,
                    &tools::ToolScope {
                        subset: subset.as_deref().unwrap_or(""),
                        include_ui: ui,
                        include_inspect: inspect,
                        agent_mode: mode.as_deref().unwrap_or("BUILD"),
                        allow_subagent: subagent,
                        enable_teamwork: teamwork,
                        enable_fast_ui: fast_ui,
                    },
                )
                .to_string(),
            ))
        }
        "toolsDefinitionsForTeammate" => {
            let hosts: String = crate::codec::arg(args, 0)?;
            let role: Option<String> = crate::codec::arg(args, 1)?;
            let mode: Option<String> = crate::codec::arg(args, 2)?;
            let inspect: bool = crate::codec::arg(args, 3)?;
            Ok(Value::String(
                tools::tools_definitions_for_teammate(
                    &hosts,
                    role.as_deref().unwrap_or("worker"),
                    mode.as_deref().unwrap_or("BUILD"),
                    inspect,
                )
                .to_string(),
            ))
        }
        "toolsValidateArguments" => {
            let hosts: String = crate::codec::arg(args, 0)?;
            let call: String = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                tools::tools_validate_arguments(&hosts, &call).to_string(),
            ))
        }
        "toolsEffectClass" => {
            let tool: Option<String> = crate::codec::arg(args, 0)?;
            let action: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(tools::tools_effect_class(
                tool.as_deref(),
                action.as_deref(),
            )))
        }
        "toolsContractFor" => {
            let tool: Option<String> = crate::codec::arg(args, 0)?;
            let action: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                tools::tools_contract_for(tool.as_deref(), action.as_deref()).to_string(),
            ))
        }
        "toolsIdempotencyKey" => {
            let tool: Option<String> = crate::codec::arg(args, 0)?;
            let action: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(tools::tools_idempotency_key(
                tool.as_deref(),
                action.as_deref(),
            )))
        }

        // --- memory.rs ---
        "memorySessionDir" => {
            let files_dir: String = crate::codec::arg(args, 0)?;
            let session: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(memory::memory_session_dir(
                &files_dir,
                session.as_deref(),
            )))
        }
        "memoryCheckpointRead" => {
            let dir: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(memory::memory_checkpoint_read(&dir)))
        }
        "memoryCheckpointSave" => {
            let dir: String = crate::codec::arg(args, 0)?;
            let summary: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                memory::memory_checkpoint_save(&dir, summary.as_deref()).to_string(),
            ))
        }
        "memoryRuntimeStateSave" => {
            let dir: String = crate::codec::arg(args, 0)?;
            let state: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                memory::memory_runtime_state_save(&dir, state.as_deref()).to_string(),
            ))
        }
        "memoryRuntimeStateRead" => {
            let dir: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(memory::memory_runtime_state_read(&dir)))
        }
        "memoryRuntimeStateClear" => {
            let dir: String = crate::codec::arg(args, 0)?;
            memory::memory_runtime_state_clear(&dir);
            Ok(Value::Null)
        }
        "memoryValidateLearning" => {
            let text: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                memory::memory_validate_learning(text.as_deref()).to_string(),
            ))
        }
        "memorySaveLearning" => {
            let dir: String = crate::codec::arg(args, 0)?;
            let summary: Option<String> = crate::codec::arg(args, 1)?;
            let record_json: String = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                memory::memory_save_learning(&dir, summary.as_deref(), &record_json).to_string(),
            ))
        }
        "memorySaveDeviceFact" => {
            let dir: String = crate::codec::arg(args, 0)?;
            let summary: Option<String> = crate::codec::arg(args, 1)?;
            let record_json: String = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                memory::memory_save_device_fact(&dir, summary.as_deref(), &record_json).to_string(),
            ))
        }
        "memoryInvalidateReusable" => {
            let dir: String = crate::codec::arg(args, 0)?;
            let id: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::Bool(memory::memory_invalidate_reusable(
                &dir,
                id.as_deref(),
                crate::codec::now_millis(),
            )))
        }
        "memoryReadLearnings" => {
            let dir: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(memory::memory_read_learnings(
                &dir,
                crate::codec::now_millis(),
            )))
        }
        "memoryReadDeviceFacts" => {
            let dir: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(memory::memory_read_device_facts(
                &dir,
                crate::codec::now_millis(),
            )))
        }
        "memorySaveEvidence" => {
            let dir: String = crate::codec::arg(args, 0)?;
            let seq: i32 = crate::codec::arg(args, 1)?;
            let action: Option<String> = crate::codec::arg(args, 2)?;
            let output: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(
                memory::memory_save_evidence(
                    &dir,
                    seq,
                    action.as_deref(),
                    output.as_deref(),
                    crate::codec::now_millis(),
                )
                .to_string(),
            ))
        }
        "memoryListEvidence" => {
            let dir: String = crate::codec::arg(args, 0)?;
            let page: i32 = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                memory::memory_list_evidence(&dir, page).to_string(),
            ))
        }
        "memoryReadEvidence" => {
            let dir: String = crate::codec::arg(args, 0)?;
            let id: Option<String> = crate::codec::arg(args, 1)?;
            let offset: i32 = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                memory::memory_read_evidence(&dir, id.as_deref(), offset).to_string(),
            ))
        }
        "memoryClear" => {
            let dir: String = crate::codec::arg(args, 0)?;
            memory::memory_clear(&dir);
            Ok(Value::Null)
        }
        "memoryExcerpt" => {
            let text: Option<String> = crate::codec::arg(args, 0)?;
            let cap: i32 = crate::codec::arg(args, 1)?;
            Ok(Value::String(memory::memory_excerpt(text.as_deref(), cap)))
        }
        "memoryRestore" => {
            let bubbles: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(memory::memory_restore(&bubbles).to_string()))
        }

        // --- tool_memory.rs ---
        "toolMemoryRecordProbe" => {
            let files_dir: String = crate::codec::arg(args, 0)?;
            let probe: Option<String> = crate::codec::arg(args, 1)?;
            tool_memory::tool_memory_record_probe(
                &files_dir,
                probe.as_deref(),
                crate::codec::now_millis(),
            );
            Ok(Value::Null)
        }
        "toolMemorySummary" => {
            let files_dir: String = crate::codec::arg(args, 0)?;
            let max_routes: i32 = crate::codec::arg(args, 1)?;
            let max_chars: i32 = crate::codec::arg(args, 2)?;
            let header: String = crate::codec::arg(args, 3)?;
            let has_root: bool = args.get(4).and_then(Value::as_bool).unwrap_or(true);
            Ok(Value::String(tool_memory::tool_memory_summary_for_mode(
                &files_dir, max_routes, max_chars, &header, has_root,
            )))
        }
        "toolMemoryList" => {
            let files_dir: String = crate::codec::arg(args, 0)?;
            let page: i32 = crate::codec::arg(args, 1)?;
            Ok(Value::String(tool_memory::tool_memory_list(
                &files_dir, page,
            )))
        }
        "toolMemoryCount" => {
            let files_dir: String = crate::codec::arg(args, 0)?;
            Ok(Value::from(tool_memory::tool_memory_count(&files_dir)))
        }
        "toolMemoryClear" => {
            let files_dir: String = crate::codec::arg(args, 0)?;
            tool_memory::tool_memory_clear(&files_dir);
            Ok(Value::Null)
        }

        // --- skills.rs ---
        "skillsParseCatalog" => {
            let tsv: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                skills::skills_parse_catalog(&tsv).to_string(),
            ))
        }
        "skillsListPage" => {
            let s: String = crate::codec::arg(args, 0)?;
            let page: i32 = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                skills::skills_list_page(&s, page).to_string(),
            ))
        }
        "skillsRankForTask" => {
            let s: String = crate::codec::arg(args, 0)?;
            let task: Option<String> = crate::codec::arg(args, 1)?;
            let boosts: bool = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                skills::skills_rank_for_task(&s, task.as_deref(), boosts).to_string(),
            ))
        }
        "skillsRankForTaskWithIntent" => {
            let s: String = crate::codec::arg(args, 0)?;
            let task: Option<String> = crate::codec::arg(args, 1)?;
            let boosts: bool = crate::codec::arg(args, 2)?;
            let intent: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(
                skills::skills_rank_for_task_with_intent(
                    &s,
                    task.as_deref(),
                    boosts,
                    intent.as_deref(),
                )
                .to_string(),
            ))
        }
        "skillsSelectedIds" => {
            let s: String = crate::codec::arg(args, 0)?;
            let task: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                skills::skills_selected_ids(&s, task.as_deref()).to_string(),
            ))
        }
        "skillsSelectedIdsForIntent" => {
            let s: String = crate::codec::arg(args, 0)?;
            let task: Option<String> = crate::codec::arg(args, 1)?;
            let intent: Option<String> = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                skills::skills_selected_ids_for_intent(&s, task.as_deref(), intent.as_deref())
                    .to_string(),
            ))
        }
        "skillsFormatContext" => {
            let ranked: String = crate::codec::arg(args, 0)?;
            let guides: String = crate::codec::arg(args, 1)?;
            let fallback: Option<String> = crate::codec::arg(args, 2)?;
            Ok(Value::String(skills::skills_format_context(
                &ranked,
                &guides,
                fallback.as_deref().unwrap_or(""),
            )))
        }

        // --- prompt.rs ---
        "promptBuildWithCaps" => {
            let base: String = crate::codec::arg(args, 0)?;
            let wd: Option<String> = crate::codec::arg(args, 1)?;
            let probe: Option<String> = crate::codec::arg(args, 2)?;
            let facts: Option<String> = crate::codec::arg(args, 3)?;
            let policy: Option<String> = crate::codec::arg(args, 4)?;
            let learnings: Option<String> = crate::codec::arg(args, 5)?;
            let skills_txt: Option<String> = crate::codec::arg(args, 6)?;
            let known: Option<String> = crate::codec::arg(args, 7)?;
            let user_pref: Option<String> = crate::codec::arg(args, 8)?;
            let compact: bool = crate::codec::arg(args, 9)?;
            Ok(Value::String(prompt::prompt_build_with_caps(
                &base,
                wd.as_deref(),
                probe.as_deref(),
                facts.as_deref(),
                policy.as_deref(),
                learnings.as_deref(),
                skills_txt.as_deref(),
                known.as_deref(),
                user_pref.as_deref(),
                compact,
            )))
        }
        "promptBuildLocalChat" => {
            let user_pref: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(prompt::prompt_build_local_chat(
                user_pref.as_deref(),
            )))
        }
        "promptBuildKnowledgeQa" => {
            let user_pref: Option<String> = crate::codec::arg(args, 0)?;
            let compact: bool = crate::codec::arg(args, 1)?;
            Ok(Value::String(prompt::prompt_build_knowledge_qa(
                user_pref.as_deref(),
                compact,
            )))
        }
        "promptBuildLocalCoding" => {
            let user_pref: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(prompt::prompt_build_local_coding(
                user_pref.as_deref(),
            )))
        }
        "promptBuildLocalFencedAgent" => {
            let wd: Option<String> = crate::codec::arg(args, 0)?;
            let root: bool = crate::codec::arg(args, 1)?;
            let a11y: bool = crate::codec::arg(args, 2)?;
            let ui: bool = crate::codec::arg(args, 3)?;
            let inspect: bool = crate::codec::arg(args, 4)?;
            let policy: Option<String> = crate::codec::arg(args, 5)?;
            let facts: Option<String> = crate::codec::arg(args, 6)?;
            let known: Option<String> = crate::codec::arg(args, 7)?;
            let user_pref: Option<String> = crate::codec::arg(args, 8)?;
            Ok(Value::String(prompt::prompt_build_local_fenced_agent(
                wd.as_deref(),
                root,
                a11y,
                ui,
                inspect,
                policy.as_deref(),
                facts.as_deref(),
                known.as_deref(),
                user_pref.as_deref(),
            )))
        }
        "promptBuildLocalNativeAgent" => {
            let soul: String = crate::codec::arg(args, 0)?;
            let wd: Option<String> = crate::codec::arg(args, 1)?;
            let root: bool = crate::codec::arg(args, 2)?;
            let a11y: bool = crate::codec::arg(args, 3)?;
            let probe: Option<String> = crate::codec::arg(args, 4)?;
            let facts: Option<String> = crate::codec::arg(args, 5)?;
            let policy: Option<String> = crate::codec::arg(args, 6)?;
            let learnings: Option<String> = crate::codec::arg(args, 7)?;
            let skills_txt: Option<String> = crate::codec::arg(args, 8)?;
            let known: Option<String> = crate::codec::arg(args, 9)?;
            let user_pref: Option<String> = crate::codec::arg(args, 10)?;
            Ok(Value::String(prompt::prompt_build_local_native_agent(
                &soul,
                wd.as_deref(),
                root,
                a11y,
                probe.as_deref(),
                facts.as_deref(),
                policy.as_deref(),
                learnings.as_deref(),
                skills_txt.as_deref(),
                known.as_deref(),
                user_pref.as_deref(),
            )))
        }
        "promptBuildCrossSessionRecall" => {
            let sessions: String = crate::codec::arg(args, 0)?;
            let exclude: Option<String> = crate::codec::arg(args, 1)?;
            let query: Option<String> = crate::codec::arg(args, 2)?;
            let max_chars: i32 = crate::codec::arg(args, 3)?;
            Ok(Value::String(prompt::prompt_build_cross_session_recall(
                &sessions,
                exclude.as_deref(),
                query.as_deref(),
                max_chars,
            )))
        }

        // --- branch.rs ---
        "branchBeforeEditedUser" => {
            let bubbles: String = crate::codec::arg(args, 0)?;
            let idx: i32 = crate::codec::arg(args, 1)?;
            let expected: Option<String> = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                branch::branch_before_edited_user(&bubbles, idx, expected.as_deref()).to_string(),
            ))
        }
        "branchRecordVariant" => {
            let bubble: String = crate::codec::arg(args, 0)?;
            let new_text: Option<String> = crate::codec::arg(args, 1)?;
            let new_reasoning: Option<String> = crate::codec::arg(args, 2)?;
            let thinking_ms: i64 = crate::codec::arg(args, 3)?;
            let model: Option<String> = crate::codec::arg(args, 4)?;
            Ok(Value::String(
                branch::branch_record_variant(
                    &bubble,
                    new_text.as_deref(),
                    new_reasoning.as_deref(),
                    thinking_ms,
                    model.as_deref(),
                    crate::codec::now_millis(),
                )
                .to_string(),
            ))
        }
        "branchSelectVariant" => {
            let bubble: String = crate::codec::arg(args, 0)?;
            let idx: i32 = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                branch::branch_select_variant(&bubble, idx).to_string(),
            ))
        }
        "branchVariantCount" => {
            let bubble: String = crate::codec::arg(args, 0)?;
            Ok(Value::from(branch::branch_variant_count(&bubble)))
        }
        "branchActiveVariantIndex" => {
            let bubble: String = crate::codec::arg(args, 0)?;
            Ok(Value::from(branch::branch_active_variant_index(&bubble)))
        }
        "branchForkPrefix" => {
            let bubbles: String = crate::codec::arg(args, 0)?;
            let end_idx: i32 = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                branch::branch_fork_prefix(&bubbles, end_idx).to_string(),
            ))
        }
        "branchUserTurnHasResponse" => {
            let bubbles: String = crate::codec::arg(args, 0)?;
            let user_idx: i32 = crate::codec::arg(args, 1)?;
            Ok(Value::Bool(branch::branch_user_turn_has_response(
                &bubbles, user_idx,
            )))
        }
        "branchPlanUndo" => {
            let bubbles: String = crate::codec::arg(args, 0)?;
            let target_idx: i32 = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                branch::branch_plan_undo(&bubbles, target_idx).to_string(),
            ))
        }
        "branchApplyUndo" => {
            let bubbles: String = crate::codec::arg(args, 0)?;
            let turn_user_idx: i32 = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                branch::branch_apply_undo(&bubbles, turn_user_idx).to_string(),
            ))
        }
        "branchClearUndoSnapshots" => {
            let bubbles: String = crate::codec::arg(args, 0)?;
            let turn_user_idx: i32 = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                branch::branch_clear_undo_snapshots(&bubbles, turn_user_idx).to_string(),
            ))
        }

        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn temp_dir(tag: &str) -> std::path::PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let d = std::env::temp_dir().join(format!("agent_domain_{tag}_{nanos}"));
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn tools_validation_and_contract() {
        let defs = tools::tools_definitions("github.com");
        let arr = defs.as_array().unwrap();
        assert!(arr.len() >= 26);
        assert!(arr.iter().any(|item| {
            item.get("function")
                .and_then(|f| f.get("name"))
                .and_then(Value::as_str)
                == Some("take_screenshot")
        }));
        assert_eq!(
            tools::tools_effect_class(Some("take_screenshot"), None),
            "READ_ONLY"
        );
        let contract = tools::tools_contract_for(Some("take_screenshot"), None);
        assert_eq!(contract["source"], "android-accessibility-screenshot");
        let inspect_no_ui = tools::tools_definitions_for(
            "github.com",
            &tools::ToolScope {
                subset: "INSPECT",
                include_ui: false,
                include_inspect: true,
                agent_mode: "EXECUTE",
                allow_subagent: true,
                enable_teamwork: false,
                enable_fast_ui: false,
            },
        );
        assert!(!inspect_no_ui.as_array().unwrap().iter().any(|item| {
            item.get("function")
                .and_then(|f| f.get("name"))
                .and_then(Value::as_str)
                == Some("take_screenshot")
        }));
        let inspect_with_ui = tools::tools_definitions_for(
            "github.com",
            &tools::ToolScope {
                subset: "INSPECT",
                include_ui: true,
                include_inspect: true,
                agent_mode: "EXECUTE",
                allow_subagent: true,
                enable_teamwork: false,
                enable_fast_ui: false,
            },
        );
        assert!(inspect_with_ui.as_array().unwrap().iter().any(|item| {
            item.get("function")
                .and_then(|f| f.get("name"))
                .and_then(Value::as_str)
                == Some("take_screenshot")
        }));

        let invalid = tools::tools_validate_arguments(
            "github.com",
            r#"{"type":"function","function":{"name":"update_plan","arguments":"{\"steps\":\"bad\"}"}}"#,
        );
        assert_eq!(invalid["ok"], false);
        assert!(
            invalid["error"]
                .as_str()
                .unwrap()
                .contains("Invalid array argument")
        );

        let helper_err = tools::tools_validate_arguments(
            "github.com",
            r#"{"type":"function","function":{"name":"agent_tool_resolve","arguments":"{\"name\":\"baksmali\"}"}}"#,
        );
        assert_eq!(helper_err["ok"], false);
        assert!(
            helper_err["error"].as_str().unwrap().contains("run_shell"),
            "expected run_shell redirect for shell helper, got: {helper_err}"
        );
        let search_err = tools::tools_validate_arguments(
            "github.com",
            r#"{"type":"function","function":{"name":"agent_tool_pkg_search","arguments":"{\"query\":\"jadx\"}"}}"#,
        );
        assert_eq!(search_err["ok"], false);
        assert!(search_err["error"].as_str().unwrap().contains("run_shell"));

        let key = tools::tools_idempotency_key(Some("run_shell"), Some("id"));
        assert!(key.starts_with("idemp_run_shell_"));
        assert_eq!(
            tools::tools_idempotency_key(Some("observe_app"), Some("pkg")),
            ""
        );

        let plan_all = tools::tools_definitions_for(
            "github.com",
            &tools::ToolScope {
                subset: "ALL",
                include_ui: true,
                include_inspect: true,
                agent_mode: "PLAN_READONLY",
                allow_subagent: true,
                enable_teamwork: true,
                enable_fast_ui: true,
            },
        );
        let plan_names: std::collections::HashSet<&str> = plan_all
            .as_array()
            .unwrap()
            .iter()
            .filter_map(|item| {
                item.get("function")
                    .and_then(|f| f.get("name"))
                    .and_then(Value::as_str)
            })
            .collect();
        for blocked in [
            "edit_file",
            "write_file",
            "revert_file",
            "act_app",
            "scroll_app",
            "gesture_app",
            "type_text",
            "drive_app_fast",
        ] {
            assert!(
                !plan_names.contains(blocked),
                "unrestricted PLAN_READONLY leaked mutating tool {blocked}"
            );
        }
        for kept in [
            "read_file",
            "glob_files",
            "grep_files",
            "observe_app",
            "take_screenshot",
            "run_shell",
            "delegate_explore",
            "search_reference",
            "read_reference",
        ] {
            assert!(
                plan_names.contains(kept),
                "unrestricted PLAN_READONLY unexpectedly dropped {kept}"
            );
        }
    }

    #[test]
    fn memory_tool_memory_skills_prompt_and_branch() {
        let dir = temp_dir("all");
        let sess_dir = memory::memory_session_dir(dir.to_str().unwrap(), Some("s1"));
        let cp = memory::memory_checkpoint_save(&sess_dir, Some("verified checkpoint"));
        assert_eq!(cp["ok"], true);
        assert_eq!(
            memory::memory_checkpoint_read(&sess_dir),
            "verified checkpoint"
        );

        let bad_learn = memory::memory_validate_learning(Some("maybe this works"));
        assert_eq!(bad_learn["ok"], false);

        tool_memory::tool_memory_record_probe(
            dir.to_str().unwrap(),
            Some("frida=/data/local/tmp/frida-inject"),
            1000,
        );
        assert_eq!(tool_memory::tool_memory_count(dir.to_str().unwrap()), 1);

        tool_memory::tool_memory_record_probe(
            dir.to_str().unwrap(),
            Some("jq=/data/adb/ai-ssistant/tools/bin/jq toybox=/system/bin/toybox"),
            2000,
        );
        let root_sum = tool_memory::tool_memory_summary_for_mode(
            dir.to_str().unwrap(),
            12,
            1800,
            "TOOLS:",
            true,
        );
        assert!(root_sum.contains("/data/adb/ai-ssistant/tools/bin/jq"));
        assert!(root_sum.contains("/system/bin/toybox"));
        let non_root_sum = tool_memory::tool_memory_summary_for_mode(
            dir.to_str().unwrap(),
            12,
            1800,
            "TOOLS:",
            false,
        );
        assert!(!non_root_sum.contains("/data/adb/ai-ssistant/tools/bin/jq"));
        assert!(non_root_sum.contains("/system/bin/toybox"));
        let restored_sum = tool_memory::tool_memory_summary_for_mode(
            dir.to_str().unwrap(),
            12,
            1800,
            "TOOLS:",
            true,
        );
        assert!(restored_sum.contains("/data/adb/ai-ssistant/tools/bin/jq"));

        let cat = skills::skills_parse_catalog(
            "android-ops\tInspect Android apps\tandroid|apk\ntask-triage\tTriage\ttriage\n",
        );
        assert_eq!(cat["ok"], true);
        let sel = skills::skills_selected_ids(&cat["skills"].to_string(), Some("inspect apk"));
        assert_eq!(sel[0], "android-ops");

        let local_chat = prompt::prompt_build_local_chat(None);
        assert!(local_chat.contains("uncensored"));

        let b = json!({"role":"assistant","text":"v1"});
        let rec = branch::branch_record_variant(&b.to_string(), Some("v2"), None, 0, None, 2000);
        assert_eq!(rec["ok"], true);
        assert_eq!(branch::branch_variant_count(&rec["bubble"].to_string()), 2);
        assert_eq!(
            branch::branch_active_variant_index(&rec["bubble"].to_string()),
            1
        );

        let _ = std::fs::remove_dir_all(&dir);
    }
}

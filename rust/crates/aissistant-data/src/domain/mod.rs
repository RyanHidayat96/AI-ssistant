//! Session, plan, model repository, and custom workspace discovery logic.

use serde_json::Value;

pub mod models;
pub mod plan;
pub mod sessions;
pub mod workspace;

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        // --- workspace.rs ---
        "workspaceLoadInstructions" => {
            let wd: Option<String> = crate::codec::arg(args, 0)?;
            let extra: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(workspace::workspace_load_instructions(
                wd.as_deref(),
                extra.as_deref(),
            )))
        }
        "workspaceDiscoverCustomSkills" => {
            let roots: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                workspace::workspace_discover_custom_skills(&roots).to_string(),
            ))
        }
        "workspaceParseSkillFile" => {
            let folder: String = crate::codec::arg(args, 0)?;
            let path: String = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                workspace::workspace_parse_skill_file(&folder, &path).to_string(),
            ))
        }

        // --- plan.rs ---
        "planNormalizeSteps" => {
            let steps: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                plan::plan_normalize_steps(&steps).to_string(),
            ))
        }
        "planApplyToolUpdate" => {
            let p: String = crate::codec::arg(args, 0)?;
            let raw: String = crate::codec::arg(args, 1)?;
            let now: i64 = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                plan::plan_apply_tool_update(&p, &raw, now).to_string(),
            ))
        }
        "planFinalizeTerminal" => {
            let p: String = crate::codec::arg(args, 0)?;
            let now: i64 = crate::codec::arg(args, 1)?;
            let outcome: String = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                plan::plan_finalize_terminal(&p, now, &outcome).to_string(),
            ))
        }
        "planTransitionStep" => {
            let p: String = crate::codec::arg(args, 0)?;
            let op: String = crate::codec::arg(args, 1)?;
            let id: String = crate::codec::arg(args, 2)?;
            let ev: Option<String> = crate::codec::arg(args, 3)?;
            let now: i64 = crate::codec::arg(args, 4)?;
            Ok(Value::String(
                plan::plan_transition_step(&p, &op, &id, ev.as_deref(), now).to_string(),
            ))
        }
        "planIsTerminal" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::Bool(plan::plan_is_terminal(&p)))
        }
        "planHasVerifiedSuccess" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::Bool(plan::plan_has_verified_success(&p)))
        }

        // --- sessions.rs ---
        "sessionReorderPersist" => {
            let sess: String = crate::codec::arg(args, 0)?;
            let cur: String = crate::codec::arg(args, 1)?;
            let title: Option<String> = crate::codec::arg(args, 2)?;
            let now: i64 = crate::codec::arg(args, 3)?;
            Ok(Value::String(
                sessions::session_reorder_persist(&sess, &cur, title.as_deref(), now).to_string(),
            ))
        }
        "sessionDelete" => {
            let sess: String = crate::codec::arg(args, 0)?;
            let cur_id: Option<String> = crate::codec::arg(args, 1)?;
            let del_id: Option<String> = crate::codec::arg(args, 2)?;
            let untitled: String = crate::codec::arg(args, 3)?;
            let fresh_id: String = crate::codec::arg(args, 4)?;
            let now: i64 = crate::codec::arg(args, 5)?;
            Ok(Value::String(
                sessions::session_delete(
                    &sess,
                    cur_id.as_deref(),
                    del_id.as_deref(),
                    &untitled,
                    &fresh_id,
                    now,
                )
                .to_string(),
            ))
        }
        "sessionDeleteMany" => {
            let sess: String = crate::codec::arg(args, 0)?;
            let cur_id: Option<String> = crate::codec::arg(args, 1)?;
            let del_ids_json: String = crate::codec::arg(args, 2)?;
            let untitled: String = crate::codec::arg(args, 3)?;
            let fresh_id: String = crate::codec::arg(args, 4)?;
            let now: i64 = crate::codec::arg(args, 5)?;
            Ok(Value::String(
                sessions::session_delete_many(
                    &sess,
                    cur_id.as_deref(),
                    &del_ids_json,
                    &untitled,
                    &fresh_id,
                    now,
                )
                .to_string(),
            ))
        }
        "sessionFork" => {
            let src: String = crate::codec::arg(args, 0)?;
            let end_idx: i32 = crate::codec::arg(args, 1)?;
            let prefix: Option<String> = crate::codec::arg(args, 2)?;
            let new_id: String = crate::codec::arg(args, 3)?;
            let now: i64 = crate::codec::arg(args, 4)?;
            Ok(Value::String(
                sessions::session_fork(&src, end_idx, prefix.as_deref(), &new_id, now).to_string(),
            ))
        }
        "sessionMigrateLegacy" => {
            let leg: String = crate::codec::arg(args, 0)?;
            let untitled: String = crate::codec::arg(args, 1)?;
            let leg_title: Option<String> = crate::codec::arg(args, 2)?;
            let new_id: String = crate::codec::arg(args, 3)?;
            let now: i64 = crate::codec::arg(args, 4)?;
            Ok(Value::String(
                sessions::session_migrate_legacy(
                    &leg,
                    &untitled,
                    leg_title.as_deref(),
                    &new_id,
                    now,
                )
                .to_string(),
            ))
        }
        "sessionMergeJournal" => {
            let sess: String = crate::codec::arg(args, 0)?;
            let id: String = crate::codec::arg(args, 1)?;
            let log: String = crate::codec::arg(args, 2)?;
            let untitled: String = crate::codec::arg(args, 3)?;
            let recovered: String = crate::codec::arg(args, 4)?;
            let now: i64 = crate::codec::arg(args, 5)?;
            Ok(Value::String(
                sessions::session_merge_journal(&sess, &id, &log, &untitled, &recovered, now)
                    .to_string(),
            ))
        }

        // --- models.rs ---
        "modelIsLocalProvider" => {
            let p: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::Bool(models::model_is_local_provider(p.as_deref())))
        }
        "modelIsLocalModel" => {
            let m: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::Bool(models::model_is_local_model(m.as_deref())))
        }
        "modelFindById" => {
            let rows: String = crate::codec::arg(args, 0)?;
            let id: Option<String> = crate::codec::arg(args, 1)?;
            let found = models::model_find_by_id(&rows, id.as_deref());
            Ok(Value::String(if found.is_null() {
                String::new()
            } else {
                found.to_string()
            }))
        }
        "modelEnsureLocalProvider" => {
            let p: String = crate::codec::arg(args, 0)?;
            let name: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                models::model_ensure_local_provider(&p, name.as_deref()).to_string(),
            ))
        }
        "modelUpsertLocal" => {
            let m: String = crate::codec::arg(args, 0)?;
            let id: Option<String> = crate::codec::arg(args, 1)?;
            let label: Option<String> = crate::codec::arg(args, 2)?;
            let filename: Option<String> = crate::codec::arg(args, 3)?;
            let path: Option<String> = crate::codec::arg(args, 4)?;
            let size: i64 = crate::codec::arg(args, 5)?;
            let ctx: i32 = crate::codec::arg(args, 6)?;
            let threads: i32 = crate::codec::arg(args, 7)?;
            let tools_en: bool = crate::codec::arg(args, 8)?;
            let uncensored: bool = crate::codec::arg(args, 9)?;
            Ok(Value::String(
                models::model_upsert_local(
                    &m,
                    id.as_deref(),
                    label.as_deref(),
                    filename.as_deref(),
                    path.as_deref(),
                    size,
                    ctx,
                    threads,
                    tools_en,
                    uncensored,
                )
                .to_string(),
            ))
        }
        "modelRemove" => {
            let m: String = crate::codec::arg(args, 0)?;
            let id: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                models::model_remove(&m, id.as_deref()).to_string(),
            ))
        }
        "modelFirstEnabled" => {
            let m: String = crate::codec::arg(args, 0)?;
            let p: String = crate::codec::arg(args, 1)?;
            let excl: Option<String> = crate::codec::arg(args, 2)?;
            let found = models::model_first_enabled(&m, &p, excl.as_deref());
            Ok(Value::String(if found.is_null() {
                String::new()
            } else {
                found.to_string()
            }))
        }
        "modelNextEnabledAfter" => {
            let m: String = crate::codec::arg(args, 0)?;
            let p: String = crate::codec::arg(args, 1)?;
            let after: Option<String> = crate::codec::arg(args, 2)?;
            let tried: Option<String> = crate::codec::arg(args, 3)?;
            let found =
                models::model_next_enabled_after(&m, &p, after.as_deref(), tried.as_deref());
            Ok(Value::String(if found.is_null() {
                String::new()
            } else {
                found.to_string()
            }))
        }
        "modelBuildLegacyMigration" => {
            let base: String = crate::codec::arg(args, 0)?;
            let key: String = crate::codec::arg(args, 1)?;
            let name: String = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                models::model_build_legacy_migration(
                    &base,
                    &key,
                    &name,
                    crate::codec::now_millis(),
                )
                .to_string(),
            ))
        }
        "modelSelectCompliantId" => {
            let m: String = crate::codec::arg(args, 0)?;
            let after: Option<String> = crate::codec::arg(args, 1)?;
            let req_prov: Option<String> = crate::codec::arg(args, 2)?;
            let blocked: Option<String> = crate::codec::arg(args, 3)?;
            let tried: Option<String> = crate::codec::arg(args, 4)?;
            let allow_local: bool = crate::codec::arg(args, 5)?;
            Ok(Value::String(models::model_select_compliant_id(
                &m,
                after.as_deref(),
                req_prov.as_deref(),
                blocked.as_deref(),
                tried.as_deref(),
                allow_local,
            )))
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
        let d = std::env::temp_dir().join(format!("data_domain_{tag}_{nanos}"));
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn workspace_and_plan_contracts() {
        let dir = temp_dir("ws");
        std::fs::write(dir.join("AGENTS.md"), "Follow evidence.").unwrap();
        let skill_dir = dir.join("skills").join("my-custom");
        std::fs::create_dir_all(&skill_dir).unwrap();
        std::fs::write(
            skill_dir.join("SKILL.md"),
            "---\nname: my-custom\ndescription: Custom guide\nkeywords: custom,test\n---\n# Guide\nBody",
        )
        .unwrap();

        let inst = workspace::workspace_load_instructions(Some(dir.to_str().unwrap()), None);
        assert!(inst.contains("Follow evidence."));
        let skills = workspace::workspace_discover_custom_skills(
            &serde_json::to_string(&vec![dir.join("skills").to_str().unwrap()]).unwrap(),
        );
        assert_eq!(skills.as_array().unwrap().len(), 1);
        assert_eq!(skills[0]["id"], "my-custom");

        let upd = plan::plan_apply_tool_update(
            r#"{"version":1,"steps":[]}"#,
            r#"[{"id":"s1","text":"Extract APK files","status":"in_progress"},{"id":"s2","text":"Verify output","status":"pending"}]"#,
            1000,
        );
        assert_eq!(upd["ok"], true);
        let fin = plan::plan_finalize_terminal(&upd["plan"].to_string(), 2000, "COMPLETED");
        assert!(!plan::plan_is_terminal(&fin.to_string()));
        let fin2 = plan::plan_transition_step(&fin.to_string(), "skip", "s2", None, 2100);
        assert!(plan::plan_is_terminal(&fin2.to_string()));

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn sessions_and_models_contracts() {
        let reordered = sessions::session_reorder_persist(
            r#"[{"id":"a"},{"id":"b"}]"#,
            r#"{"id":"b","bubbles":[]}"#,
            Some("Updated"),
            500,
        );
        assert_eq!(reordered["sessions"][0]["id"], "b");
        assert_eq!(reordered["sessions"][0]["title"], "Updated");

        assert!(models::model_is_local_provider(Some(
            r#"{"type":"local_gguf"}"#
        )));
        let up = models::model_upsert_local(
            "[]",
            None,
            Some("Gemma"),
            Some("gemma.gguf"),
            Some("/data/gemma.gguf"),
            1024,
            2048,
            4,
            true,
            true,
        );
        assert_eq!(up["models"].as_array().unwrap().len(), 1);
        assert_eq!(up["model"]["uncensored"], true);

        let same_name_diff_prov = serde_json::json!([
            {"id":"m_dahono","providerId":"p_dahono","name":"deepseek-v4.1-flash-1017","enabled":true},
            {"id":"m_9inf","providerId":"p_9inf","name":"deepseek-v4.1-flash-1017","enabled":true},
            {"id":"local_1","providerId":"local-gguf-provider","localPath":"/m.gguf","toolsEnabled":true,"enabled":true}
        ])
        .to_string();
        // Must NEVER jump to 9inferenceP even though the model name is identical.
        assert_eq!(
            models::model_select_compliant_id(
                &same_name_diff_prov,
                Some("m_dahono"),
                Some("p_dahono"),
                None,
                None,
                false,
            ),
            ""
        );
        // Local fallback allowed -> falls back to local_1, still never m_9inf.
        assert_eq!(
            models::model_select_compliant_id(
                &same_name_diff_prov,
                Some("m_dahono"),
                Some("p_dahono"),
                None,
                None,
                true,
            ),
            "local_1"
        );
        // Same-provider alternative model is selected first when present.
        let with_same_prov_alt = serde_json::json!([
            {"id":"m_dahono","providerId":"p_dahono","name":"deepseek-v4.1-flash-1017","enabled":true},
            {"id":"m_9inf","providerId":"p_9inf","name":"deepseek-v4.1-flash-1017","enabled":true},
            {"id":"m_dahono_pro","providerId":"p_dahono","name":"deepseek-v4.1-custom","enabled":true}
        ])
        .to_string();
        assert_eq!(
            models::model_select_compliant_id(
                &with_same_prov_alt,
                Some("m_dahono"),
                Some("p_dahono"),
                None,
                None,
                false,
            ),
            "m_dahono_pro"
        );

        let three = r#"[{"id":"s1"},{"id":"s2"},{"id":"s3"}]"#;
        let del_inactive = sessions::session_delete_many(
            three,
            Some("s1"),
            r#"["s2","s3",""]"#,
            "New chat",
            "fresh_1",
            1000,
        );
        assert_eq!(del_inactive["deleted_count"], 2);
        assert_eq!(del_inactive["next_id"], "s1");
        assert_eq!(del_inactive["created_fresh"], false);
        assert_eq!(del_inactive["sessions"].as_array().unwrap().len(), 1);

        let del_active = sessions::session_delete_many(
            three,
            Some("s1"),
            r#"["s1","s3"]"#,
            "New chat",
            "fresh_2",
            1001,
        );
        assert_eq!(del_active["deleted_count"], 2);
        assert_eq!(del_active["next_id"], "s2");
        assert_eq!(del_active["created_fresh"], false);

        let del_all = sessions::session_delete_many(
            three,
            Some("s1"),
            r#"["s1","s2","s3"]"#,
            "New chat",
            "fresh_3",
            1002,
        );
        assert_eq!(del_all["deleted_count"], 3);
        assert_eq!(del_all["next_id"], "fresh_3");
        assert_eq!(del_all["created_fresh"], true);
        assert_eq!(del_all["sessions"].as_array().unwrap().len(), 1);
    }
}

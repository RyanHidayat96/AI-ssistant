//! Exact Rust port of `AgentTeamBoard.java`.

use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet, VecDeque};
use std::fs;
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

pub const STATUS_OPEN: &str = "OPEN";
pub const STATUS_IN_PROGRESS: &str = "IN_PROGRESS";
pub const STATUS_DONE: &str = "DONE";
pub const STATUS_BLOCKED: &str = "BLOCKED";
pub const STATUS_DELETED: &str = "DELETED";
pub const MAX_TASKS: usize = 64;
pub const MAX_MESSAGES: usize = 64;
const MAX_SUMMARY_CHARS: usize = 3200;
const MAX_BOARDS: usize = 64;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TeamTask {
    pub id: String,
    pub title: String,
    pub description: String,
    pub status: String,
    pub owner: String,
    pub depends_on: Vec<String>,
    pub write_scopes: Vec<String>,
    pub result: String,
    pub version: i32,
    pub updated_at_ms: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TeamMessage {
    pub id: String,
    pub from: String,
    pub to: String,
    pub body: String,
    pub timestamp_ms: i64,
}

struct BoardState {
    board_file: Option<PathBuf>,
    tasks: Vec<(String, TeamTask)>,
    messages: VecDeque<TeamMessage>,
    next_task_seq: i32,
    next_msg_seq: i32,
    tmp_seq: u64,
}

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_millis() as i64)
}

fn normalize_status(raw: &str) -> String {
    let s = raw.trim().to_uppercase();
    if s == STATUS_IN_PROGRESS || s == "INPROGRESS" || s == "RUNNING" {
        STATUS_IN_PROGRESS.to_string()
    } else if s == STATUS_DONE || s == "COMPLETED" {
        STATUS_DONE.to_string()
    } else if s == STATUS_BLOCKED || s == "FAILED" {
        STATUS_BLOCKED.to_string()
    } else if s == STATUS_DELETED {
        STATUS_DELETED.to_string()
    } else {
        STATUS_OPEN.to_string()
    }
}

fn clean_deps_list(raw: Option<Vec<String>>) -> Vec<String> {
    let mut deps = Vec::new();
    if let Some(list) = raw {
        for dep in list {
            let clean = dep.trim().to_string();
            if !clean.is_empty() {
                deps.push(clean);
            }
        }
    }
    deps
}

fn normalize_write_scopes(raw: Option<Vec<String>>) -> Vec<String> {
    let mut seen = Vec::new();
    if let Some(list) = raw {
        for entry in list {
            let mut s = entry.trim().replace('\\', "/");
            while let Some(rest) = s.strip_prefix("./") {
                s = rest.to_string();
            }
            while s.ends_with('/') && s.len() > 1 {
                s.pop();
            }
            if !s.is_empty() && !seen.contains(&s) {
                seen.push(s);
            }
        }
    }
    seen
}

fn scopes_overlap(left: &str, right: &str) -> bool {
    if left == right || left == "/" || right == "/" {
        return true;
    }
    left.starts_with(&format!("{right}/")) || right.starts_with(&format!("{left}/"))
}

fn cap_utf16_with_suffix(res: &str, cap: usize, suffix: &str) -> String {
    if res.encode_utf16().count() <= cap {
        return res.to_string();
    }
    let mut cnt = 0usize;
    let mut end = 0usize;
    for (idx, ch) in res.char_indices() {
        let w = ch.len_utf16();
        if cnt + w > cap {
            break;
        }
        cnt += w;
        end = idx + ch.len_utf8();
    }
    format!("{}{suffix}", &res[..end])
}

fn op_err(msg: String, task: Option<&TeamTask>) -> String {
    json!({
        "ok": false,
        "message": msg,
        "task": task
    })
    .to_string()
}

fn op_ok(msg: String, task: &TeamTask) -> String {
    json!({
        "ok": true,
        "message": msg,
        "task": task
    })
    .to_string()
}

impl BoardState {
    fn new(work_dir: Option<&str>) -> Self {
        let board_file = work_dir
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(|wd| PathBuf::from(wd).join(".team").join("board.json"));
        let mut state = Self {
            board_file,
            tasks: Vec::new(),
            messages: VecDeque::new(),
            next_task_seq: 1,
            next_msg_seq: 1,
            tmp_seq: 1,
        };
        state.load_from_disk();
        state
    }

    fn get_task_ref(&self, id: &str) -> Option<&TeamTask> {
        self.tasks.iter().find(|(k, _)| k == id).map(|(_, v)| v)
    }

    fn put_task(&mut self, task: TeamTask) {
        if let Some((_, slot)) = self.tasks.iter_mut().find(|(k, _)| k == &task.id) {
            *slot = task;
        } else {
            self.tasks.push((task.id.clone(), task));
        }
    }

    fn load_from_disk(&mut self) {
        let Some(ref path) = self.board_file else {
            return;
        };
        if !path.is_file() {
            return;
        }
        let Ok(raw) = fs::read_to_string(path) else {
            return;
        };
        let Ok(root) = serde_json::from_str::<Value>(&raw) else {
            return;
        };
        self.next_task_seq = root
            .get("next_task_seq")
            .and_then(Value::as_i64)
            .unwrap_or(1)
            .max(1) as i32;
        self.next_msg_seq = root
            .get("next_msg_seq")
            .and_then(Value::as_i64)
            .unwrap_or(1)
            .max(1) as i32;

        if let Some(t_arr) = root.get("tasks").and_then(Value::as_array) {
            for item in t_arr {
                let id = item
                    .get("id")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_string();
                if id.is_empty() {
                    continue;
                }
                let deps: Vec<String> = item
                    .get("depends_on")
                    .and_then(Value::as_array)
                    .map(|a| {
                        a.iter()
                            .filter_map(Value::as_str)
                            .map(str::trim)
                            .filter(|s| !s.is_empty())
                            .map(str::to_string)
                            .collect()
                    })
                    .unwrap_or_default();
                let scopes_raw: Vec<String> = item
                    .get("write_scopes")
                    .and_then(Value::as_array)
                    .map(|a| {
                        a.iter()
                            .filter_map(Value::as_str)
                            .map(str::trim)
                            .filter(|s| !s.is_empty())
                            .map(str::to_string)
                            .collect()
                    })
                    .unwrap_or_default();
                let task = TeamTask {
                    id,
                    title: item
                        .get("title")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string(),
                    description: item
                        .get("description")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string(),
                    status: normalize_status(
                        item.get("status")
                            .and_then(Value::as_str)
                            .unwrap_or(STATUS_OPEN),
                    ),
                    owner: item
                        .get("owner")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string(),
                    depends_on: deps,
                    write_scopes: normalize_write_scopes(Some(scopes_raw)),
                    result: item
                        .get("result")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string(),
                    version: item
                        .get("version")
                        .and_then(Value::as_i64)
                        .unwrap_or(1)
                        .max(1) as i32,
                    updated_at_ms: item
                        .get("updated_at_ms")
                        .and_then(Value::as_i64)
                        .unwrap_or(0),
                };
                self.put_task(task);
            }
        }
        if let Some(m_arr) = root.get("messages").and_then(Value::as_array) {
            for item in m_arr {
                let msg = TeamMessage {
                    id: item
                        .get("id")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string(),
                    from: item
                        .get("from")
                        .and_then(Value::as_str)
                        .unwrap_or("coordinator")
                        .to_string(),
                    to: item
                        .get("to")
                        .and_then(Value::as_str)
                        .unwrap_or("all")
                        .to_string(),
                    body: item
                        .get("body")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string(),
                    timestamp_ms: item
                        .get("timestamp_ms")
                        .and_then(Value::as_i64)
                        .unwrap_or(0),
                };
                self.messages.push_back(msg);
            }
        }
    }

    fn save_to_disk(&mut self) {
        let Some(ref path) = self.board_file else {
            return;
        };
        if let Some(parent) = path.parent()
            && !parent.exists()
            && fs::create_dir_all(parent).is_err()
        {
            return;
        }
        let tasks_val: Vec<&TeamTask> = self.tasks.iter().map(|(_, t)| t).collect();
        let msgs_val: Vec<&TeamMessage> = self.messages.iter().collect();
        let root = json!({
            "next_task_seq": self.next_task_seq,
            "next_msg_seq": self.next_msg_seq,
            "tasks": tasks_val,
            "messages": msgs_val
        });
        let Ok(bytes) = serde_json::to_vec_pretty(&root) else {
            return;
        };
        let seq = self.tmp_seq;
        self.tmp_seq += 1;
        let tmp_path = path
            .parent()
            .map(|p| p.join(format!("board.json.{}_{seq}.tmp", std::process::id())))
            .unwrap_or_else(|| PathBuf::from(format!("board.json.{seq}.tmp")));

        if fs::write(&tmp_path, &bytes).is_ok() && fs::rename(&tmp_path, path).is_err() {
            if path.exists() {
                let _ = fs::remove_file(path);
            }
            let _ = fs::rename(&tmp_path, path);
        }
        if tmp_path.exists() {
            let _ = fs::remove_file(&tmp_path);
        }
    }

    fn validate_task_graph(&self, candidate: &TeamTask) -> String {
        let mut view: Vec<(String, TeamTask)> = self.tasks.clone();
        if let Some((_, slot)) = view.iter_mut().find(|(k, _)| k == &candidate.id) {
            *slot = candidate.clone();
        } else {
            view.push((candidate.id.clone(), candidate.clone()));
        }

        let by_id: HashMap<&str, &TeamTask> = view.iter().map(|(k, v)| (k.as_str(), v)).collect();

        for (_, task) in &view {
            if task.status == STATUS_DELETED {
                continue;
            }
            let mut seen = HashSet::new();
            for blocker_id in &task.depends_on {
                if blocker_id == &task.id {
                    return format!(
                        "TEAM_TASK_DEPENDENCY_CYCLE: task {} cannot depend on itself",
                        task.id
                    );
                }
                if !seen.insert(blocker_id.as_str()) {
                    return format!(
                        "TEAM_INVALID_ARGUMENT: task {} repeats dependency {}",
                        task.id, blocker_id
                    );
                }
                let Some(blocker) = by_id.get(blocker_id.as_str()) else {
                    return format!(
                        "TEAM_TASK_NOT_FOUND: blocker task '{}' for {} is missing or deleted",
                        blocker_id, task.id
                    );
                };
                if blocker.status == STATUS_DELETED {
                    return format!(
                        "TEAM_TASK_NOT_FOUND: blocker task '{}' for {} is missing or deleted",
                        blocker_id, task.id
                    );
                }
            }
        }

        let mut visiting = HashSet::new();
        let mut visited = HashSet::new();
        for (id, _) in &view {
            let err = detect_cycle_dfs(id.as_str(), &by_id, &mut visiting, &mut visited);
            if !err.is_empty() {
                return err;
            }
        }
        String::new()
    }

    fn unsatisfied_dependencies(&self, task: &TeamTask) -> String {
        if task.depends_on.is_empty() {
            return String::new();
        }
        let mut pending = Vec::new();
        for dep_id in &task.depends_on {
            match self.get_task_ref(dep_id) {
                Some(dep) if dep.status == STATUS_DONE => {}
                _ => pending.push(dep_id.clone()),
            }
        }
        if pending.is_empty() {
            String::new()
        } else {
            format!(
                "DEPENDENCY_BLOCKED: {} waiting on unfinished task(s): {}",
                task.id,
                pending.join(", ")
            )
        }
    }

    fn write_scope_warnings(&self, task: &TeamTask) -> Vec<String> {
        if task.write_scopes.is_empty()
            || task.status == STATUS_DELETED
            || task.status == STATUS_DONE
        {
            return Vec::new();
        }
        let mut warnings = Vec::new();
        for (_, other) in &self.tasks {
            if other.id == task.id || other.status != STATUS_IN_PROGRESS {
                continue;
            }
            for left in &task.write_scopes {
                for right in &other.write_scopes {
                    if scopes_overlap(left, right) {
                        let msg = format!(
                            "write scopes overlap with {}{}",
                            other.id,
                            if other.owner.is_empty() {
                                String::new()
                            } else {
                                format!(" ({})", other.owner)
                            }
                        );
                        if !warnings.contains(&msg) {
                            warnings.push(msg);
                        }
                    }
                }
            }
        }
        warnings
    }

    fn create_task(
        &mut self,
        title: Option<&str>,
        description: Option<&str>,
        depends_on: Option<Vec<String>>,
        write_scopes: Option<Vec<String>>,
    ) -> String {
        let clean_title = title.unwrap_or("").trim().to_string();
        if clean_title.is_empty() {
            return op_err("TEAM_INVALID_ARGUMENT: title is required".to_string(), None);
        }
        let active_count = self
            .tasks
            .iter()
            .filter(|(_, t)| t.status != STATUS_DELETED)
            .count();
        if active_count >= MAX_TASKS {
            return op_err(
                format!("TEAM_TASK_LIMIT: max {MAX_TASKS} active tasks reached"),
                None,
            );
        }
        let clean_desc = description.unwrap_or("").trim().to_string();
        let deps = clean_deps_list(depends_on);
        let scopes = normalize_write_scopes(write_scopes);

        let mut id = format!("t{}", self.next_task_seq);
        let mut seq = self.next_task_seq + 1;
        while self.get_task_ref(&id).is_some() {
            id = format!("t{seq}");
            seq += 1;
        }
        let created = TeamTask {
            id: id.clone(),
            title: clean_title.clone(),
            description: clean_desc,
            status: STATUS_OPEN.to_string(),
            owner: String::new(),
            depends_on: deps,
            write_scopes: scopes,
            result: String::new(),
            version: 1,
            updated_at_ms: now_ms(),
        };
        let dag_err = self.validate_task_graph(&created);
        if !dag_err.is_empty() {
            return op_err(dag_err, None);
        }
        self.next_task_seq = seq;
        self.put_task(created.clone());
        self.save_to_disk();
        let warnings = self.write_scope_warnings(&created);
        let msg = if warnings.is_empty() {
            format!("Created task {id} (v1): {clean_title}")
        } else {
            format!(
                "Created task {id} (v1): {clean_title} [WARNINGS: {}]",
                warnings.join("; ")
            )
        };
        op_ok(msg, &created)
    }

    fn update_task(
        &mut self,
        task_id: Option<&str>,
        owner: Option<&str>,
        status: Option<&str>,
        result: Option<&str>,
        expected_version: i32,
    ) -> String {
        let id = task_id.unwrap_or("").trim().to_string();
        if id.is_empty() {
            return op_err(
                "TEAM_INVALID_ARGUMENT: task_id is required".to_string(),
                None,
            );
        }
        let Some(existing) = self.get_task_ref(&id).cloned() else {
            return op_err(format!("TEAM_TASK_NOT_FOUND: {id}"), None);
        };
        if existing.status == STATUS_DELETED {
            return op_err(
                format!("TEAM_TASK_DELETED: task {id} is deleted"),
                Some(&existing),
            );
        }
        if expected_version >= 0 && existing.version != expected_version {
            return op_err(
                format!(
                    "CAS_CONFLICT on {id}: expected v{expected_version} but current is v{}",
                    existing.version
                ),
                Some(&existing),
            );
        }
        let next_status = normalize_status(status.unwrap_or(""));
        let trimmed_owner = owner.unwrap_or("").trim();
        let next_owner = if trimmed_owner.is_empty() {
            existing.owner.clone()
        } else {
            trimmed_owner.to_string()
        };
        if next_status == STATUS_IN_PROGRESS {
            if !existing.owner.is_empty()
                && !next_owner.is_empty()
                && existing.owner != next_owner
                && existing.status == STATUS_IN_PROGRESS
            {
                return op_err(
                    format!(
                        "CAS_CONFLICT: task {id} already owned by '{}'",
                        existing.owner
                    ),
                    Some(&existing),
                );
            }
            let blocked_reason = self.unsatisfied_dependencies(&existing);
            if !blocked_reason.is_empty() {
                return op_err(blocked_reason, Some(&existing));
            }
        }
        let next_result = match result {
            Some(r) => cap_utf16_with_suffix(r.trim(), 1600, "... [truncated]"),
            None => existing.result.clone(),
        };
        let updated = TeamTask {
            id: existing.id.clone(),
            title: existing.title.clone(),
            description: existing.description.clone(),
            status: next_status,
            owner: next_owner,
            depends_on: existing.depends_on.clone(),
            write_scopes: existing.write_scopes.clone(),
            result: next_result,
            version: existing.version + 1,
            updated_at_ms: now_ms(),
        };
        self.put_task(updated.clone());
        self.save_to_disk();
        let warnings = self.write_scope_warnings(&updated);
        let warn_suffix = if warnings.is_empty() {
            String::new()
        } else {
            format!(" [WARNINGS: {}]", warnings.join("; "))
        };
        let msg = format!(
            "Updated {id} -> {} (owner={}, v{}){warn_suffix}",
            updated.status, updated.owner, updated.version
        );
        op_ok(msg, &updated)
    }

    fn apply_action(&mut self, payload: &Value) -> String {
        let id = payload
            .get("taskId")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();
        if id.is_empty() {
            return op_err(
                "TEAM_INVALID_ARGUMENT: task_id is required".to_string(),
                None,
            );
        }
        let act = payload
            .get("action")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_lowercase();
        if act.is_empty() {
            return op_err(
                "TEAM_INVALID_ARGUMENT: action is required".to_string(),
                None,
            );
        }
        let Some(existing) = self.get_task_ref(&id).cloned() else {
            return op_err(format!("TEAM_TASK_NOT_FOUND: {id}"), None);
        };
        if existing.status == STATUS_DELETED {
            return op_err(
                format!("TEAM_TASK_DELETED: task {id} is deleted"),
                Some(&existing),
            );
        }
        let expected_version = payload
            .get("expectedVersion")
            .and_then(Value::as_i64)
            .unwrap_or(-1) as i32;
        if expected_version >= 0 && existing.version != expected_version {
            return op_err(
                format!(
                    "CAS_CONFLICT on {id}: expected v{expected_version} but current is v{}",
                    existing.version
                ),
                Some(&existing),
            );
        }
        let caller = payload
            .get("caller")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();
        let is_lead = payload
            .get("isLead")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        let is_owner = !caller.is_empty() && caller.eq_ignore_ascii_case(&existing.owner);

        let target_owner = payload
            .get("targetOwner")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim();
        let opt_title = payload
            .get("title")
            .filter(|v| !v.is_null())
            .and_then(Value::as_str);
        let opt_desc = payload
            .get("description")
            .filter(|v| !v.is_null())
            .and_then(Value::as_str);
        let opt_deps: Option<Vec<String>> = payload
            .get("dependsOn")
            .filter(|v| !v.is_null())
            .and_then(Value::as_array)
            .map(|a| {
                a.iter()
                    .filter_map(Value::as_str)
                    .map(str::to_string)
                    .collect()
            });
        let opt_scopes: Option<Vec<String>> = payload
            .get("writeScopes")
            .filter(|v| !v.is_null())
            .and_then(Value::as_array)
            .map(|a| {
                a.iter()
                    .filter_map(Value::as_str)
                    .map(str::to_string)
                    .collect()
            });
        let opt_result = payload
            .get("result")
            .filter(|v| !v.is_null())
            .and_then(Value::as_str);

        let mut next_title = existing.title.clone();
        let mut next_desc = existing.description.clone();
        let mut next_status = existing.status.clone();
        let mut next_owner = existing.owner.clone();
        let mut next_deps = existing.depends_on.clone();
        let mut next_scopes = existing.write_scopes.clone();
        let mut next_result = existing.result.clone();

        match act.as_str() {
            "claim" => {
                let claim_owner = if caller.is_empty() {
                    target_owner.to_string()
                } else {
                    caller
                };
                if claim_owner.is_empty() {
                    return op_err(
                        "TEAM_INVALID_ARGUMENT: owner is required to claim".to_string(),
                        Some(&existing),
                    );
                }
                if !existing.owner.is_empty() && !existing.owner.eq_ignore_ascii_case(&claim_owner)
                {
                    return op_err(
                        format!(
                            "CAS_CONFLICT: task {id} already owned by '{}' (v{})",
                            existing.owner, existing.version
                        ),
                        Some(&existing),
                    );
                }
                if existing.status != STATUS_OPEN {
                    if existing.status == STATUS_DONE {
                        return op_err(
                            format!("Task {id} is already DONE by {}", existing.owner),
                            Some(&existing),
                        );
                    }
                    return op_err(
                        format!("TEAM_TASK_BLOCKED: task {id} is {}", existing.status),
                        Some(&existing),
                    );
                }
                let blocked = self.unsatisfied_dependencies(&existing);
                if !blocked.is_empty() {
                    return op_err(blocked, Some(&existing));
                }
                next_status = STATUS_IN_PROGRESS.to_string();
                next_owner = claim_owner;
            }
            "release" => {
                if !is_lead && !is_owner {
                    return op_err(
                        format!(
                            "TEAM_TASK_UNAUTHORIZED: only owner or coordinator can release {id}"
                        ),
                        Some(&existing),
                    );
                }
                if existing.status != STATUS_IN_PROGRESS {
                    return op_err(
                        "TEAM_TASK_INVALID_TRANSITION: only IN_PROGRESS task can be released"
                            .to_string(),
                        Some(&existing),
                    );
                }
                next_status = STATUS_OPEN.to_string();
                next_owner.clear();
            }
            "edit" => {
                if !is_lead && !is_owner {
                    return op_err(
                        format!("TEAM_TASK_UNAUTHORIZED: only owner or coordinator can edit {id}"),
                        Some(&existing),
                    );
                }
                if opt_title.is_none()
                    && opt_desc.is_none()
                    && opt_scopes.is_none()
                    && opt_result.is_none()
                {
                    return op_err(
                        "TEAM_INVALID_ARGUMENT: edit requires title, description, write_scopes, or result"
                            .to_string(),
                        Some(&existing),
                    );
                }
                if let Some(t) = opt_title
                    && !t.trim().is_empty()
                {
                    next_title = t.trim().to_string();
                }
                if let Some(d) = opt_desc {
                    next_desc = d.trim().to_string();
                }
                if let Some(sc) = opt_scopes {
                    next_scopes = normalize_write_scopes(Some(sc));
                }
                if let Some(r) = opt_result {
                    next_result = cap_utf16_with_suffix(r.trim(), 1600, "... [truncated]");
                }
            }
            "set_dependencies" => {
                if !is_lead && !is_owner {
                    return op_err(
                        format!(
                            "TEAM_TASK_UNAUTHORIZED: only owner or coordinator can set dependencies on {id}"
                        ),
                        Some(&existing),
                    );
                }
                let Some(deps) = opt_deps else {
                    return op_err(
                        "TEAM_INVALID_ARGUMENT: set_dependencies requires depends_on".to_string(),
                        Some(&existing),
                    );
                };
                next_deps = clean_deps_list(Some(deps));
            }
            "complete" => {
                if !is_lead && !is_owner {
                    return op_err(
                        format!(
                            "TEAM_TASK_UNAUTHORIZED: only owner or coordinator can complete {id}"
                        ),
                        Some(&existing),
                    );
                }
                if existing.status != STATUS_IN_PROGRESS {
                    return op_err(
                        "TEAM_TASK_INVALID_TRANSITION: only IN_PROGRESS task can complete"
                            .to_string(),
                        Some(&existing),
                    );
                }
                next_status = STATUS_DONE.to_string();
                if let Some(r) = opt_result {
                    next_result = cap_utf16_with_suffix(r.trim(), 1600, "... [truncated]");
                }
            }
            "reopen" => {
                if !is_lead && !is_owner {
                    return op_err(
                        format!(
                            "TEAM_TASK_UNAUTHORIZED: only owner or coordinator can reopen {id}"
                        ),
                        Some(&existing),
                    );
                }
                if existing.status != STATUS_DONE {
                    return op_err(
                        "TEAM_TASK_INVALID_TRANSITION: only DONE task can reopen".to_string(),
                        Some(&existing),
                    );
                }
                next_status = STATUS_OPEN.to_string();
                next_owner.clear();
            }
            "reassign" => {
                if !is_lead {
                    return op_err(
                        "TEAM_LEAD_REQUIRED: only coordinator can reassign tasks".to_string(),
                        Some(&existing),
                    );
                }
                if existing.status != STATUS_OPEN && existing.status != STATUS_IN_PROGRESS {
                    return op_err(
                        "TEAM_TASK_INVALID_TRANSITION: only OPEN or IN_PROGRESS task can be reassigned"
                            .to_string(),
                        Some(&existing),
                    );
                }
                if target_owner.is_empty() {
                    next_status = STATUS_OPEN.to_string();
                    next_owner.clear();
                } else {
                    let blocked = self.unsatisfied_dependencies(&existing);
                    if !blocked.is_empty() {
                        return op_err(blocked, Some(&existing));
                    }
                    next_status = STATUS_IN_PROGRESS.to_string();
                    next_owner = target_owner.to_string();
                }
            }
            "delete" => {
                if !is_lead && !is_owner {
                    return op_err(
                        format!(
                            "TEAM_TASK_UNAUTHORIZED: only owner or coordinator can delete {id}"
                        ),
                        Some(&existing),
                    );
                }
                for (_, other) in &self.tasks {
                    if other.status != STATUS_DELETED
                        && other.id != id
                        && other.depends_on.contains(&id)
                    {
                        return op_err(
                            format!(
                                "TEAM_TASK_HAS_DEPENDENTS: task {id} still blocks {}",
                                other.id
                            ),
                            Some(&existing),
                        );
                    }
                }
                next_status = STATUS_DELETED.to_string();
            }
            _ => {
                return op_err(
                    format!("TEAM_INVALID_ARGUMENT: unsupported action '{act}'"),
                    Some(&existing),
                );
            }
        }

        let updated = TeamTask {
            id: existing.id.clone(),
            title: next_title,
            description: next_desc,
            status: next_status,
            owner: next_owner,
            depends_on: next_deps,
            write_scopes: next_scopes,
            result: next_result,
            version: existing.version + 1,
            updated_at_ms: now_ms(),
        };
        if act == "set_dependencies" {
            let dag_err = self.validate_task_graph(&updated);
            if !dag_err.is_empty() {
                return op_err(dag_err, Some(&existing));
            }
        }
        self.put_task(updated.clone());
        self.save_to_disk();
        let warnings = self.write_scope_warnings(&updated);
        let owner_part = if updated.owner.is_empty() {
            String::new()
        } else {
            format!(" (owner={})", updated.owner)
        };
        let warn_part = if warnings.is_empty() {
            String::new()
        } else {
            format!(" [WARNINGS: {}]", warnings.join("; "))
        };
        let msg = format!(
            "Applied {act} on {id} -> {}{owner_part} (v{}){warn_part}",
            updated.status, updated.version
        );
        op_ok(msg, &updated)
    }

    fn is_task_ready(&self, task: &TeamTask) -> bool {
        task.status == STATUS_OPEN && self.unsatisfied_dependencies(task).is_empty()
    }

    fn post_message(
        &mut self,
        from: Option<&str>,
        to: Option<&str>,
        body: Option<&str>,
    ) -> TeamMessage {
        let cf = from.unwrap_or("").trim();
        let ct = to.unwrap_or("").trim();
        let clean_from = if cf.is_empty() { "coordinator" } else { cf }.to_string();
        let clean_to = if ct.is_empty() { "all" } else { ct }.to_string();
        let clean_body = cap_utf16_with_suffix(body.unwrap_or("").trim(), 800, "... [truncated]");
        let id = format!("m{}", self.next_msg_seq);
        self.next_msg_seq += 1;
        let msg = TeamMessage {
            id,
            from: clean_from,
            to: clean_to,
            body: clean_body,
            timestamp_ms: now_ms(),
        };
        self.messages.push_back(msg.clone());
        while self.messages.len() > MAX_MESSAGES {
            self.messages.pop_front();
        }
        self.save_to_disk();
        msg
    }

    fn read_messages(&self, recipient: Option<&str>) -> Vec<TeamMessage> {
        let target = recipient.unwrap_or("").trim();
        self.messages
            .iter()
            .filter(|m| {
                target.is_empty()
                    || m.to.eq_ignore_ascii_case("all")
                    || m.to.eq_ignore_ascii_case(target)
                    || m.from.eq_ignore_ascii_case(target)
            })
            .cloned()
            .collect()
    }

    fn list_tasks(&self) -> Vec<TeamTask> {
        self.tasks
            .iter()
            .filter(|(_, t)| t.status != STATUS_DELETED)
            .map(|(_, t)| t.clone())
            .collect()
    }

    fn render_filtered_summary(&self, payload: &Value) -> String {
        let clean_task_id = payload
            .get("taskId")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim();
        if !clean_task_id.is_empty() {
            let Some(t) = self.get_task_ref(clean_task_id) else {
                return format!("[TEAM_TASK_NOT_FOUND: {clean_task_id}]");
            };
            let ready_flag = if self.is_task_ready(t) { " READY" } else { "" };
            let mut detail = format!(
                "TASK {} [{} v{}{ready_flag}]\nTitle: {}\n",
                t.id, t.status, t.version, t.title
            );
            if !t.owner.is_empty() {
                detail.push_str(&format!("Owner: {}\n", t.owner));
            }
            if !t.depends_on.is_empty() {
                detail.push_str(&format!("Depends on: {}\n", t.depends_on.join(", ")));
            }
            if !t.write_scopes.is_empty() {
                detail.push_str(&format!("Write scopes: {}\n", t.write_scopes.join(", ")));
            }
            let warns = self.write_scope_warnings(t);
            if !warns.is_empty() {
                detail.push_str(&format!("Warnings: {}\n", warns.join("; ")));
            }
            if !t.description.is_empty() {
                detail.push_str(&format!("Description: {}\n", t.description));
            }
            if !t.result.is_empty() {
                detail.push_str(&format!("Result: {}\n", t.result));
            }
            return detail.trim().to_string();
        }

        let clean_owner = payload
            .get("ownerFilter")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim();
        let unowned_filter = payload.get("unownedFilter").and_then(Value::as_bool);
        let ready_filter = payload.get("readyFilter").and_then(Value::as_bool);
        if !clean_owner.is_empty() && unowned_filter.is_some() {
            return "[TEAM_INVALID_ARGUMENT: owner and unowned filters cannot be combined]"
                .to_string();
        }
        let status_raw = payload
            .get("statusFilter")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim();
        let clean_status = if status_raw.is_empty() {
            String::new()
        } else {
            normalize_status(status_raw)
        };

        let active = self.list_tasks();
        let filtered: Vec<&TeamTask> = active
            .iter()
            .filter(|t| {
                if !clean_status.is_empty() && t.status != clean_status {
                    return false;
                }
                if !clean_owner.is_empty() && !clean_owner.eq_ignore_ascii_case(&t.owner) {
                    return false;
                }
                if let Some(uf) = unowned_filter
                    && t.owner.is_empty() != uf
                {
                    return false;
                }
                if let Some(rf) = ready_filter
                    && self.is_task_ready(t) != rf
                {
                    return false;
                }
                true
            })
            .collect();

        let mut sb = String::new();
        if let Some(roster) = payload
            .get("rosterSection")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
        {
            sb.push_str(roster);
            sb.push_str("\n\n");
        }
        sb.push_str(&format!("[TEAM BOARD: {}", filtered.len()));
        if filtered.len() != active.len() {
            sb.push_str(&format!("/{}", active.len()));
        }
        sb.push_str(&format!(" task(s), {} message(s)]\n", self.messages.len()));

        if filtered.is_empty() {
            sb.push_str(if active.is_empty() {
                "(no tasks created yet)\n"
            } else {
                "(no tasks match filter)\n"
            });
        } else {
            for t in &filtered {
                sb.push_str(&format!("- {} [{} v{}", t.id, t.status, t.version));
                if !t.owner.is_empty() {
                    sb.push_str(&format!(" owner={}", t.owner));
                }
                if !t.depends_on.is_empty() {
                    sb.push_str(&format!(" deps={}", t.depends_on.join(",")));
                }
                if !t.write_scopes.is_empty() {
                    sb.push_str(&format!(" scopes={}", t.write_scopes.join(",")));
                }
                if t.status == STATUS_OPEN {
                    sb.push_str(if self.is_task_ready(t) {
                        " ready"
                    } else {
                        " blocked"
                    });
                }
                sb.push_str(&format!("] {}", t.title));
                let warns = self.write_scope_warnings(t);
                if !warns.is_empty() {
                    sb.push_str(&format!(" [WARN: {}]", warns.join("; ")));
                }
                if !t.result.is_empty() {
                    let flat = t.result.replace('\n', " ");
                    let snippet = cap_utf16_with_suffix(flat.trim(), 140, "...");
                    sb.push_str(" => ");
                    sb.push_str(&snippet);
                }
                sb.push('\n');
                if sb.encode_utf16().count() > MAX_SUMMARY_CHARS - 420 {
                    sb.push_str("... (older/remaining tasks omitted)\n");
                    break;
                }
            }
        }
        if !self.messages.is_empty() {
            sb.push_str("RECENT MESSAGES:\n");
            let start = self.messages.len().saturating_sub(8);
            for m in self.messages.iter().skip(start) {
                sb.push_str(&format!(
                    "  * {} -> {}: {}\n",
                    m.from,
                    m.to,
                    m.body.replace('\n', " ")
                ));
                if sb.encode_utf16().count() > MAX_SUMMARY_CHARS {
                    break;
                }
            }
        }
        let trimmed = sb.trim();
        cap_utf16_with_suffix(trimmed, MAX_SUMMARY_CHARS, "\n...[truncated]")
    }
}

fn detect_cycle_dfs<'a>(
    id: &'a str,
    view: &HashMap<&'a str, &'a TeamTask>,
    visiting: &mut HashSet<&'a str>,
    visited: &mut HashSet<&'a str>,
) -> String {
    if visiting.contains(id) {
        return format!("TEAM_TASK_DEPENDENCY_CYCLE: dependency cycle includes {id}");
    }
    if visited.contains(id) {
        return String::new();
    }
    let Some(task) = view.get(id) else {
        return String::new();
    };
    if task.status == STATUS_DELETED {
        return String::new();
    }
    visiting.insert(id);
    for dep_id in &task.depends_on {
        let err = detect_cycle_dfs(dep_id.as_str(), view, visiting, visited);
        if !err.is_empty() {
            return err;
        }
    }
    visiting.remove(id);
    visited.insert(id);
    String::new()
}

struct BoardTable {
    next_id: i64,
    order: VecDeque<i64>,
    map: HashMap<i64, BoardState>,
}

impl Default for BoardTable {
    fn default() -> Self {
        Self {
            next_id: 1,
            order: VecDeque::new(),
            map: HashMap::new(),
        }
    }
}

fn table() -> &'static Mutex<BoardTable> {
    static LOCK: OnceLock<Mutex<BoardTable>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(BoardTable::default()))
}

pub fn board_new(work_dir: Option<String>) -> i64 {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    let id = t.next_id;
    t.next_id += 1;
    t.order.push_back(id);
    t.map.insert(id, BoardState::new(work_dir.as_deref()));
    while t.order.len() > MAX_BOARDS {
        if let Some(evict) = t.order.pop_front() {
            t.map.remove(&evict);
        }
    }
    id
}

pub fn board_create_task(
    handle: i64,
    title: Option<String>,
    description: Option<String>,
    deps_json: Option<String>,
    scopes_json: Option<String>,
) -> String {
    let deps = deps_json
        .as_deref()
        .and_then(|s| serde_json::from_str::<Vec<String>>(s).ok());
    let scopes = scopes_json
        .as_deref()
        .and_then(|s| serde_json::from_str::<Vec<String>>(s).ok());
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get_mut(&handle)
        .map(|b| b.create_task(title.as_deref(), description.as_deref(), deps, scopes))
        .unwrap_or_else(|| op_err("Board unavailable".to_string(), None))
}

pub fn board_update_task(
    handle: i64,
    task_id: Option<String>,
    owner: Option<String>,
    status: Option<String>,
    result: Option<String>,
    expected_version: i32,
) -> String {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get_mut(&handle)
        .map(|b| {
            b.update_task(
                task_id.as_deref(),
                owner.as_deref(),
                status.as_deref(),
                result.as_deref(),
                expected_version,
            )
        })
        .unwrap_or_else(|| op_err("Board unavailable".to_string(), None))
}

pub fn board_apply_action(handle: i64, payload_json: Option<String>) -> String {
    let payload: Value = payload_json
        .as_deref()
        .and_then(|s| serde_json::from_str(s).ok())
        .unwrap_or(Value::Null);
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get_mut(&handle)
        .map(|b| b.apply_action(&payload))
        .unwrap_or_else(|| op_err("Board unavailable".to_string(), None))
}

pub fn board_get_task(handle: i64, task_id: Option<String>) -> String {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    let clean = task_id.as_deref().unwrap_or("").trim();
    t.map
        .get(&handle)
        .and_then(|b| b.get_task_ref(clean))
        .and_then(|task| serde_json::to_string(task).ok())
        .unwrap_or_else(|| "null".to_string())
}

pub fn board_is_task_ready(handle: i64, task_id: Option<String>) -> bool {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    let clean = task_id.as_deref().unwrap_or("").trim();
    t.map
        .get(&handle)
        .and_then(|b| b.get_task_ref(clean).map(|task| b.is_task_ready(task)))
        .unwrap_or(false)
}

pub fn board_write_scope_warnings(handle: i64, task_id: Option<String>) -> String {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    let clean = task_id.as_deref().unwrap_or("").trim();
    let warnings = t
        .map
        .get(&handle)
        .and_then(|b| {
            b.get_task_ref(clean)
                .map(|task| b.write_scope_warnings(task))
        })
        .unwrap_or_default();
    serde_json::to_string(&warnings).unwrap_or_else(|_| "[]".to_string())
}

pub fn board_post_message(
    handle: i64,
    from: Option<String>,
    to: Option<String>,
    body: Option<String>,
) -> String {
    let mut t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get_mut(&handle)
        .map(|b| b.post_message(from.as_deref(), to.as_deref(), body.as_deref()))
        .and_then(|m| serde_json::to_string(&m).ok())
        .unwrap_or_else(|| "null".to_string())
}

pub fn board_read_messages(handle: i64, recipient: Option<String>) -> String {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    let list = t
        .map
        .get(&handle)
        .map(|b| b.read_messages(recipient.as_deref()))
        .unwrap_or_default();
    serde_json::to_string(&list).unwrap_or_else(|_| "[]".to_string())
}

pub fn board_list_tasks(handle: i64) -> String {
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    let list = t
        .map
        .get(&handle)
        .map(|b| b.list_tasks())
        .unwrap_or_default();
    serde_json::to_string(&list).unwrap_or_else(|_| "[]".to_string())
}

pub fn board_render_filtered_summary(handle: i64, payload_json: Option<String>) -> String {
    let payload: Value = payload_json
        .as_deref()
        .and_then(|s| serde_json::from_str(s).ok())
        .unwrap_or(Value::Null);
    let t = table().lock().unwrap_or_else(|e| e.into_inner());
    t.map
        .get(&handle)
        .map(|b| b.render_filtered_summary(&payload))
        .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cas_dag_write_scopes_and_atomic_persistence() {
        let dir = std::env::temp_dir().join(format!("team_board_rs_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        let wd = dir.to_string_lossy().to_string();
        let h = board_new(Some(wd.clone()));

        let r1: Value = serde_json::from_str(&board_create_task(
            h,
            Some("Edit A".into()),
            Some("desc".into()),
            None,
            Some(r#"["./app-src/MainActivity.java/"]"#.into()),
        ))
        .unwrap();
        assert_eq!(r1["ok"], true);

        let r2: Value = serde_json::from_str(&board_create_task(
            h,
            Some("Edit B".into()),
            Some("desc".into()),
            None,
            Some(r#"["app-src"]"#.into()),
        ))
        .unwrap();
        assert_eq!(r2["ok"], true);

        // Cycle t2 -> t1 then t1 -> t2 rejected
        let dep1: Value = serde_json::from_str(&board_apply_action(
            h,
            Some(
                json!({
                    "caller": "coordinator",
                    "isLead": true,
                    "taskId": "t2",
                    "action": "set_dependencies",
                    "dependsOn": ["t1"],
                    "expectedVersion": 1
                })
                .to_string(),
            ),
        ))
        .unwrap();
        assert_eq!(dep1["ok"], true);

        let cyc: Value = serde_json::from_str(&board_apply_action(
            h,
            Some(
                json!({
                    "caller": "coordinator",
                    "isLead": true,
                    "taskId": "t1",
                    "action": "set_dependencies",
                    "dependsOn": ["t2"],
                    "expectedVersion": 1
                })
                .to_string(),
            ),
        ))
        .unwrap();
        assert_eq!(cyc["ok"], false);
        assert!(
            cyc["message"]
                .as_str()
                .unwrap()
                .contains("TEAM_TASK_DEPENDENCY_CYCLE")
        );

        // Atomic save leaves only board.json
        let entries: Vec<_> = fs::read_dir(dir.join(".team")).unwrap().flatten().collect();
        assert_eq!(entries.len(), 1);
        assert_eq!(entries[0].file_name(), "board.json");
        let _ = fs::remove_dir_all(&dir);
    }
}

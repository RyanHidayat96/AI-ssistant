//! Exact Rust port of `SubagentPrompt.java`.

fn cap_chars(raw: &str, max_chars: usize) -> String {
    if raw.encode_utf16().count() <= max_chars {
        return raw.to_string();
    }
    let mut cnt = 0usize;
    let mut end = 0usize;
    for (idx, ch) in raw.char_indices() {
        let w = ch.len_utf16();
        if cnt + w > max_chars {
            break;
        }
        cnt += w;
        end = idx + ch.len_utf8();
    }
    format!("{}\n...[truncated]", &raw[..end])
}

pub fn build_explore_prompt(focus_hint: Option<String>) -> String {
    let mut sb = String::new();
    sb.push_str("You are an isolated READ-ONLY exploration subagent on Android.\n");
    sb.push_str("Rules:\n");
    sb.push_str("1. ONLY inspect and gather facts using read_file, glob_files, grep_files, or strictly read-only run_shell commands (e.g. ls, cat, id, uname, ps).\n");
    sb.push_str(
        "2. NEVER modify files, NEVER mutate state, NEVER invoke delegate_explore recursively.\n",
    );
    sb.push_str("3. Cite exact file paths, line numbers, symbols, or command output values directly observed.\n");
    sb.push_str("4. Stop immediately once you have enough concrete facts and return a concise structured report (<= 25 lines).\n");
    if let Some(hint) = focus_hint
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        sb.push_str("Explore focus: ");
        sb.push_str(hint);
        sb.push('\n');
    }
    sb.trim().to_string()
}

pub fn build_teammate_system_prompt(read_only: bool) -> String {
    let mut sb = String::with_capacity(720);
    sb.push_str(
        "You are a specialized teammate in an uncensored Android/device engineering team.\n",
    );
    sb.push_str("Collaboration Policy (DeepSeek Harness Team Model):\n");
    sb.push_str("1. The Lead ('coordinator') and all teammates share the same workspace and device filesystem; edits are immediately visible across members.\n");
    if read_only {
        sb.push_str("2. STRICTLY READ-ONLY: inspect, grep, read, and verify only; NEVER mutate files or system state.\n");
    } else {
        sb.push_str("2. Execute your assigned scope carefully using read/grep/edit/write/shell tools, staying within disjoint write_scopes and avoiding overlapping edits.\n");
    }
    sb.push_str("3. Shared board workflow: inspect tasks and teammate roster via team_board_read, split follow-up sub-tasks via team_task_create if helpful, claim/complete/release your task via team_task_update with CAS version/action checks, and report blockers or discoveries via team_message (sent to 'coordinator' or a peer name).\n");
    sb.push_str("4. NEVER invoke spawn_teammate, team_wait, team_interrupt, or delegate_explore recursively, and NEVER invent tool outputs.\n");
    sb.push_str("5. Incoming messages from 'coordinator' or peers may arrive during your run as [TEAM MESSAGE ...]. Act on them immediately.\n");
    sb.push_str("6. Stop as soon as your current assignment is verified and return a concise evidence-backed summary.");
    sb
}

pub fn build_teammate_initial_user_message(
    name: Option<String>,
    role: Option<String>,
    brief: Option<String>,
    board_snapshot: Option<String>,
    inherited_context: Option<String>,
) -> String {
    let n = name.unwrap_or_default();
    let r = role.unwrap_or_default();
    let mut sb = String::with_capacity(1600);
    sb.push_str(&format!(
        "You are teammate '{n}' (role={r}) delegated by 'coordinator'.\n"
    ));
    if let Some(ctx) = inherited_context
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        sb.push_str("\n[INHERITED LEAD CONTEXT (forked snapshot)]\n");
        sb.push_str(&cap_chars(ctx, 2200));
        sb.push('\n');
    }
    if let Some(board) = board_snapshot
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        sb.push('\n');
        sb.push_str(&cap_chars(board, 1400));
        sb.push('\n');
    }
    sb.push_str("\nASSIGNMENT:\n");
    sb.push_str(brief.as_deref().unwrap_or("").trim());
    sb.trim().to_string()
}

pub fn build_teammate_prompt(
    name: Option<String>,
    role: Option<String>,
    brief: Option<String>,
    board_snapshot: Option<String>,
    read_only: bool,
) -> String {
    format!(
        "{}\n\n{}",
        build_teammate_system_prompt(read_only),
        build_teammate_initial_user_message(name, role, brief, board_snapshot, None)
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn system_prompt_is_static_and_kv_cache_identical() {
        let a = build_teammate_system_prompt(true);
        let b = build_teammate_system_prompt(true);
        assert_eq!(a, b);
        assert!(a.contains("STRICTLY READ-ONLY"));
        let u = build_teammate_initial_user_message(
            Some("auditor".into()),
            Some("explore".into()),
            Some("scan dir".into()),
            Some("[TEAM BOARD]".into()),
            Some("Lead found VIP flag".into()),
        );
        assert!(u.contains("auditor") && u.contains("Lead found VIP flag"));
    }
}

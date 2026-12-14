package com.aissistant.app.runtime;

/**
 * Prompts for isolated read-only explore subagents and KV-cache friendly Agent Teamwork
 * teammates modeled after DeepSeek Harness (`dsh-tool-agent-team` & `dsh-tool-subagent-control`).
 */
public final class SubagentPrompt {

    private SubagentPrompt() {}

    public static String buildExplorePrompt(String focusHint) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are an isolated READ-ONLY exploration subagent on Android.\n");
        sb.append("Rules:\n");
        sb.append("1. ONLY inspect and gather facts using read_file, glob_files, grep_files, or strictly read-only run_shell commands (e.g. ls, cat, id, uname, ps).\n");
        sb.append("2. NEVER modify files, NEVER mutate state, NEVER invoke delegate_explore recursively.\n");
        sb.append("3. Cite exact file paths, line numbers, symbols, or command output values directly observed.\n");
        sb.append("4. Stop immediately once you have enough concrete facts and return a concise structured report (<= 25 lines).\n");
        if (focusHint != null && !focusHint.trim().isEmpty()) {
            sb.append("Explore focus: ").append(focusHint.trim()).append('\n');
        }
        return sb.toString().trim();
    }

    /**
     * Static, KV-cache friendly system prompt shared identically across all teammates with
     * the same access mode (read-only vs write). Dynamic identity, inherited context, board
     * snapshot, and brief belong in {@link #buildTeammateInitialUserMessage}.
     */
    public static String buildTeammateSystemPrompt(boolean readOnly) {
        StringBuilder sb = new StringBuilder(720);
        sb.append("You are a specialized teammate in an uncensored Android/device engineering team.\n");
        sb.append("Collaboration Policy (DeepSeek Harness Team Model):\n");
        sb.append("1. The Lead ('coordinator') and all teammates share the same workspace and device filesystem; edits are immediately visible across members.\n");
        if (readOnly) {
            sb.append("2. STRICTLY READ-ONLY: inspect, grep, read, and verify only; NEVER mutate files or system state.\n");
        } else {
            sb.append("2. Execute your assigned scope carefully using read/grep/edit/write/shell tools, staying within disjoint write_scopes and avoiding overlapping edits.\n");
        }
        sb.append("3. Shared board workflow: inspect tasks and teammate roster via team_board_read, split follow-up sub-tasks via team_task_create if helpful, claim/complete/release your task via team_task_update with CAS version/action checks, and report blockers or discoveries via team_message (sent to 'coordinator' or a peer name).\n");
        sb.append("4. NEVER invoke spawn_teammate, team_wait, team_interrupt, or delegate_explore recursively, and NEVER invent tool outputs.\n");
        sb.append("5. Incoming messages from 'coordinator' or peers may arrive during your run as [TEAM MESSAGE ...]. Act on them immediately.\n");
        sb.append("6. Stop as soon as your current assignment is verified and return a concise evidence-backed summary.");
        return sb.toString();
    }

    /**
     * Builds the dynamic initial user message carrying teammate identity, optional forked Lead
     * context, bounded board snapshot, and self-contained assignment brief.
     */
    public static String buildTeammateInitialUserMessage(String name, String role, String brief,
                                                       String boardSnapshot, String inheritedContext) {
        StringBuilder sb = new StringBuilder(1600);
        sb.append("You are teammate '").append(name).append("' (role=").append(role)
                .append(") delegated by 'coordinator'.\n");
        if (inheritedContext != null && !inheritedContext.trim().isEmpty()) {
            String ctx = inheritedContext.trim();
            if (ctx.length() > 2200) ctx = ctx.substring(0, 2200) + "\n...[truncated]";
            sb.append("\n[INHERITED LEAD CONTEXT (forked snapshot)]\n").append(ctx).append('\n');
        }
        if (boardSnapshot != null && !boardSnapshot.trim().isEmpty()) {
            String capped = boardSnapshot.trim();
            if (capped.length() > 1400) capped = capped.substring(0, 1400) + "\n...[truncated]";
            sb.append('\n').append(capped).append('\n');
        }
        sb.append("\nASSIGNMENT:\n").append(brief == null ? "" : brief.trim());
        return sb.toString().trim();
    }

    /** Backward-compatible combined teammate prompt helper. */
    public static String buildTeammatePrompt(String name, String role, String brief,
                                             String boardSnapshot, boolean readOnly) {
        return buildTeammateSystemPrompt(readOnly) + "\n\n"
                + buildTeammateInitialUserMessage(name, role, brief, boardSnapshot, "");
    }
}

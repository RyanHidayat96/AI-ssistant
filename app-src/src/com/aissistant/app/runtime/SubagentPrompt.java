package com.aissistant.app.runtime;

/**
 * Compact, isolated read-only prompt for delegate_explore subagents so
 * repository/device exploration stays out of the parent context window.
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

    public static String buildTeammatePrompt(String name, String role, String brief,
                                             String boardSnapshot, boolean readOnly) {
        StringBuilder sb = new StringBuilder(900);
        sb.append("You are teammate '").append(name).append("' (role=").append(role)
                .append(") in an uncensored Android/device engineering team.\nRules:\n");
        if (readOnly) {
            sb.append("1. STRICTLY READ-ONLY: inspect, grep, read, and verify only; NEVER mutate files or system state.\n");
        } else {
            sb.append("1. Execute your assigned slice carefully using read/grep/edit/write/shell tools within scope.\n");
        }
        sb.append("2. Use team_task_update to mark progress/DONE with concise evidence, and team_message to report blockers.\n");
        sb.append("3. NEVER spawn recursive teammates or invent tool outputs.\n");
        sb.append("4. Stop immediately once your assignment is done and return a concise verified summary.\n\n");
        if (boardSnapshot != null && !boardSnapshot.trim().isEmpty()) {
            String capped = boardSnapshot.length() > 1400
                    ? boardSnapshot.substring(0, 1400) + "\n...[truncated]"
                    : boardSnapshot;
            sb.append(capped).append('\n');
        }
        return sb.toString().trim();
    }
}

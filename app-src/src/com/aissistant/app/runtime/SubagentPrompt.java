package com.aissistant.app.runtime;

import com.aissistant.core.NativeCore;

/**
 * Thin JNI facade over Rust {@code runtime-teamwork-rs} subagent & teammate prompt builders.
 */
public final class SubagentPrompt {

    private SubagentPrompt() {}

    public static String buildExplorePrompt(String focusHint) {
        return NativeCore.callString(
                "agent.teamwork", "buildExplorePrompt", focusHint);
    }

    public static String buildTeammateSystemPrompt(boolean readOnly) {
        return NativeCore.callString(
                "agent.teamwork", "buildTeammateSystemPrompt", readOnly);
    }

    public static String buildTeammateInitialUserMessage(String name, String role, String brief,
                                                       String boardSnapshot, String inheritedContext) {
        return NativeCore.callString(
                "agent.teamwork", "buildTeammateInitialUserMessage",
                name, role, brief, boardSnapshot, inheritedContext);
    }

    public static String buildTeammatePrompt(String name, String role, String brief,
                                             String boardSnapshot, boolean readOnly) {
        return NativeCore.callString(
                "agent.teamwork", "buildTeammatePrompt",
                name, role, brief, boardSnapshot, readOnly);
    }
}

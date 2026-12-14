package com.aissistant.app.runtime;

import rustanything.AissistantCoreNative;

/**
 * Thin JNI facade over Rust {@code runtime-teamwork-rs} subagent & teammate prompt builders.
 */
public final class SubagentPrompt {

    private SubagentPrompt() {}

    public static String buildExplorePrompt(String focusHint) {
        return AissistantCoreNative.callString(
                "runtime-teamwork-rs", "buildExplorePrompt", focusHint);
    }

    public static String buildTeammateSystemPrompt(boolean readOnly) {
        return AissistantCoreNative.callString(
                "runtime-teamwork-rs", "buildTeammateSystemPrompt", readOnly);
    }

    public static String buildTeammateInitialUserMessage(String name, String role, String brief,
                                                       String boardSnapshot, String inheritedContext) {
        return AissistantCoreNative.callString(
                "runtime-teamwork-rs", "buildTeammateInitialUserMessage",
                name, role, brief, boardSnapshot, inheritedContext);
    }

    public static String buildTeammatePrompt(String name, String role, String brief,
                                             String boardSnapshot, boolean readOnly) {
        return AissistantCoreNative.callString(
                "runtime-teamwork-rs", "buildTeammatePrompt",
                name, role, brief, boardSnapshot, readOnly);
    }
}

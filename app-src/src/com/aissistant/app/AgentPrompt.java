package com.aissistant.app;

import org.json.JSONArray;
import com.aissistant.core.NativeCore;

/** Thin JNI facade over Rust {@code aissistant-agent} prompt composition and cross-session recall. */
final class AgentPrompt {
    private AgentPrompt() { }

    static String build(String workDir, String toolProbe, String deviceFacts) {
        return build(workDir, toolProbe, deviceFacts, "");
    }

    static String build(String workDir, String toolProbe, String deviceFacts, String taskPolicy) {
        return build(workDir, toolProbe, deviceFacts, taskPolicy, "");
    }

    static String build(String workDir, String toolProbe, String deviceFacts, String taskPolicy,
                        String durableLearnings) {
        return build(workDir, toolProbe, deviceFacts, taskPolicy, durableLearnings, "");
    }

    static String build(String workDir, String toolProbe, String deviceFacts, String taskPolicy,
                        String durableLearnings, String selectedSkills) {
        return build(workDir, toolProbe, deviceFacts, taskPolicy, durableLearnings, selectedSkills, "");
    }

    static String build(String workDir, String toolProbe, String deviceFacts, String taskPolicy,
                        String durableLearnings, String selectedSkills, String knownToolMemory) {
        return build(workDir, toolProbe, deviceFacts, taskPolicy, durableLearnings, selectedSkills, knownToolMemory, "");
    }

    static String build(String workDir, String toolProbe, String deviceFacts, String taskPolicy,
                        String durableLearnings, String selectedSkills, String knownToolMemory,
                        String userPersonalization) {
        return buildWithCaps(workDir, toolProbe, deviceFacts, taskPolicy, durableLearnings,
                selectedSkills, knownToolMemory, userPersonalization, false);
    }

    static String buildLocal(String workDir, String toolProbe, String deviceFacts, String taskPolicy,
                             String durableLearnings, String selectedSkills, String knownToolMemory,
                             String userPersonalization) {
        return buildWithCaps(workDir, toolProbe, deviceFacts, taskPolicy, durableLearnings,
                selectedSkills, knownToolMemory, userPersonalization, true);
    }

    static String buildLocalNativeAgent(String workDir, boolean rootGranted, boolean a11yReady,
                                          String toolProbe, String deviceFacts, String taskPolicy,
                                          String durableLearnings, String selectedSkills,
                                          String knownToolMemory, String userPersonalization) {
        String soulDoc = AgentDocuments.require("agent/SOUL.md");
        return NativeCore.callString(
                "agent.domain", "promptBuildLocalNativeAgent",
                soulDoc, workDir, rootGranted, a11yReady, toolProbe, deviceFacts,
                taskPolicy, durableLearnings, selectedSkills, knownToolMemory, userPersonalization);
    }

    static String buildLocalChat(String userPersonalization) {
        return NativeCore.callString(
                "agent.domain", "promptBuildLocalChat", userPersonalization);
    }

    static String buildKnowledgeQa(String userPersonalization, boolean compact) {
        return NativeCore.callString(
                "agent.domain", "promptBuildKnowledgeQa", userPersonalization, compact);
    }

    static String buildLocalCoding(String userPersonalization) {
        return NativeCore.callString(
                "agent.domain", "promptBuildLocalCoding", userPersonalization);
    }

    static String buildLocalFencedAgent(String workDir, boolean rootGranted, boolean a11yReady,
                                        boolean includeUi, boolean includeInspect,
                                        String taskPolicy, String deviceFacts, String userPersonalization) {
        return buildLocalFencedAgent(workDir, rootGranted, a11yReady, includeUi, includeInspect,
                taskPolicy, deviceFacts, "", userPersonalization);
    }

    static String buildLocalFencedAgent(String workDir, boolean rootGranted, boolean a11yReady,
                                        boolean includeUi, boolean includeInspect,
                                        String taskPolicy, String deviceFacts, String knownTools,
                                        String userPersonalization) {
        return NativeCore.callString(
                "agent.domain", "promptBuildLocalFencedAgent",
                workDir, rootGranted, a11yReady, includeUi, includeInspect,
                taskPolicy, deviceFacts, knownTools, userPersonalization);
    }

    static String buildCrossSessionRecall(JSONArray sessions, String excludeSessionId, String query, int maxChars) {
        if (sessions == null || sessions.length() == 0 || maxChars <= 0) return "";
        return NativeCore.callString(
                "agent.domain", "promptBuildCrossSessionRecall",
                sessions.toString(), excludeSessionId, query, maxChars);
    }

    private static String buildWithCaps(String workDir, String toolProbe, String deviceFacts, String taskPolicy,
                                        String durableLearnings, String selectedSkills, String knownToolMemory,
                                        String userPersonalization, boolean compact) {
        String baseDoc = AgentDocuments.joinRequired("agent/SOUL.md", "agent/CORE.md");
        return NativeCore.callString(
                "agent.domain", "promptBuildWithCaps",
                baseDoc, workDir, toolProbe, deviceFacts, taskPolicy,
                durableLearnings, selectedSkills, knownToolMemory, userPersonalization, compact);
    }
}

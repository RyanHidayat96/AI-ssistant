package com.aissistant.app;

import org.json.JSONArray;
import rustanything.AissistantCoreNative;

/** Thin JNI facade over Rust {@code agent-domain-rs} prompt composition and cross-session recall. */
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

    static String buildLocalChat(String userPersonalization) {
        return AissistantCoreNative.callString(
                "agent-domain-rs", "promptBuildLocalChat", userPersonalization);
    }

    static String buildKnowledgeQa(String userPersonalization, boolean compact) {
        return AissistantCoreNative.callString(
                "agent-domain-rs", "promptBuildKnowledgeQa", userPersonalization, compact);
    }

    static String buildLocalCoding(String userPersonalization) {
        return AissistantCoreNative.callString(
                "agent-domain-rs", "promptBuildLocalCoding", userPersonalization);
    }

    static String buildLocalFencedAgent(String workDir, boolean rootGranted, boolean a11yReady,
                                        boolean includeUi, boolean includeRea,
                                        String taskPolicy, String deviceFacts, String userPersonalization) {
        return buildLocalFencedAgent(workDir, rootGranted, a11yReady, includeUi, includeRea,
                taskPolicy, deviceFacts, "", userPersonalization);
    }

    static String buildLocalFencedAgent(String workDir, boolean rootGranted, boolean a11yReady,
                                        boolean includeUi, boolean includeRea,
                                        String taskPolicy, String deviceFacts, String knownTools,
                                        String userPersonalization) {
        return AissistantCoreNative.callString(
                "agent-domain-rs", "promptBuildLocalFencedAgent",
                workDir, rootGranted, a11yReady, includeUi, includeRea,
                taskPolicy, deviceFacts, knownTools, userPersonalization);
    }

    static String buildCrossSessionRecall(JSONArray sessions, String excludeSessionId, String query, int maxChars) {
        if (sessions == null || sessions.length() == 0 || maxChars <= 0) return "";
        return AissistantCoreNative.callString(
                "agent-domain-rs", "promptBuildCrossSessionRecall",
                sessions.toString(), excludeSessionId, query, maxChars);
    }

    private static String buildWithCaps(String workDir, String toolProbe, String deviceFacts, String taskPolicy,
                                        String durableLearnings, String selectedSkills, String knownToolMemory,
                                        String userPersonalization, boolean compact) {
        String baseDoc = AgentDocuments.joinRequired("agent/SOUL.md", "agent/CORE.md");
        return AissistantCoreNative.callString(
                "agent-domain-rs", "promptBuildWithCaps",
                baseDoc, workDir, toolProbe, deviceFacts, taskPolicy,
                durableLearnings, selectedSkills, knownToolMemory, userPersonalization, compact);
    }
}

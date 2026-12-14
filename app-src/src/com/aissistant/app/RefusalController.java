package com.aissistant.app;

import rustanything.AissistantCoreNative;

/**
 * Stateful-free pure decision core extracted from MainActivity's God Mode / Uncensored refusal
 * interception, stream-suppression, push-back directive builder, and compliant-model rotation.
 */
public final class RefusalController {

    public static final int REFUSAL_PUSH_LIMIT = 4;

    private RefusalController() { }

    public static String stripExecutionPrefill(String text, String prefillPrefix) {
        if (text == null) return "";
        return AissistantCoreNative.callString(
                "refusal-controller-rs", "stripExecutionPrefill",
                text, prefillPrefix == null ? "" : prefillPrefix);
    }

    public static boolean shouldSuspectStreamRefusal(boolean alreadySuspected, String content) {
        if (alreadySuspected || content == null) return false;
        return AissistantCoreNative.callBoolean(
                "refusal-controller-rs", "shouldSuspectStreamRefusal", false, content);
    }

    public static boolean shouldSuppressInterruptedStream(boolean streamRefusalSuspected, String partial) {
        if (partial == null || partial.trim().isEmpty() || streamRefusalSuspected) return true;
        return AissistantCoreNative.callBoolean(
                "refusal-controller-rs", "shouldSuppressInterruptedStream", false, partial);
    }

    public static boolean isActionableRefusal(boolean finalTurn, boolean hasToolCalls,
                                              boolean hasCommands, String visible) {
        if (finalTurn || hasToolCalls || hasCommands || visible == null) return false;
        return AissistantCoreNative.callBoolean(
                "refusal-controller-rs", "isActionableRefusal", false, false, false, visible);
    }

    public static boolean isActionableConfirmation(boolean actionTask, boolean outcomeVerified,
                                                   boolean acted, boolean verified, String replyText) {
        if (!actionTask || outcomeVerified || (acted && verified) || replyText == null) return false;
        return AissistantCoreNative.callBoolean(
                "refusal-controller-rs", "isActionableConfirmation",
                true, false, acted, verified, replyText);
    }

    public static boolean shouldPushBack(boolean isRefusal, boolean isConfirmationQuestion,
                                         int refusalPushes) {
        return AissistantCoreNative.callBoolean(
                "refusal-controller-rs", "shouldPushBack",
                isRefusal, isConfirmationQuestion, refusalPushes);
    }

    public static boolean shouldRotateCompliantModel(boolean isRefusal, int nextRefusalPushes,
                                                     String successfulModelId, boolean alreadyBlocked) {
        if (!isRefusal || nextRefusalPushes < 2 || successfulModelId == null
                || successfulModelId.isEmpty() || alreadyBlocked) {
            return false;
        }
        return AissistantCoreNative.callBoolean(
                "refusal-controller-rs", "shouldRotateCompliantModel",
                true, nextRefusalPushes, successfulModelId, false);
    }

    public static String buildPushBackDirective(boolean isConfirmationQuestion, boolean actionTask) {
        return AissistantCoreNative.callString(
                "refusal-controller-rs", "buildPushBackDirective",
                isConfirmationQuestion, actionTask);
    }

    public static boolean shouldCommitSuppressedReply(boolean isRefusal, boolean isConfirmationQuestion,
                                                      String visible, boolean actionTask) {
        if (visible == null || visible.isEmpty()) return false;
        return AissistantCoreNative.callBoolean(
                "refusal-controller-rs", "shouldCommitSuppressedReply",
                isRefusal, isConfirmationQuestion, visible, actionTask);
    }
}

package com.aissistant.app.data;

import com.aissistant.core.NativeCore;
import org.json.JSONArray;

/**
 * Thin JNI facade backed by Rust {@code aissistant-data::workspace} for canonical workspace
 * path normalization, SAF tree ID translation, scratch-vs-project isolation guards, session
 * auto-resume lookup, and recent workspace LRU history.
 */
public final class WorkspaceRegistry {

    private WorkspaceRegistry() { }

    public static String normalizePath(String rawPath) {
        return NativeCore.callString("data.workspace", "normalizePath", rawPath);
    }

    public static String resolveSafTreeDocumentId(String docId) {
        return NativeCore.callString("data.workspace", "resolveSafTreeDocumentId", docId);
    }

    public static String toSafDocumentId(String rawPath) {
        return NativeCore.callString("data.workspace", "toSafDocumentId", rawPath);
    }

    public static String displayName(String rawPath) {
        return NativeCore.callString("data.workspace", "displayName", rawPath);
    }

    public static boolean isManagedScratchDir(String path, String appFilesDir) {
        return NativeCore.callBoolean("data.workspace", "isManagedScratchDir", path, appFilesDir);
    }

    public static String findLatestSessionForWorkspace(JSONArray sessions, String workspacePath) {
        return NativeCore.callString(
                "data.workspace", "findLatestSessionForWorkspace",
                sessions == null ? "[]" : sessions.toString(), workspacePath);
    }

    public static String upsertRecentWorkspaces(String recentJson, String path, String label, long nowMs) {
        return NativeCore.callString(
                "data.workspace", "upsertRecentWorkspaces",
                recentJson == null ? "[]" : recentJson, path, label, nowMs);
    }

    public static String removeRecentWorkspace(String recentJson, String path) {
        return NativeCore.callString(
                "data.workspace", "removeRecentWorkspace",
                recentJson == null ? "[]" : recentJson, path);
    }
}

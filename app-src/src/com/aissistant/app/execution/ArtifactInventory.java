package com.aissistant.app.execution;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Classifies generated files so cleanup can never remove reusable shared tools. */
public final class ArtifactInventory {
    public enum Scope { SHARED_REUSABLE, RUN_EPHEMERAL, EXTERNAL }

    private ArtifactInventory() { }

    public static Entry classify(File sharedToolsRoot, File runWorkspace, File candidate, String runId) {
        if (ToolWorkspace.isPathContained(sharedToolsRoot, candidate)) {
            return new Entry(candidate, Scope.SHARED_REUSABLE, "shared-tool-cache", false);
        }
        if (ToolWorkspace.isPathContained(runWorkspace, candidate)) {
            return new Entry(candidate, Scope.RUN_EPHEMERAL, safeRunId(runId), true);
        }
        return new Entry(candidate, Scope.EXTERNAL, "external", false);
    }

    /** Only a caller-selected artifact in current run workspace can be deleted. */
    public static boolean deleteSelectedEphemeral(File sharedToolsRoot, File runWorkspace,
                                                   File candidate, String runId) throws IOException {
        Entry entry = classify(sharedToolsRoot, runWorkspace, candidate, runId);
        if (!entry.cleanupAllowed || candidate == null || candidate.equals(runWorkspace)) return false;
        return deleteTree(candidate);
    }

    public static List<Entry> cleanupCandidates(File sharedToolsRoot, File runWorkspace,
                                                 List<File> candidates, String runId) {
        if (candidates == null || candidates.isEmpty()) return Collections.emptyList();
        List<Entry> result = new ArrayList<>();
        for (File candidate : candidates) {
            Entry entry = classify(sharedToolsRoot, runWorkspace, candidate, runId);
            if (entry.cleanupAllowed) result.add(entry);
        }
        return result;
    }

    private static boolean deleteTree(File target) throws IOException {
        if (!target.exists()) return false;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        if (!target.delete()) throw new IOException("Could not delete selected ephemeral artifact: " + target);
        return true;
    }

    private static String safeRunId(String runId) {
        String value = runId == null ? "" : runId.replaceAll("[^A-Za-z0-9_.-]", "_");
        return value.isEmpty() ? "current-run" : value;
    }

    public static final class Entry {
        public final File path;
        public final Scope scope;
        public final String owner;
        public final boolean cleanupAllowed;

        Entry(File path, Scope scope, String owner, boolean cleanupAllowed) {
            this.path = path;
            this.scope = scope;
            this.owner = owner;
            this.cleanupAllowed = cleanupAllowed;
        }
    }
}

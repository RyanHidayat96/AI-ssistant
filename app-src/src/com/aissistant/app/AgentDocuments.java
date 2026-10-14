package com.aissistant.app;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Loads immutable agent instructions packaged with the APK. */
final class AgentDocuments {
    interface Source {
        String read(String path) throws IOException;
    }

    private static volatile Source source;
    private static final ConcurrentMap<String, String> CACHE = new ConcurrentHashMap<>();

    private AgentDocuments() { }

    static void install(Source assetSource) {
        if (assetSource == null) throw new IllegalArgumentException("Agent document source is required");
        source = assetSource;
        CACHE.clear();
    }

    static void verify() {
        require("agent/SOUL.md");
        require("agent/CORE.md");
        require("agent/AGENTS.md");
        require("agent/skills/catalog.tsv");
    }

    static String joinRequired(String... paths) {
        StringBuilder out = new StringBuilder();
        for (String path : paths) {
            String document = require(path);
            if (out.length() > 0) out.append("\n\n");
            out.append(document);
        }
        return out.toString();
    }

    static String require(String path) {
        if (path == null || !path.startsWith("agent/") || path.contains("..")) {
            throw new IllegalArgumentException("Invalid agent document path");
        }
        String cached = CACHE.get(path);
        if (cached != null) return cached;

        Source current = source;
        if (current == null) throw new IllegalStateException("Agent documents are not initialized");
        final String loaded;
        try {
            loaded = normalize(current.read(path));
        } catch (IOException error) {
            throw new IllegalStateException("Cannot load agent document: " + path, error);
        }
        if (loaded.isEmpty()) throw new IllegalStateException("Agent document is empty: " + path);
        String existing = CACHE.putIfAbsent(path, loaded);
        return existing == null ? loaded : existing;
    }

    private static String normalize(String value) {
        if (value == null) return "";
        return value.replace("\r\n", "\n").replace('\r', '\n').trim();
    }
}

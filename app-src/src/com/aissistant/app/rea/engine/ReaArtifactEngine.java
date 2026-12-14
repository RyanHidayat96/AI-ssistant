package com.aissistant.app.rea.engine;

import org.json.JSONObject;
import rustanything.AissistantCoreNative;

import java.io.File;

/**
 * Thin JNI facade over Rust {@code rea-extra-engines-rs} artifact inspection,
 * ASAR manifest extraction, Zip-Slip-safe unpacking, plist decoding, firmware scan,
 * and bundle diffing.
 */
public final class ReaArtifactEngine {

    public ReaArtifactEngine() { }

    public JSONObject inspectArtifact(File file) {
        if (file == null || !file.exists()) return new JSONObject();
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "inspectArtifact", file.getAbsolutePath()));
    }

    public JSONObject inspectAsar(File asarFile) {
        if (asarFile == null || !asarFile.exists()) return new JSONObject();
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "inspectAsar", asarFile.getAbsolutePath()));
    }

    public JSONObject extractArtifact(File archiveFile, File outDir) {
        if (archiveFile == null || !archiveFile.exists() || outDir == null) return new JSONObject();
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "extractArtifact",
                archiveFile.getAbsolutePath(), outDir.getAbsolutePath()));
    }

    public JSONObject inspectPlist(File plistFile) {
        if (plistFile == null || !plistFile.exists()) return new JSONObject();
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "inspectPlist", plistFile.getAbsolutePath()));
    }

    public JSONObject inspectFirmwareRegions(File firmwareFile) {
        if (firmwareFile == null || !firmwareFile.exists()) return new JSONObject();
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "inspectFirmwareRegions", firmwareFile.getAbsolutePath()));
    }

    public JSONObject compareArtifacts(File fileA, File fileB) {
        if (fileA == null || !fileA.exists() || fileB == null || !fileB.exists()) return new JSONObject();
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "compareArtifacts",
                fileA.getAbsolutePath(), fileB.getAbsolutePath()));
    }

    public JSONObject compareBundles(File bundleA, File bundleB) {
        if (bundleA == null || !bundleA.exists() || bundleB == null || !bundleB.exists()) return new JSONObject();
        return parseObject(AissistantCoreNative.callString(
                "rea-extra-engines-rs", "compareBundles",
                bundleA.getAbsolutePath(), bundleB.getAbsolutePath()));
    }

    private static JSONObject parseObject(String raw) {
        try {
            return raw == null || raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }
}

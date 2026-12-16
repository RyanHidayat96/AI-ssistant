package com.aissistant.app.data;

import com.aissistant.core.NativeCore;

/**
 * Thin JNI facade backed by Rust {@code aissistant-data::attachments} for image/file
 * classification, MIME detection, size formatting, bubble attachment parsing, and provider path checks.
 */
public final class AttachmentHelper {

    private AttachmentHelper() { }

    public static boolean isImagePath(String path) {
        return NativeCore.callBoolean("data.attachments", "isImagePath", path == null ? "" : path);
    }

    public static String detectMimeType(String pathOrName) {
        return NativeCore.callString("data.attachments", "detectMimeType",
                pathOrName == null ? "" : pathOrName);
    }

    public static String formatFileSize(long sizeBytes) {
        return NativeCore.callString("data.attachments", "formatFileSize", sizeBytes);
    }

    public static String fileExtensionBadge(String name) {
        return NativeCore.callString("data.attachments", "fileExtensionBadge",
                name == null ? "" : name);
    }

    public static String buildModelText(String attachmentsJson, String userText) {
        return NativeCore.callString("data.attachments", "buildModelText",
                attachmentsJson == null ? "[]" : attachmentsJson,
                userText == null ? "" : userText);
    }

    public static String parseBubbleAttachments(String bubbleJson) {
        return NativeCore.callString("data.attachments", "parseBubbleAttachments",
                bubbleJson == null ? "{}" : bubbleJson);
    }

    public static String deriveCleanTitle(String rawText, String attachmentsJson, int maxChars) {
        return NativeCore.callString("data.attachments", "deriveCleanTitle",
                rawText == null ? "" : rawText,
                attachmentsJson == null ? "[]" : attachmentsJson,
                maxChars);
    }

    public static boolean validateProviderFileName(String segment) {
        return NativeCore.callBoolean("data.attachments", "validateProviderFileName",
                segment == null ? "" : segment);
    }

    public static String extractMarkdownImages(String text) {
        return NativeCore.callString("data.attachments", "extractMarkdownImages",
                text == null ? "" : text);
    }

    public static String prepareImageExport(String rawName, String sourcePath, long timestampMs) {
        return NativeCore.callString("data.attachments", "prepareImageExport",
                rawName == null ? "" : rawName,
                sourcePath == null ? "" : sourcePath,
                timestampMs);
    }

    public static String formatImageMetadata(String name, int width, int height, long sizeBytes, String mime) {
        return NativeCore.callString("data.attachments", "formatImageMetadata",
                name == null ? "" : name,
                width,
                height,
                sizeBytes,
                mime == null ? "" : mime);
    }

    public static boolean isSupportedDocumentPath(String pathOrName) {
        return NativeCore.callBoolean("data.documents", "isSupportedDocumentPath",
                pathOrName == null ? "" : pathOrName);
    }

    public static String inspectDocument(String path) {
        return NativeCore.callString("data.documents", "inspectDocument",
                path == null ? "" : path);
    }

    public static String buildHybridDocumentContext(String attachmentsJson,
                                                    String userText,
                                                    int maxTotalChars,
                                                    int maxPerFileChars,
                                                    boolean visionSupported) {
        return NativeCore.callString("data.documents", "buildHybridDocumentContext",
                attachmentsJson == null ? "[]" : attachmentsJson,
                userText == null ? "" : userText,
                maxTotalChars,
                maxPerFileChars,
                visionSupported);
    }
}

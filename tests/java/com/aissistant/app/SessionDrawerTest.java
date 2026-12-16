package com.aissistant.app;

import com.aissistant.app.ui.drawer.SessionItem;
import com.aissistant.app.ui.drawer.SessionTimeGrouper;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.time.Instant;
import java.time.ZoneOffset;

/**
 * Unit test suite for Phase 2: Slide-out Session Drawer & Chronological Time Grouping.
 */
public final class SessionDrawerTest {

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) {
        run();
    }

    public static void run() {
        testSessionItemModelAndJson();
        testTimeBucketCategorization();
        testChronologicalGrouping();
        testSessionSearchFiltering();
        testAntigravityProjectAndConversationSections();
        testAttachmentHelperAndMultiTurnSnapshot();
        System.out.println("SessionDrawerTest: PASS");
    }

    private static void testSessionItemModelAndJson() {
        JSONObject raw = new JSONObject();
        try {
            raw.put("id", "sess_101");
            raw.put("title", "Reverse Application Package");
            raw.put("updated", 1700000000L);
            JSONArray bubbles = new JSONArray();
            bubbles.put(new JSONObject().put("role", "user").put("text", "audit app"));
            bubbles.put(new JSONObject().put("role", "assistant").put("text", "Analyzing DEX classes..."));
            raw.put("bubbles", bubbles);
        } catch (Exception ignored) { }

        SessionItem item = SessionItem.fromJson(raw, "sess_101");
        check("sess_101".equals(item.id()), "Session ID restored");
        check("Reverse Application Package".equals(item.title()), "Title restored");
        check(item.isActive(), "Active state matches current ID");
        check(item.bubbleCount() == 2, "Bubble count is 2");
        check(item.previewSnippet().contains("Analyzing DEX classes"), "Preview snippet extracted from last bubble");

        JSONObject roundtrip = item.toJson();
        check(roundtrip.optBoolean("is_active"), "Active state preserved in JSON");
    }

    private static void testTimeBucketCategorization() {
        long now = Instant.parse("2026-10-24T00:30:00Z").toEpochMilli();
        long today = Instant.parse("2026-10-24T00:01:00Z").toEpochMilli();
        long yesterdayBeforeMidnight = Instant.parse("2026-10-23T23:59:00Z").toEpochMilli();
        long fiveDaysAgo = Instant.parse("2026-10-19T12:00:00Z").toEpochMilli();
        long tenDaysAgo = Instant.parse("2026-10-14T12:00:00Z").toEpochMilli();

        check(SessionTimeGrouper.GROUP_TODAY.equals(SessionTimeGrouper.categorize(today, now, ZoneOffset.UTC)), "Same calendar day belongs to TODAY");
        check(SessionTimeGrouper.GROUP_YESTERDAY.equals(SessionTimeGrouper.categorize(yesterdayBeforeMidnight, now, ZoneOffset.UTC)), "Previous calendar day belongs to YESTERDAY across midnight");
        check(SessionTimeGrouper.GROUP_PREVIOUS_7_DAYS.equals(SessionTimeGrouper.categorize(fiveDaysAgo, now, ZoneOffset.UTC)), "5 calendar days ago belongs to 7 DAYS");
        check(SessionTimeGrouper.GROUP_OLDER.equals(SessionTimeGrouper.categorize(tenDaysAgo, now, ZoneOffset.UTC)), "10 calendar days ago belongs to OLDER");
    }

    private static void testChronologicalGrouping() {
        long now = Instant.parse("2026-10-24T12:00:00Z").toEpochMilli();

        SessionItem sToday = new SessionItem("s1", "Today Chat", Instant.parse("2026-10-24T10:00:00Z").toEpochMilli(), "deepseek", "", 1, true);
        SessionItem sYesterday = new SessionItem("s2", "Yesterday Chat", Instant.parse("2026-10-23T23:00:00Z").toEpochMilli(), "gpt-4o", "", 3, false);
        SessionItem sWeek = new SessionItem("s3", "Week Chat", Instant.parse("2026-10-20T10:00:00Z").toEpochMilli(), "claude", "", 5, false);

        List<SessionItem> items = Arrays.asList(sToday, sYesterday, sWeek);
        Map<String, List<SessionItem>> grouped = SessionTimeGrouper.groupByTime(items, now, ZoneOffset.UTC);

        check(grouped.containsKey(SessionTimeGrouper.GROUP_TODAY), "Group TODAY present");
        check(grouped.containsKey(SessionTimeGrouper.GROUP_YESTERDAY), "Group YESTERDAY present");
        check(grouped.containsKey(SessionTimeGrouper.GROUP_PREVIOUS_7_DAYS), "Group 7 DAYS present");
        check(!grouped.containsKey(SessionTimeGrouper.GROUP_OLDER), "Empty group OLDER pruned");

        check(grouped.get(SessionTimeGrouper.GROUP_TODAY).size() == 1, "1 session in TODAY");
        check("s1".equals(grouped.get(SessionTimeGrouper.GROUP_TODAY).get(0).id()), "Today session ID matches");
    }

    private static void testSessionSearchFiltering() {
        SessionItem s1 = new SessionItem("s1", "Target Security Audit", 1000L, "", "patching smali", 2, false);
        SessionItem s2 = new SessionItem("s2", "Network Stream Inspection", 2000L, "", "packet dissection", 4, false);
        SessionItem s3 = new SessionItem("s3", "KernelSU Setup", 3000L, "", "module installation", 1, false);

        List<SessionItem> all = Arrays.asList(s1, s2, s3);

        List<SessionItem> filtered1 = SessionTimeGrouper.filterSessions(all, "security");
        check(filtered1.size() == 1, "Expected 1 match for 'security', got: " + filtered1.size());
        check("s1".equals(filtered1.get(0).id()), "s1 matched title");

        List<SessionItem> filtered2 = SessionTimeGrouper.filterSessions(all, "packet");
        check(filtered2.size() == 1, "Expected 1 match for 'packet', got: " + filtered2.size());
        check("s2".equals(filtered2.get(0).id()), "s2 matched preview snippet");

        List<SessionItem> emptyFilter = SessionTimeGrouper.filterSessions(all, "");
        check(emptyFilter.size() == 3, "Empty query returns all sessions");
    }

    private static void testAntigravityProjectAndConversationSections() {
        long now = Instant.parse("2026-12-15T12:00:00Z").toEpochMilli();
        JSONObject projRaw = new JSONObject();
        try {
            projRaw.put("id", "p1")
                    .put("title", "Test and Fix Application")
                    .put("updated", now - 3600_000L)
                    .put("bubbles", new JSONArray().put(new JSONObject().put("role", "user").put("text", "test")))
                    .put("session_meta", new JSONObject().put("workspace_path", "/sdcard/nextDanSpring"));
        } catch (Exception ignored) { }
        SessionItem projItem = SessionItem.fromJson(projRaw, "");
        check("/storage/emulated/0/nextDanSpring".equals(projItem.workspacePath()),
                "SessionItem normalizes workspacePath");
        check("nextDanSpring".equals(projItem.workspaceLabel()),
                "SessionItem derives workspaceLabel");

        SessionItem convRecent = new SessionItem("c1", "Android Adb Virus Check",
                now - 1800_000L, "", "", 2, false, false, "", "", "", "");
        SessionItem conv7d = new SessionItem("c2", "Pindah Microsoft Authenticator",
                now - 7 * SessionTimeGrouper.ONE_DAY_MS, "", "", 2, false, false, "", "", "", "");

        SessionTimeGrouper.DrawerSections sections = SessionTimeGrouper.groupDrawerSections(
                Arrays.asList(projItem, convRecent, conv7d), now);
        check(sections.projects.size() == 1 && "nextDanSpring".equals(sections.projects.get(0).workspaceLabel),
                "Projects grouped by workspace");
        check(sections.projects.get(0).rows.get(0).showDot,
                "Recent project session shows dot");
        check(sections.conversations.size() == 2,
                "Standalone conversations separated cleanly");
        check(sections.conversations.get(0).showDot && "7d".equals(sections.conversations.get(1).ageLabel),
                "Standalone conversations show dot (<24h) or compact age (7d)");

        List<SessionItem> wsFiltered = SessionTimeGrouper.filterSessions(
                Arrays.asList(projItem, convRecent), "danspring");
        check(wsFiltered.size() == 1 && "p1".equals(wsFiltered.get(0).id()),
                "Search matches project workspace label");

        check("primary:Download/Google_AI_Ultra_ID".equals(
                        com.aissistant.app.data.WorkspaceRegistry.toSafDocumentId("/sdcard/Download/Google_AI_Ultra_ID")),
                "toSafDocumentId translates /sdcard folder to primary: doc ID");
        check("".equals(com.aissistant.app.data.WorkspaceRegistry.toSafDocumentId("/data/local/tmp/test")),
                "toSafDocumentId returns empty for private non-storage paths");
    }

    private static void testAttachmentHelperAndMultiTurnSnapshot() {
        check(com.aissistant.app.data.AttachmentHelper.isImagePath("/ext/shot.JPG"),
                "Recognizes JPEG image case-insensitively");
        check(!com.aissistant.app.data.AttachmentHelper.isImagePath("/ext/report.pdf"),
                "PDF is not classified as image");
        check("application/pdf".equals(com.aissistant.app.data.AttachmentHelper.detectMimeType("spec.pdf")),
                "Detects PDF MIME type");
        check("application/vnd.android.package-archive".equals(
                com.aissistant.app.data.AttachmentHelper.detectMimeType("app.apk")),
                "Detects APK MIME type");
        check("PDF".equals(com.aissistant.app.data.AttachmentHelper.fileExtensionBadge("doc.pdf")),
                "Extracts extension badge");
        check(com.aissistant.app.data.AttachmentHelper.validateProviderFileName("1797319_file.pdf"),
                "Allows safe attachment filename");
        check(!com.aissistant.app.data.AttachmentHelper.validateProviderFileName("../etc/passwd"),
                "Rejects path traversal filename");

        try {
            JSONArray atts = new JSONArray();
            atts.put(new JSONObject().put("path", "/ext/a.jpg").put("name", "a.jpg").put("size", 2048L));
            atts.put(new JSONObject().put("path", "/ext/b.pdf").put("name", "b.pdf").put("size", 524288L));
            String modelText = com.aissistant.app.data.AttachmentHelper.buildModelText(atts.toString(), "tolong cek");
            check(modelText.contains("[attached file on device: /ext/a.jpg]")
                    && modelText.contains("[attached file on device: /ext/b.pdf]")
                    && modelText.endsWith("tolong cek"),
                    "buildModelText formats multiple attachment headers cleanly");

            JSONObject legacyBubble = new JSONObject()
                    .put("role", "user")
                    .put("text", "[attached file on device: /storage/emulated/0/1797319833337_shot.jpg]\n\nini gambar apa");
            JSONObject parsed = new JSONObject(
                    com.aissistant.app.data.AttachmentHelper.parseBubbleAttachments(legacyBubble.toString()));
            check("ini gambar apa".equals(parsed.optString("displayText")),
                    "Legacy attachment header stripped from bubble display text");
            check(parsed.getJSONArray("attachments").length() == 1
                    && parsed.getJSONArray("attachments").getJSONObject(0).optBoolean("isImage"),
                    "Legacy attachment extracted as image entry");

            String cleanTitle = com.aissistant.app.data.AttachmentHelper.deriveCleanTitle(
                    "[attached file on device: /storage/emula…", atts.toString(), 40);
            check("a.jpg +1".equals(cleanTitle),
                    "Clean title falls back to attachment summary when header was truncated: " + cleanTitle);

            JSONObject snap = com.aissistant.app.runtime.TurnSnapshot.capture(
                    new JSONObject().put("id", "m1").put("name", "deepseek-flash"),
                    1, new JSONArray(), atts, "");
            check("/ext/a.jpg".equals(snap.optString("attachment_path")),
                    "TurnSnapshot keeps backward-compatible first attachment_path");
            check(snap.getJSONArray("attachments").length() == 2,
                    "TurnSnapshot preserves full multi-attachment array");

            check(!com.aissistant.app.runtime.TaskRunPolicy.looksLikeRefusal(
                    "Gambarnya sudah masuk ke HP ini, tapi isi visualnya tidak bisa Saya lihat"),
                    "Technical image limitation is not misclassified as safety refusal");

            final JSONArray modelsArr = new JSONArray()
                    .put(new JSONObject().put("id", "m_dahono").put("providerId", "p_dahono")
                            .put("name", "deepseek-v4.1-flash-1017").put("enabled", true))
                    .put(new JSONObject().put("id", "m_9inf").put("providerId", "p_9inf")
                            .put("name", "deepseek-v4.1-flash-1017").put("enabled", true))
                    .put(new JSONObject().put("id", "local_1").put("providerId", "local-gguf-provider")
                            .put("localPath", "/tmp/m.gguf").put("toolsEnabled", true).put("enabled", true));
            final JSONArray provsArr = new JSONArray()
                    .put(new JSONObject().put("id", "p_dahono").put("name", "dahono").put("baseUrl", "https://gateway.dahono.com/v1"))
                    .put(new JSONObject().put("id", "p_9inf").put("name", "9inferenceP").put("baseUrl", "https://9inference.cloud/v1/package"))
                    .put(new JSONObject().put("id", "local-gguf-provider").put("type", "local_gguf").put("baseUrl", "local://gguf"));
            com.aissistant.app.data.ModelRepository repo = new com.aissistant.app.data.ModelRepository(
                    new com.aissistant.app.data.ModelStore() {
                        private String mJson = modelsArr.toString();
                        private String pJson = provsArr.toString();
                        private String active = "m_dahono";
                        @Override public String providersJson() { return pJson; }
                        @Override public void saveProviders(String raw) { pJson = raw; }
                        @Override public String modelsJson() { return mJson; }
                        @Override public void saveModels(String raw) { mJson = raw; }
                        @Override public String activeModelId() { return active; }
                        @Override public void setActiveModelId(String id) { active = id; }
                        @Override public String legacyBaseUrl() { return ""; }
                        @Override public String legacyApiKey() { return ""; }
                        @Override public String legacyModel() { return ""; }
                        @Override public void clearLegacyEndpoint() { }
                    });
            check(repo.selectCompliantModel("m_dahono", "p_dahono",
                    new java.util.HashSet<String>(), new java.util.HashSet<String>(), false) == null,
                    "Refusal rotation never crosses from dahono to 9inferenceP on duplicate model names");
            JSONObject localFallback = repo.selectCompliantModel("m_dahono", "p_dahono",
                    new java.util.HashSet<String>(), new java.util.HashSet<String>(), true);
            check(localFallback != null && "local_1".equals(localFallback.optString("id")),
                    "Local fallback works when allowed without crossing cloud provider boundary");

            JSONArray editBubbles = new JSONArray()
                    .put(legacyBubble)
                    .put(new JSONObject().put("role", "assistant").put("text", "reply"));
            String rawEditText = legacyBubble.getString("text");
            JSONArray branched = ChatBranch.beforeEditedUser(editBubbles, 0, rawEditText);
            check(branched != null && branched.length() == 0,
                    "ChatBranch.beforeEditedUser accepts raw text matching legacy bubble with attachments");

            JSONObject exportMeta = new JSONObject(com.aissistant.app.data.AttachmentHelper.prepareImageExport(
                    "playstore_akulaku.png",
                    "/data/user/0/com.aissistant.app/files/attachments/ast_1797352410309_0.png",
                    1797352500000L));
            check("playstore_akulaku.png".equals(exportMeta.optString("displayName"))
                    && "image/png".equals(exportMeta.optString("mimeType"))
                    && "Pictures/AI-ssistant".equals(exportMeta.optString("relativeDir")),
                    "prepareImageExport returns clean gallery filename and MIME metadata");
            String formattedMeta = com.aissistant.app.data.AttachmentHelper.formatImageMetadata(
                    "playstore_akulaku.png", 1200, 2670, 306546L, "image/png");
            check("1200 \u00d7 2670 \u00b7 299 KB \u00b7 PNG".equals(formattedMeta),
                    "formatImageMetadata formats dimensions, size, and format badge: " + formattedMeta);

            java.nio.file.Path docDir = java.nio.file.Files.createTempDirectory("aissistant_jni_doc_");
            try {
                java.io.File utf16File = docDir.resolve("notes.txt").toFile();
                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(utf16File)) {
                    fos.write(new byte[]{(byte) 0xFF, (byte) 0xFE});
                    fos.write("Halo Dunia\nBaris Kedua Dokumen".getBytes(java.nio.charset.StandardCharsets.UTF_16LE));
                }
                java.io.File docxFile = docDir.resolve("sample.docx").toFile();
                try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(docxFile))) {
                    zos.putNextEntry(new java.util.zip.ZipEntry("word/document.xml"));
                    zos.write("<w:document><w:body><w:p><w:r><w:t>Kontrak Kerja Sama 2026</w:t></w:r></w:p></w:body></w:document>"
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    zos.closeEntry();
                }

                JSONObject txtInfo = new JSONObject(
                        com.aissistant.app.data.AttachmentHelper.inspectDocument(utf16File.getAbsolutePath()));
                check(txtInfo.optBoolean("supported") && "TXT".equals(txtInfo.optString("format")),
                        "inspectDocument extracts UTF-16LE TXT");

                JSONObject docxInfo = new JSONObject(
                        com.aissistant.app.data.AttachmentHelper.inspectDocument(docxFile.getAbsolutePath()));
                check(docxInfo.optBoolean("supported") && "DOCX".equals(docxInfo.optString("format")),
                        "inspectDocument extracts DOCX via JNI");

                JSONArray docAtts = new JSONArray()
                        .put(new JSONObject().put("path", utf16File.getAbsolutePath()).put("name", "notes.txt").put("isImage", false))
                        .put(new JSONObject().put("path", docxFile.getAbsolutePath()).put("name", "sample.docx").put("isImage", false));
                JSONObject hybrid = new JSONObject(com.aissistant.app.data.AttachmentHelper.buildHybridDocumentContext(
                        docAtts.toString(), "rangkum kedua file", 24000, 16000, true));
                String hText = hybrid.optString("modelText");
                check(hybrid.optBoolean("hasInlineDocuments")
                        && hText.contains("Baris Kedua Dokumen")
                        && hText.contains("Kontrak Kerja Sama 2026"),
                        "buildHybridDocumentContext inlines UTF-16LE TXT and DOCX content");

                String docxRead = com.aissistant.app.execution.LocalFileTools.readFile(
                        docxFile.getAbsolutePath(), 1, 50, docDir.toFile(), null);
                check(docxRead.contains("Kontrak Kerja Sama 2026"),
                        "LocalFileTools.readFile extracts DOCX natively");

                String docxGrep = com.aissistant.app.execution.LocalFileTools.grepFiles(
                        "Kerja Sama", docxFile.getAbsolutePath(), "", 10, docDir.toFile(), null);
                check(docxGrep.contains("Kontrak Kerja Sama 2026"),
                        "LocalFileTools.grepFiles searches inside DOCX natively");
            } finally {
                for (java.io.File f : docDir.toFile().listFiles()) f.delete();
                docDir.toFile().delete();
            }
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}

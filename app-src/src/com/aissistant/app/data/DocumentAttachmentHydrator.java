package com.aissistant.app.data;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Hydrates non-image document attachments into bounded inline context (full or preview+pagination)
 * via Rust {@code data.documents}, plus Android {@link PdfRenderer} visual page fallback for
 * scanned PDFs when a Vision-capable model is active.
 */
public final class DocumentAttachmentHydrator {

    public static final class HydratedTurn {
        public final String modelText;
        public final List<String> visualPdfDataUrls;
        public final boolean hasInlineDocuments;

        HydratedTurn(String modelText, List<String> visualPdfDataUrls, boolean hasInlineDocuments) {
            this.modelText = modelText == null ? "" : modelText;
            this.visualPdfDataUrls = visualPdfDataUrls == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(visualPdfDataUrls);
            this.hasInlineDocuments = hasInlineDocuments;
        }
    }

    private static final int CLOUD_MAX_TOTAL_CHARS = 24_000;
    private static final int CLOUD_MAX_PER_FILE_CHARS = 16_000;
    private static final int LOCAL_MAX_PER_FILE_CHARS = 5_000;
    private static final int MAX_PDF_RENDER_SIDE_PX = 1280;
    private static final int PDF_JPEG_QUALITY = 82;

    private DocumentAttachmentHydrator() { }

    public static HydratedTurn hydrate(String attachmentsJson,
                                       String userCaption,
                                       boolean visionSupported,
                                       boolean isLocalModel,
                                       int localCtxTokens,
                                       int remainingVisionSlots) {
        if (attachmentsJson == null || attachmentsJson.trim().isEmpty()) {
            return null;
        }

        int maxTotal = isLocalModel
                ? Math.min(8_000, Math.max(2_500, (localCtxTokens * 3) / 4))
                : CLOUD_MAX_TOTAL_CHARS;
        int maxPerFile = isLocalModel ? LOCAL_MAX_PER_FILE_CHARS : CLOUD_MAX_PER_FILE_CHARS;

        try {
            String raw = AttachmentHelper.buildHybridDocumentContext(
                    attachmentsJson,
                    userCaption == null ? "" : userCaption,
                    maxTotal,
                    maxPerFile,
                    visionSupported);
            if (raw == null || raw.isEmpty()) return null;

            JSONObject res = new JSONObject(raw);
            String modelText = res.optString("modelText", "");
            boolean hasInline = res.optBoolean("hasInlineDocuments", false);
            List<String> rendered = new ArrayList<>();

            if (visionSupported && remainingVisionSlots > 0) {
                JSONArray pdfReqs = res.optJSONArray("visualPdfRequests");
                if (pdfReqs != null && pdfReqs.length() > 0) {
                    int slots = remainingVisionSlots;
                    for (int i = 0; i < pdfReqs.length() && slots > 0; i++) {
                        JSONObject req = pdfReqs.optJSONObject(i);
                        if (req == null) continue;
                        String pdfPath = req.optString("path", "").trim();
                        int maxPages = Math.max(1, Math.min(slots, req.optInt("maxPages", 4)));
                        if (pdfPath.isEmpty()) continue;
                        List<String> pages = renderPdfPagesToDataUrls(pdfPath, maxPages);
                        rendered.addAll(pages);
                        slots = Math.max(0, remainingVisionSlots - rendered.size());
                    }
                }
            }
            return new HydratedTurn(modelText, rendered, hasInline);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static List<String> renderPdfPagesToDataUrls(String path, int maxPages) {
        List<String> urls = new ArrayList<>();
        File file = new File(path);
        if (!file.isFile()) return urls;

        ParcelFileDescriptor pfd = null;
        PdfRenderer renderer = null;
        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new PdfRenderer(pfd);
            int total = renderer.getPageCount();
            int count = Math.min(total, maxPages);
            for (int i = 0; i < count; i++) {
                PdfRenderer.Page page = null;
                Bitmap bitmap = null;
                try {
                    page = renderer.openPage(i);
                    int pw = Math.max(1, page.getWidth());
                    int ph = Math.max(1, page.getHeight());
                    float scale = Math.min(2.0f, (float) MAX_PDF_RENDER_SIDE_PX / Math.max(pw, ph));
                    if (scale <= 0f) scale = 1.0f;
                    int bw = Math.max(1, Math.round(pw * scale));
                    int bh = Math.max(1, Math.round(ph * scale));
                    bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                    Canvas canvas = new Canvas(bitmap);
                    canvas.drawColor(Color.WHITE);
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);

                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    bitmap.compress(Bitmap.CompressFormat.JPEG, PDF_JPEG_QUALITY, bos);
                    String b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
                    urls.add("data:image/jpeg;base64," + b64);
                } finally {
                    if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
                    if (page != null) {
                        try { page.close(); } catch (Throwable ignored) { }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Encrypted or malformed PDF; caller already falls back safely.
        } finally {
            if (renderer != null) {
                try { renderer.close(); } catch (Throwable ignored) { }
            }
            if (pfd != null) {
                try { pfd.close(); } catch (Throwable ignored) { }
            }
        }
        return urls;
    }
}

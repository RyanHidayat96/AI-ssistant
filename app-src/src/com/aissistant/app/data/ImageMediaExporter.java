package com.aissistant.app.data;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

import com.aissistant.app.AttachmentContentProvider;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Handles saving chat images to MediaStore Gallery, staging shareable ContentProvider URIs,
 * copying image URIs to Clipboard, and probing image dimensions/metadata.
 */
public final class ImageMediaExporter {

    public static final class ImageInfo {
        public final String path;
        public final String displayName;
        public final int width;
        public final int height;
        public final long sizeBytes;
        public final String sizeLabel;
        public final String mimeType;
        public final String summary;

        ImageInfo(String path, String displayName, int width, int height, long sizeBytes,
                  String sizeLabel, String mimeType, String summary) {
            this.path = path;
            this.displayName = displayName;
            this.width = width;
            this.height = height;
            this.sizeBytes = sizeBytes;
            this.sizeLabel = sizeLabel;
            this.mimeType = mimeType;
            this.summary = summary;
        }
    }

    public static final class ExportResult {
        public final boolean ok;
        public final String displayName;
        public final String locationLabel;
        public final Uri uri;
        public final String error;

        ExportResult(boolean ok, String displayName, String locationLabel, Uri uri, String error) {
            this.ok = ok;
            this.displayName = displayName;
            this.locationLabel = locationLabel;
            this.uri = uri;
            this.error = error;
        }
    }

    public interface SaveCallback {
        void onComplete(ExportResult result);
    }

    private static final ExecutorService EXPORT_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private ImageMediaExporter() { }

    public static ImageInfo probeImage(String path, String rawName) {
        if (path == null || path.trim().isEmpty()) {
            return new ImageInfo("", rawName == null ? "" : rawName, 0, 0, 0L, "", "image/png", "");
        }
        File file = new File(path);
        String resolvedName = (rawName == null || rawName.trim().isEmpty()) ? file.getName() : rawName.trim();
        long sizeBytes = file.isFile() ? file.length() : 0L;
        int w = 0;
        int h = 0;
        String mime = AttachmentHelper.detectMimeType(resolvedName);
        if (file.isFile()) {
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(path, opts);
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    w = opts.outWidth;
                    h = opts.outHeight;
                }
                if (opts.outMimeType != null && !opts.outMimeType.trim().isEmpty()) {
                    mime = opts.outMimeType.trim();
                }
            } catch (Throwable ignored) { }
        }
        String sizeLabel = AttachmentHelper.formatFileSize(sizeBytes);
        String summary = AttachmentHelper.formatImageMetadata(resolvedName, w, h, sizeBytes, mime);
        return new ImageInfo(path, resolvedName, w, h, sizeBytes, sizeLabel, mime, summary);
    }

    /**
     * Returns a ContentProvider URI usable across apps. If the image sits outside app-managed
     * attachment directories (e.g. a screenshot saved in /sdcard or /data/local/tmp), copies it
     * byte-for-byte into internal attachments storage so AttachmentContentProvider can serve it safely.
     */
    public static Uri ensureShareableUri(Context context, String path, String rawName) {
        if (context == null || path == null || path.trim().isEmpty()) return null;
        File src = new File(path);
        if (!src.isFile()) return null;
        Uri existing = AttachmentContentProvider.uriForFile(context, src);
        if (existing != null) return existing;

        String cleanName = prepareExportMeta(rawName, path).optString("displayName", "");
        if (cleanName.isEmpty() || !AttachmentHelper.validateProviderFileName(cleanName)) {
            cleanName = "image.png";
        }
        File dir = new File(context.getFilesDir(), "attachments");
        dir.mkdirs();
        File staged = new File(dir, "share_" + System.currentTimeMillis() + "_" + cleanName);
        if (!AttachmentHelper.validateProviderFileName(staged.getName())) {
            staged = new File(dir, "share_" + System.currentTimeMillis() + ".png");
        }
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(staged)) {
            copyStream(in, out);
        } catch (Throwable t) {
            if (staged.exists()) staged.delete();
            return null;
        }
        return AttachmentContentProvider.uriForFile(context, staged);
    }

    public static void saveToGalleryAsync(final Context context,
                                          final String path,
                                          final String rawName,
                                          final SaveCallback callback) {
        final Context appCtx = context == null ? null : context.getApplicationContext();
        EXPORT_EXECUTOR.execute(new Runnable() {
            @Override public void run() {
                final ExportResult result = saveToGallerySync(appCtx, path, rawName);
                if (callback != null) {
                    MAIN_HANDLER.post(new Runnable() {
                        @Override public void run() { callback.onComplete(result); }
                    });
                }
            }
        });
    }

    private static ExportResult saveToGallerySync(Context context, String path, String rawName) {
        if (context == null || path == null || path.trim().isEmpty()) {
            return new ExportResult(false, "", "", null, "Missing image path");
        }
        File src = new File(path);
        if (!src.isFile()) {
            return new ExportResult(false, "", "", null, "Image file not found");
        }

        JSONObject meta = prepareExportMeta(rawName, path);
        String displayName = meta.optString("displayName", src.getName());
        String mimeType = meta.optString("mimeType", AttachmentHelper.detectMimeType(displayName));
        if (!mimeType.startsWith("image/")) mimeType = "image/png";
        String relativeDir = meta.optString("relativeDir", "Pictures/AI-ssistant");

        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
            values.put(MediaStore.Images.Media.MIME_TYPE, mimeType);
            values.put(MediaStore.Images.Media.RELATIVE_PATH, relativeDir);
            values.put(MediaStore.Images.Media.IS_PENDING, 1);

            Uri uri = null;
            try {
                uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri == null) {
                    return new ExportResult(false, displayName, relativeDir, null, "MediaStore insert failed");
                }
                try (InputStream in = new FileInputStream(src);
                     OutputStream out = resolver.openOutputStream(uri)) {
                    if (out == null) {
                        throw new IllegalStateException("Cannot open MediaStore output stream");
                    }
                    copyStream(in, out);
                }
                ContentValues ready = new ContentValues();
                ready.put(MediaStore.Images.Media.IS_PENDING, 0);
                resolver.update(uri, ready, null, null);
                return new ExportResult(true, displayName, relativeDir + "/" + displayName, uri, "");
            } catch (Throwable t) {
                if (uri != null) {
                    try { resolver.delete(uri, null, null); } catch (Throwable ignored) { }
                }
                String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                return new ExportResult(false, displayName, relativeDir, null, msg);
            }
        }

        // Legacy Android 8-9 fallback (WRITE_EXTERNAL_STORAGE maxSdkVersion=28)
        try {
            File picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
            File targetDir = new File(picturesDir, "AI-ssistant");
            if (!targetDir.exists() && !targetDir.mkdirs()) {
                return new ExportResult(false, displayName, relativeDir, null, "Cannot create Pictures/AI-ssistant");
            }
            File dst = uniqueDestFile(targetDir, displayName);
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = new FileOutputStream(dst)) {
                copyStream(in, out);
            }
            MediaScannerConnection.scanFile(context, new String[]{dst.getAbsolutePath()},
                    new String[]{mimeType}, null);
            return new ExportResult(true, dst.getName(), relativeDir + "/" + dst.getName(),
                    Uri.fromFile(dst), "");
        } catch (Throwable t) {
            String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            return new ExportResult(false, displayName, relativeDir, null, msg);
        }
    }

    public static boolean shareImage(Context context, String path, String rawName, String chooserTitle) {
        if (context == null) return false;
        Uri uri = ensureShareableUri(context, path, rawName);
        if (uri == null) return false;
        String displayName = prepareExportMeta(rawName, path).optString("displayName", "image.png");
        String mimeType = AttachmentHelper.detectMimeType(displayName);
        if (!mimeType.startsWith("image/")) mimeType = "image/*";

        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(mimeType);
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(ClipData.newRawUri(displayName, uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            Intent chooser = Intent.createChooser(send, chooserTitle);
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(chooser);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean copyImageToClipboard(Context context, String path, String rawName) {
        if (context == null) return false;
        Uri uri = ensureShareableUri(context, path, rawName);
        if (uri == null) return false;
        try {
            ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) return false;
            String displayName = prepareExportMeta(rawName, path).optString("displayName", "image.png");
            ClipData clip = ClipData.newUri(context.getContentResolver(), displayName, uri);
            clipboard.setPrimaryClip(clip);
            return clipboard.hasPrimaryClip();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static JSONObject prepareExportMeta(String rawName, String path) {
        try {
            String json = AttachmentHelper.prepareImageExport(rawName, path, System.currentTimeMillis());
            if (json != null && !json.isEmpty()) return new JSONObject(json);
        } catch (Throwable ignored) { }
        return new JSONObject();
    }

    private static File uniqueDestFile(File dir, String displayName) {
        File candidate = new File(dir, displayName);
        if (!candidate.exists()) return candidate;
        int dot = displayName.lastIndexOf('.');
        String stem = dot > 0 ? displayName.substring(0, dot) : displayName;
        String ext = dot > 0 ? displayName.substring(dot) : "";
        for (int n = 1; n <= 999; n++) {
            File alt = new File(dir, stem + " (" + n + ")" + ext);
            if (!alt.exists()) return alt;
        }
        return new File(dir, stem + "_" + System.currentTimeMillis() + ext);
    }

    private static void copyStream(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        out.flush();
    }
}

package com.aissistant.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import com.aissistant.app.data.AttachmentHelper;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

/**
 * Lightweight zero-AndroidX read-only ContentProvider serving saved chat attachments safely
 * across Android 7–16 without FileUriExposedException.
 */
public final class AttachmentContentProvider extends ContentProvider {

    public static final String AUTHORITY = "com.aissistant.app.attachments";
    private static final String[] DEFAULT_COLUMNS = {
            OpenableColumns.DISPLAY_NAME,
            OpenableColumns.SIZE
    };

    public static Uri uriForFile(Context context, File file) {
        if (context == null || file == null) return null;
        try {
            String target = file.getCanonicalPath();
            File extBase = context.getExternalFilesDir(null);
            if (extBase != null) {
                File extAttach = new File(extBase, "attachments");
                String extRoot = extAttach.getCanonicalPath();
                if (target.startsWith(extRoot + File.separator)) {
                    String name = target.substring(extRoot.length() + 1);
                    if (AttachmentHelper.validateProviderFileName(name)) {
                        return new Uri.Builder()
                                .scheme("content")
                                .authority(AUTHORITY)
                                .appendPath("ext")
                                .appendPath(name)
                                .build();
                    }
                }
            }
            File intAttach = new File(context.getFilesDir(), "attachments");
            String intRoot = intAttach.getCanonicalPath();
            if (target.startsWith(intRoot + File.separator)) {
                String name = target.substring(intRoot.length() + 1);
                if (AttachmentHelper.validateProviderFileName(name)) {
                    return new Uri.Builder()
                            .scheme("content")
                            .authority(AUTHORITY)
                            .appendPath("int")
                            .appendPath(name)
                            .build();
                }
            }
            if (target.toLowerCase(java.util.Locale.ROOT).endsWith(".apk")) {
                File apkAttach = new File(new File(context.getFilesDir(), "tools"), "apks");
                String apkRoot = apkAttach.getCanonicalPath();
                if (target.startsWith(apkRoot + File.separator)) {
                    String name = target.substring(apkRoot.length() + 1);
                    if (AttachmentHelper.validateProviderFileName(name)) {
                        return new Uri.Builder()
                                .scheme("content")
                                .authority(AUTHORITY)
                                .appendPath("apk")
                                .appendPath(name)
                                .build();
                    }
                }
                File sbApkAttach = new File(new File(context.getFilesDir(), "tools-sandbox"), "apks");
                String sbApkRoot = sbApkAttach.getCanonicalPath();
                if (target.startsWith(sbApkRoot + File.separator)) {
                    String name = target.substring(sbApkRoot.length() + 1);
                    if (AttachmentHelper.validateProviderFileName(name)) {
                        return new Uri.Builder()
                                .scheme("content")
                                .authority(AUTHORITY)
                                .appendPath("apk_sb")
                                .appendPath(name)
                                .build();
                    }
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private File resolveFile(Uri uri) {
        Context ctx = getContext();
        if (ctx == null || uri == null || !AUTHORITY.equals(uri.getAuthority())) return null;
        List<String> segs = uri.getPathSegments();
        if (segs == null || segs.size() != 2) return null;
        String scope = segs.get(0);
        String name = segs.get(1);
        if (!AttachmentHelper.validateProviderFileName(name)) return null;
        File dir = null;
        if ("ext".equals(scope)) {
            File extBase = ctx.getExternalFilesDir(null);
            if (extBase != null) dir = new File(extBase, "attachments");
        } else if ("int".equals(scope)) {
            dir = new File(ctx.getFilesDir(), "attachments");
        } else if ("apk".equals(scope) && name.toLowerCase(java.util.Locale.ROOT).endsWith(".apk")) {
            dir = new File(new File(ctx.getFilesDir(), "tools"), "apks");
        } else if ("apk_sb".equals(scope) && name.toLowerCase(java.util.Locale.ROOT).endsWith(".apk")) {
            dir = new File(new File(ctx.getFilesDir(), "tools-sandbox"), "apks");
        }
        if (dir == null) return null;
        try {
            String dirCanon = dir.getCanonicalPath();
            File target = new File(dir, name);
            String targetCanon = target.getCanonicalPath();
            if (!targetCanon.startsWith(dirCanon + File.separator)) return null;
            return target;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        File f = resolveFile(uri);
        if (f != null) {
            return AttachmentHelper.detectMimeType(f.getName());
        }
        String last = uri == null ? "" : uri.getLastPathSegment();
        return AttachmentHelper.detectMimeType(last == null ? "" : last);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File file = resolveFile(uri);
        if (file == null || !file.isFile()) return null;
        String[] cols = (projection != null && projection.length > 0) ? projection : DEFAULT_COLUMNS;
        String[] resolvedCols = new String[cols.length];
        Object[] values = new Object[cols.length];
        int count = 0;
        for (String col : cols) {
            if (OpenableColumns.DISPLAY_NAME.equals(col)) {
                resolvedCols[count] = OpenableColumns.DISPLAY_NAME;
                values[count++] = file.getName();
            } else if (OpenableColumns.SIZE.equals(col)) {
                resolvedCols[count] = OpenableColumns.SIZE;
                values[count++] = file.length();
            }
        }
        String[] outCols = new String[count];
        Object[] outVals = new Object[count];
        System.arraycopy(resolvedCols, 0, outCols, 0, count);
        System.arraycopy(values, 0, outVals, 0, count);
        MatrixCursor cursor = new MatrixCursor(outCols, 1);
        cursor.addRow(outVals);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && !"r".equals(mode)) {
            throw new FileNotFoundException("Read-only attachment provider");
        }
        File file = resolveFile(uri);
        if (file == null || !file.isFile()) {
            throw new FileNotFoundException("Attachment not found");
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }
}

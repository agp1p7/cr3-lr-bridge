package com.cr3bridge.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Custom ContentProvider that serves either SAF URIs (zero-copy proxy) or staged local cache files
 * under clean content://com.cr3bridge.app.provider/... URIs with image/x-canon-cr3 MIME type
 * and full OpenableColumns metadata for Adobe Lightroom Mobile.
 */
public final class Cr3BridgeProvider extends ContentProvider {

    public static final String AUTHORITY = "com.cr3bridge.app.provider";
    public static final String MIME_CR3 = "image/x-canon-cr3";

    private static final long ENTRY_TTL_MS = 30L * 60L * 1000L;
    private static final int PRUNE_THRESHOLD = 64;

    private static final ConcurrentHashMap<String, BridgeEntry> ENTRIES = new ConcurrentHashMap<>();

    private static final class BridgeEntry {
        final Uri safUri;
        final File localFile;
        final String displayName;
        final long size;
        final long createdAtMs;

        BridgeEntry(Uri safUri, File localFile, String displayName, long size) {
            this.safUri = safUri;
            this.localFile = localFile;
            this.displayName = displayName;
            this.size = size;
            this.createdAtMs = System.currentTimeMillis();
        }
    }

    private static void pruneStaleEntriesIfNeeded() {
        if (ENTRIES.size() <= PRUNE_THRESHOLD) return;
        long cutoff = System.currentTimeMillis() - ENTRY_TTL_MS;
        ENTRIES.entrySet().removeIf(e -> e.getValue().createdAtMs < cutoff);
    }

    public static Uri registerSaf(Uri safUri, String displayName, long size) {
        pruneStaleEntriesIfNeeded();
        String id = UUID.randomUUID().toString();
        ENTRIES.put(id, new BridgeEntry(safUri, null, displayName, size));
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("raw")
                .appendPath(id)
                .appendPath(displayName)
                .build();
    }

    public static Uri registerFile(File file, String displayName, long size) {
        pruneStaleEntriesIfNeeded();
        String id = UUID.randomUUID().toString();
        ENTRIES.put(id, new BridgeEntry(null, file, displayName, size));
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("cache")
                .appendPath(id)
                .appendPath(displayName)
                .build();
    }

    public static void clearRegisteredEntries() {
        ENTRIES.clear();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return MIME_CR3;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        BridgeEntry entry = resolveEntry(uri);
        if (entry == null) {
            return new MatrixCursor(projection != null ? projection : new String[]{
                    OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE
            });
        }

        String[] cols = projection;
        if (cols == null || cols.length == 0) {
            cols = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        }

        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            String col = cols[i];
            if (OpenableColumns.DISPLAY_NAME.equals(col)) {
                row[i] = entry.displayName;
            } else if (OpenableColumns.SIZE.equals(col)) {
                row[i] = entry.size;
            } else if ("mime_type".equals(col)) {
                row[i] = MIME_CR3;
            } else if ("_data".equals(col) && entry.localFile != null) {
                row[i] = entry.localFile.getAbsolutePath();
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        BridgeEntry entry = resolveEntry(uri);
        if (entry == null) {
            throw new FileNotFoundException("Unknown bridge URI: " + uri);
        }
        if (entry.localFile != null) {
            return ParcelFileDescriptor.open(entry.localFile, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        if (entry.safUri != null && getContext() != null) {
            return getContext().getContentResolver().openFileDescriptor(entry.safUri, "r");
        }
        throw new FileNotFoundException("Backing source missing for URI: " + uri);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    private static BridgeEntry resolveEntry(Uri uri) {
        if (uri == null) return null;
        List<String> segs = uri.getPathSegments();
        if (segs == null || segs.size() < 2) return null;
        return ENTRIES.get(segs.get(1));
    }
}

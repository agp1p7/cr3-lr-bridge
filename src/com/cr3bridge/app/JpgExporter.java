package com.cr3bridge.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.List;
import java.util.Locale;

/**
 * Losslessly extracts embedded full-res Track-1 JPEG (fallback: PRVW / THMB) from Canon .CR3
 * files and writes them directly into Android Gallery (Pictures/CR3Bridge) with zero re-encoding.
 */
public final class JpgExporter {

    private static final int MAX_JPEG_BYTES = 32 * 1024 * 1024;
    private static final String SUB_FOLDER = "CR3Bridge";

    public interface ProgressCallback {
        void onProgress(int completed, int total, String fileName);
    }

    public static final class ExportResult {
        public int exportedCount;
        public int failedCount;
        public String lastError = "";
    }

    private JpgExporter() {
    }

    public static ExportResult exportItemsToGallery(
            Context context,
            List<Cr3Item> items,
            ProgressCallback callback) {

        ExportResult result = new ExportResult();
        if (items == null || items.isEmpty()) return result;

        ContentResolver resolver = context.getContentResolver();
        int total = items.size();

        for (int i = 0; i < total; i++) {
            Cr3Item item = items.get(i);
            if (callback != null) {
                callback.onProgress(i, total, item.displayName);
            }
            try {
                byte[] jpegBytes = extractBestJpeg(resolver, item);
                String jpgName = toJpgFileName(item.displayName);
                saveJpegToGallery(context, resolver, jpgName, jpegBytes);
                result.exportedCount++;
            } catch (Exception e) {
                result.failedCount++;
                result.lastError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            }
            if (callback != null) {
                callback.onProgress(i + 1, total, item.displayName);
            }
        }
        return result;
    }

    private static byte[] extractBestJpeg(ContentResolver resolver, Cr3Item item) throws IOException {
        try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(item.safUri, "r")) {
            if (pfd == null) {
                throw new IOException("無法開啟檔案：" + item.displayName);
            }
            try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
                FileChannel ch = fis.getChannel();
                long size = item.fileSize > 0 ? item.fileSize : ch.size();
                Cr3Parser.Cr3Metadata meta = item.metadata;
                if (meta == null) {
                    meta = Cr3Parser.parse(ch, size);
                    item.metadata = meta;
                    item.metaLoaded = true;
                }

                long offset = -1;
                int length = 0;
                if (meta.fullJpegOffset >= 0 && meta.fullJpegLength > 0) {
                    offset = meta.fullJpegOffset;
                    length = meta.fullJpegLength;
                } else if (meta.prvwOffset >= 0 && meta.prvwLength > 0) {
                    offset = meta.prvwOffset;
                    length = meta.prvwLength;
                } else if (meta.thmbOffset >= 0 && meta.thmbLength > 0) {
                    offset = meta.thmbOffset;
                    length = meta.thmbLength;
                }

                if (offset < 0 || length <= 0 || length > MAX_JPEG_BYTES) {
                    throw new IOException("找不到內嵌 JPG：" + item.displayName);
                }

                byte[] data = new byte[length];
                ByteBuffer buf = ByteBuffer.wrap(data);
                ch.position(offset);
                while (buf.hasRemaining()) {
                    int n = ch.read(buf);
                    if (n < 0) break;
                }
                return data;
            }
        }
    }

    private static void saveJpegToGallery(
            Context context,
            ContentResolver resolver,
            String jpgName,
            byte[] jpegBytes) throws IOException {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, jpgName);
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            values.put(MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/" + SUB_FOLDER);
            values.put(MediaStore.Images.Media.IS_PENDING, 1);

            Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new IOException("無法寫入媒體庫：" + jpgName);
            }
            try (OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) {
                    throw new IOException("無法開啟輸出串流：" + jpgName);
                }
                out.write(jpegBytes);
                out.flush();
            } catch (IOException e) {
                resolver.delete(uri, null, null);
                throw e;
            }
            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(uri, values, null, null);
        } else {
            File dir = new File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    SUB_FOLDER);
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("無法建立相簿資料夾：" + dir.getAbsolutePath());
            }
            File outFile = new File(dir, jpgName);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(jpegBytes);
                fos.flush();
            }
            MediaScannerConnection.scanFile(
                    context,
                    new String[]{outFile.getAbsolutePath()},
                    new String[]{"image/jpeg"},
                    null);
        }
    }

    private static String toJpgFileName(String cr3Name) {
        if (cr3Name == null || cr3Name.isEmpty()) {
            return "export_" + System.currentTimeMillis() + ".jpg";
        }
        String lower = cr3Name.toLowerCase(Locale.US);
        if (lower.endsWith(".cr3")) {
            return cr3Name.substring(0, cr3Name.length() - 4) + ".jpg";
        }
        return cr3Name + ".jpg";
    }
}

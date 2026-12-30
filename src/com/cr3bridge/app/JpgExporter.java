package com.cr3bridge.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.ExifInterface;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Losslessly extracts embedded full-res Track-1 JPEG (with EXIF orientation patch if missing)
 * from Canon .CR3 files (and copies .JPG or converts .CR2/.HIF) into Pictures/CR3Bridge,
 * supporting cancellation and duplicate prevention.
 */
public final class JpgExporter {

    private static final int MAX_JPEG_BYTES = 32 * 1024 * 1024;
    private static final String SUB_FOLDER = "CR3Bridge";

    public interface ProgressCallback {
        void onProgress(int completed, int total, String fileName);
    }

    public static final class ExportResult {
        public int exportedCount;
        public int skippedCount;
        public int failedCount;
        public boolean cancelled;
        public String lastError = "";
        public final List<Cr3Item> touchedItems = new ArrayList<>();
    }

    private JpgExporter() {
    }

    public static ExportResult exportItemsToGallery(
            Context context,
            List<Cr3Item> items,
            AtomicBoolean cancelFlag,
            ProgressCallback callback) {

        ExportResult result = new ExportResult();
        if (items == null || items.isEmpty()) return result;

        ContentResolver resolver = context.getContentResolver();
        int total = items.size();

        for (int i = 0; i < total; i++) {
            if (cancelFlag != null && cancelFlag.get()) {
                result.cancelled = true;
                break;
            }
            Cr3Item item = items.get(i);
            if (callback != null) {
                callback.onProgress(i, total, item.displayName);
            }
            try {
                String jpgName = toJpgFileName(item.displayName);
                if (alreadyExistsInGallery(resolver, jpgName)) {
                    item.exportedJpg = true;
                    result.touchedItems.add(item);
                    result.skippedCount++;
                } else {
                    byte[] jpegBytes = loadOrExtractJpeg(context, resolver, item);
                    saveJpegToGallery(context, resolver, jpgName, jpegBytes);
                    item.exportedJpg = true;
                    result.touchedItems.add(item);
                    result.exportedCount++;
                }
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

    private static boolean alreadyExistsInGallery(ContentResolver resolver, String jpgName) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            String[] proj = new String[]{MediaStore.Images.Media._ID};
            String sel = MediaStore.Images.Media.DISPLAY_NAME + " = ? AND "
                    + MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?";
            String[] args = new String[]{jpgName, "%" + SUB_FOLDER + "%"};
            try (Cursor c = resolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, sel, args, null)) {
                return c != null && c.moveToFirst();
            } catch (Exception e) {
                return false;
            }
        } else {
            File outFile = new File(
                    new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), SUB_FOLDER),
                    jpgName);
            return outFile.exists() && outFile.length() > 0;
        }
    }

    private static byte[] loadOrExtractJpeg(
            Context context, ContentResolver resolver, Cr3Item item) throws IOException {
        if (item.hasPairedJpg()) {
            return copyAllBytes(resolver, item.pairedJpgUri);
        }
        if (item.mediaKind == Cr3Item.MediaKind.JPG) {
            return copyAllBytes(resolver, item.safUri);
        }
        if (item.isRawKind()) {
            try {
                return extractBestRawJpeg(context, resolver, item);
            } catch (IOException e) {
                if (item.mediaKind == Cr3Item.MediaKind.CR3) {
                    throw e;
                }
                // Fallback for stripped RAWs (e.g. DNG without embedded JPEG)
            }
        }
        Cr3BitmapDecoder.DecodedPreview res = Cr3BitmapDecoder.decodePreviewForKind(
                resolver, item.safUri, item.fileSize, item.mediaKind, item.metadata, true, 4096);
        if (res == null || res.bitmap == null) {
            throw new IOException("無法解碼影像：" + item.displayName);
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            res.bitmap.compress(Bitmap.CompressFormat.JPEG, 95, baos);
        } finally {
            res.bitmap.recycle();
        }
        return baos.toByteArray();
    }

    private static byte[] copyAllBytes(ContentResolver resolver, Uri uri) throws IOException {
        try (InputStream in = resolver.openInputStream(uri);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            if (in == null) throw new IOException("無法開啟檔案串流");
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        }
    }

    private static byte[] extractBestRawJpeg(
            Context context, ContentResolver resolver, Cr3Item item) throws IOException {
        byte[] data;
        int rawOrientation = 1;
        try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(item.safUri, "r")) {
            if (pfd == null) {
                throw new IOException("無法開啟檔案：" + item.displayName);
            }
            try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
                FileChannel ch = fis.getChannel();
                long size = item.fileSize > 0 ? item.fileSize : ch.size();
                Cr3Parser.Cr3Metadata meta = item.metadata;
                if (meta == null) {
                    meta = (item.mediaKind == Cr3Item.MediaKind.CR3)
                            ? Cr3Parser.parse(ch, size)
                            : TiffRawParser.parse(ch, size, item.mediaKind == Cr3Item.MediaKind.RAF);
                    item.metadata = meta;
                    item.metaLoaded = true;
                }
                rawOrientation = meta.orientation;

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

                data = new byte[length];
                ByteBuffer buf = ByteBuffer.wrap(data);
                ch.position(offset);
                while (buf.hasRemaining()) {
                    int n = ch.read(buf);
                    if (n < 0) break;
                }
            }
        }

        if (rawOrientation >= 2 && rawOrientation <= 8) {
            data = patchOrientationIfMissing(context, data, rawOrientation);
        }
        return data;
    }

    private static byte[] patchOrientationIfMissing(Context context, byte[] jpegBytes, int targetOrientation) {
        try {
            ExifInterface probe = new ExifInterface(new ByteArrayInputStream(jpegBytes));
            int existing = probe.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED);
            if (existing != ExifInterface.ORIENTATION_UNDEFINED
                    && existing != ExifInterface.ORIENTATION_NORMAL) {
                return jpegBytes;
            }
        } catch (Exception ignored) {
            // Attempt temp-file patch below
        }

        File tmp = null;
        try {
            tmp = File.createTempFile("cr3_orient_", ".jpg", context.getCacheDir());
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(jpegBytes);
            }
            ExifInterface exif = new ExifInterface(tmp.getAbsolutePath());
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(targetOrientation));
            exif.saveAttributes();
            try (FileInputStream fis = new FileInputStream(tmp);
                 ByteArrayOutputStream baos = new ByteArrayOutputStream((int) tmp.length())) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = fis.read(buf)) != -1) {
                    baos.write(buf, 0, n);
                }
                return baos.toByteArray();
            }
        } catch (Exception ignored) {
            return jpegBytes;
        } finally {
            if (tmp != null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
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

    private static String toJpgFileName(String srcName) {
        if (srcName == null || srcName.isEmpty()) {
            return "export_" + System.currentTimeMillis() + ".jpg";
        }
        String lower = srcName.toLowerCase(Locale.US);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return srcName;
        }
        int dot = srcName.lastIndexOf('.');
        if (dot > 0) {
            return srcName.substring(0, dot) + ".jpg";
        }
        return srcName + ".jpg";
    }
}

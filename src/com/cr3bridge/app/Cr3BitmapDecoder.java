package com.cr3bridge.app;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/**
 * Android-side wrapper around Cr3Parser that opens SAF ParcelFileDescriptors,
 * extracts the target embedded JPEG slice (PRVW/THMB or Track-1 full-res JPEG),
 * downsamples to the target edge size, and applies EXIF orientation rotation.
 */
public final class Cr3BitmapDecoder {

    public static final class DecodedPreview {
        public final Bitmap bitmap;
        public final Cr3Parser.Cr3Metadata metadata;
        public final boolean isFullRes;

        public DecodedPreview(Bitmap bitmap, Cr3Parser.Cr3Metadata metadata, boolean isFullRes) {
            this.bitmap = bitmap;
            this.metadata = metadata;
            this.isFullRes = isFullRes;
        }
    }

    private Cr3BitmapDecoder() {
    }

    public static Cr3Parser.Cr3Metadata readMetadata(ContentResolver resolver, Uri uri, long fileSizeHint) {
        try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "r")) {
            if (pfd == null) return new Cr3Parser.Cr3Metadata();
            try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
                FileChannel ch = fis.getChannel();
                long size = fileSizeHint > 0 ? fileSizeHint : safeSize(ch);
                return Cr3Parser.parse(ch, size);
            }
        } catch (Exception e) {
            return new Cr3Parser.Cr3Metadata();
        }
    }

    public static DecodedPreview decodePreview(
            ContentResolver resolver,
            Uri uri,
            long fileSizeHint,
            Cr3Parser.Cr3Metadata existingMeta,
            boolean preferFullRes,
            int maxEdgePx) {

        try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "r")) {
            if (pfd == null) return null;
            try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
                FileChannel ch = fis.getChannel();
                long size = fileSizeHint > 0 ? fileSizeHint : safeSize(ch);
                Cr3Parser.Cr3Metadata meta = existingMeta != null ? existingMeta : Cr3Parser.parse(ch, size);

                long offset = -1;
                int length = 0;
                boolean usedFullRes = false;

                if (preferFullRes) {
                    if (meta.fullJpegOffset >= 0 && meta.fullJpegLength > 0) {
                        offset = meta.fullJpegOffset;
                        length = meta.fullJpegLength;
                        usedFullRes = true;
                    } else if (meta.prvwOffset >= 0 && meta.prvwLength > 0) {
                        offset = meta.prvwOffset;
                        length = meta.prvwLength;
                    } else if (meta.thmbOffset >= 0 && meta.thmbLength > 0) {
                        offset = meta.thmbOffset;
                        length = meta.thmbLength;
                    }
                } else {
                    if (meta.prvwOffset >= 0 && meta.prvwLength > 0) {
                        offset = meta.prvwOffset;
                        length = meta.prvwLength;
                    } else if (meta.thmbOffset >= 0 && meta.thmbLength > 0) {
                        offset = meta.thmbOffset;
                        length = meta.thmbLength;
                    } else if (meta.fullJpegOffset >= 0 && meta.fullJpegLength > 0) {
                        offset = meta.fullJpegOffset;
                        length = meta.fullJpegLength;
                        usedFullRes = true;
                    }
                }

                if (offset < 0 || length <= 0 || length > 32 * 1024 * 1024) {
                    return new DecodedPreview(null, meta, false);
                }

                byte[] jpegBytes = readExact(ch, offset, length);
                Bitmap bmp = decodeSampledAndRotated(jpegBytes, maxEdgePx, meta.getRotationDegrees());
                return new DecodedPreview(bmp, meta, usedFullRes);
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap decodeSampledAndRotated(byte[] jpegBytes, int maxEdgePx, int rotationDeg) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, bounds);

        int w = bounds.outWidth;
        int h = bounds.outHeight;
        if (w <= 0 || h <= 0) return null;

        int inSampleSize = 1;
        int maxDim = Math.max(w, h);
        while (maxDim / inSampleSize > maxEdgePx * 1.35) {
            inSampleSize *= 2;
        }

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = inSampleSize;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, opts);
        if (decoded == null) return null;

        if (rotationDeg == 0) {
            return decoded;
        }

        Matrix m = new Matrix();
        m.postRotate(rotationDeg);
        Bitmap rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), m, true);
        if (rotated != decoded) {
            decoded.recycle();
        }
        return rotated;
    }

    private static byte[] readExact(FileChannel ch, long offset, int length) throws IOException {
        byte[] data = new byte[length];
        ByteBuffer buf = ByteBuffer.wrap(data);
        ch.position(offset);
        while (buf.hasRemaining()) {
            int n = ch.read(buf);
            if (n < 0) break;
        }
        return data;
    }

    private static long safeSize(FileChannel ch) {
        try {
            return ch.size();
        } catch (IOException e) {
            return 0L;
        }
    }
}

package com.cr3bridge.app;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Locale;

/**
 * Android-side decoder supporting Canon .CR3 (via Cr3Parser random-access slices)
 * plus .CR2, .JPG/.JPEG, and .HIF/.HEIF via ExifInterface + BitmapFactory.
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

    public static Cr3Parser.Cr3Metadata readMetadataForKind(
            ContentResolver resolver, Uri uri, long fileSizeHint, Cr3Item.MediaKind kind) {
        if (kind == null || kind == Cr3Item.MediaKind.CR3) {
            return readMetadata(resolver, uri, fileSizeHint);
        }
        if (kind != Cr3Item.MediaKind.JPG && kind != Cr3Item.MediaKind.HIF) {
            return readTiffRawMetadata(resolver, uri, fileSizeHint, kind);
        }
        return readExifMetadata(resolver, uri, kind);
    }

    public static DecodedPreview decodePreviewForKind(
            ContentResolver resolver,
            Uri uri,
            long fileSizeHint,
            Cr3Item.MediaKind kind,
            Cr3Parser.Cr3Metadata existingMeta,
            boolean preferFullRes,
            int maxEdgePx) {
        if (kind == null || kind == Cr3Item.MediaKind.CR3) {
            return decodePreview(resolver, uri, fileSizeHint, existingMeta, preferFullRes, maxEdgePx);
        }
        if (kind != Cr3Item.MediaKind.JPG && kind != Cr3Item.MediaKind.HIF) {
            return decodeTiffRawPreview(resolver, uri, fileSizeHint, kind, existingMeta, preferFullRes, maxEdgePx);
        }
        return decodeStandardImage(resolver, uri, kind, existingMeta, maxEdgePx);
    }

    private static Cr3Parser.Cr3Metadata readTiffRawMetadata(
            ContentResolver resolver, Uri uri, long fileSizeHint, Cr3Item.MediaKind kind) {
        try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "r")) {
            if (pfd != null) {
                try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
                    FileChannel ch = fis.getChannel();
                    long size = fileSizeHint > 0 ? fileSizeHint : safeSize(ch);
                    Cr3Parser.Cr3Metadata meta = TiffRawParser.parse(ch, size, kind == Cr3Item.MediaKind.RAF);
                    if (meta != null && (meta.fullJpegLength > 0 || !meta.cameraModel.isEmpty())) {
                        return meta;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return readExifMetadata(resolver, uri, kind);
    }

    private static DecodedPreview decodeTiffRawPreview(
            ContentResolver resolver,
            Uri uri,
            long fileSizeHint,
            Cr3Item.MediaKind kind,
            Cr3Parser.Cr3Metadata existingMeta,
            boolean preferFullRes,
            int maxEdgePx) {
        try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "r")) {
            if (pfd != null) {
                try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
                    FileChannel ch = fis.getChannel();
                    long size = fileSizeHint > 0 ? fileSizeHint : safeSize(ch);
                    Cr3Parser.Cr3Metadata meta = existingMeta != null
                            ? existingMeta
                            : TiffRawParser.parse(ch, size, kind == Cr3Item.MediaKind.RAF);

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

                    if (offset >= 0 && length > 0 && length <= 32 * 1024 * 1024) {
                        byte[] jpegBytes = readExact(ch, offset, length);
                        Bitmap bmp = decodeSampledAndRotated(jpegBytes, maxEdgePx, meta.getRotationDegrees());
                        if (bmp != null) {
                            return new DecodedPreview(bmp, meta, usedFullRes);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return decodeStandardImage(resolver, uri, kind, existingMeta, maxEdgePx);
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

    private static Cr3Parser.Cr3Metadata readExifMetadata(
            ContentResolver resolver, Uri uri, Cr3Item.MediaKind kind) {
        Cr3Parser.Cr3Metadata meta = new Cr3Parser.Cr3Metadata();
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) return meta;
            ExifInterface exif = new ExifInterface(in);
            String model = exif.getAttribute(ExifInterface.TAG_MODEL);
            if (model != null && !model.trim().isEmpty()) {
                meta.cameraModel = model.trim();
            } else {
                meta.cameraModel = kind.name();
            }
            String lens = exif.getAttribute("LensModel");
            if (lens != null) meta.lensModel = lens.trim();

            String exp = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME);
            if (exp != null && !exp.isEmpty()) {
                try {
                    double sec = Double.parseDouble(exp);
                    if (sec > 0 && sec < 1.0) {
                        meta.shutterSpeed = "1/" + Math.round(1.0 / sec) + "s";
                    } else if (sec >= 1.0) {
                        meta.shutterSpeed = String.format(Locale.US, sec == Math.rint(sec) ? "%.0fs" : "%.1fs", sec);
                    }
                } catch (NumberFormatException ignored) {
                }
            }

            String fnum = exif.getAttribute(ExifInterface.TAG_F_NUMBER);
            if (fnum != null && !fnum.isEmpty()) {
                try {
                    double f = Double.parseDouble(fnum);
                    if (f > 0) {
                        meta.aperture = Math.abs(f - Math.rint(f)) < 0.05
                                ? String.format(Locale.US, "f/%.0f", Math.rint(f))
                                : String.format(Locale.US, "f/%.1f", f);
                    }
                } catch (NumberFormatException ignored) {
                }
            }

            String iso = exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS);
            if (iso == null || iso.isEmpty()) iso = exif.getAttribute("PhotographicSensitivity");
            if (iso != null && !iso.isEmpty()) meta.iso = iso.trim();

            double focal = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, -1.0);
            if (focal > 0) {
                meta.focalLength = Math.abs(focal - Math.rint(focal)) < 0.05
                        ? String.format(Locale.US, "%.0fmm", Math.rint(focal))
                        : String.format(Locale.US, "%.1fmm", focal);
            }

            String dt = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if (dt == null || dt.isEmpty()) dt = exif.getAttribute(ExifInterface.TAG_DATETIME);
            if (dt != null) meta.dateTimeOriginal = dt.trim();

            int orient = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (orient >= 1 && orient <= 8) meta.orientation = orient;
        } catch (Exception ignored) {
            if (meta.cameraModel.isEmpty()) meta.cameraModel = kind.name();
        }
        return meta;
    }

    private static DecodedPreview decodeStandardImage(
            ContentResolver resolver,
            Uri uri,
            Cr3Item.MediaKind kind,
            Cr3Parser.Cr3Metadata existingMeta,
            int maxEdgePx) {
        try {
            Cr3Parser.Cr3Metadata meta = existingMeta != null ? existingMeta : readExifMetadata(resolver, uri, kind);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = resolver.openInputStream(uri)) {
                if (in == null) return new DecodedPreview(null, meta, false);
                BitmapFactory.decodeStream(in, null, bounds);
            }

            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) {
                return new DecodedPreview(null, meta, false);
            }

            int inSampleSize = 1;
            int maxDim = Math.max(w, h);
            while (maxDim / inSampleSize > maxEdgePx * 1.35) {
                inSampleSize *= 2;
            }

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = inSampleSize;
            opts.inPreferredConfig = (maxEdgePx <= 512)
                    ? Bitmap.Config.RGB_565
                    : Bitmap.Config.ARGB_8888;
            Bitmap decoded;
            try (InputStream in = resolver.openInputStream(uri)) {
                if (in == null) return new DecodedPreview(null, meta, false);
                decoded = BitmapFactory.decodeStream(in, null, opts);
            }
            if (decoded == null) {
                return new DecodedPreview(null, meta, false);
            }

            int rot = meta.getRotationDegrees();
            if (rot != 0) {
                Matrix m = new Matrix();
                m.postRotate(rot);
                Bitmap rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), m, true);
                if (rotated != decoded) decoded.recycle();
                decoded = rotated;
            }
            return new DecodedPreview(decoded, meta, true);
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
        opts.inPreferredConfig = (maxEdgePx <= 512)
                ? Bitmap.Config.RGB_565
                : Bitmap.Config.ARGB_8888;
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

package com.cr3bridge.app;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Pure-Java Canon CR3 (ISOBMFF + embedded TIFF IFD) metadata and preview locator.
 * Uses random-access seeks via FileChannel so large mdat raw payloads are skipped in O(1).
 */
public final class Cr3Parser {

    // 85c0b687-820f-11e0-8111-f4ce462b6a48 (Canon metadata UUID inside moov)
    private static final byte[] UUID_CANON_META = new byte[]{
            (byte) 0x85, (byte) 0xC0, (byte) 0xB6, (byte) 0x87,
            (byte) 0x82, (byte) 0x0F, (byte) 0x11, (byte) 0xE0,
            (byte) 0x81, (byte) 0x11, (byte) 0xF4, (byte) 0xCE,
            (byte) 0x46, (byte) 0x2B, (byte) 0x6A, (byte) 0x48
    };

    // eaf42b5e-1c98-4b88-b9fb-b7dc406e4d16 (Canon PRVW preview UUID at top level)
    private static final byte[] UUID_CANON_PRVW = new byte[]{
            (byte) 0xEA, (byte) 0xF4, (byte) 0x2B, (byte) 0x5E,
            (byte) 0x1C, (byte) 0x98, (byte) 0x4B, (byte) 0x88,
            (byte) 0xB9, (byte) 0xFB, (byte) 0xB7, (byte) 0xDC,
            (byte) 0x40, (byte) 0x6E, (byte) 0x4D, (byte) 0x16
    };

    public static final class Cr3Metadata {
        public String cameraModel = "";
        public String lensModel = "";
        public String shutterSpeed = "";
        public String aperture = "";
        public String iso = "";
        public String focalLength = "";
        public String exposureBias = "";
        public String dateTimeOriginal = "";
        public int orientation = 1;

        public long thmbOffset = -1;
        public int thmbLength = 0;

        public long prvwOffset = -1;
        public int prvwLength = 0;

        public long fullJpegOffset = -1;
        public int fullJpegLength = 0;

        public int getRotationDegrees() {
            switch (orientation) {
                case 3:
                    return 180;
                case 6:
                    return 90;
                case 8:
                    return 270;
                default:
                    return 0;
            }
        }

        public String shortExifSummary() {
            StringBuilder sb = new StringBuilder();
            appendPart(sb, shutterSpeed, "  ");
            appendPart(sb, aperture, "  ");
            if (!iso.isEmpty()) {
                appendPart(sb, "ISO" + iso, "  ");
            }
            if (sb.length() == 0 && !cameraModel.isEmpty()) {
                return cameraModel;
            }
            return sb.toString();
        }

        public String fullExifSummary() {
            StringBuilder sb = new StringBuilder();
            appendPart(sb, cameraModel, " · ");
            appendPart(sb, lensModel, " · ");
            appendPart(sb, focalLength, " · ");
            appendPart(sb, shutterSpeed, " · ");
            appendPart(sb, aperture, " · ");
            if (!iso.isEmpty()) {
                appendPart(sb, "ISO " + iso, " · ");
            }
            appendPart(sb, exposureBias, " · ");
            if (sb.length() == 0) {
                return "Canon CR3";
            }
            return sb.toString();
        }

        private static void appendPart(StringBuilder sb, String part, String sep) {
            if (part == null || part.isEmpty()) return;
            if (sb.length() > 0) sb.append(sep);
            sb.append(part);
        }
    }

    private Cr3Parser() {
    }

    public static Cr3Metadata parse(FileChannel ch, long fileSize) throws IOException {
        Cr3Metadata meta = new Cr3Metadata();
        long limit = fileSize > 0 ? fileSize : ch.size();
        parseTopLevelBoxes(ch, 0L, limit, limit, meta);
        return meta;
    }

    private static void parseTopLevelBoxes(FileChannel ch, long start, long end, long fileSize, Cr3Metadata meta)
            throws IOException {
        long pos = start;
        while (pos + 8 <= end) {
            BoxHeader box = readBoxHeader(ch, pos, end);
            if (box == null) break;

            if ("moov".equals(box.type)) {
                if (box.payloadSize > 0 && box.payloadSize <= 4L * 1024L * 1024L) {
                    byte[] moovBuf = readBytes(ch, box.payloadStart, (int) box.payloadSize);
                    parseMoovChildrenFromBytes(ch, moovBuf, 0, moovBuf.length, box.payloadStart, fileSize, meta);
                } else {
                    parseMoovChildren(ch, box.payloadStart, box.end, fileSize, meta);
                }
            } else if ("uuid".equals(box.type) && box.payloadSize >= 16) {
                byte[] uuid = readBytes(ch, box.payloadStart, 16);
                if (bytesEqual(uuid, UUID_CANON_PRVW)) {
                    parseCanonPrvwUuid(ch, box.payloadStart + 16, box.end, meta);
                }
            }
            // mdat and other boxes are skipped in O(1) by advancing pos to box.end
            pos = box.end;
        }
    }

    private static void parseMoovChildrenFromBytes(
            FileChannel ch, byte[] buf, int start, int end, long baseFileOffset, long fileSize, Cr3Metadata meta)
            throws IOException {
        int pos = start;
        while (pos + 8 <= end) {
            BytesBox box = readBoxHeaderFromBytes(buf, pos, end);
            if (box == null) break;

            if ("uuid".equals(box.type) && box.payloadSize >= 16) {
                if (bytesEqualSlice(buf, box.payloadStart, UUID_CANON_META)) {
                    parseCanonMetaChildrenFromBytes(
                            buf, box.payloadStart + 16, box.end, baseFileOffset, meta);
                }
            } else if ("trak".equals(box.type)) {
                parseTrakFromBytes(ch, buf, box.payloadStart, box.end, fileSize, meta);
            }
            pos = box.end;
        }
    }

    private static void parseCanonMetaChildrenFromBytes(
            byte[] buf, int start, int end, long baseFileOffset, Cr3Metadata meta) {
        int pos = start;
        while (pos + 8 <= end) {
            BytesBox box = readBoxHeaderFromBytes(buf, pos, end);
            if (box == null) break;

            if ("CMT1".equals(box.type) || "CMT2".equals(box.type)) {
                int len = box.end - box.payloadStart;
                if (len >= 8 && len <= 1024 * 1024) {
                    byte[] tiff = new byte[len];
                    System.arraycopy(buf, box.payloadStart, tiff, 0, len);
                    parseTiffIfd(tiff, meta);
                }
            } else if ("THMB".equals(box.type)) {
                int scanLen = Math.min(128, box.end - box.payloadStart);
                if (scanLen > 3) {
                    int soiRel = findJpegSoiSlice(buf, box.payloadStart, scanLen);
                    if (soiRel >= 0) {
                        long absOffset = baseFileOffset + box.payloadStart + soiRel;
                        long jpegLen = (box.end - (box.payloadStart + soiRel));
                        if (jpegLen > 64 && jpegLen <= Integer.MAX_VALUE) {
                            meta.thmbOffset = absOffset;
                            meta.thmbLength = (int) jpegLen;
                        }
                    }
                }
            }
            pos = box.end;
        }
    }

    private static void parseTrakFromBytes(
            FileChannel ch, byte[] buf, int start, int end, long fileSize, Cr3Metadata meta)
            throws IOException {
        SampleLocation loc = new SampleLocation();
        parseTrakContainersFromBytes(buf, start, end, loc);
        if (loc.offset > 0 && loc.size > 1024 && loc.offset + loc.size <= fileSize) {
            byte[] magic = readBytes(ch, loc.offset, 3);
            if ((magic[0] & 0xFF) == 0xFF && (magic[1] & 0xFF) == 0xD8 && (magic[2] & 0xFF) == 0xFF) {
                if (loc.size > meta.fullJpegLength && loc.size <= Integer.MAX_VALUE) {
                    meta.fullJpegOffset = loc.offset;
                    meta.fullJpegLength = (int) loc.size;
                }
            }
        }
    }

    private static void parseTrakContainersFromBytes(byte[] buf, int start, int end, SampleLocation loc) {
        int pos = start;
        while (pos + 8 <= end) {
            BytesBox box = readBoxHeaderFromBytes(buf, pos, end);
            if (box == null) break;

            if ("mdia".equals(box.type) || "minf".equals(box.type) || "stbl".equals(box.type)) {
                parseTrakContainersFromBytes(buf, box.payloadStart, box.end, loc);
            } else if ("stco".equals(box.type)) {
                int len = box.end - box.payloadStart;
                if (len >= 12) {
                    long count = readUInt32BE(buf, box.payloadStart + 4);
                    if (count >= 1) {
                        loc.offset = readUInt32BE(buf, box.payloadStart + 8);
                    }
                }
            } else if ("co64".equals(box.type)) {
                int len = box.end - box.payloadStart;
                if (len >= 16) {
                    long count = readUInt32BE(buf, box.payloadStart + 4);
                    if (count >= 1) {
                        loc.offset = readInt64BE(buf, box.payloadStart + 8);
                    }
                }
            } else if ("stsz".equals(box.type)) {
                int len = box.end - box.payloadStart;
                if (len >= 12) {
                    long constantSize = readUInt32BE(buf, box.payloadStart + 4);
                    long sampleCount = readUInt32BE(buf, box.payloadStart + 8);
                    if (constantSize > 0) {
                        loc.size = constantSize;
                    } else if (sampleCount >= 1 && len >= 16) {
                        loc.size = readUInt32BE(buf, box.payloadStart + 12);
                    }
                }
            }
            pos = box.end;
        }
    }

    private static BytesBox readBoxHeaderFromBytes(byte[] buf, int pos, int containerEnd) {
        if (pos + 8 > containerEnd) return null;
        long size = readUInt32BE(buf, pos);
        String type = new String(buf, pos + 4, 4, StandardCharsets.US_ASCII);
        int headerLen = 8;

        if (size == 1) {
            if (pos + 16 > containerEnd) return null;
            size = readInt64BE(buf, pos + 8);
            headerLen = 16;
        } else if (size == 0) {
            size = containerEnd - pos;
        }

        if (size < headerLen) return null;
        long boxEndLong = pos + size;
        int boxEnd = (boxEndLong <= pos || boxEndLong > containerEnd) ? containerEnd : (int) boxEndLong;
        return new BytesBox(type, pos + headerLen, boxEnd);
    }

    private static int findJpegSoiSlice(byte[] data, int start, int length) {
        int limit = start + length - 3;
        for (int i = start; i <= limit; i++) {
            if ((data[i] & 0xFF) == 0xFF
                    && (data[i + 1] & 0xFF) == 0xD8
                    && (data[i + 2] & 0xFF) == 0xFF) {
                return i - start;
            }
        }
        return -1;
    }

    private static boolean bytesEqualSlice(byte[] buf, int offset, byte[] target) {
        if (offset < 0 || target == null || offset + target.length > buf.length) return false;
        for (int i = 0; i < target.length; i++) {
            if (buf[offset + i] != target[i]) return false;
        }
        return true;
    }

    private static final class BytesBox {
        final String type;
        final int payloadStart;
        final int end;
        final int payloadSize;

        BytesBox(String type, int payloadStart, int end) {
            this.type = type;
            this.payloadStart = payloadStart;
            this.end = end;
            this.payloadSize = Math.max(0, end - payloadStart);
        }
    }

    private static void parseMoovChildren(FileChannel ch, long start, long end, long fileSize, Cr3Metadata meta)
            throws IOException {
        long pos = start;
        while (pos + 8 <= end) {
            BoxHeader box = readBoxHeader(ch, pos, end);
            if (box == null) break;

            if ("uuid".equals(box.type) && box.payloadSize >= 16) {
                byte[] uuid = readBytes(ch, box.payloadStart, 16);
                if (bytesEqual(uuid, UUID_CANON_META)) {
                    parseCanonMetaChildren(ch, box.payloadStart + 16, box.end, meta);
                }
            } else if ("trak".equals(box.type)) {
                parseTrak(ch, box.payloadStart, box.end, fileSize, meta);
            }
            pos = box.end;
        }
    }

    private static void parseCanonMetaChildren(FileChannel ch, long start, long end, Cr3Metadata meta)
            throws IOException {
        long pos = start;
        while (pos + 8 <= end) {
            BoxHeader box = readBoxHeader(ch, pos, end);
            if (box == null) break;

            if ("CMT1".equals(box.type) || "CMT2".equals(box.type)) {
                long len = box.end - box.payloadStart;
                if (len >= 8 && len <= 1024 * 1024) {
                    byte[] tiff = readBytes(ch, box.payloadStart, (int) len);
                    parseTiffIfd(tiff, meta);
                }
            } else if ("THMB".equals(box.type)) {
                int scanLen = (int) Math.min(128L, box.end - box.payloadStart);
                if (scanLen > 3) {
                    byte[] head = readBytes(ch, box.payloadStart, scanLen);
                    int soiRel = findJpegSoi(head);
                    if (soiRel >= 0) {
                        long absOffset = box.payloadStart + soiRel;
                        long jpegLen = box.end - absOffset;
                        if (jpegLen > 64 && jpegLen <= Integer.MAX_VALUE) {
                            meta.thmbOffset = absOffset;
                            meta.thmbLength = (int) jpegLen;
                        }
                    }
                }
            }
            pos = box.end;
        }
    }

    private static void parseCanonPrvwUuid(FileChannel ch, long start, long end, Cr3Metadata meta)
            throws IOException {
        int probeLen = (int) Math.min(64L, end - start);
        if (probeLen < 12) return;
        byte[] probe = readBytes(ch, start, probeLen);

        for (int i = 4; i <= probe.length - 4; i++) {
            if (probe[i] == 'P' && probe[i + 1] == 'R' && probe[i + 2] == 'V' && probe[i + 3] == 'W') {
                long prvwBoxStart = start + i - 4;
                long prvwSize = readUInt32BE(probe, i - 4);
                long prvwEnd = (prvwSize >= 8 && prvwBoxStart + prvwSize <= end) ? (prvwBoxStart + prvwSize) : end;
                long prvwPayloadStart = prvwBoxStart + 8;
                int scanLen = (int) Math.min(128L, prvwEnd - prvwPayloadStart);
                if (scanLen > 3) {
                    byte[] head = readBytes(ch, prvwPayloadStart, scanLen);
                    int soiRel = findJpegSoi(head);
                    if (soiRel >= 0) {
                        long absOffset = prvwPayloadStart + soiRel;
                        long jpegLen = prvwEnd - absOffset;
                        if (jpegLen > 128 && jpegLen <= Integer.MAX_VALUE) {
                            meta.prvwOffset = absOffset;
                            meta.prvwLength = (int) jpegLen;
                        }
                    }
                }
                return;
            }
        }
    }

    private static void parseTrak(FileChannel ch, long start, long end, long fileSize, Cr3Metadata meta)
            throws IOException {
        SampleLocation loc = new SampleLocation();
        parseTrakContainers(ch, start, end, loc);
        if (loc.offset > 0 && loc.size > 1024 && loc.offset + loc.size <= fileSize) {
            byte[] magic = readBytes(ch, loc.offset, 3);
            if ((magic[0] & 0xFF) == 0xFF && (magic[1] & 0xFF) == 0xD8 && (magic[2] & 0xFF) == 0xFF) {
                if (loc.size > meta.fullJpegLength && loc.size <= Integer.MAX_VALUE) {
                    meta.fullJpegOffset = loc.offset;
                    meta.fullJpegLength = (int) loc.size;
                }
            }
        }
    }

    private static void parseTrakContainers(FileChannel ch, long start, long end, SampleLocation loc)
            throws IOException {
        long pos = start;
        while (pos + 8 <= end) {
            BoxHeader box = readBoxHeader(ch, pos, end);
            if (box == null) break;

            if ("mdia".equals(box.type) || "minf".equals(box.type) || "stbl".equals(box.type)) {
                parseTrakContainers(ch, box.payloadStart, box.end, loc);
            } else if ("stco".equals(box.type)) {
                long len = box.end - box.payloadStart;
                if (len >= 12) {
                    byte[] buf = readBytes(ch, box.payloadStart, 12);
                    long count = readUInt32BE(buf, 4);
                    if (count >= 1) {
                        loc.offset = readUInt32BE(buf, 8);
                    }
                }
            } else if ("co64".equals(box.type)) {
                long len = box.end - box.payloadStart;
                if (len >= 16) {
                    byte[] buf = readBytes(ch, box.payloadStart, 16);
                    long count = readUInt32BE(buf, 4);
                    if (count >= 1) {
                        loc.offset = readInt64BE(buf, 8);
                    }
                }
            } else if ("stsz".equals(box.type)) {
                long len = box.end - box.payloadStart;
                if (len >= 12) {
                    int readLen = (int) Math.min(16L, len);
                    byte[] buf = readBytes(ch, box.payloadStart, readLen);
                    long constantSize = readUInt32BE(buf, 4);
                    long sampleCount = readUInt32BE(buf, 8);
                    if (constantSize > 0) {
                        loc.size = constantSize;
                    } else if (sampleCount >= 1 && readLen >= 16) {
                        loc.size = readUInt32BE(buf, 12);
                    }
                }
            }
            pos = box.end;
        }
    }

    private static void parseTiffIfd(byte[] tiff, Cr3Metadata meta) {
        if (tiff.length < 10) return;
        ByteOrder order;
        if (tiff[0] == 'I' && tiff[1] == 'I') {
            order = ByteOrder.LITTLE_ENDIAN;
        } else if (tiff[0] == 'M' && tiff[1] == 'M') {
            order = ByteOrder.BIG_ENDIAN;
        } else {
            return;
        }

        ByteBuffer bb = ByteBuffer.wrap(tiff).order(order);
        int magic = bb.getShort(2) & 0xFFFF;
        if (magic != 42) return;

        long ifdOffsetLong = bb.getInt(4) & 0xFFFFFFFFL;
        if (ifdOffsetLong < 8 || ifdOffsetLong + 2 > tiff.length) return;
        int ifdOffset = (int) ifdOffsetLong;

        int entryCount = bb.getShort(ifdOffset) & 0xFFFF;
        int entriesStart = ifdOffset + 2;
        if (entriesStart + entryCount * 12L > tiff.length) {
            entryCount = (tiff.length - entriesStart) / 12;
        }

        for (int i = 0; i < entryCount; i++) {
            int pos = entriesStart + i * 12;
            int tag = bb.getShort(pos) & 0xFFFF;
            int type = bb.getShort(pos + 2) & 0xFFFF;
            long count = bb.getInt(pos + 4) & 0xFFFFFFFFL;
            int valueFieldOffset = pos + 8;

            switch (tag) {
                case 0x0110: { // Camera Model
                    String v = readTiffAscii(tiff, bb, type, count, valueFieldOffset);
                    if (!v.isEmpty()) meta.cameraModel = v;
                    break;
                }
                case 0x0112: { // Orientation
                    int orient = readTiffIntValue(bb, type, count, valueFieldOffset);
                    if (orient >= 1 && orient <= 8) meta.orientation = orient;
                    break;
                }
                case 0x0132: { // DateTime
                    if (meta.dateTimeOriginal.isEmpty()) {
                        String v = readTiffAscii(tiff, bb, type, count, valueFieldOffset);
                        if (!v.isEmpty()) meta.dateTimeOriginal = v;
                    }
                    break;
                }
                case 0x9003: { // DateTimeOriginal
                    String v = readTiffAscii(tiff, bb, type, count, valueFieldOffset);
                    if (!v.isEmpty()) meta.dateTimeOriginal = v;
                    break;
                }
                case 0xA434: { // LensModel
                    String v = readTiffAscii(tiff, bb, type, count, valueFieldOffset);
                    if (!v.isEmpty()) meta.lensModel = v;
                    break;
                }
                case 0x829A: { // ExposureTime (RATIONAL)
                    long[] rat = readTiffUnsignedRational(tiff, bb, type, valueFieldOffset);
                    if (rat != null && rat[1] > 0) {
                        meta.shutterSpeed = formatShutter(rat[0], rat[1]);
                    }
                    break;
                }
                case 0x829D: { // FNumber (RATIONAL)
                    long[] rat = readTiffUnsignedRational(tiff, bb, type, valueFieldOffset);
                    if (rat != null && rat[1] > 0) {
                        double f = (double) rat[0] / (double) rat[1];
                        meta.aperture = formatAperture(f);
                    }
                    break;
                }
                case 0x8827: { // ISOSpeedRatings (SHORT/LONG)
                    int isoVal = readTiffIntValue(bb, type, count, valueFieldOffset);
                    if (isoVal > 0) meta.iso = String.valueOf(isoVal);
                    break;
                }
                case 0x920A: { // FocalLength (RATIONAL)
                    long[] rat = readTiffUnsignedRational(tiff, bb, type, valueFieldOffset);
                    if (rat != null && rat[1] > 0) {
                        double mm = (double) rat[0] / (double) rat[1];
                        if (Math.abs(mm - Math.rint(mm)) < 0.05) {
                            meta.focalLength = String.format(Locale.US, "%.0fmm", Math.rint(mm));
                        } else {
                            meta.focalLength = String.format(Locale.US, "%.1fmm", mm);
                        }
                    }
                    break;
                }
                case 0x9204: { // ExposureBiasValue (SRATIONAL)
                    int[] srat = readTiffSignedRational(tiff, bb, type, valueFieldOffset);
                    if (srat != null && srat[1] != 0) {
                        double ev = (double) srat[0] / (double) srat[1];
                        if (Math.abs(ev) < 0.01) {
                            meta.exposureBias = "0 EV";
                        } else {
                            meta.exposureBias = String.format(Locale.US, "%+.1f EV", ev);
                        }
                    }
                    break;
                }
                default:
                    break;
            }
        }
    }

    private static String readTiffAscii(byte[] tiff, ByteBuffer bb, int type, long count, int valueFieldOffset) {
        if (type != 2 || count <= 0 || count > 512) return "";
        int len = (int) count;
        int start;
        if (len <= 4) {
            start = valueFieldOffset;
        } else {
            long off = bb.getInt(valueFieldOffset) & 0xFFFFFFFFL;
            if (off + len > tiff.length) return "";
            start = (int) off;
        }
        int actualLen = 0;
        while (actualLen < len && tiff[start + actualLen] != 0) {
            actualLen++;
        }
        return new String(tiff, start, actualLen, StandardCharsets.UTF_8).trim();
    }

    private static int readTiffIntValue(ByteBuffer bb, int type, long count, int valueFieldOffset) {
        if (count < 1) return -1;
        if (type == 3) { // SHORT
            return bb.getShort(valueFieldOffset) & 0xFFFF;
        } else if (type == 4) { // LONG
            return bb.getInt(valueFieldOffset);
        }
        return -1;
    }

    private static long[] readTiffUnsignedRational(byte[] tiff, ByteBuffer bb, int type, int valueFieldOffset) {
        if (type != 5 && type != 10) return null;
        long off = bb.getInt(valueFieldOffset) & 0xFFFFFFFFL;
        if (off + 8 > tiff.length) return null;
        int p = (int) off;
        long num = bb.getInt(p) & 0xFFFFFFFFL;
        long den = bb.getInt(p + 4) & 0xFFFFFFFFL;
        return new long[]{num, den};
    }

    private static int[] readTiffSignedRational(byte[] tiff, ByteBuffer bb, int type, int valueFieldOffset) {
        if (type != 10 && type != 5) return null;
        long off = bb.getInt(valueFieldOffset) & 0xFFFFFFFFL;
        if (off + 8 > tiff.length) return null;
        int p = (int) off;
        int num = bb.getInt(p);
        int den = bb.getInt(p + 4);
        return new int[]{num, den};
    }

    private static String formatShutter(long num, long den) {
        if (num == 0) return "";
        if (num < den) {
            long inv = Math.round((double) den / (double) num);
            return "1/" + inv + "s";
        }
        double sec = (double) num / (double) den;
        if (Math.abs(sec - Math.rint(sec)) < 0.05) {
            return String.format(Locale.US, "%.0fs", Math.rint(sec));
        }
        return String.format(Locale.US, "%.1fs", sec);
    }

    private static String formatAperture(double f) {
        if (f <= 0) return "";
        if (Math.abs(f - Math.rint(f)) < 0.05) {
            return String.format(Locale.US, "f/%.0f", Math.rint(f));
        }
        return String.format(Locale.US, "f/%.1f", f);
    }

    private static BoxHeader readBoxHeader(FileChannel ch, long pos, long containerEnd) throws IOException {
        if (pos + 8 > containerEnd) return null;
        byte[] hdr = readBytes(ch, pos, 8);
        long size = readUInt32BE(hdr, 0);
        String type = new String(hdr, 4, 4, StandardCharsets.US_ASCII);
        long headerLen = 8;

        if (size == 1) {
            if (pos + 16 > containerEnd) return null;
            byte[] ext = readBytes(ch, pos + 8, 8);
            size = readInt64BE(ext, 0);
            headerLen = 16;
        } else if (size == 0) {
            size = containerEnd - pos;
        }

        if (size < headerLen) return null;
        long boxEnd = pos + size;
        if (boxEnd <= pos || boxEnd > containerEnd) {
            boxEnd = containerEnd;
        }
        return new BoxHeader(type, pos + headerLen, boxEnd);
    }

    private static byte[] readBytes(FileChannel ch, long offset, int length) throws IOException {
        byte[] arr = new byte[length];
        ByteBuffer buf = ByteBuffer.wrap(arr);
        ch.position(offset);
        while (buf.hasRemaining()) {
            int n = ch.read(buf);
            if (n < 0) break;
        }
        return arr;
    }

    private static int findJpegSoi(byte[] data) {
        for (int i = 0; i <= data.length - 3; i++) {
            if ((data[i] & 0xFF) == 0xFF
                    && (data[i + 1] & 0xFF) == 0xD8
                    && (data[i + 2] & 0xFF) == 0xFF) {
                return i;
            }
        }
        return -1;
    }

    private static long readUInt32BE(byte[] b, int off) {
        return ((b[off] & 0xFFL) << 24)
                | ((b[off + 1] & 0xFFL) << 16)
                | ((b[off + 2] & 0xFFL) << 8)
                | (b[off + 3] & 0xFFL);
    }

    private static long readInt64BE(byte[] b, int off) {
        return ((b[off] & 0xFFL) << 56)
                | ((b[off + 1] & 0xFFL) << 48)
                | ((b[off + 2] & 0xFFL) << 40)
                | ((b[off + 3] & 0xFFL) << 32)
                | ((b[off + 4] & 0xFFL) << 24)
                | ((b[off + 5] & 0xFFL) << 16)
                | ((b[off + 6] & 0xFFL) << 8)
                | (b[off + 7] & 0xFFL);
    }

    private static boolean bytesEqual(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return false;
        }
        return true;
    }

    private static final class BoxHeader {
        final String type;
        final long payloadStart;
        final long end;
        final long payloadSize;

        BoxHeader(String type, long payloadStart, long end) {
            this.type = type;
            this.payloadStart = payloadStart;
            this.end = end;
            this.payloadSize = Math.max(0L, end - payloadStart);
        }
    }

    private static final class SampleLocation {
        long offset = -1;
        long size = 0;
    }
}

package com.cr3bridge.app;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java O(1) embedded JPEG preview and EXIF parser for multi-brand camera RAW formats:
 * Nikon (.NEF/.NRW), Sony (.ARW), Canon (.CR2), Fujifilm (.RAF), Adobe/Leica/Ricoh (.DNG),
 * Olympus/OM System (.ORF), and Panasonic (.RW2).
 * Zero Android imports so it runs directly in host JDK 17 tests.
 */
public final class TiffRawParser {

    private static final byte[] FUJI_MAGIC = "FUJIFILMCCD-RAW ".getBytes(StandardCharsets.US_ASCII);
    private static final int HEAD_BUF_MAX = 256 * 1024;
    private static final int MIN_JPEG_BYTES = 1024;
    private static final int MAX_JPEG_BYTES = 32 * 1024 * 1024;
    private static final int MAX_IFDS = 32;
    private static final int MAX_IFD_DEPTH = 3;

    private static final class JpegCandidate {
        final long offset;
        final int length;

        JpegCandidate(long offset, int length) {
            this.offset = offset;
            this.length = length;
        }
    }

    private static final class BufferReader {
        final FileChannel ch;
        final long fileSize;
        final byte[] head;
        final ByteOrder order;

        BufferReader(FileChannel ch, long fileSize, byte[] head, ByteOrder order) {
            this.ch = ch;
            this.fileSize = fileSize;
            this.head = head;
            this.order = order;
        }

        byte[] readRange(long offset, int length) throws IOException {
            if (offset < 0 || length <= 0 || offset + length > fileSize) return null;
            if (offset + length <= head.length) {
                byte[] out = new byte[length];
                System.arraycopy(head, (int) offset, out, 0, length);
                return out;
            }
            byte[] out = new byte[length];
            ByteBuffer bb = ByteBuffer.wrap(out);
            ch.position(offset);
            while (bb.hasRemaining()) {
                int n = ch.read(bb);
                if (n < 0) return null;
            }
            return out;
        }

        int readU16(byte[] buf, int pos) {
            if (order == ByteOrder.LITTLE_ENDIAN) {
                return (buf[pos] & 0xFF) | ((buf[pos + 1] & 0xFF) << 8);
            }
            return ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
        }

        long readU32(byte[] buf, int pos) {
            if (order == ByteOrder.LITTLE_ENDIAN) {
                return (buf[pos] & 0xFFL)
                        | ((buf[pos + 1] & 0xFFL) << 8)
                        | ((buf[pos + 2] & 0xFFL) << 16)
                        | ((buf[pos + 3] & 0xFFL) << 24);
            }
            return ((buf[pos] & 0xFFL) << 24)
                    | ((buf[pos + 1] & 0xFFL) << 16)
                    | ((buf[pos + 2] & 0xFFL) << 8)
                    | (buf[pos + 3] & 0xFFL);
        }

        int readI32(byte[] buf, int pos) {
            return (int) readU32(buf, pos);
        }

        boolean isJpegAt(long offset, long length) {
            if (offset < 0 || length < MIN_JPEG_BYTES || length > MAX_JPEG_BYTES) return false;
            if (offset + length > fileSize) return false;
            try {
                byte[] magic = readRange(offset, 3);
                return magic != null
                        && (magic[0] & 0xFF) == 0xFF
                        && (magic[1] & 0xFF) == 0xD8
                        && (magic[2] & 0xFF) == 0xFF;
            } catch (IOException e) {
                return false;
            }
        }
    }

    private TiffRawParser() {
    }

    public static Cr3Parser.Cr3Metadata parse(FileChannel ch, long fileSize) throws IOException {
        return parse(ch, fileSize, false);
    }

    public static Cr3Parser.Cr3Metadata parse(FileChannel ch, long fileSize, boolean isRafHint) throws IOException {
        Cr3Parser.Cr3Metadata meta = new Cr3Parser.Cr3Metadata();
        long limit = fileSize > 0 ? fileSize : ch.size();
        if (limit < 16) return meta;

        byte[] probe = readExact(ch, 0L, (int) Math.min(128L, limit));
        if (probe == null || probe.length < 8) return meta;

        if (isRafHint || startsWith(probe, FUJI_MAGIC)) {
            parseRaf(ch, limit, probe, meta);
            return meta;
        }

        int headLen = (int) Math.min((long) HEAD_BUF_MAX, limit);
        byte[] head = readExact(ch, 0L, headLen);
        if (head == null || head.length < 8) return meta;

        parseTiffContainer(ch, limit, head, meta);
        return meta;
    }

    private static void parseRaf(FileChannel ch, long limit, byte[] header, Cr3Parser.Cr3Metadata meta)
            throws IOException {
        if (!startsWith(header, FUJI_MAGIC) || header.length < 0x5C) {
            return;
        }
        long jpegOffset = readU32BE(header, 0x54);
        long jpegLength = readU32BE(header, 0x58);
        if (jpegOffset <= 0 || jpegLength < MIN_JPEG_BYTES || jpegLength > MAX_JPEG_BYTES) {
            return;
        }
        if (jpegOffset + jpegLength > limit) {
            return;
        }
        byte[] magic = readExact(ch, jpegOffset, 3);
        if (magic == null
                || (magic[0] & 0xFF) != 0xFF
                || (magic[1] & 0xFF) != 0xD8
                || (magic[2] & 0xFF) != 0xFF) {
            return;
        }

        meta.fullJpegOffset = jpegOffset;
        meta.fullJpegLength = (int) jpegLength;
        meta.prvwOffset = jpegOffset;
        meta.prvwLength = (int) jpegLength;

        int appScanLen = (int) Math.min(65536L, jpegLength);
        byte[] jpegHead = readExact(ch, jpegOffset, appScanLen);
        if (jpegHead != null) {
            parseJpegApp1Exif(jpegHead, meta);
        }
    }

    private static void parseJpegApp1Exif(byte[] jpegHead, Cr3Parser.Cr3Metadata meta) {
        int pos = 2; // Skip SOI 0xFF 0xD8
        while (pos + 4 <= jpegHead.length) {
            if ((jpegHead[pos] & 0xFF) != 0xFF) break;
            int marker = jpegHead[pos + 1] & 0xFF;
            while (marker == 0xFF && pos + 2 < jpegHead.length) {
                pos++;
                marker = jpegHead[pos + 1] & 0xFF;
            }
            if (marker == 0xDA || marker == 0xD9) break; // SOS / EOI
            int segLen = ((jpegHead[pos + 2] & 0xFF) << 8) | (jpegHead[pos + 3] & 0xFF);
            if (segLen < 2) break;
            int payloadStart = pos + 4;
            int payloadEnd = payloadStart + segLen - 2;
            if (payloadEnd > jpegHead.length) break;

            if (marker == 0xE1 && segLen >= 16
                    && jpegHead[payloadStart] == 'E'
                    && jpegHead[payloadStart + 1] == 'x'
                    && jpegHead[payloadStart + 2] == 'i'
                    && jpegHead[payloadStart + 3] == 'f'
                    && jpegHead[payloadStart + 4] == 0
                    && jpegHead[payloadStart + 5] == 0) {
                int tiffLen = payloadEnd - (payloadStart + 6);
                byte[] tiffBytes = new byte[tiffLen];
                System.arraycopy(jpegHead, payloadStart + 6, tiffBytes, 0, tiffLen);
                parseTiffContainer(null, tiffBytes.length, tiffBytes, meta);
                return;
            }
            pos = payloadEnd;
        }
    }

    private static void parseTiffContainer(
            FileChannel ch, long limit, byte[] head, Cr3Parser.Cr3Metadata meta) {
        if (head.length < 8) return;
        ByteOrder order;
        if (head[0] == 'I' && head[1] == 'I') {
            order = ByteOrder.LITTLE_ENDIAN;
        } else if (head[0] == 'M' && head[1] == 'M') {
            order = ByteOrder.BIG_ENDIAN;
        } else {
            return;
        }

        BufferReader reader = new BufferReader(ch, limit, head, order);
        int magic = reader.readU16(head, 2);
        // 42 = standard TIFF (NEF/ARW/CR2/DNG), 0x4F52/0x5352 = Olympus ORF, 0x0055 = Panasonic RW2
        if (magic != 42 && magic != 0x4F52 && magic != 0x5352 && magic != 0x0055) {
            return;
        }

        long firstIfd = reader.readU32(head, 4);
        Set<Long> visited = new HashSet<>();
        List<JpegCandidate> candidates = new ArrayList<>();
        String[] makeHolder = new String[]{""};

        traverseIfdChain(reader, firstIfd, 0, visited, candidates, meta, makeHolder);

        if (meta.cameraModel.isEmpty() && !makeHolder[0].isEmpty()) {
            meta.cameraModel = makeHolder[0];
        }

        if (!candidates.isEmpty()) {
            Collections.sort(candidates, new Comparator<JpegCandidate>() {
                @Override
                public int compare(JpegCandidate a, JpegCandidate b) {
                    return Integer.compare(b.length, a.length);
                }
            });
            JpegCandidate largest = candidates.get(0);
            meta.fullJpegOffset = largest.offset;
            meta.fullJpegLength = largest.length;

            if (candidates.size() >= 3) {
                JpegCandidate mid = candidates.get(1);
                JpegCandidate smallest = candidates.get(candidates.size() - 1);
                meta.prvwOffset = mid.offset;
                meta.prvwLength = mid.length;
                meta.thmbOffset = smallest.offset;
                meta.thmbLength = smallest.length;
            } else if (candidates.size() == 2) {
                JpegCandidate smallest = candidates.get(1);
                meta.prvwOffset = largest.offset;
                meta.prvwLength = largest.length;
                if (smallest.offset != largest.offset) {
                    meta.thmbOffset = smallest.offset;
                    meta.thmbLength = smallest.length;
                }
            } else {
                meta.prvwOffset = largest.offset;
                meta.prvwLength = largest.length;
            }
        }
    }

    private static void traverseIfdChain(
            BufferReader reader,
            long ifdOffset,
            int depth,
            Set<Long> visited,
            List<JpegCandidate> candidates,
            Cr3Parser.Cr3Metadata meta,
            String[] makeHolder) {

        long current = ifdOffset;
        while (current >= 8 && current + 6 <= reader.fileSize
                && depth <= MAX_IFD_DEPTH
                && visited.size() < MAX_IFDS
                && visited.add(current)) {

            long nextIfd = parseSingleIfd(reader, current, depth, visited, candidates, meta, makeHolder);
            current = nextIfd;
        }
    }

    private static long parseSingleIfd(
            BufferReader reader,
            long ifdOffset,
            int depth,
            Set<Long> visited,
            List<JpegCandidate> candidates,
            Cr3Parser.Cr3Metadata meta,
            String[] makeHolder) {

        try {
            byte[] countBuf = reader.readRange(ifdOffset, 2);
            if (countBuf == null) return 0L;
            int count = reader.readU16(countBuf, 0);
            if (count <= 0 || count > 512) return 0L;

            int entriesBytes = count * 12;
            byte[] table = reader.readRange(ifdOffset + 2, entriesBytes + 4);
            if (table == null) {
                table = reader.readRange(ifdOffset + 2, entriesBytes);
                if (table == null) return 0L;
            }

            long jpegIfOffset = -1L;
            long jpegIfLen = 0L;
            long stripOffset = -1L;
            long stripLen = 0L;
            long rw2JpgOffset = -1L;
            long rw2JpgLen = 0L;
            List<Long> subIfds = null;
            long exifIfdOffset = -1L;

            for (int i = 0; i < count; i++) {
                int p = i * 12;
                int tag = reader.readU16(table, p);
                int type = reader.readU16(table, p + 2);
                long cnt = reader.readU32(table, p + 4);
                int valField = p + 8;

                switch (tag) {
                    case 0x010F: { // Make
                        if (makeHolder[0].isEmpty()) {
                            String v = readAscii(reader, table, type, cnt, valField);
                            if (!v.isEmpty()) makeHolder[0] = v;
                        }
                        break;
                    }
                    case 0x0110: { // Model
                        if (meta.cameraModel.isEmpty()) {
                            String v = readAscii(reader, table, type, cnt, valField);
                            if (!v.isEmpty()) meta.cameraModel = v;
                        }
                        break;
                    }
                    case 0x0112: { // Orientation
                        int orient = readIntValue(reader, table, type, cnt, valField);
                        if (orient >= 1 && orient <= 8 && meta.orientation == 1) {
                            meta.orientation = orient;
                        }
                        break;
                    }
                    case 0x0132: { // DateTime
                        if (meta.dateTimeOriginal.isEmpty()) {
                            String v = readAscii(reader, table, type, cnt, valField);
                            if (!v.isEmpty()) meta.dateTimeOriginal = v;
                        }
                        break;
                    }
                    case 0x9003: { // DateTimeOriginal
                        String v = readAscii(reader, table, type, cnt, valField);
                        if (!v.isEmpty()) meta.dateTimeOriginal = v;
                        break;
                    }
                    case 0xA434: { // LensModel
                        String v = readAscii(reader, table, type, cnt, valField);
                        if (!v.isEmpty()) meta.lensModel = v;
                        break;
                    }
                    case 0x829A: { // ExposureTime
                        long[] rat = readUnsignedRational(reader, table, type, valField);
                        if (rat != null && rat[1] > 0) {
                            meta.shutterSpeed = formatShutter(rat[0], rat[1]);
                        }
                        break;
                    }
                    case 0x829D: { // FNumber
                        long[] rat = readUnsignedRational(reader, table, type, valField);
                        if (rat != null && rat[1] > 0) {
                            meta.aperture = formatAperture((double) rat[0] / (double) rat[1]);
                        }
                        break;
                    }
                    case 0x8827: { // ISOSpeedRatings
                        int isoVal = readIntValue(reader, table, type, cnt, valField);
                        if (isoVal > 0 && meta.iso.isEmpty()) {
                            meta.iso = String.valueOf(isoVal);
                        }
                        break;
                    }
                    case 0x920A: { // FocalLength
                        long[] rat = readUnsignedRational(reader, table, type, valField);
                        if (rat != null && rat[1] > 0) {
                            double mm = (double) rat[0] / (double) rat[1];
                            meta.focalLength = Math.abs(mm - Math.rint(mm)) < 0.05
                                    ? String.format(Locale.US, "%.0fmm", Math.rint(mm))
                                    : String.format(Locale.US, "%.1fmm", mm);
                        }
                        break;
                    }
                    case 0x9204: { // ExposureBiasValue
                        int[] srat = readSignedRational(reader, table, type, valField);
                        if (srat != null && srat[1] != 0) {
                            double ev = (double) srat[0] / (double) srat[1];
                            meta.exposureBias = Math.abs(ev) < 0.01
                                    ? "0 EV"
                                    : String.format(Locale.US, "%+.1f EV", ev);
                        }
                        break;
                    }
                    case 0x8769: { // ExifIFD
                        long off = reader.readU32(table, valField);
                        if (off >= 8 && off < reader.fileSize) exifIfdOffset = off;
                        break;
                    }
                    case 0x014A: { // SubIFDs
                        subIfds = readU32Array(reader, table, type, cnt, valField, 16);
                        break;
                    }
                    case 0x0201: { // JPEGInterchangeFormat
                        long off = reader.readU32(table, valField);
                        if (off > 0) jpegIfOffset = off;
                        break;
                    }
                    case 0x0202: { // JPEGInterchangeFormatLength
                        long len = readLongScalar(reader, table, type, cnt, valField);
                        if (len > 0) jpegIfLen = len;
                        break;
                    }
                    case 0x0111: { // StripOffsets
                        List<Long> offs = readU32Array(reader, table, type, cnt, valField, 1);
                        if (offs != null && !offs.isEmpty()) stripOffset = offs.get(0);
                        break;
                    }
                    case 0x0117: { // StripByteCounts
                        if (cnt == 1) {
                            stripLen = readLongScalar(reader, table, type, cnt, valField);
                        } else if (cnt > 1 && cnt <= 64) {
                            List<Long> lens = readU32Array(reader, table, type, cnt, valField, (int) cnt);
                            if (lens != null) {
                                long sum = 0L;
                                for (Long l : lens) sum += l;
                                stripLen = sum;
                            }
                        }
                        break;
                    }
                    case 0x002E: { // Panasonic RW2 JpgFromRaw
                        if (cnt >= MIN_JPEG_BYTES && cnt <= MAX_JPEG_BYTES && (type == 7 || type == 1)) {
                            long off = reader.readU32(table, valField);
                            if (off > 0) {
                                rw2JpgOffset = off;
                                rw2JpgLen = cnt;
                            }
                        }
                        break;
                    }
                    default:
                        break;
                }
            }

            if (jpegIfOffset > 0 && jpegIfLen > 0 && reader.isJpegAt(jpegIfOffset, jpegIfLen)) {
                candidates.add(new JpegCandidate(jpegIfOffset, (int) jpegIfLen));
            }
            if (stripOffset > 0 && stripLen > 0 && reader.isJpegAt(stripOffset, stripLen)) {
                candidates.add(new JpegCandidate(stripOffset, (int) stripLen));
            }
            if (rw2JpgOffset > 0 && rw2JpgLen > 0 && reader.isJpegAt(rw2JpgOffset, rw2JpgLen)) {
                candidates.add(new JpegCandidate(rw2JpgOffset, (int) rw2JpgLen));
            }

            if (exifIfdOffset >= 8 && depth + 1 <= MAX_IFD_DEPTH && visited.size() < MAX_IFDS
                    && visited.add(exifIfdOffset)) {
                parseSingleIfd(reader, exifIfdOffset, depth + 1, visited, candidates, meta, makeHolder);
            }

            if (subIfds != null && depth + 1 <= MAX_IFD_DEPTH) {
                for (Long sub : subIfds) {
                    if (sub >= 8 && visited.size() < MAX_IFDS) {
                        traverseIfdChain(reader, sub, depth + 1, visited, candidates, meta, makeHolder);
                    }
                }
            }

            if (table.length >= entriesBytes + 4) {
                return reader.readU32(table, entriesBytes);
            }
            return 0L;
        } catch (IOException e) {
            return 0L;
        }
    }

    private static String readAscii(BufferReader reader, byte[] table, int type, long count, int valField)
            throws IOException {
        if (type != 2 || count <= 0 || count > 512) return "";
        int len = (int) count;
        byte[] src;
        int start;
        if (len <= 4) {
            src = table;
            start = valField;
        } else {
            long off = reader.readU32(table, valField);
            src = reader.readRange(off, len);
            if (src == null) return "";
            start = 0;
        }
        int actual = 0;
        while (actual < len && src[start + actual] != 0) {
            actual++;
        }
        return new String(src, start, actual, StandardCharsets.UTF_8).trim();
    }

    private static int readIntValue(BufferReader reader, byte[] table, int type, long count, int valField) {
        if (count < 1) return -1;
        if (type == 3) return reader.readU16(table, valField);
        if (type == 4) return reader.readI32(table, valField);
        return -1;
    }

    private static long readLongScalar(BufferReader reader, byte[] table, int type, long count, int valField) {
        if (count < 1) return 0L;
        if (type == 3) return reader.readU16(table, valField);
        if (type == 4) return reader.readU32(table, valField);
        return 0L;
    }

    private static List<Long> readU32Array(
            BufferReader reader, byte[] table, int type, long count, int valField, int maxItems)
            throws IOException {
        if (count <= 0) return null;
        int take = (int) Math.min(count, maxItems);
        List<Long> out = new ArrayList<>(take);
        if (type == 3) { // SHORT
            if (count <= 2) {
                for (int i = 0; i < take; i++) {
                    out.add((long) reader.readU16(table, valField + i * 2));
                }
            } else {
                long off = reader.readU32(table, valField);
                byte[] buf = reader.readRange(off, take * 2);
                if (buf == null) return null;
                for (int i = 0; i < take; i++) {
                    out.add((long) reader.readU16(buf, i * 2));
                }
            }
            return out;
        }
        if (type == 4 || type == 13) { // LONG / IFD
            if (count == 1) {
                out.add(reader.readU32(table, valField));
            } else {
                long off = reader.readU32(table, valField);
                byte[] buf = reader.readRange(off, take * 4);
                if (buf == null) return null;
                for (int i = 0; i < take; i++) {
                    out.add(reader.readU32(buf, i * 4));
                }
            }
            return out;
        }
        return null;
    }

    private static long[] readUnsignedRational(BufferReader reader, byte[] table, int type, int valField)
            throws IOException {
        if (type != 5 && type != 10) return null;
        long off = reader.readU32(table, valField);
        byte[] buf = reader.readRange(off, 8);
        if (buf == null) return null;
        return new long[]{reader.readU32(buf, 0), reader.readU32(buf, 4)};
    }

    private static int[] readSignedRational(BufferReader reader, byte[] table, int type, int valField)
            throws IOException {
        if (type != 10 && type != 5) return null;
        long off = reader.readU32(table, valField);
        byte[] buf = reader.readRange(off, 8);
        if (buf == null) return null;
        return new int[]{reader.readI32(buf, 0), reader.readI32(buf, 4)};
    }

    private static String formatShutter(long num, long den) {
        if (num == 0) return "";
        if (num < den) {
            return "1/" + Math.round((double) den / (double) num) + "s";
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

    private static byte[] readExact(FileChannel ch, long offset, int length) throws IOException {
        if (ch == null || offset < 0 || length <= 0) return null;
        byte[] arr = new byte[length];
        ByteBuffer buf = ByteBuffer.wrap(arr);
        ch.position(offset);
        while (buf.hasRemaining()) {
            int n = ch.read(buf);
            if (n < 0) return null;
        }
        return arr;
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data == null || data.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) return false;
        }
        return true;
    }

    private static long readU32BE(byte[] b, int off) {
        return ((b[off] & 0xFFL) << 24)
                | ((b[off + 1] & 0xFFL) << 16)
                | ((b[off + 2] & 0xFFL) << 8)
                | (b[off + 3] & 0xFFL);
    }
}

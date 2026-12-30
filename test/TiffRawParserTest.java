import com.cr3bridge.app.Cr3Parser;
import com.cr3bridge.app.TiffRawParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Host JDK 17 test verifying TiffRawParser handles Nikon/Sony/Canon TIFF+SubIFD,
 * Panasonic RW2 (magic 0x0055, tag 0x002E), and Fujifilm RAF (0x54/0x58 + APP1 EXIF).
 */
public final class TiffRawParserTest {

    public static void main(String[] args) throws Exception {
        testNikonSonySubIfd();
        testPanasonicRw2();
        testFujifilmRaf();
        System.out.println("ALL TiffRawParserTest ASSERTIONS PASSED!");
    }

    private static void testNikonSonySubIfd() throws Exception {
        int thumbLen = 1500;
        int fullLen = 4096;
        int fileLen = 8192;
        byte[] buf = new byte[fileLen];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);

        // TIFF header
        buf[0] = 'I'; buf[1] = 'I';
        bb.putShort(2, (short) 42);
        bb.putInt(4, 8); // IFD0 offset

        int ifd0 = 8;
        int entries = 6;
        bb.putShort(ifd0, (short) entries);

        int modelOff = 200;
        int exifOff = 256;
        int subIfdArrOff = 400;
        int subIfd1 = 500;
        int thumbOff = 1000;
        int fullOff = 3000;

        writeAscii(buf, modelOff, "NIKON Z8\0");
        writeFakeJpeg(buf, thumbOff, thumbLen);
        writeFakeJpeg(buf, fullOff, fullLen);

        // IFD0 entries (sorted by tag)
        putEntry(bb, ifd0 + 2 + 0 * 12, 0x0110, 2, 9, modelOff); // Model
        putEntry(bb, ifd0 + 2 + 1 * 12, 0x0112, 3, 1, 6);        // Orientation = 6 (90 deg)
        putEntry(bb, ifd0 + 2 + 2 * 12, 0x014A, 4, 1, subIfd1);  // SubIFDs single offset
        putEntry(bb, ifd0 + 2 + 3 * 12, 0x0201, 4, 1, thumbOff); // JPEGInterchangeFormat
        putEntry(bb, ifd0 + 2 + 4 * 12, 0x0202, 4, 1, thumbLen); // JPEGInterchangeFormatLength
        putEntry(bb, ifd0 + 2 + 5 * 12, 0x8769, 4, 1, exifOff);  // ExifIFD
        bb.putInt(ifd0 + 2 + entries * 12, 0); // next IFD

        // SubIFD1 with larger full-res JPEG
        bb.putShort(subIfd1, (short) 2);
        putEntry(bb, subIfd1 + 2, 0x0201, 4, 1, fullOff);
        putEntry(bb, subIfd1 + 14, 0x0202, 4, 1, fullLen);
        bb.putInt(subIfd1 + 26, 0);

        // ExifIFD with shutter 1/500, f/2.8, ISO 800, 50mm
        int shutterOff = 340;
        int fnumOff = 348;
        int focalOff = 356;
        bb.putInt(shutterOff, 1); bb.putInt(shutterOff + 4, 500);
        bb.putInt(fnumOff, 28); bb.putInt(fnumOff + 4, 10);
        bb.putInt(focalOff, 50); bb.putInt(focalOff + 4, 1);
        bb.putShort(exifOff, (short) 4);
        putEntry(bb, exifOff + 2 + 0 * 12, 0x829A, 5, 1, shutterOff);
        putEntry(bb, exifOff + 2 + 1 * 12, 0x829D, 5, 1, fnumOff);
        putEntry(bb, exifOff + 2 + 2 * 12, 0x8827, 3, 1, 800);
        putEntry(bb, exifOff + 2 + 3 * 12, 0x920A, 5, 1, focalOff);
        bb.putInt(exifOff + 2 + 4 * 12, 0);

        // Suppress unused warning
        if (subIfdArrOff < 0) throw new AssertionError();

        Cr3Parser.Cr3Metadata meta = parseBytes(buf, false);
        assertEq("NIKON Z8", meta.cameraModel, "NEF camera model");
        assertEq("1/500s", meta.shutterSpeed, "NEF shutter");
        assertEq("f/2.8", meta.aperture, "NEF aperture");
        assertEq("800", meta.iso, "NEF iso");
        assertEq("50mm", meta.focalLength, "NEF focal");
        assertTrue(meta.orientation == 6, "NEF orientation 6");
        assertTrue(meta.fullJpegOffset == fullOff && meta.fullJpegLength == fullLen, "NEF full jpeg");
        assertTrue(meta.thmbOffset == thumbOff && meta.thmbLength == thumbLen, "NEF thumb jpeg");
    }

    private static void testPanasonicRw2() throws Exception {
        int jpgOff = 512;
        int jpgLen = 2048;
        byte[] buf = new byte[4096];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);

        buf[0] = 'I'; buf[1] = 'I';
        bb.putShort(2, (short) 0x0055); // RW2 magic
        bb.putInt(4, 8);
        bb.putShort(8, (short) 2);
        writeAscii(buf, 128, "DC-S5M2\0");
        writeFakeJpeg(buf, jpgOff, jpgLen);
        putEntry(bb, 10, 0x002E, 7, jpgLen, jpgOff); // JpgFromRaw
        putEntry(bb, 22, 0x0110, 2, 8, 128);
        bb.putInt(34, 0);

        Cr3Parser.Cr3Metadata meta = parseBytes(buf, false);
        assertEq("DC-S5M2", meta.cameraModel, "RW2 model");
        assertTrue(meta.fullJpegOffset == jpgOff && meta.fullJpegLength == jpgLen, "RW2 JpgFromRaw");
    }

    private static void testFujifilmRaf() throws Exception {
        int jpgOff = 256;
        int jpgLen = 2048;
        byte[] buf = new byte[4096];
        ByteBuffer be = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN);

        byte[] magic = "FUJIFILMCCD-RAW ".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, buf, 0, magic.length);
        be.putInt(0x54, jpgOff);
        be.putInt(0x58, jpgLen);

        // Build JPEG SOI + APP1 Exif segment
        buf[jpgOff] = (byte) 0xFF;
        buf[jpgOff + 1] = (byte) 0xD8;
        buf[jpgOff + 2] = (byte) 0xFF;
        buf[jpgOff + 3] = (byte) 0xE1;
        int tiffStart = jpgOff + 12;
        byte[] model = "X-T5\0".getBytes(StandardCharsets.US_ASCII);
        int tiffSize = 8 + 2 + 12 + 4 + model.length;
        be.putShort(jpgOff + 4, (short) (2 + 6 + tiffSize));
        System.arraycopy("Exif\0\0".getBytes(StandardCharsets.US_ASCII), 0, buf, jpgOff + 6, 6);

        ByteBuffer le = ByteBuffer.wrap(buf, tiffStart, tiffSize).slice().order(ByteOrder.LITTLE_ENDIAN);
        buf[tiffStart] = 'I'; buf[tiffStart + 1] = 'I';
        le.putShort(2, (short) 42);
        le.putInt(4, 8);
        le.putShort(8, (short) 1);
        putEntry(le, 10, 0x0110, 2, model.length, 26);
        le.putInt(22, 0);
        System.arraycopy(model, 0, buf, tiffStart + 26, model.length);

        Cr3Parser.Cr3Metadata meta = parseBytes(buf, true);
        assertEq("X-T5", meta.cameraModel, "RAF model from APP1 Exif");
        assertTrue(meta.fullJpegOffset == jpgOff && meta.fullJpegLength == jpgLen, "RAF jpeg range");
    }

    private static Cr3Parser.Cr3Metadata parseBytes(byte[] data, boolean isRaf) throws Exception {
        File tmp = File.createTempFile("tiffrawtest_", isRaf ? ".raf" : ".raw");
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(data);
            }
            try (FileInputStream fis = new FileInputStream(tmp)) {
                return TiffRawParser.parse(fis.getChannel(), data.length, isRaf);
            }
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static void putEntry(ByteBuffer bb, int pos, int tag, int type, int count, int value) {
        bb.putShort(pos, (short) tag);
        bb.putShort(pos + 2, (short) type);
        bb.putInt(pos + 4, count);
        bb.putInt(pos + 8, value);
    }

    private static void writeAscii(byte[] buf, int off, String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, buf, off, b.length);
    }

    private static void writeFakeJpeg(byte[] buf, int off, int len) {
        buf[off] = (byte) 0xFF;
        buf[off + 1] = (byte) 0xD8;
        buf[off + 2] = (byte) 0xFF;
        buf[off + len - 2] = (byte) 0xFF;
        buf[off + len - 1] = (byte) 0xD9;
    }

    private static void assertEq(String expected, String actual, String msg) {
        if (!expected.equals(actual)) {
            throw new AssertionError(msg + " — expected '" + expected + "', got '" + actual + "'");
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Assertion failed: " + msg);
        }
    }
}

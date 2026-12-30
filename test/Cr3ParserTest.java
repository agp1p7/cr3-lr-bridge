import com.cr3bridge.app.Cr3Parser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardOpenOption;

/**
 * Standalone host test verifying Cr3Parser against synthetic Canon EOS R7 CR3 files
 * (stco 32-bit and co64 64-bit offsets, CMT1/CMT2 Little-Endian TIFF EXIF, THMB, PRVW).
 */
public final class Cr3ParserTest {

    private static final byte[] UUID_META = new byte[]{
            (byte) 0x85, (byte) 0xC0, (byte) 0xB6, (byte) 0x87,
            (byte) 0x82, (byte) 0x0F, (byte) 0x11, (byte) 0xE0,
            (byte) 0x81, (byte) 0x11, (byte) 0xF4, (byte) 0xCE,
            (byte) 0x46, (byte) 0x2B, (byte) 0x6A, (byte) 0x48
    };

    private static final byte[] UUID_PRVW = new byte[]{
            (byte) 0xEA, (byte) 0xF4, (byte) 0x2B, (byte) 0x5E,
            (byte) 0x1C, (byte) 0x98, (byte) 0x4B, (byte) 0x88,
            (byte) 0xB9, (byte) 0xFB, (byte) 0xB7, (byte) 0xDC,
            (byte) 0x40, (byte) 0x6E, (byte) 0x4D, (byte) 0x16
    };

    public static void main(String[] args) throws Exception {
        testSyntheticR7(false);
        testSyntheticR7(true);
        System.out.println("ALL Cr3ParserTest ASSERTIONS PASSED!");
    }

    private static void testSyntheticR7(boolean useCo64) throws Exception {
        byte[] fakeThumbJpeg = makeFakeJpeg(200);
        byte[] fakePrvwJpeg = makeFakeJpeg(800);
        byte[] fakeFullJpeg = makeFakeJpeg(4096);

        byte[] cmt1 = buildCmt1Tiff();
        byte[] cmt2 = buildCmt2Tiff();
        byte[] thmbPayload = concat(new byte[]{0, 0, 0, 0, 0, (byte) 0xA0, 0, 0x78}, fakeThumbJpeg);

        byte[] canonMetaChildren = concat(
                makeBox("CMT1", cmt1),
                makeBox("CMT2", cmt2),
                makeBox("THMB", thmbPayload)
        );
        byte[] metaUuidBox = makeBox("uuid", concat(UUID_META, canonMetaChildren));

        byte[] prvwPayload = concat(new byte[]{0, 0, 0, 1, 0, 0, 0, 0}, fakePrvwJpeg);
        byte[] prvwBox = makeBox("PRVW", prvwPayload);
        byte[] topPrvwUuid = makeBox("uuid", concat(UUID_PRVW, concat(new byte[8], prvwBox)));

        byte[] ftyp = makeBox("ftyp", "crx \0\0\0\1crx isom".getBytes(StandardCharsets.US_ASCII));

        // Build moov twice so we know exact file offset of mdat payload
        byte[] dummyTrak = buildTrak(useCo64, 0L, fakeFullJpeg.length);
        byte[] dummyMoov = makeBox("moov", concat(metaUuidBox, dummyTrak));
        long mdatStart = (long) ftyp.length + dummyMoov.length + topPrvwUuid.length;
        long fullJpegOffset = mdatStart + 8L; // after mdat 8-byte box header

        byte[] realTrak = buildTrak(useCo64, fullJpegOffset, fakeFullJpeg.length);
        byte[] realMoov = makeBox("moov", concat(metaUuidBox, realTrak));
        byte[] mdat = makeBox("mdat", concat(fakeFullJpeg, new byte[2048]));

        byte[] cr3Bytes = concat(concat(ftyp, realMoov), concat(topPrvwUuid, mdat));

        File tmp = File.createTempFile("r7_test_", ".cr3");
        tmp.deleteOnExit();
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(cr3Bytes);
        }

        Cr3Parser.Cr3Metadata meta;
        try (FileChannel ch = FileChannel.open(tmp.toPath(), StandardOpenOption.READ)) {
            meta = Cr3Parser.parse(ch, tmp.length());
        }

        assertEq("Canon EOS R7", meta.cameraModel, "cameraModel");
        assertEq("RF70-200mm F2.8 L IS USM", meta.lensModel, "lensModel");
        assertEq("1/1000s", meta.shutterSpeed, "shutterSpeed");
        assertEq("f/2.8", meta.aperture, "aperture");
        assertEq("800", meta.iso, "iso");
        assertEq("100mm", meta.focalLength, "focalLength");
        assertEq("+0.3 EV", meta.exposureBias, "exposureBias");
        assertTrue(meta.orientation == 6, "orientation == 6");
        assertTrue(meta.getRotationDegrees() == 90, "rotation == 90");

        assertTrue(meta.thmbOffset > 0 && meta.thmbLength == fakeThumbJpeg.length, "THMB offset/len");
        assertTrue(meta.prvwOffset > 0 && meta.prvwLength == fakePrvwJpeg.length, "PRVW offset/len");
        assertTrue(meta.fullJpegOffset == fullJpegOffset && meta.fullJpegLength == fakeFullJpeg.length,
                "fullJpeg offset/len (useCo64=" + useCo64 + ")");
    }

    private static byte[] buildTrak(boolean useCo64, long offset, int size) {
        byte[] offsetBox;
        if (useCo64) {
            ByteBuffer bb = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN);
            bb.putInt(0); // version/flags
            bb.putInt(1); // count
            bb.putLong(offset);
            offsetBox = makeBox("co64", bb.array());
        } else {
            ByteBuffer bb = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN);
            bb.putInt(0);
            bb.putInt(1);
            bb.putInt((int) offset);
            offsetBox = makeBox("stco", bb.array());
        }

        ByteBuffer stsz = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN);
        stsz.putInt(0); // version/flags
        stsz.putInt(0); // variable sample size
        stsz.putInt(1); // sample count
        stsz.putInt(size);

        byte[] stbl = makeBox("stbl", concat(makeBox("stsz", stsz.array()), offsetBox));
        byte[] minf = makeBox("minf", stbl);
        byte[] mdia = makeBox("mdia", minf);
        return makeBox("trak", mdia);
    }

    private static byte[] buildCmt1Tiff() {
        byte[] model = "Canon EOS R7\0".getBytes(StandardCharsets.US_ASCII);
        int entries = 2;
        int dataStart = 8 + 2 + entries * 12;
        ByteBuffer bb = ByteBuffer.allocate(dataStart + model.length).order(ByteOrder.LITTLE_ENDIAN);
        bb.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8);
        bb.putShort((short) entries);
        // 0x0110 Model
        bb.putShort((short) 0x0110).putShort((short) 2).putInt(model.length).putInt(dataStart);
        // 0x0112 Orientation = 6
        bb.putShort((short) 0x0112).putShort((short) 3).putInt(1).putShort((short) 6).putShort((short) 0);
        bb.position(dataStart);
        bb.put(model);
        return bb.array();
    }

    private static byte[] buildCmt2Tiff() {
        byte[] lens = "RF70-200mm F2.8 L IS USM\0".getBytes(StandardCharsets.US_ASCII);
        int entries = 6;
        int dataStart = 8 + 2 + entries * 12;
        // 4 rationals (8 bytes each) + lens string
        int totalLen = dataStart + 32 + lens.length;
        ByteBuffer bb = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN);
        bb.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8);
        bb.putShort((short) entries);

        int pExp = dataStart;
        int pFnum = dataStart + 8;
        int pEv = dataStart + 16;
        int pFocal = dataStart + 24;
        int pLens = dataStart + 32;

        // 0x829A ExposureTime 1/1000
        bb.putShort((short) 0x829A).putShort((short) 5).putInt(1).putInt(pExp);
        // 0x829D FNumber 28/10
        bb.putShort((short) 0x829D).putShort((short) 5).putInt(1).putInt(pFnum);
        // 0x8827 ISO = 800
        bb.putShort((short) 0x8827).putShort((short) 3).putInt(1).putShort((short) 800).putShort((short) 0);
        // 0x9204 EV = +3/10
        bb.putShort((short) 0x9204).putShort((short) 10).putInt(1).putInt(pEv);
        // 0x920A Focal = 100/1
        bb.putShort((short) 0x920A).putShort((short) 5).putInt(1).putInt(pFocal);
        // 0xA434 LensModel
        bb.putShort((short) 0xA434).putShort((short) 2).putInt(lens.length).putInt(pLens);

        bb.position(pExp);
        bb.putInt(1).putInt(1000);
        bb.putInt(28).putInt(10);
        bb.putInt(3).putInt(10);
        bb.putInt(100).putInt(1);
        bb.put(lens);
        return bb.array();
    }

    private static byte[] makeFakeJpeg(int len) {
        byte[] b = new byte[len];
        b[0] = (byte) 0xFF;
        b[1] = (byte) 0xD8;
        b[2] = (byte) 0xFF;
        b[3] = (byte) 0xE0;
        b[len - 2] = (byte) 0xFF;
        b[len - 1] = (byte) 0xD9;
        return b;
    }

    private static byte[] makeBox(String type, byte[] payload) {
        ByteBuffer bb = ByteBuffer.allocate(8 + payload.length).order(ByteOrder.BIG_ENDIAN);
        bb.putInt(8 + payload.length);
        bb.put(type.getBytes(StandardCharsets.US_ASCII));
        bb.put(payload);
        return bb.array();
    }

    private static byte[] concat(byte[]... arrays) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] a : arrays) {
            out.write(a, 0, a.length);
        }
        return out.toByteArray();
    }

    private static void assertEq(String expected, String actual, String name) {
        if (!expected.equals(actual)) {
            throw new AssertionError(name + ": expected '" + expected + "', got '" + actual + "'");
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Assertion failed: " + msg);
        }
    }
}

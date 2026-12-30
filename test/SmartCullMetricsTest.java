import com.cr3bridge.app.SmartCullMetrics;

import java.util.ArrayList;
import java.util.List;

/**
 * Standalone host test verifying SmartCullMetrics CV primitives, burst grouping,
 * portrait eye-open filtering, and street subject-peak sharpness ranking.
 */
public final class SmartCullMetricsTest {

    public static void main(String[] args) {
        testDHash();
        testSharpnessAndExposure();
        testEventPortraitBurst();
        testStreetSceneRanking();
        testFaceEyeCoordinates();
        System.out.println("ALL SmartCullMetricsTest ASSERTIONS PASSED!");
    }

    private static void testDHash() {
        int w = 90, h = 60;
        int[] patternA = new int[w * h];
        int[] patternB = new int[w * h];
        int[] patternDiff = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                patternA[y * w + x] = (x * 255) / w;
                patternB[y * w + x] = Math.min(255, ((x + 2) * 255) / w);
                patternDiff[y * w + x] = ((w - x) * 255) / w;
            }
        }
        long hA = SmartCullMetrics.computeDHash(patternA, w, h);
        long hB = SmartCullMetrics.computeDHash(patternB, w, h);
        long hDiff = SmartCullMetrics.computeDHash(patternDiff, w, h);

        assertTrue(SmartCullMetrics.hammingDistance(hA, hB) <= 4, "similar gradient dHash close");
        assertTrue(SmartCullMetrics.hammingDistance(hA, hDiff) >= 32, "opposite gradient dHash far");
    }

    private static void testSharpnessAndExposure() {
        int w = 128, h = 96;
        int[] sharp = new int[w * h];
        int[] smooth = new int[w * h];
        int[] overExposed = new int[w * h];
        int[] underExposed = new int[w * h];

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                // High-frequency 2x2 pattern inside center subject box
                boolean inBox = x >= 40 && x <= 88 && y >= 24 && y <= 72;
                sharp[y * w + x] = inBox ? ((((x / 2) + (y / 2)) % 2 == 0) ? 230 : 25) : 128;
                smooth[y * w + x] = 120 + (x % 3);
                overExposed[y * w + x] = 254;
                underExposed[y * w + x] = 2;
            }
        }

        double sharpEnergy = SmartCullMetrics.computeBoxSharpness(sharp, w, h, 40, 24, 88, 72, true);
        double smoothEnergy = SmartCullMetrics.computeBoxSharpness(smooth, w, h, 40, 24, 88, 72, true);
        assertTrue(sharpEnergy > 10000.0, "checkerboard box sharp energy high: " + sharpEnergy);
        assertTrue(smoothEnergy < 200.0, "smooth box energy low: " + smoothEnergy);

        double peakSharp = SmartCullMetrics.computeScenePeakSharpness(sharp, w, h);
        double peakSmooth = SmartCullMetrics.computeScenePeakSharpness(smooth, w, h);
        assertTrue(peakSharp > peakSmooth * 20.0, "scene peak detects sharp subject amid flat bg");

        double[] expHi = SmartCullMetrics.computeExposureStats(overExposed);
        double[] expLo = SmartCullMetrics.computeExposureStats(underExposed);
        assertTrue(expHi[0] > 0.99 && expHi[2] > 250.0, "highlight clipping detected");
        assertTrue(expLo[1] > 0.99 && expLo[2] < 5.0, "shadow clipping detected");
    }

    private static void testEventPortraitBurst() {
        List<SmartCullMetrics.PhotoAnalysis> list = new ArrayList<>();

        // Shot 0: Burst #1 - sharp, eyes open, smiling -> should win BURST_BEST
        SmartCullMetrics.PhotoAnalysis s0 = new SmartCullMetrics.PhotoAnalysis();
        s0.index = 0;
        s0.timestampSec = 1000L;
        s0.dHash = 0x0F0F0F0F0F0F0F0FL;
        s0.primaryFaceCount = 1;
        s0.primaryFaceSharpness = 1800.0;
        s0.sceneSharpness = 1600.0;
        s0.minEyeOpenProb = 0.95f;
        s0.avgSmileProb = 0.85f;
        s0.meanLuma = 128.0;
        s0.stdLuma = 48.0;
        list.add(s0);

        // Shot 1: Burst #1 (1s later, same scene) - sharp, BUT eyes closed -> CLOSED_EYES
        SmartCullMetrics.PhotoAnalysis s1 = new SmartCullMetrics.PhotoAnalysis();
        s1.index = 1;
        s1.timestampSec = 1001L;
        s1.dHash = 0x0F0F0F0F0F0F0F0EL;
        s1.primaryFaceCount = 1;
        s1.primaryFaceSharpness = 1900.0;
        s1.sceneSharpness = 1650.0;
        s1.minEyeOpenProb = 0.08f;
        s1.avgSmileProb = 0.80f;
        s1.meanLuma = 128.0;
        s1.stdLuma = 48.0;
        list.add(s1);

        // Shot 2: Burst #1 (2s later) - eyes open, BUT blurry -> BLURRY
        SmartCullMetrics.PhotoAnalysis s2 = new SmartCullMetrics.PhotoAnalysis();
        s2.index = 2;
        s2.timestampSec = 1002L;
        s2.dHash = 0x0F0F0F0F0F0F0F0DL;
        s2.primaryFaceCount = 1;
        s2.primaryFaceSharpness = 140.0;
        s2.sceneSharpness = 160.0;
        s2.minEyeOpenProb = 0.92f;
        s2.avgSmileProb = 0.60f;
        s2.meanLuma = 128.0;
        s2.stdLuma = 45.0;
        list.add(s2);

        SmartCullMetrics.CullSummary summary = SmartCullMetrics.rankAndClassify(
                list, SmartCullMetrics.CullPreset.EVENT_PORTRAIT, 1);

        assertTrue(summary.burstGroupCount == 1, "1 burst group");
        assertTrue(s0.verdict == SmartCullMetrics.CullVerdict.BURST_BEST, "s0 is BURST_BEST, got " + s0.verdict);
        assertTrue(s1.verdict == SmartCullMetrics.CullVerdict.CLOSED_EYES, "s1 is CLOSED_EYES, got " + s1.verdict);
        assertTrue(s2.verdict == SmartCullMetrics.CullVerdict.BLURRY, "s2 is BLURRY, got " + s2.verdict);
        assertTrue(summary.recommendedCount == 1 && summary.flaggedCount == 2, "counts 1 rec, 2 flagged");
    }

    private static void testStreetSceneRanking() {
        List<SmartCullMetrics.PhotoAnalysis> list = new ArrayList<>();

        SmartCullMetrics.PhotoAnalysis sharpStreet = new SmartCullMetrics.PhotoAnalysis();
        sharpStreet.index = 0;
        sharpStreet.timestampSec = 2000L;
        sharpStreet.dHash = 0x1111111111111111L;
        sharpStreet.primaryFaceCount = 0;
        sharpStreet.sceneSharpness = 2200.0;
        sharpStreet.meanLuma = 118.0;
        sharpStreet.stdLuma = 52.0;
        list.add(sharpStreet);

        SmartCullMetrics.PhotoAnalysis blurryStreet = new SmartCullMetrics.PhotoAnalysis();
        blurryStreet.index = 1;
        blurryStreet.timestampSec = 2030L; // 30s later, different scene
        blurryStreet.dHash = 0xEEEEEEEEEEEEEEEEL;
        blurryStreet.primaryFaceCount = 0;
        blurryStreet.sceneSharpness = 120.0;
        blurryStreet.meanLuma = 115.0;
        blurryStreet.stdLuma = 38.0;
        list.add(blurryStreet);

        SmartCullMetrics.CullSummary summary = SmartCullMetrics.rankAndClassify(
                list, SmartCullMetrics.CullPreset.STREET_DOC, 1);

        assertTrue(summary.burstGroupCount == 2, "2 distinct scenes");
        assertTrue(sharpStreet.verdict == SmartCullMetrics.CullVerdict.RECOMMENDED,
                "sharp street recommended, got " + sharpStreet.verdict);
        assertTrue(blurryStreet.verdict == SmartCullMetrics.CullVerdict.BLURRY,
                "blurry street flagged blurry, got " + blurryStreet.verdict);
    }

    private static void testFaceEyeCoordinates() {
        SmartCullMetrics.PhotoAnalysis withFace = new SmartCullMetrics.PhotoAnalysis();
        List<SmartCullMetrics.FaceMetric> faces = new ArrayList<>();
        // Larger primary face around x=200..400 (center 300/1000=0.30), y=100..300 (eye-line 176/800=0.22)
        faces.add(new SmartCullMetrics.FaceMetric(200, 100, 400, 300, 0.9f, 0.7f));
        // Smaller secondary face
        faces.add(new SmartCullMetrics.FaceMetric(600, 200, 700, 300, 0.8f, 0.5f));
        SmartCullMetrics.populateFaceMetrics(withFace, faces, 1000, 800);
        assertTrue(withFace.primaryFaceCenterX > 0.29f && withFace.primaryFaceCenterX < 0.31f,
                "face centerX expected ~0.30, got " + withFace.primaryFaceCenterX);
        assertTrue(withFace.primaryFaceCenterY > 0.21f && withFace.primaryFaceCenterY < 0.23f,
                "face eye-line Y expected ~0.22, got " + withFace.primaryFaceCenterY);
        assertTrue(withFace.primaryFaces != null && withFace.primaryFaces.size() == 2,
                "expected 2 stored primary faces");
        assertTrue(withFace.primaryFaces.get(0).eyeX > 0.29f && withFace.primaryFaces.get(0).eyeX < 0.31f,
                "face[0] must be largest face");
        assertTrue(withFace.primaryFaces.get(1).eyeX > 0.64f && withFace.primaryFaces.get(1).eyeX < 0.66f,
                "face[1] must be smaller face");

        SmartCullMetrics.PhotoAnalysis noFace = new SmartCullMetrics.PhotoAnalysis();
        SmartCullMetrics.populateFaceMetrics(noFace, new ArrayList<>(), 1000, 800);
        assertTrue(noFace.primaryFaceCenterX == -1f && noFace.primaryFaceCenterY == -1f,
                "no-face coordinates must reset to -1f");
        assertTrue(noFace.primaryFaces != null && noFace.primaryFaces.isEmpty(),
                "no-face primaryFaces must be empty");

        // Explicit eye landmarks must override bbox estimate
        SmartCullMetrics.PhotoAnalysis lmFace = new SmartCullMetrics.PhotoAnalysis();
        List<SmartCullMetrics.FaceMetric> lmList = new ArrayList<>();
        lmList.add(new SmartCullMetrics.FaceMetric(200, 100, 400, 300, 285f, 164f, 0.96f, 0.5f));
        SmartCullMetrics.populateFaceMetrics(lmFace, lmList, 1000, 800);
        assertTrue(Math.abs(lmFace.primaryFaces.get(0).eyeX - 0.285f) < 0.002f,
                "explicit eyeX landmark preserved");
        assertTrue(Math.abs(lmFace.primaryFaces.get(0).eyeY - 0.205f) < 0.002f,
                "explicit eyeY landmark preserved");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Assertion failed: " + msg);
        }
    }
}

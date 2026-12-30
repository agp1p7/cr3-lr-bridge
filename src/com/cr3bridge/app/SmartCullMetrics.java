package com.cr3bridge.app;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java CV metrics, burst grouping, adaptive sharpness normalization,
 * and portrait/event/street scoring for offline smart culling.
 * Zero Android/ML Kit dependencies so it runs directly on host JDK 17 tests.
 */
public final class SmartCullMetrics {

    public enum CullPreset {
        EVENT_PORTRAIT,
        STREET_DOC,
        STRICT_EYES
    }

    public enum CullVerdict {
        NONE,
        BURST_BEST,
        RECOMMENDED,
        CLOSED_EYES,
        BLURRY,
        EXPOSURE_BAD,
        NORMAL
    }

    public static final class FaceMetric {
        public final int left;
        public final int top;
        public final int right;
        public final int bottom;
        public final float eyeX;        // -1f if unavailable (landmark-free fallback)
        public final float eyeY;
        public final float eyeOpenProb; // -1f if unknown (e.g., side profile)
        public final float smileProb;   // -1f if unknown
        public double faceSharpness;

        public FaceMetric(int left, int top, int right, int bottom, float eyeOpenProb, float smileProb) {
            this(left, top, right, bottom, -1f, -1f, eyeOpenProb, smileProb);
        }

        public FaceMetric(int left, int top, int right, int bottom,
                          float eyeX, float eyeY, float eyeOpenProb, float smileProb) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.eyeX = eyeX;
            this.eyeY = eyeY;
            this.eyeOpenProb = eyeOpenProb;
            this.smileProb = smileProb;
        }

        public long area() {
            return Math.max(0L, (long) (right - left)) * Math.max(0L, (long) (bottom - top));
        }
    }

    public static final class FaceBox {
        public final float left;
        public final float top;
        public final float right;
        public final float bottom;
        public final float eyeX;
        public final float eyeY;
        public final float eyeOpenProb;

        public FaceBox(float left, float top, float right, float bottom,
                       float eyeX, float eyeY, float eyeOpenProb) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.eyeX = eyeX;
            this.eyeY = eyeY;
            this.eyeOpenProb = eyeOpenProb;
        }
    }

    public static final class PhotoAnalysis {
        public int index;
        public long timestampSec;
        public long dHash;
        public double sceneSharpness;
        public double primaryFaceSharpness;
        public int primaryFaceCount;
        public float primaryFaceCenterX = -1f; // normalized 0..1 eye-line center, -1 if unavailable
        public float primaryFaceCenterY = -1f;
        public List<FaceBox> primaryFaces = new ArrayList<>();
        public float minEyeOpenProb = -1f;
        public float avgSmileProb = -1f;
        public double highlightClipRatio;
        public double shadowClipRatio;
        public double meanLuma;
        public double stdLuma;

        public int burstGroupId;
        public int burstRank;
        public int burstSize;
        public int finalScore;
        public CullVerdict verdict = CullVerdict.NONE;
        public String shortTag = "";
        public String detailSummary = "";
    }

    public static final class CullSummary {
        public int totalAnalyzed;
        public int burstGroupCount;
        public int recommendedCount;
        public int flaggedCount;
    }

    private SmartCullMetrics() {
    }

    public static long computeDHash(int[] luma, int w, int h) {
        if (luma == null || w < 9 || h < 8) return 0L;
        int[] grid = new int[9 * 8];
        for (int y = 0; y < 8; y++) {
            int sy = Math.min(h - 1, (y * h + h / 2) / 8);
            for (int x = 0; x < 9; x++) {
                int sx = Math.min(w - 1, (x * w + w / 2) / 9);
                grid[y * 9 + x] = luma[sy * w + sx];
            }
        }
        long hash = 0L;
        int bit = 0;
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                if (grid[y * 9 + x] > grid[y * 9 + x + 1]) {
                    hash |= (1L << bit);
                }
                bit++;
            }
        }
        return hash;
    }

    public static int hammingDistance(long a, long b) {
        return Long.bitCount(a ^ b);
    }

    /**
     * Computes Sobel Tenengrad mean gradient energy inside a region.
     * For faces (focusUpperEyes = true), weights the upper 65% where eyes sit.
     */
    public static double computeBoxSharpness(
            int[] luma, int w, int h,
            int left, int top, int right, int bottom,
            boolean focusUpperEyes) {

        if (luma == null || w < 4 || h < 4) return 0.0;
        int boxH = bottom - top;
        int effectiveBottom = (focusUpperEyes && boxH >= 12)
                ? top + Math.max(8, (int) (boxH * 0.65f))
                : bottom;

        int x0 = Math.max(1, left);
        int y0 = Math.max(1, top);
        int x1 = Math.min(w - 2, right);
        int y1 = Math.min(h - 2, effectiveBottom);
        if (x1 <= x0 || y1 <= y0) return 0.0;

        double sum = 0.0;
        long count = 0;
        for (int y = y0; y <= y1; y++) {
            int row = y * w;
            int rowUp = (y - 1) * w;
            int rowDn = (y + 1) * w;
            for (int x = x0; x <= x1; x++) {
                int tl = luma[rowUp + x - 1];
                int tc = luma[rowUp + x];
                int tr = luma[rowUp + x + 1];
                int ml = luma[row + x - 1];
                int mr = luma[row + x + 1];
                int bl = luma[rowDn + x - 1];
                int bc = luma[rowDn + x];
                int br = luma[rowDn + x + 1];

                int gx = -tl + tr - 2 * ml + 2 * mr - bl + br;
                int gy = -tl - 2 * tc - tr + bl + 2 * bc + br;
                sum += (double) gx * gx + (double) gy * gy;
                count++;
            }
        }
        return count > 0 ? sum / (double) count : 0.0;
    }

    /**
     * Evaluates central 85% across an 8x6 grid and averages the sharpest top 15% patches,
     * so shallow-DOF bokeh backgrounds do not penalize tack-sharp subjects.
     */
    public static double computeScenePeakSharpness(int[] luma, int w, int h) {
        if (luma == null || w < 32 || h < 24) return 0.0;
        int marginX = (int) (w * 0.075);
        int marginY = (int) (h * 0.075);
        int cw = w - 2 * marginX;
        int ch = h - 2 * marginY;
        int cols = 8;
        int rows = 6;
        double[] patches = new double[cols * rows];
        int idx = 0;
        for (int r = 0; r < rows; r++) {
            int y0 = marginY + (r * ch) / rows;
            int y1 = marginY + ((r + 1) * ch) / rows;
            for (int c = 0; c < cols; c++) {
                int x0 = marginX + (c * cw) / cols;
                int x1 = marginX + ((c + 1) * cw) / cols;
                patches[idx++] = computeBoxSharpness(luma, w, h, x0, y0, x1, y1, false);
            }
        }
        Arrays.sort(patches);
        int topK = Math.max(1, (int) Math.ceil(patches.length * 0.15));
        double sum = 0.0;
        for (int i = patches.length - topK; i < patches.length; i++) {
            sum += patches[i];
        }
        return sum / topK;
    }

    /**
     * Returns [highlightClipRatio, shadowClipRatio, meanLuma, stdLuma].
     */
    public static double[] computeExposureStats(int[] luma) {
        if (luma == null || luma.length == 0) {
            return new double[]{0.0, 0.0, 128.0, 0.0};
        }
        int n = luma.length;
        long hi = 0;
        long lo = 0;
        double sum = 0.0;
        for (int v : luma) {
            if (v >= 250) hi++;
            if (v <= 6) lo++;
            sum += v;
        }
        double mean = sum / n;
        double varSum = 0.0;
        for (int v : luma) {
            double d = v - mean;
            varSum += d * d;
        }
        double std = Math.sqrt(varSum / n);
        return new double[]{(double) hi / n, (double) lo / n, mean, std};
    }

    public static long parseExifTimestampSec(String exifDateTime, long fallbackMillis) {
        if (exifDateTime != null && !exifDateTime.trim().isEmpty()) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US);
                Date d = sdf.parse(exifDateTime.trim());
                if (d != null) {
                    return d.getTime() / 1000L;
                }
            } catch (ParseException ignored) {
            }
        }
        return fallbackMillis / 1000L;
    }

    public static void populateFaceMetrics(PhotoAnalysis out, List<FaceMetric> faces, int frameW, int frameH) {
        out.primaryFaceCenterX = -1f;
        out.primaryFaceCenterY = -1f;
        if (out.primaryFaces == null) {
            out.primaryFaces = new ArrayList<>();
        } else {
            out.primaryFaces.clear();
        }
        if (faces == null || faces.isEmpty()) {
            out.primaryFaceCount = 0;
            out.primaryFaceSharpness = 0.0;
            out.minEyeOpenProb = -1f;
            out.avgSmileProb = -1f;
            return;
        }

        long frameArea = Math.max(1L, (long) frameW * frameH);
        long maxFaceArea = 0L;
        for (FaceMetric f : faces) {
            if (f.area() > maxFaceArea) maxFaceArea = f.area();
        }

        List<FaceMetric> primary = new ArrayList<>();
        for (FaceMetric f : faces) {
            long area = f.area();
            if (area >= maxFaceArea * 0.06 && area >= frameArea * 0.0010) {
                primary.add(f);
            }
        }
        if (primary.isEmpty()) {
            out.primaryFaceCount = 0;
            out.primaryFaceSharpness = 0.0;
            out.minEyeOpenProb = -1f;
            out.avgSmileProb = -1f;
            return;
        }

        Collections.sort(primary, new Comparator<FaceMetric>() {
            @Override
            public int compare(FaceMetric a, FaceMetric b) {
                return Long.compare(b.area(), a.area());
            }
        });

        out.primaryFaceCount = primary.size();
        double sharpSum = 0.0;
        float minEye = 2.0f;
        boolean hasEye = false;
        float smileSum = 0.0f;
        int smileCount = 0;
        float fw = Math.max(1f, (float) frameW);
        float fh = Math.max(1f, (float) frameH);

        int maxStored = Math.min(12, primary.size());
        for (int i = 0; i < primary.size(); i++) {
            FaceMetric f = primary.get(i);
            if (i < maxStored) {
                float l = (float) clamp01(f.left / fw);
                float t = (float) clamp01(f.top / fh);
                float r = (float) clamp01(f.right / fw);
                float b = (float) clamp01(f.bottom / fh);
                float ex = (f.eyeX >= 0f && f.eyeY >= 0f)
                        ? (float) clamp01(f.eyeX / fw)
                        : (float) clamp01(((f.left + f.right) * 0.5f) / fw);
                float ey = (f.eyeX >= 0f && f.eyeY >= 0f)
                        ? (float) clamp01(f.eyeY / fh)
                        : (float) clamp01((f.top + (f.bottom - f.top) * 0.38f) / fh);
                out.primaryFaces.add(new FaceBox(l, t, r, b, ex, ey, f.eyeOpenProb));
            }
            sharpSum += f.faceSharpness;
            if (f.eyeOpenProb >= 0f) {
                hasEye = true;
                if (f.eyeOpenProb < minEye) minEye = f.eyeOpenProb;
            }
            if (f.smileProb >= 0f) {
                smileSum += f.smileProb;
                smileCount++;
            }
        }

        if (!out.primaryFaces.isEmpty()) {
            out.primaryFaceCenterX = out.primaryFaces.get(0).eyeX;
            out.primaryFaceCenterY = out.primaryFaces.get(0).eyeY;
        }

        out.primaryFaceSharpness = sharpSum / primary.size();
        out.minEyeOpenProb = hasEye ? minEye : -1f;
        out.avgSmileProb = smileCount > 0 ? (smileSum / smileCount) : -1f;
    }

    public static CullSummary rankAndClassify(List<PhotoAnalysis> list, CullPreset preset, int keepPerBurst) {
        CullSummary summary = new CullSummary();
        if (list == null || list.isEmpty()) return summary;
        summary.totalAnalyzed = list.size();

        // 1. Burst grouping on ordered shots
        int currentGroup = 1;
        list.get(0).burstGroupId = currentGroup;
        for (int i = 1; i < list.size(); i++) {
            PhotoAnalysis prev = list.get(i - 1);
            PhotoAnalysis curr = list.get(i);
            long dt = Math.abs(curr.timestampSec - prev.timestampSec);
            int dist = hammingDistance(prev.dHash, curr.dHash);
            boolean sameBurst = (dt <= 4 && dist <= 20) || (dt <= 15 && dist <= 10);
            if (!sameBurst) {
                currentGroup++;
            }
            curr.burstGroupId = currentGroup;
        }
        summary.burstGroupCount = currentGroup;

        // 2. Adaptive folder-wide 90th-percentile sharpness references with absolute floors
        List<Double> faceSharps = new ArrayList<>();
        List<Double> sceneSharps = new ArrayList<>();
        for (PhotoAnalysis a : list) {
            if (a.primaryFaceCount > 0) faceSharps.add(a.primaryFaceSharpness);
            sceneSharps.add(a.sceneSharpness);
        }
        double refFaceSharp = Math.max(250.0, percentile(faceSharps, 0.90));
        double refSceneSharp = Math.max(350.0, percentile(sceneSharps, 0.90));

        // 3. Score and flag each shot
        float eyeThresh = (preset == CullPreset.STRICT_EYES) ? 0.45f : 0.35f;
        for (PhotoAnalysis a : list) {
            double faceNorm = clamp01(a.primaryFaceSharpness / refFaceSharp);
            double sceneNorm = clamp01(a.sceneSharpness / refSceneSharp);
            double expScore = computeExposureHealth(a);

            boolean badExposure = a.highlightClipRatio > 0.22
                    || a.shadowClipRatio > 0.45
                    || a.meanLuma < 14.0
                    || a.meanLuma > 242.0;

            boolean closedEyes = a.primaryFaceCount > 0
                    && a.minEyeOpenProb >= 0f
                    && a.minEyeOpenProb < eyeThresh;

            boolean blurry = (a.primaryFaceCount > 0)
                    ? (faceNorm < 0.24 && sceneNorm < 0.28)
                    : (sceneNorm < 0.22);

            double rawScore;
            if (a.primaryFaceCount > 0) {
                double eyeNorm = a.minEyeOpenProb >= 0f ? clamp01(a.minEyeOpenProb) : 0.72;
                double smileNorm = a.avgSmileProb >= 0f ? clamp01(a.avgSmileProb) : 0.45;
                if (preset == CullPreset.STRICT_EYES) {
                    rawScore = 100.0 * (0.50 * faceNorm + 0.35 * eyeNorm + 0.10 * expScore + 0.05 * smileNorm);
                    if (closedEyes) rawScore -= 50.0;
                } else if (preset == CullPreset.STREET_DOC) {
                    double subjNorm = Math.max(faceNorm, sceneNorm);
                    rawScore = 100.0 * (0.65 * subjNorm + 0.20 * eyeNorm + 0.15 * expScore);
                    if (closedEyes) rawScore -= 20.0;
                } else { // EVENT_PORTRAIT
                    rawScore = 100.0 * (0.55 * faceNorm + 0.25 * eyeNorm + 0.10 * expScore + 0.10 * smileNorm);
                    if (closedEyes) rawScore -= 35.0;
                }
            } else {
                rawScore = 100.0 * (0.75 * sceneNorm + 0.25 * expScore);
            }

            if (badExposure) rawScore -= 25.0;
            if (blurry) rawScore -= 30.0;
            a.finalScore = (int) Math.round(Math.max(0.0, Math.min(100.0, rawScore)));

            // Flag priority: closed eyes > blurry > exposure
            if (closedEyes) {
                a.verdict = CullVerdict.CLOSED_EYES;
            } else if (blurry) {
                a.verdict = CullVerdict.BLURRY;
            } else if (badExposure) {
                a.verdict = CullVerdict.EXPOSURE_BAD;
            } else {
                a.verdict = CullVerdict.NORMAL;
            }
        }

        // 4. Rank within burst groups and assign final verdicts & labels
        int i = 0;
        while (i < list.size()) {
            int gId = list.get(i).burstGroupId;
            int j = i;
            while (j < list.size() && list.get(j).burstGroupId == gId) {
                j++;
            }
            List<PhotoAnalysis> group = new ArrayList<>(list.subList(i, j));
            int gSize = group.size();

            if (gSize >= 2) {
                Collections.sort(group, new Comparator<PhotoAnalysis>() {
                    @Override
                    public int compare(PhotoAnalysis o1, PhotoAnalysis o2) {
                        int p1 = (isFlaggedVerdict(o1.verdict) ? -1000 : 0) + o1.finalScore;
                        int p2 = (isFlaggedVerdict(o2.verdict) ? -1000 : 0) + o2.finalScore;
                        return Integer.compare(p2, p1);
                    }
                });
                int keepLimit = keepPerBurst <= 0 ? gSize : Math.min(gSize, keepPerBurst);
                for (int r = 0; r < gSize; r++) {
                    PhotoAnalysis m = group.get(r);
                    m.burstSize = gSize;
                    m.burstRank = r + 1;
                    if (!isFlaggedVerdict(m.verdict) && r < keepLimit && m.finalScore >= 45) {
                        m.verdict = CullVerdict.BURST_BEST;
                    }
                }
            } else {
                PhotoAnalysis single = group.get(0);
                single.burstSize = 1;
                single.burstRank = 1;
                if (!isFlaggedVerdict(single.verdict) && single.finalScore >= 60) {
                    single.verdict = CullVerdict.RECOMMENDED;
                }
            }
            i = j;
        }

        // 5. Generate tags & summary counters
        for (PhotoAnalysis a : list) {
            buildLabels(a);
            if (a.verdict == CullVerdict.BURST_BEST || a.verdict == CullVerdict.RECOMMENDED) {
                summary.recommendedCount++;
            } else if (isFlaggedVerdict(a.verdict)) {
                summary.flaggedCount++;
            }
        }
        return summary;
    }

    private static boolean isFlaggedVerdict(CullVerdict v) {
        return v == CullVerdict.CLOSED_EYES || v == CullVerdict.BLURRY || v == CullVerdict.EXPOSURE_BAD;
    }

    private static double computeExposureHealth(PhotoAnalysis a) {
        double score = 1.0;
        if (a.highlightClipRatio > 0.05) {
            score -= Math.min(0.5, (a.highlightClipRatio - 0.05) * 2.2);
        }
        if (a.shadowClipRatio > 0.15) {
            score -= Math.min(0.4, (a.shadowClipRatio - 0.15) * 1.4);
        }
        if (a.meanLuma < 35.0) {
            score -= (35.0 - a.meanLuma) / 70.0;
        } else if (a.meanLuma > 220.0) {
            score -= (a.meanLuma - 220.0) / 70.0;
        }
        if (a.stdLuma < 18.0) {
            score -= 0.15;
        }
        return clamp01(score);
    }

    private static void buildLabels(PhotoAnalysis a) {
        switch (a.verdict) {
            case BURST_BEST:
                a.shortTag = "✨ " + a.finalScore;
                break;
            case RECOMMENDED:
                a.shortTag = "✨ " + a.finalScore;
                break;
            case CLOSED_EYES:
                a.shortTag = "😑 閉眼";
                break;
            case BLURRY:
                a.shortTag = "🌀 失焦";
                break;
            case EXPOSURE_BAD:
                a.shortTag = a.meanLuma > 180.0 ? "☀ 過曝" : "🌑 過暗";
                break;
            default:
                a.shortTag = "";
                break;
        }

        StringBuilder sb = new StringBuilder();
        if (a.verdict == CullVerdict.BURST_BEST) {
            sb.append("✨ 連拍優選 ").append(a.finalScore).append("分");
        } else if (a.verdict == CullVerdict.RECOMMENDED) {
            sb.append("✨ 推薦 ").append(a.finalScore).append("分");
        } else if (a.verdict == CullVerdict.CLOSED_EYES) {
            sb.append("⚠ 偵測到閉眼 (").append(a.finalScore).append("分)");
        } else if (a.verdict == CullVerdict.BLURRY) {
            sb.append("⚠ 疑似脫焦 (").append(a.finalScore).append("分)");
        } else if (a.verdict == CullVerdict.EXPOSURE_BAD) {
            sb.append(a.meanLuma > 180.0 ? "⚠ 高光過曝 (" : "⚠ 暗部欠曝 (").append(a.finalScore).append("分)");
        } else {
            sb.append("一般 ").append(a.finalScore).append("分");
        }

        if (a.burstSize >= 2) {
            sb.append(" · 連拍組 #").append(a.burstGroupId)
                    .append(" (").append(a.burstRank).append("/").append(a.burstSize).append(")");
        }
        if (a.primaryFaceCount > 0) {
            sb.append(" · ").append(a.primaryFaceCount).append("人臉");
            if (a.minEyeOpenProb >= 0f) {
                sb.append(a.minEyeOpenProb >= 0.35f ? " · 睜眼 ✓" : " · 閉眼");
            }
        } else {
            sb.append(" · 街景/無明顯人臉");
        }
        a.detailSummary = sb.toString();
    }

    private static double percentile(List<Double> values, double p) {
        if (values == null || values.isEmpty()) return 0.0;
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int idx = (int) Math.round(p * (sorted.size() - 1));
        idx = Math.max(0, Math.min(sorted.size() - 1, idx));
        return sorted.get(idx);
    }

    private static double clamp01(double v) {
        if (v < 0.0) return 0.0;
        if (v > 1.0) return 1.0;
        return v;
    }
}

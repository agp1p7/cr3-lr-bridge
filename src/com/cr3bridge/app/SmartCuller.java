package com.cr3bridge.app;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.PointF;
import android.graphics.Rect;
import android.util.Log;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.Face;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.face.FaceDetector;
import com.google.mlkit.vision.face.FaceDetectorOptions;
import com.google.mlkit.vision.face.FaceLandmark;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Offline multi-threaded Smart Culling & on-demand Loupe eye-detection engine powered by
 * bundled Google ML Kit Face Detection (ACCURATE + FAST fallback, real eye landmarks)
 * + pure-Java Tenengrad sharpness, exposure clipping, and dHash burst grouping.
 */
public final class SmartCuller {

    private static final String TAG = "SmartCuller";
    private static final int DETECT_MAX_DIM = 1280;
    private static final float MIN_FACE_SIZE = 0.025f;

    public interface ProgressListener {
        void onProgress(int completed, int total, String fileName);
    }

    private SmartCuller() {
    }

    private static FaceDetector buildDetector(int performanceMode) {
        FaceDetectorOptions opts = new FaceDetectorOptions.Builder()
                .setPerformanceMode(performanceMode)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setMinFaceSize(MIN_FACE_SIZE)
                .build();
        return FaceDetection.getClient(opts);
    }

    /**
     * Runs immediate on-demand ML Kit face & eye-landmark detection on an existing Loupe bitmap.
     * Never recycles the source bitmap. Returns normalized FaceBoxes sorted largest-first.
     */
    public static List<SmartCullMetrics.FaceBox> detectFacesOnBitmap(Bitmap src) {
        if (src == null || src.isRecycled()) return new ArrayList<>();
        int sw = src.getWidth();
        int sh = src.getHeight();
        if (sw < 16 || sh < 16) return new ArrayList<>();

        Bitmap work = src;
        boolean ownsWork = false;
        if (Math.max(sw, sh) > DETECT_MAX_DIM) {
            float scale = (float) DETECT_MAX_DIM / Math.max(sw, sh);
            int nw = Math.max(16, Math.round(sw * scale));
            int nh = Math.max(16, Math.round(sh * scale));
            work = Bitmap.createScaledBitmap(src, nw, nh, true);
            ownsWork = (work != src);
        }

        FaceDetector accurate = buildDetector(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE);
        FaceDetector fast = null;
        try {
            InputImage image = InputImage.fromBitmap(work, 0);
            List<Face> faces = Tasks.await(accurate.process(image));
            if (faces == null || faces.isEmpty()) {
                fast = buildDetector(FaceDetectorOptions.PERFORMANCE_MODE_FAST);
                faces = Tasks.await(fast.process(image));
            }
            if (faces == null || faces.isEmpty()) {
                return new ArrayList<>();
            }
            SmartCullMetrics.PhotoAnalysis tmp = new SmartCullMetrics.PhotoAnalysis();
            List<SmartCullMetrics.FaceMetric> metrics = extractFaceMetrics(faces, null, 0, 0);
            SmartCullMetrics.populateFaceMetrics(tmp, metrics, work.getWidth(), work.getHeight());
            return tmp.primaryFaces != null ? tmp.primaryFaces : new ArrayList<>();
        } catch (Exception e) {
            Log.w(TAG, "On-demand face detection failed", e);
            return new ArrayList<>();
        } finally {
            accurate.close();
            if (fast != null) fast.close();
            if (ownsWork && work != null && !work.isRecycled()) {
                work.recycle();
            }
        }
    }

    public static SmartCullMetrics.CullSummary analyzeFolder(
            ContentResolver resolver,
            List<Cr3Item> items,
            SmartCullMetrics.CullPreset preset,
            int keepPerBurst,
            AtomicBoolean cancelled,
            ProgressListener progressListener) throws Exception {

        int total = items.size();
        if (total == 0) {
            return new SmartCullMetrics.CullSummary();
        }

        final SmartCullMetrics.PhotoAnalysis[] results = new SmartCullMetrics.PhotoAnalysis[total];
        final AtomicInteger nextIndex = new AtomicInteger(0);
        final AtomicInteger doneCount = new AtomicInteger(0);

        int cores = Runtime.getRuntime().availableProcessors();
        int workerCount = Math.min(total, Math.max(4, Math.min(6, cores - 1)));
        ExecutorService pool = Executors.newFixedThreadPool(workerCount);
        List<Callable<Void>> tasks = new ArrayList<>(workerCount);

        for (int w = 0; w < workerCount; w++) {
            tasks.add(() -> {
                FaceDetector accurate = buildDetector(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE);
                FaceDetector fast = buildDetector(FaceDetectorOptions.PERFORMANCE_MODE_FAST);
                try {
                    while (!cancelled.get()) {
                        int idx = nextIndex.getAndIncrement();
                        if (idx >= total) break;

                        Cr3Item item = items.get(idx);
                        SmartCullMetrics.PhotoAnalysis analysis = analyzeSingleItem(
                                resolver, item, idx, accurate, fast);
                        results[idx] = analysis;

                        int done = doneCount.incrementAndGet();
                        if (progressListener != null && !cancelled.get()) {
                            progressListener.onProgress(done, total, item.displayName);
                        }
                    }
                } finally {
                    accurate.close();
                    fast.close();
                }
                return null;
            });
        }

        try {
            List<Future<Void>> futures = pool.invokeAll(tasks);
            for (Future<Void> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        if (cancelled.get()) {
            return null;
        }

        List<SmartCullMetrics.PhotoAnalysis> list = Arrays.asList(results);
        SmartCullMetrics.CullSummary summary = SmartCullMetrics.rankAndClassify(list, preset, keepPerBurst);
        for (int i = 0; i < total; i++) {
            items.get(i).smartAnalysis = results[i];
        }
        return summary;
    }

    private static SmartCullMetrics.PhotoAnalysis analyzeSingleItem(
            ContentResolver resolver,
            Cr3Item item,
            int index,
            FaceDetector accurateDetector,
            FaceDetector fastDetector) {

        SmartCullMetrics.PhotoAnalysis out = new SmartCullMetrics.PhotoAnalysis();
        out.index = index;

        Cr3BitmapDecoder.DecodedPreview preview = Cr3BitmapDecoder.decodePreviewForKind(
                resolver, item.safUri, item.fileSize, item.mediaKind, item.metadata, false, DETECT_MAX_DIM);

        if (preview != null && preview.metadata != null) {
            item.metadata = preview.metadata;
            item.metaLoaded = true;
            out.timestampSec = SmartCullMetrics.parseExifTimestampSec(
                    preview.metadata.dateTimeOriginal, item.lastModified);
        } else {
            out.timestampSec = item.lastModified / 1000L;
        }

        if (preview == null || preview.bitmap == null) {
            return out;
        }

        Bitmap bmp = preview.bitmap;
        try {
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int[] pixels = new int[w * h];
            bmp.getPixels(pixels, 0, w, 0, 0, w, h);

            int[] luma = new int[pixels.length];
            for (int i = 0; i < pixels.length; i++) {
                int c = pixels[i];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                luma[i] = (r * 77 + g * 150 + b * 29) >> 8;
            }

            out.dHash = SmartCullMetrics.computeDHash(luma, w, h);
            out.sceneSharpness = SmartCullMetrics.computeScenePeakSharpness(luma, w, h);
            double[] exp = SmartCullMetrics.computeExposureStats(luma);
            out.highlightClipRatio = exp[0];
            out.shadowClipRatio = exp[1];
            out.meanLuma = exp[2];
            out.stdLuma = exp[3];

            InputImage image = InputImage.fromBitmap(bmp, 0);
            List<Face> faces = Tasks.await(accurateDetector.process(image));
            if (faces == null || faces.isEmpty()) {
                faces = Tasks.await(fastDetector.process(image));
            }
            if (faces != null && !faces.isEmpty()) {
                List<SmartCullMetrics.FaceMetric> metrics = extractFaceMetrics(faces, luma, w, h);
                SmartCullMetrics.populateFaceMetrics(out, metrics, w, h);
            }
        } catch (Exception e) {
            Log.w(TAG, "Analysis failed for " + item.displayName, e);
        } finally {
            bmp.recycle();
        }
        return out;
    }

    private static List<SmartCullMetrics.FaceMetric> extractFaceMetrics(
            List<Face> faces, int[] luma, int w, int h) {
        List<SmartCullMetrics.FaceMetric> metrics = new ArrayList<>(faces.size());
        for (Face face : faces) {
            Rect box = face.getBoundingBox();
            Float leftEyeProb = face.getLeftEyeOpenProbability();
            Float rightEyeProb = face.getRightEyeOpenProbability();
            float eyeOpen = -1f;
            if (leftEyeProb != null && rightEyeProb != null) {
                eyeOpen = Math.min(leftEyeProb, rightEyeProb);
            } else if (leftEyeProb != null) {
                eyeOpen = leftEyeProb;
            } else if (rightEyeProb != null) {
                eyeOpen = rightEyeProb;
            }
            Float smileObj = face.getSmilingProbability();
            float smile = smileObj != null ? smileObj : -1f;

            FaceLandmark leftLm = face.getLandmark(FaceLandmark.LEFT_EYE);
            FaceLandmark rightLm = face.getLandmark(FaceLandmark.RIGHT_EYE);
            float eyeX = -1f;
            float eyeY = -1f;
            if (leftLm != null && rightLm != null) {
                PointF lp = leftLm.getPosition();
                PointF rp = rightLm.getPosition();
                eyeX = (lp.x + rp.x) * 0.5f;
                eyeY = (lp.y + rp.y) * 0.5f;
            } else if (leftLm != null) {
                PointF lp = leftLm.getPosition();
                eyeX = lp.x;
                eyeY = lp.y;
            } else if (rightLm != null) {
                PointF rp = rightLm.getPosition();
                eyeX = rp.x;
                eyeY = rp.y;
            }

            SmartCullMetrics.FaceMetric fm = new SmartCullMetrics.FaceMetric(
                    box.left, box.top, box.right, box.bottom, eyeX, eyeY, eyeOpen, smile);
            if (luma != null && w > 0 && h > 0) {
                fm.faceSharpness = SmartCullMetrics.computeBoxSharpness(
                        luma, w, h, box.left, box.top, box.right, box.bottom, true);
            }
            metrics.add(fm);
        }
        return metrics;
    }
}

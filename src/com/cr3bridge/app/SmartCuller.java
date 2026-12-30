package com.cr3bridge.app;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.Rect;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.Face;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.face.FaceDetector;
import com.google.mlkit.vision.face.FaceDetectorOptions;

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
 * Offline multi-threaded Smart Culling engine powered by bundled Google ML Kit Face Detection
 * + pure-Java Tenengrad sharpness, exposure clipping, and dHash burst grouping.
 */
public final class SmartCuller {

    public interface ProgressListener {
        void onProgress(int completed, int total, String fileName);
    }

    private SmartCuller() {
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
                FaceDetectorOptions opts = new FaceDetectorOptions.Builder()
                        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                        .setMinFaceSize(0.06f)
                        .build();
                FaceDetector detector = FaceDetection.getClient(opts);
                try {
                    while (!cancelled.get()) {
                        int idx = nextIndex.getAndIncrement();
                        if (idx >= total) break;

                        Cr3Item item = items.get(idx);
                        SmartCullMetrics.PhotoAnalysis analysis = analyzeSingleItem(resolver, item, idx, detector);
                        results[idx] = analysis;

                        int done = doneCount.incrementAndGet();
                        if (progressListener != null && !cancelled.get()) {
                            progressListener.onProgress(done, total, item.displayName);
                        }
                    }
                } finally {
                    detector.close();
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
            FaceDetector detector) {

        SmartCullMetrics.PhotoAnalysis out = new SmartCullMetrics.PhotoAnalysis();
        out.index = index;

        Cr3BitmapDecoder.DecodedPreview preview = Cr3BitmapDecoder.decodePreviewForKind(
                resolver, item.safUri, item.fileSize, item.mediaKind, item.metadata, false, 768);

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

            List<Face> faces = Tasks.await(detector.process(InputImage.fromBitmap(bmp, 0)));
            if (faces != null && !faces.isEmpty()) {
                List<SmartCullMetrics.FaceMetric> metrics = new ArrayList<>(faces.size());
                for (Face face : faces) {
                    Rect box = face.getBoundingBox();
                    Float leftEye = face.getLeftEyeOpenProbability();
                    Float rightEye = face.getRightEyeOpenProbability();
                    float eyeOpen = -1f;
                    if (leftEye != null && rightEye != null) {
                        eyeOpen = Math.min(leftEye, rightEye);
                    } else if (leftEye != null) {
                        eyeOpen = leftEye;
                    } else if (rightEye != null) {
                        eyeOpen = rightEye;
                    }
                    Float smileObj = face.getSmilingProbability();
                    float smile = smileObj != null ? smileObj : -1f;

                    SmartCullMetrics.FaceMetric fm = new SmartCullMetrics.FaceMetric(
                            box.left, box.top, box.right, box.bottom, eyeOpen, smile);
                    fm.faceSharpness = SmartCullMetrics.computeBoxSharpness(
                            luma, w, h, box.left, box.top, box.right, box.bottom, true);
                    metrics.add(fm);
                }
                SmartCullMetrics.populateFaceMetrics(out, metrics, w, h);
            }
        } catch (Exception ignored) {
        } finally {
            bmp.recycle();
        }
        return out;
    }
}

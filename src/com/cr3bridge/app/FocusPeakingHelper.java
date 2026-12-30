package com.cr3bridge.app;

import android.graphics.Bitmap;
import android.graphics.Color;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * True optical Laplacian (2nd-derivative) focus peaking overlay.
 * - No downscaling up to 3600px so slight misfocus is never hidden.
 * - Zero forced percentage quota: truly out-of-focus photos stay clean (no fake green edges).
 * - 4-neighbor continuity check suppresses isolated high-ISO sensor noise.
 * - 2 sensitivity levels: LEVEL_STANDARD (1) and LEVEL_HIGH (2).
 */
public final class FocusPeakingHelper {

    public static final int LEVEL_STANDARD = 1;
    public static final int LEVEL_HIGH = 2;

    private static final int MAX_DIM = 3600;
    private static final int STD_LAP_THRESH = 64;
    private static final int STD_NEIGHBOR_THRESH = 38;
    private static final int HIGH_LAP_THRESH = 42;
    private static final int HIGH_NEIGHBOR_THRESH = 24;

    private static final int NUM_WORKERS = Math.min(4, Math.max(1, Runtime.getRuntime().availableProcessors()));
    private static final ExecutorService COMPUTE_POOL = Executors.newFixedThreadPool(NUM_WORKERS, r -> {
        Thread t = new Thread(r, "FocusPeaking");
        t.setDaemon(true);
        return t;
    });

    private FocusPeakingHelper() {
    }

    public static Bitmap createFocusPeakingPreview(Bitmap src) {
        return createFocusPeakingPreview(src, LEVEL_STANDARD);
    }

    public static Bitmap createFocusPeakingPreview(Bitmap src, int level) {
        if (src == null || src.isRecycled()) return null;
        int srcW = src.getWidth();
        int srcH = src.getHeight();
        if (srcW < 4 || srcH < 4) return null;

        Bitmap work;
        if (Math.max(srcW, srcH) > MAX_DIM) {
            float scale = (float) MAX_DIM / Math.max(srcW, srcH);
            int nw = Math.max(4, Math.round(srcW * scale));
            int nh = Math.max(4, Math.round(srcH * scale));
            work = Bitmap.createScaledBitmap(src, nw, nh, true);
            if (work == src) {
                work = src.copy(Bitmap.Config.ARGB_8888, true);
            }
        } else {
            work = src.copy(Bitmap.Config.ARGB_8888, true);
        }
        if (work == null) return null;
        if (!work.isMutable()) {
            Bitmap mutable = work.copy(Bitmap.Config.ARGB_8888, true);
            work.recycle();
            work = mutable;
        }
        if (work == null) return null;

        final int w = work.getWidth();
        final int h = work.getHeight();
        final int total = w * h;
        final int[] pixels = new int[total];
        work.getPixels(pixels, 0, w, 0, 0, w, h);

        final int[] luma = new int[total];
        runBands(0, h, (yStart, yEnd) -> {
            for (int y = yStart; y < yEnd; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    int c = pixels[row + x];
                    int r = (c >> 16) & 0xFF;
                    int g = (c >> 8) & 0xFF;
                    int b = c & 0xFF;
                    luma[row + x] = (r * 77 + g * 150 + b * 29) >> 8;
                }
            }
        });

        // Pass 1: 5-point Laplacian magnitude (stored as unsigned byte, scaled >> 1, max 255)
        final int lapThresh = (level == LEVEL_HIGH) ? HIGH_LAP_THRESH : STD_LAP_THRESH;
        final int neighborThresh = (level == LEVEL_HIGH) ? HIGH_NEIGHBOR_THRESH : STD_NEIGHBOR_THRESH;
        final byte[] lapMap = new byte[total];

        runBands(1, h - 1, (yStart, yEnd) -> {
            for (int y = yStart; y < yEnd; y++) {
                int row = y * w;
                int rowUp = row - w;
                int rowDn = row + w;
                for (int x = 1; x < w - 1; x++) {
                    int c = luma[row + x];
                    int lap = (c << 2) - luma[rowUp + x] - luma[rowDn + x] - luma[row + x - 1] - luma[row + x + 1];
                    if (lap < 0) lap = -lap;
                    int scaled = lap >> 1;
                    lapMap[row + x] = (byte) (scaled > 255 ? 255 : scaled);
                }
            }
        });

        final int scaledLapThresh = lapThresh >> 1;
        final int scaledNeighborThresh = neighborThresh >> 1;

        // Pass 2: Highlight only pixels exceeding absolute threshold AND supported by a sharp neighbor
        runBands(1, h - 1, (yStart, yEnd) -> {
            for (int y = yStart; y < yEnd; y++) {
                int row = y * w;
                int rowUp = row - w;
                int rowDn = row + w;
                for (int x = 1; x < w - 1; x++) {
                    int v = lapMap[row + x] & 0xFF;
                    if (v >= scaledLapThresh) {
                        int nUp = lapMap[rowUp + x] & 0xFF;
                        int nDn = lapMap[rowDn + x] & 0xFF;
                        int nLt = lapMap[row + x - 1] & 0xFF;
                        int nRt = lapMap[row + x + 1] & 0xFF;
                        if (nUp >= scaledNeighborThresh
                                || nDn >= scaledNeighborThresh
                                || nLt >= scaledNeighborThresh
                                || nRt >= scaledNeighborThresh) {
                            int c = pixels[row + x];
                            int nr = (((c >> 16) & 0xFF) + 0x22 * 4) / 5;
                            int ng = (((c >> 8) & 0xFF) + 0xFF * 4) / 5;
                            int nb = ((c & 0xFF) + 0x66 * 4) / 5;
                            pixels[row + x] = Color.argb(255, nr, ng, nb);
                        }
                    }
                }
            }
        });

        work.setPixels(pixels, 0, w, 0, 0, w, h);
        return work;
    }

    private interface BandTask {
        void run(int yStart, int yEnd);
    }

    private static void runBands(int startRow, int endRow, BandTask task) {
        int rows = endRow - startRow;
        if (rows <= 0) return;
        int workers = Math.min(NUM_WORKERS, Math.max(1, rows / 96));
        if (workers <= 1) {
            task.run(startRow, endRow);
            return;
        }
        List<Future<?>> futures = new ArrayList<>(workers);
        int band = (rows + workers - 1) / workers;
        for (int i = 0; i < workers; i++) {
            final int y0 = startRow + i * band;
            final int y1 = Math.min(endRow, y0 + band);
            if (y0 >= y1) break;
            futures.add(COMPUTE_POOL.submit(() -> task.run(y0, y1)));
        }
        for (Future<?> f : futures) {
            try {
                f.get();
            } catch (Exception ignored) {
            }
        }
    }
}

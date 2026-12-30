package com.cr3bridge.app;

import android.graphics.Bitmap;
import android.graphics.Color;

/**
 * Generates an adaptive Sobel edge-energy focus peaking overlay (neon green highlights
 * on the sharpest in-focus contours) without recycling the source bitmap.
 */
public final class FocusPeakingHelper {

    private static final int MAX_DIM = 2048;
    private static final int MIN_MAG_FLOOR = 120;
    private static final double TOP_EDGE_FRACTION = 0.045;

    private FocusPeakingHelper() {
    }

    public static Bitmap createFocusPeakingPreview(Bitmap src) {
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

        int w = work.getWidth();
        int h = work.getHeight();
        int total = w * h;
        int[] pixels = new int[total];
        work.getPixels(pixels, 0, w, 0, 0, w, h);

        int[] luma = new int[total];
        for (int i = 0; i < total; i++) {
            int c = pixels[i];
            int r = (c >> 16) & 0xFF;
            int g = (c >> 8) & 0xFF;
            int b = c & 0xFF;
            luma[i] = (r * 77 + g * 150 + b * 29) >> 8;
        }

        // First pass: L1 Sobel magnitude histogram to pick an adaptive top-4.5% edge threshold
        int[] hist = new int[256];
        int interiorCount = 0;
        for (int y = 1; y < h - 1; y++) {
            int row = y * w;
            int rowUp = row - w;
            int rowDn = row + w;
            for (int x = 1; x < w - 1; x++) {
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
                int mag = (gx < 0 ? -gx : gx) + (gy < 0 ? -gy : gy);
                int bin = mag >> 2;
                if (bin > 255) bin = 255;
                hist[bin]++;
                interiorCount++;
            }
        }

        int targetCount = Math.max(1, (int) Math.round(interiorCount * TOP_EDGE_FRACTION));
        int acc = 0;
        int thresholdBin = 255;
        for (int b = 255; b >= 0; b--) {
            acc += hist[b];
            if (acc >= targetCount) {
                thresholdBin = b;
                break;
            }
        }
        int threshold = Math.max(MIN_MAG_FLOOR, thresholdBin << 2);

        // Second pass: blend neon green (80% green + 20% original) onto tack-sharp edges
        for (int y = 1; y < h - 1; y++) {
            int row = y * w;
            int rowUp = row - w;
            int rowDn = row + w;
            for (int x = 1; x < w - 1; x++) {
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
                int mag = (gx < 0 ? -gx : gx) + (gy < 0 ? -gy : gy);
                if (mag >= threshold) {
                    int c = pixels[row + x];
                    int nr = (((c >> 16) & 0xFF) + 0x22 * 4) / 5;
                    int ng = (((c >> 8) & 0xFF) + 0xFF * 4) / 5;
                    int nb = ((c & 0xFF) + 0x66 * 4) / 5;
                    pixels[row + x] = Color.argb(255, nr, ng, nb);
                }
            }
        }

        work.setPixels(pixels, 0, w, 0, 0, w, h);
        return work;
    }
}

package com.cr3bridge.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Lightweight dark-glass 256-bin luminance histogram overlay with highlight/shadow clipping readouts,
 * plus a static zebra clipping overlay generator for focus/exposure inspection.
 */
public class HistogramView extends View {

    private static final int HI_CLIP_THRESHOLD = 250;
    private static final int LO_CLIP_THRESHOLD = 6;
    private static final int ZEBRA_WORKERS = Math.min(4, Math.max(1, Runtime.getRuntime().availableProcessors()));
    private static final ExecutorService ZEBRA_POOL = Executors.newFixedThreadPool(ZEBRA_WORKERS, r -> {
        Thread t = new Thread(r, "ZebraOverlay");
        t.setDaemon(true);
        return t;
    });

    private final int[] bins = new int[256];
    private int maxBin = 1;
    private double hiClipPct = 0.0;
    private double loClipPct = 0.0;
    private boolean hasData = false;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hiPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint loPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wavePath = new Path();
    private final RectF cardRect = new RectF();

    public HistogramView(Context context) {
        super(context);
        init(context);
    }

    public HistogramView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public HistogramView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        float density = context.getResources().getDisplayMetrics().density;

        bgPaint.setColor(Color.parseColor("#CC141311"));
        bgPaint.setStyle(Paint.Style.FILL);

        borderPaint.setColor(Color.parseColor("#44EDE8DF"));
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(Math.max(1f, density));

        gridPaint.setColor(Color.parseColor("#22EDE8DF"));
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(Math.max(1f, density * 0.7f));

        barPaint.setColor(Color.parseColor("#CCE5A853"));
        barPaint.setStyle(Paint.Style.FILL);

        hiPaint.setColor(Color.parseColor("#FFE05A47"));
        hiPaint.setStyle(Paint.Style.FILL);

        loPaint.setColor(Color.parseColor("#FF60A5FA"));
        loPaint.setStyle(Paint.Style.FILL);

        textPaint.setColor(Color.parseColor("#FFEDE8DF"));
        textPaint.setTextSize(10.5f * density);
        textPaint.setFakeBoldText(false);
    }

    public void setBitmap(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) {
            hasData = false;
            invalidate();
            return;
        }

        for (int i = 0; i < 256; i++) {
            bins[i] = 0;
        }

        int w = bmp.getWidth();
        int h = bmp.getHeight();
        // Sample grid so even 3200px bitmaps compute in < 4ms
        int step = Math.max(2, Math.max(w, h) / 240);
        long hiCount = 0;
        long loCount = 0;
        long total = 0;

        int[] row = new int[w];
        for (int y = 0; y < h; y += step) {
            bmp.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x += step) {
                int c = row[x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                int luma = (r * 77 + g * 150 + b * 29) >> 8;
                bins[luma]++;
                if (luma >= HI_CLIP_THRESHOLD) hiCount++;
                if (luma <= LO_CLIP_THRESHOLD) loCount++;
                total++;
            }
        }

        int peak = 1;
        // Ignore extreme 0 and 255 spikes slightly so midtones stay readable
        for (int i = 2; i < 254; i++) {
            if (bins[i] > peak) peak = bins[i];
        }
        int edgePeak = Math.max(bins[0], Math.max(bins[1], Math.max(bins[254], bins[255])));
        if (edgePeak > peak && edgePeak < peak * 4) {
            peak = edgePeak;
        }

        maxBin = peak;
        if (total > 0) {
            hiClipPct = (hiCount * 100.0) / total;
            loClipPct = (loCount * 100.0) / total;
        } else {
            hiClipPct = 0.0;
            loClipPct = 0.0;
        }
        hasData = total > 0;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float density = getResources().getDisplayMetrics().density;
        float radius = 10f * density;
        float pad = 8f * density;

        cardRect.set(1f, 1f, w - 1f, h - 1f);
        canvas.drawRoundRect(cardRect, radius, radius, bgPaint);
        canvas.drawRoundRect(cardRect, radius, radius, borderPaint);

        if (!hasData) {
            canvas.drawText("直方圖載入中...", pad, h * 0.5f, textPaint);
            return;
        }

        String caption = String.format(Locale.US, "高光過曝 %.1f%% · 暗部死黑 %.1f%% (預覽)", hiClipPct, loClipPct);
        canvas.drawText(caption, pad, pad + textPaint.getTextSize() * 0.85f, textPaint);

        float top = pad + textPaint.getTextSize() + 5f * density;
        float bottom = h - pad;
        float left = pad;
        float right = w - pad;
        float plotW = Math.max(1f, right - left);
        float plotH = Math.max(1f, bottom - top);

        // Subtle quarter grid lines
        for (int i = 1; i <= 3; i++) {
            float gx = left + plotW * (i / 4f);
            canvas.drawLine(gx, top, gx, bottom, gridPaint);
        }

        wavePath.reset();
        wavePath.moveTo(left, bottom);
        for (int i = 0; i < 256; i++) {
            float x = left + (i / 255f) * plotW;
            float norm = Math.min(1f, (float) bins[i] / (float) maxBin);
            float y = bottom - norm * plotH;
            wavePath.lineTo(x, y);
        }
        wavePath.lineTo(right, bottom);
        wavePath.close();
        canvas.drawPath(wavePath, barPaint);

        // Shadow & highlight clipping edge bars
        if (loClipPct >= 0.2) {
            canvas.drawRect(left, top, left + 4f * density, bottom, loPaint);
        }
        if (hiClipPct >= 0.2) {
            canvas.drawRect(right - 4f * density, top, right, bottom, hiPaint);
        }
    }

    /**
     * Generates a separate copy of the bitmap highlighting blown highlights (red)
     * and crushed shadows (blue). Never recycles the source bitmap.
     */
    public static Bitmap createClippingPreview(Bitmap src) {
        if (src == null || src.isRecycled()) return null;
        int srcW = src.getWidth();
        int srcH = src.getHeight();
        if (srcW <= 0 || srcH <= 0) return null;

        int maxDim = 3200;
        Bitmap work;
        boolean needScale = Math.max(srcW, srcH) > maxDim;
        if (needScale) {
            float scale = (float) maxDim / Math.max(srcW, srcH);
            int nw = Math.max(1, Math.round(srcW * scale));
            int nh = Math.max(1, Math.round(srcH * scale));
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
        final int[] pixels = new int[w * h];
        work.getPixels(pixels, 0, w, 0, 0, w, h);
        final int hiColor = Color.argb(255, 255, 59, 48);
        final int loColor = Color.argb(255, 56, 189, 248);

        int workers = Math.min(ZEBRA_WORKERS, Math.max(1, h / 128));
        if (workers <= 1) {
            applyZebraBand(pixels, w, 0, h, hiColor, loColor);
        } else {
            List<Future<?>> futures = new ArrayList<>(workers);
            int band = (h + workers - 1) / workers;
            for (int i = 0; i < workers; i++) {
                final int yStart = i * band;
                final int yEnd = Math.min(h, yStart + band);
                if (yStart >= yEnd) break;
                futures.add(ZEBRA_POOL.submit(() -> applyZebraBand(pixels, w, yStart, yEnd, hiColor, loColor)));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (Exception ignored) {
                }
            }
        }
        work.setPixels(pixels, 0, w, 0, 0, w, h);
        return work;
    }

    private static void applyZebraBand(int[] pixels, int w, int yStart, int yEnd, int hiColor, int loColor) {
        for (int y = yStart; y < yEnd; y++) {
            int row = y * w;
            boolean stripe = ((y >> 2) & 1) == 0;
            for (int x = 0; x < w; x++) {
                int c = pixels[row + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                int luma = (r * 77 + g * 150 + b * 29) >> 8;
                if (luma >= HI_CLIP_THRESHOLD) {
                    if (stripe || (((x + y) >> 2) & 1) == 0) {
                        pixels[row + x] = hiColor;
                    }
                } else if (luma <= LO_CLIP_THRESHOLD) {
                    if (!stripe || (((x - y) >> 2) & 1) == 0) {
                        pixels[row + x] = loColor;
                    }
                }
            }
        }
    }
}

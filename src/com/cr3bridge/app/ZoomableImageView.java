package com.cr3bridge.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

/**
 * Pinch-to-zoom, mouse-wheel zoom, right/middle/side-button mouse actions,
 * double-tap focus-check (1x -> 2.5x -> 5x -> 1x), pan, and 1x-swipe navigation
 * ImageView tailored for EOS R7 eye-AF inspection.
 */
public class ZoomableImageView extends ImageView {

    public interface OnInteractionListener {
        void onSwipeNext();
        void onSwipePrev();
        void onSingleTap();
        void onZoomChanged(float scale);
        void onRightClick();
        void onMiddleClick();
        void onSideBack();
        void onSideForward();
    }

    public interface OnTransformSyncListener {
        void onTransformChanged(float relScale, float normCx, float normCy);
    }

    private final Matrix matrix = new Matrix();
    private final float[] matrixValues = new float[9];

    private float minScale = 1.0f;
    private float currentScale = 1.0f;
    private static final float MAX_ZOOM_MULT = 6.0f;
    private static final int SPECIAL_MOUSE_BUTTONS =
            MotionEvent.BUTTON_SECONDARY
                    | MotionEvent.BUTTON_TERTIARY
                    | MotionEvent.BUTTON_BACK
                    | MotionEvent.BUTTON_FORWARD;

    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;
    private OnInteractionListener listener;
    private OnTransformSyncListener transformSyncListener;
    private boolean suppressSync = false;

    private int lastViewW = 0;
    private int lastViewH = 0;
    private int pendingMouseButton = 0;
    private long lastWheelNavTimeMs = 0L;

    public ZoomableImageView(Context context) {
        super(context);
        init(context);
    }

    public ZoomableImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public ZoomableImageView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        super.setScaleType(ScaleType.MATRIX);
        scaleDetector = new ScaleGestureDetector(context, new ScaleListener());
        gestureDetector = new GestureDetector(context, new GestureListener());
    }

    public void setOnInteractionListener(OnInteractionListener listener) {
        this.listener = listener;
    }

    public void setOnTransformSyncListener(OnTransformSyncListener syncListener) {
        this.transformSyncListener = syncListener;
    }

    public Bitmap getCurrentBitmap() {
        Drawable d = getDrawable();
        if (d instanceof BitmapDrawable) {
            return ((BitmapDrawable) d).getBitmap();
        }
        return null;
    }

    public void applyExternalTransform(float relScale, float normCx, float normCy) {
        Drawable d = getDrawable();
        int vw = getWidth();
        int vh = getHeight();
        if (d == null || vw <= 0 || vh <= 0 || minScale <= 0f) return;

        suppressSync = true;
        try {
            fitToCenter();
            float clampedRel = Math.max(1.0f, Math.min(MAX_ZOOM_MULT, relScale));
            if (clampedRel > 1.01f) {
                matrix.postScale(clampedRel, clampedRel, vw * 0.5f, vh * 0.5f);
                currentScale = minScale * clampedRel;
                RectF newRect = getDisplayRect();
                if (newRect != null) {
                    float desiredX = newRect.left + normCx * newRect.width();
                    float desiredY = newRect.top + normCy * newRect.height();
                    matrix.postTranslate(vw * 0.5f - desiredX, vh * 0.5f - desiredY);
                }
                clampTranslation();
                setImageMatrix(matrix);
            }
            notifyZoom();
        } finally {
            suppressSync = false;
        }
    }

    private void emitTransformSync() {
        if (suppressSync || transformSyncListener == null) return;
        float rel = getRelativeZoom();
        float normCx = 0.5f;
        float normCy = 0.5f;
        RectF rect = getDisplayRect();
        if (rect != null && rect.width() > 0 && rect.height() > 0) {
            normCx = (getWidth() * 0.5f - rect.left) / rect.width();
            normCy = (getHeight() * 0.5f - rect.top) / rect.height();
        }
        transformSyncListener.onTransformChanged(rel, normCx, normCy);
    }

    public void setBitmapResetZoom(Bitmap bm) {
        super.setImageBitmap(bm);
        resetZoom();
    }

    public void setBitmapPreserveZoom(Bitmap bm) {
        float prevRel = getRelativeZoom();
        if (prevRel <= 1.03f) {
            super.setImageBitmap(bm);
            resetZoom();
            return;
        }
        RectF oldRect = getDisplayRect();
        float normCx = 0.5f;
        float normCy = 0.5f;
        if (oldRect != null && oldRect.width() > 0 && oldRect.height() > 0) {
            normCx = (getWidth() * 0.5f - oldRect.left) / oldRect.width();
            normCy = (getHeight() * 0.5f - oldRect.top) / oldRect.height();
        }
        super.setImageBitmap(bm);
        fitToCenter();
        if (bm != null && getWidth() > 0 && getHeight() > 0) {
            float targetScale = Math.min(MAX_ZOOM_MULT, prevRel);
            matrix.postScale(targetScale, targetScale, getWidth() * 0.5f, getHeight() * 0.5f);
            currentScale = minScale * targetScale;
            RectF newRect = getDisplayRect();
            if (newRect != null) {
                float desiredX = newRect.left + normCx * newRect.width();
                float desiredY = newRect.top + normCy * newRect.height();
                matrix.postTranslate(getWidth() * 0.5f - desiredX, getHeight() * 0.5f - desiredY);
            }
            clampTranslation();
            setImageMatrix(matrix);
            notifyZoom();
        }
    }

    public void resetZoom() {
        fitToCenter();
        notifyZoom();
        emitTransformSync();
    }

    public float getRelativeZoom() {
        if (minScale <= 0f) return 1.0f;
        return Math.max(1.0f, currentScale / minScale);
    }

    public void zoomBy(float factor, float pivotX, float pivotY) {
        if (minScale <= 0f || getDrawable() == null) return;
        float cur = getMatrixScale();
        if (cur <= 0f) return;
        float maxAbs = minScale * MAX_ZOOM_MULT;
        float target = cur * factor;
        if (target < minScale) {
            factor = minScale / cur;
        } else if (target > maxAbs) {
            factor = maxAbs / cur;
        }
        matrix.postScale(factor, factor, pivotX, pivotY);
        currentScale = getMatrixScale();
        clampTranslation();
        setImageMatrix(matrix);
        notifyZoom();
        emitTransformSync();
    }

    public void toggleQuickZoom() {
        toggleQuickZoom(0.5f, 0.5f);
    }

    public void toggleQuickZoom(float normX, float normY) {
        if (minScale <= 0f || getDrawable() == null) return;
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0) return;

        if (getRelativeZoom() < 1.8f) {
            float cx = Math.max(0f, Math.min(1f, normX));
            float cy = Math.max(0f, Math.min(1f, normY));
            fitToCenter();
            float targetRel = Math.min(MAX_ZOOM_MULT, 2.5f);
            matrix.postScale(targetRel, targetRel, vw * 0.5f, vh * 0.5f);
            currentScale = minScale * targetRel;
            RectF newRect = getDisplayRect();
            if (newRect != null) {
                float desiredX = newRect.left + cx * newRect.width();
                float desiredY = newRect.top + cy * newRect.height();
                matrix.postTranslate(vw * 0.5f - desiredX, vh * 0.5f - desiredY);
            }
            clampTranslation();
            setImageMatrix(matrix);
            notifyZoom();
            emitTransformSync();
        } else {
            resetZoom();
        }
    }

    public void panBy(float dx, float dy) {
        if (getRelativeZoom() <= 1.03f) return;
        matrix.postTranslate(dx, dy);
        clampTranslation();
        setImageMatrix(matrix);
        emitTransformSync();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != lastViewW || h != lastViewH) {
            lastViewW = w;
            lastViewH = h;
            fitToCenter();
            notifyZoom();
        }
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_SCROLL && event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) {
            float vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            float hScroll = event.getAxisValue(MotionEvent.AXIS_HSCROLL);
            boolean shiftHeld = (event.getMetaState() & KeyEvent.META_SHIFT_ON) != 0;

            if (Math.abs(hScroll) > Math.abs(vScroll) || (shiftHeld && vScroll != 0f)) {
                long now = System.currentTimeMillis();
                if (now - lastWheelNavTimeMs >= 180L && listener != null) {
                    lastWheelNavTimeMs = now;
                    float dir = Math.abs(hScroll) > Math.abs(vScroll) ? hScroll : -vScroll;
                    if (dir > 0f) {
                        listener.onSwipeNext();
                    } else if (dir < 0f) {
                        listener.onSwipePrev();
                    }
                }
                return true;
            }

            if (vScroll != 0f) {
                float factor = (float) Math.pow(1.22, vScroll);
                zoomBy(factor, event.getX(), event.getY());
                return true;
            }
        } else if ((action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE)
                && (event.getActionButton() & SPECIAL_MOUSE_BUTTONS) != 0) {
            // Consume secondary/middle/side button events so Android/HyperOS does not map right-click to Back
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            int btn = event.getButtonState() & SPECIAL_MOUSE_BUTTONS;
            if (btn != 0) {
                pendingMouseButton = btn;
                return true;
            }
        } else if (action == MotionEvent.ACTION_MOVE && pendingMouseButton != 0) {
            return true;
        } else if (action == MotionEvent.ACTION_UP && pendingMouseButton != 0) {
            int btn = pendingMouseButton;
            pendingMouseButton = 0;
            if (listener != null) {
                if ((btn & MotionEvent.BUTTON_SECONDARY) != 0) {
                    listener.onRightClick();
                } else if ((btn & MotionEvent.BUTTON_TERTIARY) != 0) {
                    listener.onMiddleClick();
                } else if ((btn & MotionEvent.BUTTON_BACK) != 0) {
                    listener.onSideBack();
                } else if ((btn & MotionEvent.BUTTON_FORWARD) != 0) {
                    listener.onSideForward();
                }
            }
            return true;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            pendingMouseButton = 0;
        }

        boolean handled = scaleDetector.onTouchEvent(event);
        if (!scaleDetector.isInProgress()) {
            handled = gestureDetector.onTouchEvent(event) || handled;
        }
        return handled || super.onTouchEvent(event);
    }

    private void fitToCenter() {
        Drawable d = getDrawable();
        int vw = getWidth();
        int vh = getHeight();
        if (d == null || vw <= 0 || vh <= 0) return;

        int dw = d.getIntrinsicWidth();
        int dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return;

        float scale = Math.min((float) vw / (float) dw, (float) vh / (float) dh);
        minScale = scale;
        currentScale = scale;

        float dx = (vw - dw * scale) * 0.5f;
        float dy = (vh - dh * scale) * 0.5f;

        matrix.reset();
        matrix.postScale(scale, scale);
        matrix.postTranslate(dx, dy);
        setImageMatrix(matrix);
    }

    private void clampTranslation() {
        RectF rect = getDisplayRect();
        if (rect == null) return;

        int vw = getWidth();
        int vh = getHeight();
        float deltaX = 0f;
        float deltaY = 0f;

        if (rect.width() <= vw) {
            deltaX = (vw - rect.width()) * 0.5f - rect.left;
        } else if (rect.left > 0) {
            deltaX = -rect.left;
        } else if (rect.right < vw) {
            deltaX = vw - rect.right;
        }

        if (rect.height() <= vh) {
            deltaY = (vh - rect.height()) * 0.5f - rect.top;
        } else if (rect.top > 0) {
            deltaY = -rect.top;
        } else if (rect.bottom < vh) {
            deltaY = vh - rect.bottom;
        }

        matrix.postTranslate(deltaX, deltaY);
    }

    private RectF getDisplayRect() {
        Drawable d = getDrawable();
        if (d == null) return null;
        RectF rect = new RectF(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        matrix.mapRect(rect);
        return rect;
    }

    private float getMatrixScale() {
        matrix.getValues(matrixValues);
        return matrixValues[Matrix.MSCALE_X];
    }

    private void notifyZoom() {
        if (listener != null) {
            listener.onZoomChanged(getRelativeZoom());
        }
    }

    private final class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override
        public boolean onScale(ScaleGestureDetector detector) {
            zoomBy(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
            return true;
        }
    }

    private final class GestureListener extends GestureDetector.SimpleOnGestureListener {
        @Override
        public boolean onDown(MotionEvent e) {
            return true;
        }

        @Override
        public boolean onSingleTapConfirmed(MotionEvent e) {
            if (listener != null) listener.onSingleTap();
            return true;
        }

        @Override
        public boolean onDoubleTap(MotionEvent e) {
            if (minScale <= 0f) return false;
            float rel = getRelativeZoom();
            float nextRel;
            if (rel < 1.8f) {
                nextRel = 2.5f;
            } else if (rel < 4.0f) {
                nextRel = 5.0f;
            } else {
                resetZoom();
                return true;
            }

            float targetAbs = minScale * nextRel;
            float factor = targetAbs / getMatrixScale();
            zoomBy(factor, e.getX(), e.getY());
            return true;
        }

        @Override
        public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
            if (getRelativeZoom() > 1.03f) {
                panBy(-distanceX, -distanceY);
                return true;
            }
            return false;
        }

        @Override
        public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
            if (e1 == null || e2 == null) return false;
            if (getRelativeZoom() > 1.05f) return false;

            float dx = e2.getX() - e1.getX();
            float dy = e2.getY() - e1.getY();
            if (Math.abs(dx) > Math.abs(dy) && Math.abs(dx) > 100 && Math.abs(velocityX) > 300) {
                if (listener != null) {
                    if (dx < 0) {
                        listener.onSwipeNext();
                    } else {
                        listener.onSwipePrev();
                    }
                }
                return true;
            }
            return false;
        }
    }
}

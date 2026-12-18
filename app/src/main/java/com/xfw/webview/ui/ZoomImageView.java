package com.xfw.webview.ui;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewConfiguration;

import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatImageView;

/**
 * Full-screen image view following X web lightbox gestures:
 * pinch zoom, pan (when zoomed), double-tap zoom, single-tap toggle controls,
 * swipe down to dismiss and swipe horizontally to switch images.
 */
public class ZoomImageView extends AppCompatImageView {

    public interface TapListener {
        void onSingleTap();
        default void onDismissDrag(float dy) {}
        default void onDismissRelease(float dy) {}
        default void onDismissCancel() {}
        default void onHorizontalSwipe(int direction) {}
    }

    private static final float MAX_ZOOM = 6f;
    private static final float DOUBLE_TAP_ZOOM = 2.5f;

    private final Matrix drawMatrix = new Matrix();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;
    private TapListener tapListener;

    private float userZoom = 1f;
    private float transX = 0f, transY = 0f;
    private float scaleAtGestureStart = 1f;
    private float focusXAtStart = 0f, focusYAtStart = 0f;
    private float lastX = 0f, lastY = 0f;
    private float downX = 0f, downY = 0f;
    private float dragDy = 0f, dragDx = 0f;
    private boolean dragging = false;
    private boolean dismissDragging = false;
    private boolean horizontalDragging = false;
    private boolean flingSwiped = false;
    private final int touchSlop;
    private final float density;

    public ZoomImageView(Context context) {
        this(context, null);
    }

    public ZoomImageView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setScaleType(ScaleType.MATRIX);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        density = context.getResources().getDisplayMetrics().density;
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector detector) {
                scaleAtGestureStart = userZoom;
                focusXAtStart = detector.getFocusX() - getWidth() / 2f;
                focusYAtStart = detector.getFocusY() - getHeight() / 2f;
                dismissDragging = false;
                horizontalDragging = false;
                setTranslationY(0f);
                setTranslationX(0f);
                return true;
            }

            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                float newZoom = clamp(userZoomAtStart() * detector.getScaleFactor(), 1f, MAX_ZOOM);
                float oldZoom = userZoom;
                if (oldZoom <= 0f) return true;
                // Keep the content point under the pinch focus fixed on screen.
                float contentX = (focusXAtStart - transX) / oldZoom;
                float contentY = (focusYAtStart - transY) / oldZoom;
                userZoom = newZoom;
                transX = focusXAtStart - contentX * newZoom;
                transY = focusYAtStart - contentY * newZoom;
                clampTranslation();
                applyMatrix();
                return true;
            }
        });
        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                float fx = e.getX() - getWidth() / 2f;
                float fy = e.getY() - getHeight() / 2f;
                if (userZoom > 1.2f) {
                    userZoom = 1f;
                    transX = 0f;
                    transY = 0f;
                } else {
                    float oldZoom = userZoom;
                    float contentX = (fx - transX) / oldZoom;
                    float contentY = (fy - transY) / oldZoom;
                    userZoom = DOUBLE_TAP_ZOOM;
                    transX = fx - contentX * userZoom;
                    transY = fy - contentY * userZoom;
                }
                clampTranslation();
                applyMatrix();
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (tapListener != null) tapListener.onSingleTap();
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (e1 == null || e2 == null || userZoom > 1.001f) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dx) > touchSlop * 2f && Math.abs(dx) > Math.abs(dy) * 1.25f
                        && Math.abs(velocityX) > Math.abs(velocityY)) {
                    flingSwiped = true;
                    horizontalDragging = false;
                    setTranslationX(0f);
                    if (tapListener != null) tapListener.onHorizontalSwipe(dx < 0 ? 1 : -1);
                    return true;
                }
                return false;
            }
        });
    }

    private float userZoomAtStart() {
        return scaleAtGestureStart;
    }

    public void setTapListener(TapListener l) {
        this.tapListener = l;
    }

    @Override
    public void setImageDrawable(@Nullable Drawable drawable) {
        super.setImageDrawable(drawable);
        resetZoom();
    }

    @Override
    public void setImageBitmap(android.graphics.Bitmap bm) {
        super.setImageBitmap(bm);
        resetZoom();
    }

    public void resetZoom() {
        userZoom = 1f;
        transX = 0f;
        transY = 0f;
        dismissDragging = false;
        horizontalDragging = false;
        setTranslationX(0f);
        setTranslationY(0f);
        applyMatrix();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        clampTranslation();
        applyMatrix();
    }

    private void applyMatrix() {
        Drawable d = getDrawable();
        int vw = getWidth(), vh = getHeight();
        if (d == null || vw <= 0 || vh <= 0) return;
        float dw = d.getIntrinsicWidth();
        float dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return;
        float base = Math.min(vw / dw, vh / dh);
        float total = base * userZoom;
        drawMatrix.reset();
        drawMatrix.postScale(total, total);
        drawMatrix.postTranslate(vw / 2f + transX - dw * total / 2f, vh / 2f + transY - dh * total / 2f);
        setImageMatrix(drawMatrix);
    }

    private void clampTranslation() {
        Drawable d = getDrawable();
        int vw = getWidth(), vh = getHeight();
        if (d == null || vw <= 0 || vh <= 0) {
            transX = 0f;
            transY = 0f;
            return;
        }
        float dw = d.getIntrinsicWidth();
        float dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return;
        float base = Math.min(vw / dw, vh / dh);
        float dispW = dw * base * userZoom;
        float dispH = dh * base * userZoom;
        float maxX = Math.max(0f, (dispW - vw) / 2f);
        float maxY = Math.max(0f, (dispH - vh) / 2f);
        transX = clamp(transX, -maxX, maxX);
        transY = clamp(transY, -maxY, maxY);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = event.getX();
                lastY = event.getY();
                downX = lastX;
                downY = lastY;
                dragDy = 0f;
                dragDx = 0f;
                dragging = false;
                dismissDragging = false;
                horizontalDragging = false;
                flingSwiped = false;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                dragging = false;
                if (dismissDragging || horizontalDragging) {
                    dismissDragging = false;
                    horizontalDragging = false;
                    setTranslationX(0f);
                    setTranslationY(0f);
                    if (tapListener != null) tapListener.onDismissCancel();
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (event.getPointerCount() == 1 && !scaleDetector.isInProgress()) {
                    float x = event.getX();
                    float y = event.getY();
                    if (userZoom > 1.001f) {
                        float dx = x - lastX;
                        float dy = y - lastY;
                        if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop || dragging) {
                            dragging = true;
                            transX += dx;
                            transY += dy;
                            clampTranslation();
                            applyMatrix();
                        }
                        lastX = x;
                        lastY = y;
                    } else {
                        float dx = x - downX;
                        float dy = y - downY;
                        if (!dismissDragging && !horizontalDragging) {
                            if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.15f) {
                                dismissDragging = true;
                            } else if (Math.abs(dx) > touchSlop * 1.5f && Math.abs(dx) > Math.abs(dy) * 1.15f) {
                                horizontalDragging = true;
                            }
                        }
                        if (dismissDragging) {
                            dragDy = dy;
                            setTranslationY(dy);
                            if (tapListener != null) tapListener.onDismissDrag(dy);
                        } else if (horizontalDragging) {
                            dragDx = dx;
                            setTranslationX(dx * 0.35f);
                        }
                        lastX = x;
                        lastY = y;
                    }
                }
                break;
            case MotionEvent.ACTION_UP:
                if (dismissDragging) {
                    dismissDragging = false;
                    float threshold = Math.max(96f * density, getHeight() * 0.12f);
                    if (Math.abs(dragDy) > threshold) {
                        if (tapListener != null) tapListener.onDismissRelease(dragDy);
                    } else {
                        setTranslationY(0f);
                        if (tapListener != null) tapListener.onDismissCancel();
                    }
                } else if (horizontalDragging) {
                    horizontalDragging = false;
                    float threshold = getWidth() * 0.16f;
                    if (!flingSwiped && Math.abs(dragDx) > threshold) {
                        if (tapListener != null) tapListener.onHorizontalSwipe(dragDx < 0 ? 1 : -1);
                    }
                    setTranslationX(0f);
                }
                dragging = false;
                break;
            case MotionEvent.ACTION_CANCEL:
                if (dismissDragging || horizontalDragging) {
                    dismissDragging = false;
                    horizontalDragging = false;
                    setTranslationX(0f);
                    setTranslationY(0f);
                    if (tapListener != null) tapListener.onDismissCancel();
                }
                dragging = false;
                break;
        }
        return true;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
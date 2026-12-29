package com.xfw.webview.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import com.xfw.webview.util.ThemeManager;

/**
 * XFW 设置页滑杆：沿用夏夏设计工坊 FocusDemo 里的液态玻璃滑杆方案，
 * 改成 XFW 深色主题——胶囊轨道 + 强调色渐变填充 + 带投影/高光的玻璃液滴滑块。
 * 只接受整数，拖动时实时回调；按下时滑块放大 14%，松手平滑回落并给一次轻触感。
 */
public class XfwSlider extends View {

    public interface OnValueChangeListener {
        void onValueChanged(int value);
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float density;
    private final int accentColor;
    private final int surfaceHighColor;
    private final int borderColor;

    private int min = 0;
    private int max = 100;
    private int value = 0;
    private float press = 0f;
    private boolean dragging = false;
    private OnValueChangeListener listener;
    private ValueAnimator pressAnimator;
    private final float thumbR0;
    private final RadialGradient thumbShader;
    private LinearGradient trackFillShader;

    public XfwSlider(Context context) {
        this(context, null);
    }

    public XfwSlider(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        accentColor = ThemeManager.accent(context);
        surfaceHighColor = ThemeManager.surfaceHigh(context);
        borderColor = ThemeManager.border(context);
        thumbR0 = dp(10.2f);
        int bottomTint = mixColor(0xFFE6EDF7, accentColor, 0.24f);
        thumbShader = new RadialGradient(-thumbR0 * 0.34f, -thumbR0 * 0.40f, thumbR0 * 1.85f,
                new int[]{0xFFFFFFFF, 0xFFF4F8FF, bottomTint},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        setClickable(true);
        setFocusable(true);
        setWillNotDraw(false);
    }

    public void setRange(int min, int max, int value) {
        this.min = min;
        this.max = Math.max(min + 1, max);
        this.value = clamp(value, this.min, this.max);
        updateTrackShader();
        invalidate();
    }

    public void setValue(int v) {
        int nv = clamp(v, min, max);
        if (nv == value) return;
        value = nv;
        updateTrackShader();
        invalidate();
    }

    public int getValue() { return value; }
    public int getMin() { return min; }
    public int getMax() { return max; }

    public void setOnValueChangeListener(OnValueChangeListener l) {
        listener = l;
    }

    private float dp(float v) { return v * density; }

    private float trackLeft() { return dp(13f); }

    private float trackRight() { return getWidth() - dp(13f); }

    private float fraction() {
        return (value - min) / (float) Math.max(1, max - min);
    }

    private void animatePress(float target) {
        if (pressAnimator != null) pressAnimator.cancel();
        pressAnimator = ValueAnimator.ofFloat(press, target);
        pressAnimator.setDuration(target > press ? 150 : 190);
        pressAnimator.setInterpolator(new DecelerateInterpolator(1.8f));
        pressAnimator.addUpdateListener(a -> {
            press = (float) a.getAnimatedValue();
            invalidate();
        });
        pressAnimator.start();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (!enabled) {
            dragging = false;
            if (pressAnimator != null) pressAnimator.cancel();
            press = 0f;
        }
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = resolveSize(Math.round(dp(240)), widthMeasureSpec);
        int h = resolveSize(Math.round(dp(46)), heightMeasureSpec);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        if (w <= 1f || h <= 1f) return;
        float alpha = isEnabled() ? 1f : 0.42f;
        float cy = h / 2f;
        float l = trackLeft();
        float r = Math.max(l + 1f, trackRight());
        float th = dp(7.5f);
        float top = cy - th / 2f;
        float bottom = cy + th / 2f;
        float tr = th / 2f;

        // 轨道底：深色表面 + 细描边，保持克制的 XFW 卡片语言
        rect.set(l, top, r, bottom);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(withAlpha(surfaceHighColor, Math.round(255 * alpha)));
        canvas.drawRoundRect(rect, tr, tr, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1f));
        paint.setColor(withAlpha(borderColor, Math.round(255 * alpha)));
        rect.set(l + dp(0.5f), top + dp(0.5f), r - dp(0.5f), bottom - dp(0.5f));
        canvas.drawRoundRect(rect, Math.max(0.5f, tr - dp(0.5f)), Math.max(0.5f, tr - dp(0.5f)), paint);
        paint.setStyle(Paint.Style.FILL);

        // 已填充轨道：强调色渐变 + 顶部细高光
        float frac = fraction();
        float thumbX = l + frac * Math.max(1f, r - l);
        float fillRight = Math.min(r, Math.max(l + th, thumbX));
        if (frac > 0.004f) {
            rect.set(l, top, fillRight, bottom);
            paint.setShader(trackFillShader);
            paint.setAlpha(Math.round(255 * alpha));
            canvas.drawRoundRect(rect, tr, tr, paint);
            paint.setAlpha(255);
            paint.setShader(null);
            float hiLeft = l + dp(3f);
            float hiRight = fillRight - dp(3f);
            if (hiRight > hiLeft) {
                rect.set(hiLeft, top + dp(1.25f), hiRight, top + th * 0.44f);
                paint.setColor(withAlpha(0xFFFFFFFF, Math.round(0x30 * alpha)));
                canvas.drawRoundRect(rect, dp(1.5f), dp(1.5f), paint);
            }
        }

        // 滑块：投影 + 按压光晕 + 玻璃液滴（按 scale 缩放画布，径向渐变只创建一次）
        float scale = 1f + 0.14f * press;
        float rr = thumbR0 * scale;
        if (press > 0.01f) {
            paint.setColor(withAlpha(accentColor, Math.round(0x33 * press * alpha)));
            canvas.drawCircle(thumbX, cy, rr + dp(6f) * press, paint);
        }
        paint.setColor(withAlpha(0xFF000000, Math.round(0x4D * alpha)));
        canvas.drawCircle(thumbX, cy + dp(2.4f), rr + dp(2.2f), paint);

        canvas.save();
        canvas.translate(thumbX, cy);
        canvas.scale(scale, scale);
        paint.setShader(thumbShader);
        paint.setAlpha(Math.round(255 * alpha));
        canvas.drawCircle(0, 0, thumbR0, paint);
        paint.setAlpha(255);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1.7f));
        paint.setColor(withAlpha(accentColor, Math.round(0xD9 * alpha)));
        canvas.drawCircle(0, 0, thumbR0 - dp(0.85f), paint);
        paint.setStrokeWidth(dp(0.8f));
        paint.setColor(withAlpha(0xFFFFFFFF, Math.round(0xB8 * alpha)));
        canvas.drawCircle(0, 0, thumbR0 - dp(2.3f), paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(withAlpha(0xFFFFFFFF, Math.round(0xD0 * alpha)));
        canvas.drawCircle(-thumbR0 * 0.32f, -thumbR0 * 0.36f, thumbR0 * 0.16f, paint);
        canvas.restore();
    }

    private void updateTrackShader() {
        float w = getWidth(), h = getHeight();
        if (w <= 1f || h <= 1f) return;
        float l = trackLeft();
        float r = Math.max(l + 1f, trackRight());
        float cy = h / 2f;
        float th = dp(7.5f);
        float frac = fraction();
        float thumbX = l + frac * Math.max(1f, r - l);
        float fillRight = Math.min(r, Math.max(l + th, thumbX));
        int c0 = mixColor(0xFF000000, accentColor, 0.70f);
        int c1 = accentColor;
        int c2 = mixColor(accentColor, 0xFFFFFFFF, 0.16f);
        trackFillShader = new LinearGradient(l, cy - th / 2f, fillRight, cy + th / 2f,
                new int[]{c0, c1, c2}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateTrackShader();
    }

    private void updateFromX(float x) {
        float l = trackLeft();
        float r = Math.max(l + 1f, trackRight());
        float frac = clamp((x - l) / (r - l), 0f, 1f);
        int nv = clamp(Math.round(min + frac * (max - min)), min, max);
        if (nv == value) return;
        value = nv;
        updateTrackShader();
        invalidate();
        if (listener != null) listener.onValueChanged(value);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!isEnabled()) return false;
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            dragging = true;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            animatePress(1f);
            updateFromX(ev.getX());
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (dragging) updateFromX(ev.getX());
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (dragging) {
                dragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                animatePress(0f);
                if (action == MotionEvent.ACTION_UP) {
                    performClick();
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                }
            }
            return true;
        }
        return super.onTouchEvent(ev);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int withAlpha(int color, int a) {
        return (Math.max(0, Math.min(255, a)) << 24) | (color & 0x00FFFFFF);
    }

    /** 把 from 向 to 混合 t（0..1），保留不透明通道。 */
    private static int mixColor(int from, int to, float t) {
        float p = 1f - Math.max(0f, Math.min(1f, t));
        int r = Math.round(((from >> 16) & 0xFF) * p + ((to >> 16) & 0xFF) * (1f - p));
        int g = Math.round(((from >> 8) & 0xFF) * p + ((to >> 8) & 0xFF) * (1f - p));
        int b = Math.round((from & 0xFF) * p + (to & 0xFF) * (1f - p));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
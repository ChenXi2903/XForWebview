package com.xfw.webview.ui;

import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

import com.xfw.webview.R;

/**
 * XFW 主线的液态玻璃底部导航（由已验收的 FocusDemo 9.0 Dock 适配为 5 标签深色版）。
 *
 * 交互与形态沿用验收版本：
 * - 平时为灰色选中胶囊；
 * - 按下时旧胶囊化成玻璃并迅速飞到手指处，宽高按验收比例收窄（0.95 标签宽再减 4dp，高为 Dock 的 2/3），保持圆角矩形；
 * - 拖动时玻璃跟随并带轻微拉伸，邻近图标按高斯权重让位、放大；
 * - 松手时单向滑向目标并边移动边缩小，不回弹、不突然消失，最后变回灰色胶囊盖回去；
 * - 高光弧按各圆角圆心绘制，避免出现菱形光斑。
 *
 * 关闭 Dock 液态玻璃开关后走轻量静态绘制：纯色底栏 + 选中胶囊，不跑液态玻璃高光与形变动画。
 */
public class LiquidDockView extends FrameLayout {

    public interface OnTabSelectedListener {
        void onTabSelected(int index);
    }

    private static final int TAB_COUNT = 5;
    private static final int[] LABEL_RES = {
            R.string.tab_home, R.string.tab_search, R.string.tab_notifications,
            R.string.tab_messages, R.string.tab_profile
    };
    private static final int[] ICON_RES = {
            R.drawable.ic_home, R.drawable.ic_search, R.drawable.ic_bell,
            R.drawable.ic_mail, R.drawable.ic_person
    };

    private final float density = getResources().getDisplayMetrics().density;
    private final String[] labels = new String[TAB_COUNT];
    private final Drawable[] icons = new Drawable[TAB_COUNT];
    private Overlay overlay;
    private OnTabSelectedListener listener;

    private float progress = 0f;
    private float focusPos = 0f;
    private float energy = 0f;
    private float focusX = 0f;
    private float focusY = 0f;
    private boolean pointerActive = false;
    private boolean downInside = false;
    private float downX, downY;
    private final float touchSlop;
    private int nearestIndex = 0;

    private ValueAnimator energyAnimator;
    private ValueAnimator pressAnimator;
    private float pressT = 1f;
    private float pressFromPos = 0f;
    private float pressFromMix = 0f;
    private ValueAnimator releaseAnimator;
    private boolean releaseActive = false;
    private float releaseT = 1f;
    private float releaseFromPos = 0f;
    private float releaseToPos = 0f;
    private float releaseFromMix = 1f;

    private boolean glassEnabled = true;
    private boolean labelsVisible = true;
    private int accentColor = 0xFF1D9BF0;
    private int accentSoftColor = 0xFF163A55;
    private int surfaceColor = 0xFF16181C;
    private int borderColor = 0xFF2F3336;

    public LiquidDockView(Context context) {
        this(context, null);
    }

    public LiquidDockView(Context context, AttributeSet attrs) {
        super(context, attrs);
        touchSlop = 8f * density;
        for (int i = 0; i < TAB_COUNT; i++) {
            labels[i] = context.getString(LABEL_RES[i]);
            Drawable d = context.getDrawable(ICON_RES[i]);
            icons[i] = d == null ? null : d.mutate();
        }
        setWillNotDraw(false);
        setClickable(true);
        setFocusable(true);
        overlay = new Overlay(context);
        overlay.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(overlay);
    }

    public void setOnTabSelectedListener(OnTabSelectedListener l) {
        this.listener = l;
    }

    /** Dock 液态玻璃开关：关闭后不跑液态玻璃层与形变动画，改用轻量静态底栏。 */
    public void setGlassEnabled(boolean enabled) {
        if (this.glassEnabled == enabled) return;
        this.glassEnabled = enabled;
        resetTouchState();
        if (!enabled) {
            cancelEnergy();
            cancelPress();
            cancelRelease();
            energy = 0f;
        }
        focusPos = progress;
        if (overlay != null) overlay.invalidate();
    }

    public boolean isGlassEnabled() {
        return glassEnabled;
    }

    /** Dock 文字标签开关：关闭后只保留 5 个图标并垂直居中，玻璃触摸动画不变。 */
    public void setLabelsVisible(boolean visible) {
        if (this.labelsVisible == visible) return;
        this.labelsVisible = visible;
        if (overlay != null) overlay.invalidate();
    }

    public boolean isLabelsVisible() {
        return labelsVisible;
    }

    public void setThemeColors(int accent, int accentSoft, int surface, int border) {
        this.accentColor = accent;
        this.accentSoftColor = accentSoft;
        this.surfaceColor = surface;
        this.borderColor = border;
        if (overlay != null) overlay.invalidate();
    }

    public void setSelectedIndex(int index) {
        index = Math.max(0, Math.min(TAB_COUNT - 1, index));
        progress = index;
        // 例如未登录/演示模式里目标标签被主线拒绝，或从个人主页返回：
        // 不要继续飞向被拒绝的标签，也不要突然消失，而是从当前玻璃状态平滑收回正确标签
        if (releaseActive && Math.round(releaseToPos) != index) {
            redirectRelease(index, 260L);
            if (overlay != null) overlay.invalidate();
            return;
        }
        if (!pointerActive && !releaseActive) focusPos = index;
        if (overlay != null) overlay.invalidate();
    }

    public int getSelectedIndex() {
        return Math.round(progress);
    }

    private float dp(float v) {
        return v * density;
    }

    private float pad(float w) {
        return dp(7f);
    }

    private float tabWidth(float w) {
        return (w - pad(w) * 2f) / TAB_COUNT;
    }

    private float tabCenterX(float w, int i) {
        return pad(w) + (i + 0.5f) * tabWidth(w);
    }

    private float indexCoordForX(float x, float w) {
        return (x - pad(w)) / tabWidth(w) - 0.5f;
    }

    private float restPillW(float tabW) {
        return Math.min(tabW * 0.82f, dp(96f));
    }

    private float restPillH(float bodyH, float tabW) {
        return Math.min(bodyH - dp(8f), restPillW(tabW) * 0.96f);
    }

    private void resetTouchState() {
        downInside = false;
        pointerActive = false;
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return false;
        if (!glassEnabled) return handleFlatTouch(ev, w, h);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float x = ev.getX(), y = ev.getY();
                if (y < -dp(4f) || y > h + dp(4f)) {
                    downInside = false;
                    return false;
                }
                // 上一次松手动画没播完时，从当前玻璃位置/尺寸无缝接管，不跳变
                float fromPos = currentGlassPos();
                float fromMix = currentGlassMix();
                cancelRelease();
                cancelPress();
                pressFromPos = fromPos;
                pressFromMix = fromMix;
                pressT = 0f;

                downInside = true;
                downX = x;
                downY = y;
                pointerActive = true;
                focusX = x;
                focusY = Math.max(dp(6f), Math.min(h - dp(6f), y));
                focusPos = clamp(indexCoordForX(x, w), 0f, TAB_COUNT - 1);
                nearestIndex = Math.round(focusPos);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                startPressAnimation();
                animateEnergy(1f, 190L);
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (overlay != null) overlay.invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!downInside) return false;
                float x = ev.getX(), y = ev.getY();
                focusX = x;
                focusY = Math.max(dp(6f), Math.min(h - dp(6f), y));
                focusPos = clamp(indexCoordForX(x, w), 0f, TAB_COUNT - 1);
                int newNearest = Math.round(focusPos);
                if (newNearest != nearestIndex) {
                    nearestIndex = newNearest;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                if (overlay != null) overlay.invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (!downInside) return false;
                float fromPos = currentGlassPos();
                float fromMix = currentGlassMix();
                downInside = false;
                pointerActive = false;
                int target = nearestIndex;
                releaseFromPos = fromPos;
                releaseFromMix = fromMix;
                startReleaseAnimation(target, 300L);
                animateEnergy(0f, 300L);
                if (Math.abs(ev.getY() - downY) < dp(46f)) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    performClick();
                    if (listener != null) listener.onTabSelected(target);
                    else setSelectedIndex(target);
                }
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (overlay != null) overlay.invalidate();
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                float fromPos = currentGlassPos();
                float fromMix = currentGlassMix();
                downInside = false;
                pointerActive = false;
                int target = Math.round(progress);
                nearestIndex = target;
                releaseFromPos = fromPos;
                releaseFromMix = fromMix;
                startReleaseAnimation(target, 240L);
                animateEnergy(0f, 240L);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (overlay != null) overlay.invalidate();
                return true;
            }
            default:
                return super.onTouchEvent(ev);
        }
    }

    /** 关闭液态玻璃时的轻量触摸逻辑：只跟踪高亮并正常切换，不启动任何形变动画。 */
    private boolean handleFlatTouch(MotionEvent ev, float w, float h) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float y = ev.getY();
                if (y < 0 || y > h) return false;
                downInside = true;
                downX = ev.getX();
                downY = y;
                pointerActive = true;
                nearestIndex = clampIndex(Math.round(indexCoordForX(downX, w)));
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                if (overlay != null) overlay.invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!downInside) return false;
                int newNearest = clampIndex(Math.round(indexCoordForX(ev.getX(), w)));
                if (newNearest != nearestIndex) {
                    nearestIndex = newNearest;
                    if (overlay != null) overlay.invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (!downInside) return false;
                downInside = false;
                pointerActive = false;
                int target = nearestIndex;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (overlay != null) overlay.invalidate();
                if (Math.abs(ev.getY() - downY) < dp(46f)) {
                    performClick();
                    if (listener != null) listener.onTabSelected(target);
                    else setSelectedIndex(target);
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                downInside = false;
                pointerActive = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (overlay != null) overlay.invalidate();
                return true;
            }
            default:
                return super.onTouchEvent(ev);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private static int clampIndex(int i) {
        return Math.max(0, Math.min(TAB_COUNT - 1, i));
    }

    /** 当前玻璃所在的连续标签坐标（0..4）；静止时就是 progress。 */
    private float currentGlassPos() {
        if (pointerActive) {
            float m = easeOutCubic(pressT);
            return pressFromPos + (focusPos - pressFromPos) * m;
        }
        if (releaseActive) {
            float t = clamp01(releaseT);
            float move = easeOutCubic(clamp01(t / 0.72f));
            return releaseFromPos + (releaseToPos - releaseFromPos) * move;
        }
        return progress;
    }

    /** 0 = 灰色胶囊尺寸，1 = 完整触摸玻璃尺寸。 */
    private float currentGlassMix() {
        if (pointerActive) {
            return pressFromMix + (1f - pressFromMix) * easeOutCubic(pressT);
        }
        if (releaseActive) {
            float shrink = smooth(clamp01((releaseT - 0.10f) / 0.90f));
            return releaseFromMix * (1f - shrink);
        }
        return 0f;
    }

    private void startPressAnimation() {
        if (pressAnimator != null) pressAnimator.cancel();
        pressAnimator = ValueAnimator.ofFloat(0f, 1f);
        pressAnimator.setDuration(200L);
        pressAnimator.setInterpolator(new LinearInterpolator());
        pressAnimator.addUpdateListener(a -> {
            pressT = (float) a.getAnimatedValue();
            if (overlay != null) overlay.invalidate();
        });
        pressAnimator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;
            @Override public void onAnimationCancel(android.animation.Animator animation) { cancelled = true; }
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (cancelled) return;
                pressT = 1f;
                if (overlay != null) overlay.invalidate();
            }
        });
        pressAnimator.start();
    }

    private void cancelPress() {
        if (pressAnimator != null) {
            pressAnimator.cancel();
            pressAnimator = null;
        }
        pressT = 1f;
    }

    private void startReleaseAnimation(int target, long duration) {
        if (releaseAnimator != null) releaseAnimator.cancel();
        releaseToPos = clamp(target, 0f, TAB_COUNT - 1);
        releaseT = 0f;
        releaseActive = true;
        final float targetPos = releaseToPos;
        releaseAnimator = ValueAnimator.ofFloat(0f, 1f);
        releaseAnimator.setDuration(duration);
        releaseAnimator.setInterpolator(new LinearInterpolator());
        releaseAnimator.addUpdateListener(a -> {
            releaseT = (float) a.getAnimatedValue();
            if (overlay != null) overlay.invalidate();
        });
        releaseAnimator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;
            @Override public void onAnimationCancel(android.animation.Animator animation) { cancelled = true; }
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (cancelled) return;
                releaseT = 1f;
                releaseActive = false;
                focusPos = targetPos;
                if (overlay != null) overlay.invalidate();
            }
        });
        releaseAnimator.start();
    }

    private void cancelRelease() {
        if (releaseAnimator != null) {
            releaseAnimator.cancel();
            releaseAnimator = null;
        }
        releaseActive = false;
        releaseT = 1f;
    }

    /** 松手动画中途被主线改判目标时，从当前玻璃位置/尺寸无缝改飞新目标。 */
    private void redirectRelease(int target, long duration) {
        float fromPos = currentGlassPos();
        float fromMix = currentGlassMix();
        cancelRelease();
        releaseFromPos = fromPos;
        releaseFromMix = fromMix;
        startReleaseAnimation(target, duration);
    }

    private void animateEnergy(float target, long duration) {
        if (energyAnimator != null) energyAnimator.cancel();
        energyAnimator = ValueAnimator.ofFloat(energy, target);
        energyAnimator.setDuration(duration);
        energyAnimator.setInterpolator(new DecelerateInterpolator(1.6f));
        energyAnimator.addUpdateListener(a -> {
            energy = (float) a.getAnimatedValue();
            if (overlay != null) overlay.invalidate();
        });
        energyAnimator.start();
    }

    private void cancelEnergy() {
        if (energyAnimator != null) {
            energyAnimator.cancel();
            energyAnimator = null;
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static float smooth(float t) {
        t = clamp01(t);
        return t * t * (3f - 2f * t);
    }

    private static float easeOutCubic(float t) {
        t = clamp01(t);
        float u = 1f - t;
        return 1f - u * u * u;
    }

    private static int scaleAlpha(int color, float factor) {
        int a = Math.round(((color >>> 24) & 0xFF) * clamp01(factor));
        return (color & 0x00FFFFFF) | (a << 24);
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    private static int lerpColor(int a, int b, float t) {
        t = clamp01(t);
        int aa = Color.alpha(a), ra = Color.red(a), ga = Color.green(a), ba = Color.blue(a);
        int ab = Color.alpha(b), rb = Color.red(b), gb = Color.green(b), bb = Color.blue(b);
        return Color.argb(
                Math.round(aa + (ab - aa) * t),
                Math.round(ra + (rb - ra) * t),
                Math.round(ga + (gb - ga) * t),
                Math.round(ba + (bb - ba) * t));
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        cancelEnergy();
        cancelPress();
        cancelRelease();
    }

    private class Overlay extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clipPath = new Path();
        private final Path wavePath = new Path();
        private final RectF rect = new RectF();
        private final RectF tmpRect = new RectF();
        private final Typeface typeMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private final Typeface typeBold = Typeface.create("sans-serif", Typeface.BOLD);
        private final int mutedColor = 0xFF8B98A5;
        private final int labelColor = 0xFFE7E9EA;

        Overlay(Context context) {
            super(context);
            setWillNotDraw(false);
            textPaint.setTypeface(typeMedium);
            textPaint.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (!glassEnabled) {
                drawFlat(canvas, w, h);
                return;
            }
            float bodyH = h;
            float radius = bodyH / 2f;
            float pad = pad(w);
            float tabW = tabWidth(w);
            float e = clamp01(energy);

            float glassPos = currentGlassPos();
            float glassMix = currentGlassMix();
            float tabCx = pad + (glassPos + 0.5f) * tabW;
            float indicatorPos = glassPos;

            boolean transitioning = pointerActive || releaseActive;
            float pillPos = pointerActive ? pressFromPos : (releaseActive ? releaseToPos : glassPos);
            float pillCx = pad + (pillPos + 0.5f) * tabW;
            float glassAlpha = 0f;
            float pillAlpha = 1f;
            if (pointerActive) {
                glassAlpha = smooth(clamp01(glassMix * 1.35f));
                pillAlpha = 1f - glassAlpha;
            } else if (releaseActive) {
                glassAlpha = smooth(clamp01(glassMix * 3.2f));
                pillAlpha = 1f - glassAlpha;
            }
            if (!transitioning) {
                pillCx = tabCx;
                pillAlpha = 1f;
                glassAlpha = 0f;
            }

            // 1) Dock 玻璃本体：烟熏深色液态玻璃 + 纯白反光层次 + 主题色淡焦散
            drawClearGlass(canvas, 0f, 0f, w, h, radius, e, tabW);

            // 2) 静止/回缩时的灰色选中胶囊
            if (pillAlpha > 0.01f) {
                drawRestPill(canvas, pillCx, 0f, bodyH, tabW, pillAlpha);
            }

            // 3) 图标 + 标签（手指附近按高斯权重让位、放大、变主题色）
            float baseTileY = labelsVisible ? bodyH * 0.365f : bodyH * 0.5f;
            float baseLabelY = h - dp(10.5f);
            float baseTileSize = dp(30f);
            for (int i = 0; i < TAB_COUNT; i++) {
                float dist = i - focusPos;
                float f = (float) Math.exp(-(dist * dist) * 0.88f) * e;
                float sel = 1f - clamp01(Math.abs(indicatorPos - i) * 1.25f);
                float pointerMix = pointerActive ? clamp01(1f - Math.abs(focusPos - i)) : 0f;
                float colorMix = Math.max(sel, pointerMix);

                float dx = dist * f * dp(8f);
                float dy = -f * dp(7f) - sel * dp(1.4f);
                float cx = tabCenterX(w, i) + dx;
                float cy = baseTileY + dy;
                float tileScale = 1f + 0.22f * f + 0.05f * sel;
                int glyphColor = lerpColor(mutedColor, accentColor, colorMix);

                canvas.save();
                canvas.translate(cx, cy);
                canvas.scale(tileScale, tileScale);
                drawGlassTile(canvas, baseTileSize, sel, colorMix);
                drawIcon(canvas, i, dp(17f), glyphColor);
                canvas.restore();

                if (labelsVisible) {
                    float labelSize = dp(10.2f) * (1f + 0.06f * f);
                    textPaint.setTypeface(colorMix > 0.55f ? typeBold : typeMedium);
                    textPaint.setTextSize(labelSize);
                    textPaint.setColor(glyphColor);
                    textPaint.setAlpha(Math.round(255 * (0.80f + 0.20f * colorMix)));
                    canvas.drawText(labels[i], cx, baseLabelY + dy * 0.55f, textPaint);
                    textPaint.setAlpha(255);
                }
            }

            // 4) 触摸液态玻璃：形状在“灰色胶囊(0)”和“圆角触摸玻璃(1)”之间连续变形
            if (glassAlpha > 0.01f) {
                float pillW = restPillW(tabW);
                float pillH = restPillH(bodyH, tabW);
                boolean stretching = pointerActive && pressT >= 0.999f && e > 0.02f;
                float stretch = stretching ? clamp01(Math.abs(focusPos - progress) * 0.9f) * dp(9f) : 0f;
                // 验收版宽度：0.95 个标签宽再减 4dp，圆角矩形外框保持不变
                float fullW = tabW * 0.95f * (1f + 0.035f * e) + stretch * 0.50f - dp(4f);
                if (fullW < pillW) fullW = pillW;
                if (fullW > w - dp(4f)) fullW = w - dp(4f);
                float fullH = (bodyH + dp(10f)) * (2f / 3f) * (1f + 0.03f * e);
                float m = clamp01(glassMix);
                float lw = pillW + (fullW - pillW) * m;
                float lh = pillH + (fullH - pillH) * m;
                float half = lw / 2f + dp(2f);
                float cx = clamp(tabCx, half, w - half);
                float cy = bodyH * 0.5f - m * e * dp(2.8f) - m * dp(0.5f);
                drawTouchLens(canvas, cx, cy, lw, lh, e, glassAlpha);
            }
        }

        /** 关闭 Dock 液态玻璃后的轻量底栏：纯色圆角底 + 细边 + 选中胶囊，无玻璃高光与动画。 */
        private void drawFlat(Canvas canvas, float w, float h) {
            float pad = pad(w);
            float tabW = tabWidth(w);
            float rad = h / 2f;
            rect.set(0f, 0f, w, h);
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(surfaceColor);
            canvas.drawRoundRect(rect, rad, rad, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1f));
            paint.setColor(borderColor);
            tmpRect.set(dp(0.5f), dp(0.5f), w - dp(0.5f), h - dp(0.5f));
            canvas.drawRoundRect(tmpRect, rad - dp(0.5f), rad - dp(0.5f), paint);
            paint.setStyle(Paint.Style.FILL);

            int selected = Math.round(progress);
            int hover = pointerActive ? nearestIndex : -1;
            float pillW = restPillW(tabW);
            float pillH = restPillH(h, tabW);
            float pillRad = pillH / 2f;
            float pillCx = tabCenterX(w, clampIndex(hover >= 0 ? hover : selected));
            float pillCy = h * 0.5f;
            rect.set(pillCx - pillW / 2f, pillCy - pillH / 2f,
                    pillCx + pillW / 2f, pillCy + pillH / 2f);
            paint.setColor(accentSoftColor);
            canvas.drawRoundRect(rect, pillRad, pillRad, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1f));
            paint.setColor(withAlpha(accentColor, 0x99));
            tmpRect.set(rect.left + dp(0.5f), rect.top + dp(0.5f),
                    rect.right - dp(0.5f), rect.bottom - dp(0.5f));
            canvas.drawRoundRect(tmpRect, pillRad - dp(0.5f), pillRad - dp(0.5f), paint);
            paint.setStyle(Paint.Style.FILL);

            float tileY = labelsVisible ? h * 0.365f : h * 0.5f;
            float labelY = h - dp(10.5f);
            float tileSize = dp(30f);
            for (int i = 0; i < TAB_COUNT; i++) {
                boolean active = i == selected || i == hover;
                int color = active ? accentColor : mutedColor;
                float cx = tabCenterX(w, i);
                canvas.save();
                canvas.translate(cx, tileY);
                drawFlatTile(canvas, tileSize, active);
                drawIcon(canvas, i, dp(17f), color);
                canvas.restore();
                if (labelsVisible) {
                    textPaint.setTypeface(active ? typeBold : typeMedium);
                    textPaint.setTextSize(dp(10.2f));
                    textPaint.setColor(active ? accentColor : labelColor);
                    textPaint.setAlpha(active ? 255 : 196);
                    canvas.drawText(labels[i], cx, labelY, textPaint);
                    textPaint.setAlpha(255);
                }
            }
        }

        private void drawFlatTile(Canvas canvas, float size, boolean active) {
            float half = size / 2f;
            float rad = size * 0.32f;
            rect.set(-half, -half, half, half);
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(active ? withAlpha(accentColor, 0x22) : 0x0DFFFFFF);
            canvas.drawRoundRect(rect, rad, rad, paint);
        }

        private void drawClearGlass(Canvas canvas, float l, float t, float r, float b,
                                    float radius, float e, float tabW) {
            float w = r - l, h = b - t;
            clipPath.reset();
            clipPath.addRoundRect(l, t, r, b, radius, radius, Path.Direction.CW);
            int save = canvas.save();
            canvas.clipPath(clipPath);

            // 烟熏深色玻璃底：给图标稳定对比度，同时保留玻璃透底感
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(0f, t, 0f, b,
                    new int[]{0xE61B2432, 0xD9111823, 0xEB0A0F17},
                    new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(l, t, r, b, paint);

            // 当前标签附近的主题色淡焦散，让不同强调色在底栏上有呼应
            float orbX = tabCenterX(w, Math.round(progress));
            float orbY = t + h * 0.95f;
            float orbR = Math.max(tabW * 2.2f, dp(150f));
            paint.setShader(new RadialGradient(orbX, orbY, orbR,
                    new int[]{withAlpha(accentColor, 0x42), withAlpha(accentColor, 0x16), 0x00000000},
                    new float[]{0f, 0.56f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(l, t, r, b, paint);

            // 顶部月牙薄光
            paint.setShader(new LinearGradient(0f, t, 0f, t + h * 0.30f,
                    new int[]{0x30FFFFFF, 0x0DFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(l, t, r, t + h * 0.30f, paint);

            // 底部冷白反光
            paint.setShader(new LinearGradient(0f, t + h * 0.70f, 0f, b,
                    new int[]{0x00FFFFFF, 0x18FFFFFF, 0x30D9EEFF},
                    new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(l, t + h * 0.70f, r, b, paint);
            paint.setShader(null);

            // 玻璃面上的柔和斜向反射：一宽一窄，低透明不抢图标
            wavePath.reset();
            wavePath.moveTo(l + w * 0.085f, t);
            wavePath.lineTo(l + w * 0.205f, t);
            wavePath.lineTo(l + w * 0.325f, b);
            wavePath.lineTo(l + w * 0.205f, b);
            wavePath.close();
            paint.setColor(0x12FFFFFF);
            canvas.drawPath(wavePath, paint);
            wavePath.reset();
            wavePath.moveTo(l + w * 0.255f, t);
            wavePath.lineTo(l + w * 0.300f, t);
            wavePath.lineTo(l + w * 0.420f, b);
            wavePath.lineTo(l + w * 0.375f, b);
            wavePath.close();
            paint.setColor(0x0AFFFFFF);
            canvas.drawPath(wavePath, paint);

            // 内倒角：贴着胶囊轮廓的一圈窄亮边，制造玻璃厚度（不再画顶部/底部水平白线）
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.BUTT);
            paint.setStrokeWidth(dp(1.2f));
            paint.setShader(new LinearGradient(0f, t, 0f, b,
                    new int[]{0x00FFFFFF, 0x4DFFFFFF, 0x00FFFFFF, 0x38F0FAFF},
                    new float[]{0f, 0.28f, 0.62f, 1f}, Shader.TileMode.CLAMP));
            rect.set(l + dp(2.1f), t + dp(2.1f), r - dp(2.1f), b - dp(2.1f));
            canvas.drawRoundRect(rect, radius - dp(2.1f), radius - dp(2.1f), paint);
            paint.setShader(null);

            // 按下时沿玻璃表面扩散的白色高光
            if (e > 0.015f) {
                float fx = clamp(focusX, l, r);
                float fy = clamp(focusY, t + dp(4f), b - dp(4f));
                float rad = h * 1.7f;
                paint.setStyle(Paint.Style.FILL);
                paint.setShader(new RadialGradient(fx, fy, rad,
                        new int[]{Color.argb(Math.round(60 * e), 255, 255, 255), 0x00FFFFFF},
                        new float[]{0f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawCircle(fx, fy, rad, paint);
                paint.setShader(null);
            }
            canvas.restoreToCount(save);

            // 3D 圆润外沿：沿整个胶囊轮廓的柔和细边
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.1f));
            paint.setShader(new LinearGradient(0f, t, 0f, b,
                    new int[]{0x8CFFFFFF, 0x42FFFFFF, 0x24FFFFFF, 0x66E6F5FF},
                    new float[]{0f, 0.34f, 0.70f, 1f}, Shader.TileMode.CLAMP));
            rect.set(l + dp(0.65f), t + dp(0.65f), r - dp(0.65f), b - dp(0.65f));
            canvas.drawRoundRect(rect, radius - dp(0.65f), radius - dp(0.65f), paint);
            paint.setShader(null);

            // 曲面高光：全部沿胶囊左右两端的圆角弧线走，与轮廓贴合
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            float cxL = l + radius;
            float cxR = r - radius;
            float cyT = t + radius;
            float cyB = b - radius;

            // 左上肩部主高光：从左侧弧面弯到顶部，呈连续弧形
            float rHi = Math.max(dp(2f), radius - dp(2.3f));
            tmpRect.set(cxL - rHi, cyT - rHi, cxL + rHi, cyT + rHi);
            paint.setStrokeWidth(dp(2.1f));
            paint.setShader(new LinearGradient(l, cyT, cxL, t,
                    new int[]{0x5CFFFFFF, 0xF0FFFFFF, 0xC8FFFFFF},
                    new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawArc(tmpRect, 182f, 86f, false, paint);
            paint.setShader(null);

            // 左上内圈细弧，增加玻璃壁的层次
            float rInner = Math.max(dp(1.6f), radius - dp(5.4f));
            tmpRect.set(cxL - rInner, cyT - rInner, cxL + rInner, cyT + rInner);
            paint.setStrokeWidth(dp(1.05f));
            paint.setColor(0x99FFFFFF);
            canvas.drawArc(tmpRect, 198f, 54f, false, paint);

            // 右上肩部短弧高光（贴着右上圆角）
            tmpRect.set(cxR - rHi, cyT - rHi, cxR + rHi, cyT + rHi);
            paint.setStrokeWidth(dp(1.25f));
            paint.setColor(0x8CFFFFFF);
            canvas.drawArc(tmpRect, 280f, 32f, false, paint);

            // 左下冷白反光弧
            float rLo = Math.max(dp(2f), radius - dp(2.8f));
            tmpRect.set(cxL - rLo, cyB - rLo, cxL + rLo, cyB + rLo);
            paint.setStrokeWidth(dp(1.15f));
            paint.setColor(0x59E8F6FF);
            canvas.drawArc(tmpRect, 106f, 56f, false, paint);

            // 右下主题色细色散弧，呼应当前强调色
            float rAcc = Math.max(dp(2f), radius - dp(3.0f));
            tmpRect.set(cxR - rAcc, cyB - rAcc, cxR + rAcc, cyB + rAcc);
            paint.setStrokeWidth(dp(1.05f));
            paint.setColor(withAlpha(accentColor, 0x8C));
            canvas.drawArc(tmpRect, 12f, 52f, false, paint);
            paint.setStrokeCap(Paint.Cap.BUTT);

            // 极淡的当前主题色收边
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(0.9f));
            paint.setColor(withAlpha(accentColor, 0x2E));
            rect.set(l + dp(1.2f), t + dp(1.2f), r - dp(1.2f), b - dp(1.2f));
            canvas.drawRoundRect(rect, radius - dp(1.2f), radius - dp(1.2f), paint);
            paint.setStyle(Paint.Style.FILL);
        }

        /** 静止/回缩时的灰色选中胶囊（酷安式灰底，不做成玻璃泡）。 */
        private void drawRestPill(Canvas canvas, float cx, float top, float bodyH, float tabW, float alpha) {
            if (alpha <= 0.01f) return;
            float pw = restPillW(tabW);
            float ph = restPillH(bodyH, tabW);
            float rad = ph / 2f;
            float cy = top + bodyH * 0.5f;
            rect.set(cx - pw / 2f, cy - ph / 2f, cx + pw / 2f, cy + ph / 2f);
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(0f, rect.top, 0f, rect.bottom,
                    new int[]{scaleAlpha(0x4A6B7280, alpha), scaleAlpha(0x326B7280, alpha)},
                    null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, rad, rad, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(0.8f));
            paint.setColor(scaleAlpha(0x38FFFFFF, alpha));
            tmpRect.set(rect.left + dp(0.6f), rect.top + dp(0.6f), rect.right - dp(0.6f), rect.bottom - dp(0.6f));
            canvas.drawRoundRect(tmpRect, rad - dp(0.6f), rad - dp(0.6f), paint);
            paint.setStyle(Paint.Style.FILL);
        }

        /** 触摸时浮出的圆角矩形液态玻璃：比 Dock 本体略高、宽约 0.95 个标签并再收 4dp。 */
        private void drawTouchLens(Canvas canvas, float cx, float cy, float lw, float lh,
                                   float e, float appear) {
            float rad = lh / 2f;
            rect.set(cx - lw / 2f, cy - lh / 2f, cx + lw / 2f, cy + lh / 2f);
            int layer = -1;
            if (appear < 0.995f) {
                layer = canvas.saveLayerAlpha(rect.left - dp(6f), rect.top - dp(6f),
                        rect.right + dp(6f), rect.bottom + dp(6f), Math.round(255 * appear));
            }

            // 很轻的投影：把玻璃托起来，不铺灰底
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x40000000);
            tmpRect.set(rect.left + dp(2f), rect.top + dp(4.2f), rect.right - dp(2f), rect.bottom + dp(4.6f));
            canvas.drawRoundRect(tmpRect, rad, rad, paint);

            // 清透圆角玻璃本体：叠在深色 Dock 与图标上仍能看清下面内容，同时明显浮起
            paint.setShader(new LinearGradient(0f, rect.top, 0f, rect.bottom,
                    new int[]{0x3DFFFFFF, 0x1AFFFFFF, 0x0DFFFFFF, 0x14FFFFFF, 0x2EFFFFFF},
                    new float[]{0f, 0.20f, 0.52f, 0.78f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, rad, rad, paint);
            paint.setShader(null);

            clipPath.reset();
            clipPath.addRoundRect(rect, rad, rad, Path.Direction.CW);
            int save = canvas.save();
            canvas.clipPath(clipPath);

            // 顶部月牙薄光
            paint.setShader(new LinearGradient(0f, rect.top, 0f, rect.top + lh * 0.34f,
                    new int[]{0x52FFFFFF, 0x16FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(rect.left, rect.top, rect.right, rect.top + lh * 0.34f, paint);

            // 底部只掺一层很淡的当前主题色焦散
            int tint = lerpColor(0xFFFFFFFF, accentColor, 0.55f);
            paint.setShader(new LinearGradient(0f, rect.bottom - lh * 0.26f, 0f, rect.bottom,
                    new int[]{0x00FFFFFF, withAlpha(tint, 0x1F), 0x40F0FAFF},
                    new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(rect.left, rect.bottom - lh * 0.26f, rect.right, rect.bottom, paint);
            paint.setShader(null);

            // 整面柔和斜向反光，不画硬边斜条，避免和圆角高光叠出菱形
            paint.setShader(new LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                    new int[]{0x16FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x0CFFFFFF},
                    new float[]{0f, 0.28f, 0.72f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(rect, paint);
            paint.setShader(null);

            // 触摸点附近聚光
            if (e > 0.02f) {
                float fx = clamp(focusX, rect.left + rad * 0.5f, rect.right - rad * 0.5f);
                float fy = clamp(focusY, rect.top + dp(4f), rect.bottom - dp(4f));
                float rr = lh * 1.45f;
                paint.setShader(new RadialGradient(fx, fy, rr,
                        new int[]{Color.argb(Math.round(56 * e), 255, 255, 255), 0x00FFFFFF},
                        null, Shader.TileMode.CLAMP));
                canvas.drawCircle(fx, fy, rr, paint);
                paint.setShader(null);
            }
            canvas.restoreToCount(save);

            // 玻璃壁厚度：圆角外圈高光 + 内圈冷白细边
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.7f));
            paint.setShader(new LinearGradient(0f, rect.top, 0f, rect.bottom,
                    new int[]{0xF2FFFFFF, 0x8CFFFFFF, 0x40FFFFFF, 0xB3EAF8FF},
                    new float[]{0f, 0.32f, 0.66f, 1f}, Shader.TileMode.CLAMP));
            tmpRect.set(rect.left + dp(0.85f), rect.top + dp(0.85f),
                    rect.right - dp(0.85f), rect.bottom - dp(0.85f));
            canvas.drawRoundRect(tmpRect, rad - dp(0.85f), rad - dp(0.85f), paint);
            paint.setShader(null);
            paint.setStrokeWidth(dp(1.0f));
            paint.setColor(0x40FFFFFF);
            tmpRect.set(rect.left + dp(2.2f), rect.top + dp(2.2f),
                    rect.right - dp(2.2f), rect.bottom - dp(2.2f));
            canvas.drawRoundRect(tmpRect, rad - dp(2.2f), rad - dp(2.2f), paint);

            // 左上高光严格沿圆角弧线（各角以自身圆心为基准），不会切出菱形光斑
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            float cxTL = rect.left + rad;
            float cyTL = rect.top + rad;
            float rOuter = Math.max(dp(1f), rad - dp(2.3f));
            tmpRect.set(cxTL - rOuter, cyTL - rOuter, cxTL + rOuter, cyTL + rOuter);
            paint.setStrokeWidth(dp(2.2f));
            paint.setShader(new LinearGradient(rect.left, cyTL, cxTL, rect.top,
                    new int[]{0x99FFFFFF, 0xF0FFFFFF, 0xCCFFFFFF},
                    new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawArc(tmpRect, 186f, 80f, false, paint);
            paint.setShader(null);

            float rInner = Math.max(dp(0.8f), rad - dp(5.0f));
            tmpRect.set(cxTL - rInner, cyTL - rInner, cxTL + rInner, cyTL + rInner);
            paint.setStrokeWidth(dp(1.15f));
            paint.setColor(0xB3FFFFFF);
            canvas.drawArc(tmpRect, 204f, 46f, false, paint);

            // 右上短高光（同样贴着圆角走）
            float cxTR = rect.right - rad;
            tmpRect.set(cxTR - rOuter, cyTL - rOuter, cxTR + rOuter, cyTL + rOuter);
            paint.setStrokeWidth(dp(1.2f));
            paint.setColor(0x8CFFFFFF);
            canvas.drawArc(tmpRect, 284f, 24f, false, paint);

            // 右下主题色细色散弧
            float cyBR = rect.bottom - rad;
            float rAcc = Math.max(dp(0.8f), rad - dp(2.8f));
            tmpRect.set(cxTR - rAcc, cyBR - rAcc, cxTR + rAcc, cyBR + rAcc);
            paint.setStrokeWidth(dp(1.0f));
            paint.setColor(withAlpha(accentColor, 0x99));
            canvas.drawArc(tmpRect, 4f, 42f, false, paint);

            // 底部细高光（贴底直线段，两端收在圆角内）
            paint.setStrokeWidth(dp(1.1f));
            paint.setColor(0x73FFFFFF);
            float bottomLineY = rect.bottom - dp(1.9f);
            canvas.drawLine(rect.left + rad, bottomLineY, rect.right - rad, bottomLineY, paint);
            paint.setStrokeCap(Paint.Cap.BUTT);
            paint.setStyle(Paint.Style.FILL);

            if (layer >= 0) canvas.restoreToCount(layer);
        }

        private void drawGlassTile(Canvas canvas, float size, float sel, float colorMix) {
            float half = size / 2f;
            float rad = size * 0.315f;
            rect.set(-half, -half, half, half);

            // 选中/靠近手指时的柔和主题色晕
            if (sel > 0.02f) {
                paint.setShader(null);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(withAlpha(accentColor, Math.round(30 * sel)));
                tmpRect.set(rect.left - dp(2.2f), rect.top - dp(2.2f), rect.right + dp(2.2f), rect.bottom + dp(2.2f));
                canvas.drawRoundRect(tmpRect, rad + dp(2.2f), rad + dp(2.2f), paint);
            }

            // 底座投影（很轻）
            paint.setColor(0x33000000);
            tmpRect.set(rect.left, rect.top + dp(1.4f), rect.right, rect.bottom + dp(1.4f));
            canvas.drawRoundRect(tmpRect, rad, rad, paint);

            // 透明玻璃图标砖：白色高光为主，选中时带一点当前主题色
            int tint = lerpColor(0xFFFFFFFF, accentColor, 0.26f);
            paint.setShader(new LinearGradient(0f, rect.top, 0f, rect.bottom,
                    new int[]{
                            lerpColor(0x1FFFFFFF, 0x52FFFFFF, sel),
                            lerpColor(0x0CFFFFFF, withAlpha(tint, 0x40), sel),
                            lerpColor(0x05FFFFFF, withAlpha(tint, 0x24), sel)
                    }, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, rad, rad, paint);
            paint.setShader(null);

            // 顶部细小反光 + 玻璃边
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.0f));
            paint.setColor(lerpColor(0x59FFFFFF, 0xCCFFFFFF, sel));
            tmpRect.set(rect.left + dp(0.5f), rect.top + dp(0.5f), rect.right - dp(0.5f), rect.bottom - dp(0.5f));
            canvas.drawRoundRect(tmpRect, rad - dp(0.5f), rad - dp(0.5f), paint);
            paint.setColor(0x26000000);
            paint.setStrokeWidth(dp(0.8f));
            tmpRect.set(rect.left + dp(1.2f), rect.top + dp(1.2f), rect.right - dp(1.2f), rect.bottom - dp(1.2f));
            canvas.drawRoundRect(tmpRect, rad - dp(1.2f), rad - dp(1.2f), paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x73FFFFFF);
            canvas.drawRoundRect(rect.left + size * 0.22f, rect.top + dp(1.7f),
                    rect.left + size * 0.62f, rect.top + dp(2.7f), dp(0.6f), dp(0.6f), paint);
        }

        private void drawIcon(Canvas canvas, int index, float size, int color) {
            Drawable icon = icons[index];
            if (icon == null) return;
            int half = Math.round(size / 2f);
            icon.setBounds(-half, -half, half, half);
            icon.setTint(color);
            icon.draw(canvas);
            icon.setTintList(null);
        }
    }
}
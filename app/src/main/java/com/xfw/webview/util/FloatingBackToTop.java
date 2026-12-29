package com.xfw.webview.util;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.Toast;

/**
 * 可拖动的悬浮回顶滑块。主页与离线缓存界面共用。
 *
 * 点击规则：首次点击延迟到双击判定窗口结束后提示“请再点一次回到顶部”，
 * 窗口内再次点击则直接回到顶部；双击时不会弹出提示。
 */
public class FloatingBackToTop {

    public interface ScrollAction {
        void scrollToTop();
    }

    private static final long DOUBLE_TAP_MS = 280L;
    private static final long CONFIRM_WINDOW_MS = 2600L;

    private final View ball;
    private final FrameLayout parent;
    private final ScrollAction action;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final int touchSlop;
    private final float edgePx;
    private Toast toast;
    private boolean visible;
    private boolean singleTapPending;
    private boolean armed;
    private long armedAt;
    private boolean released;

    private final Runnable promptRunnable;

    public FloatingBackToTop(View ball, FrameLayout parent, ScrollAction action) {
        this.ball = ball;
        this.parent = parent;
        this.action = action;
        this.promptRunnable = () -> {
            if (released || !visible) return;
            singleTapPending = false;
            armed = true;
            armedAt = SystemClock.uptimeMillis();
            if (toast != null) toast.cancel();
            toast = Toast.makeText(ball.getContext(), "请再点一次回到顶部", Toast.LENGTH_SHORT);
            toast.show();
        };
        Context c = ball.getContext();
        this.touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        this.edgePx = 10f * c.getResources().getDisplayMetrics().density;
        this.ball.setVisibility(View.GONE);

        ball.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY, startTx, startTy;
            boolean dragging;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        startTx = v.getTranslationX();
                        startTy = v.getTranslationY();
                        dragging = false;
                        animateScale(v, 0.94f);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = e.getRawX() - downRawX;
                        float dy = e.getRawY() - downRawY;
                        if (!dragging && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                            dragging = true;
                            cancelTapState();
                            animateScale(v, 1f);
                        }
                        if (dragging) {
                            setClampedTranslation(startTx + dx, startTy + dy);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP: {
                        animateScale(v, 1f);
                        if (!dragging) {
                            v.performClick();
                            handleTap();
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_CANCEL:
                        animateScale(v, 1f);
                        return true;
                }
                return false;
            }
        });

        parent.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (visible && ((r - l) != (or - ol) || (b - t) != (ob - ot))) {
                clampToParent();
            }
        });
    }

    /** 显示或隐藏滑块；由设置开关和当前所在页面共同决定。 */
    public void setVisible(boolean show) {
        if (released) return;
        if (visible == show) {
            if (show) clampToParent();
            return;
        }
        visible = show;
        cancelTapState();
        ball.animate().cancel();
        ball.setScaleX(1f);
        ball.setScaleY(1f);
        ball.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            ball.post(this::clampToParent);
        }
    }

    public boolean isVisible() {
        return visible;
    }

    public void release() {
        released = true;
        visible = false;
        cancelTapState();
        handler.removeCallbacksAndMessages(null);
        if (toast != null) {
            toast.cancel();
            toast = null;
        }
        ball.animate().cancel();
    }

    private void handleTap() {
        long now = SystemClock.uptimeMillis();
        if (singleTapPending) {
            // 双击：撤掉尚未显示的提示，直接执行回顶。
            handler.removeCallbacks(promptRunnable);
            singleTapPending = false;
            armed = false;
            performScroll();
            return;
        }
        if (armed && now - armedAt <= CONFIRM_WINDOW_MS) {
            armed = false;
            if (toast != null) {
                toast.cancel();
                toast = null;
            }
            performScroll();
            return;
        }
        armed = false;
        singleTapPending = true;
        handler.removeCallbacks(promptRunnable);
        handler.postDelayed(promptRunnable, DOUBLE_TAP_MS);
    }

    private void performScroll() {
        try {
            ball.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        } catch (Throwable ignored) {}
        if (action != null) action.scrollToTop();
    }

    private void cancelTapState() {
        handler.removeCallbacks(promptRunnable);
        singleTapPending = false;
        armed = false;
    }

    private void animateScale(View v, float scale) {
        v.animate().cancel();
        v.animate().scaleX(scale).scaleY(scale).setDuration(85L).start();
    }

    private void clampToParent() {
        setClampedTranslation(ball.getTranslationX(), ball.getTranslationY());
    }

    private void setClampedTranslation(float tx, float ty) {
        int pw = parent.getWidth();
        int ph = parent.getHeight();
        int bw = ball.getWidth();
        int bh = ball.getHeight();
        if (pw <= 0 || ph <= 0 || bw <= 0 || bh <= 0) {
            ball.setTranslationX(tx);
            ball.setTranslationY(ty);
            return;
        }
        int rightMargin = 0;
        int bottomMargin = 0;
        ViewGroupLp lp = new ViewGroupLp(ball);
        rightMargin = lp.rightMargin;
        bottomMargin = lp.bottomMargin;
        // 默认 layout_gravity=bottom|end 对应的基准位置；translation 在此基础上偏移。
        float baseLeft = pw - rightMargin - bw;
        float baseTop = ph - bottomMargin - bh;
        float minTx = edgePx - baseLeft;
        float maxTx = pw - edgePx - bw - baseLeft;
        float minTy = edgePx - baseTop;
        float maxTy = ph - edgePx - bh - baseTop;
        if (minTx > maxTx) { minTx = 0f; maxTx = 0f; }
        if (minTy > maxTy) { minTy = 0f; maxTy = 0f; }
        tx = Math.max(minTx, Math.min(maxTx, tx));
        ty = Math.max(minTy, Math.min(maxTy, ty));
        ball.setTranslationX(tx);
        ball.setTranslationY(ty);
    }

    private static final class ViewGroupLp {
        final int rightMargin;
        final int bottomMargin;

        ViewGroupLp(View v) {
            int r = 0, b = 0;
            if (v.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
                r = lp.rightMargin;
                b = lp.bottomMargin;
            } else if (v.getLayoutParams() instanceof android.view.ViewGroup.MarginLayoutParams) {
                android.view.ViewGroup.MarginLayoutParams lp =
                        (android.view.ViewGroup.MarginLayoutParams) v.getLayoutParams();
                r = lp.rightMargin;
                b = lp.bottomMargin;
            }
            rightMargin = r;
            bottomMargin = b;
        }
    }
}
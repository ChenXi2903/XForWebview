package com.xfw.webview;


import com.xfw.webview.util.XfwToast;
import com.xfw.webview.util.ThemeManager;
import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.method.DigitsKeyListener;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.OfflineStore;
import com.xfw.webview.data.PostScoring;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;
import com.xfw.webview.data.TweetDedupe;
import com.xfw.webview.net.OfflineNetworkMonitor;
import com.xfw.webview.ui.ImageLoader;
import com.xfw.webview.ui.TweetAdapter;
import com.xfw.webview.util.FloatingBackToTop;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.util.LogSpec;
import com.xfw.webview.web.EngineBus;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 离线下载（测试功能）独立界面。
 * 构建/抓取状态由应用级 OfflineCacheManager 持有：未暂停时退出界面后台继续缓存；
 * 暂停仅由当前存活的 Activity 实例持有，界面被销毁或进程结束后暂停失效并按终止处理。
 * 此界面只负责展示、参数设置、清理与可收起/可拖动的悬浮操作面板。
 */
public class OfflineCacheActivity extends AppCompatActivity
        implements TweetAdapter.Listener, OfflineCacheManager.Listener, ManualCacheManager.Listener {

    private static final int CACHE_TAB_AUTO = 0;
    private static final int CACHE_TAB_MANUAL = 1;

    private Prefs prefs;
    private OfflineStore store;
    private OfflineStore manualStore;
    private ImageLoader images;
    private OfflineCacheManager manager;
    private ManualCacheManager manualManager;
    private int cacheTab = CACHE_TAB_AUTO;
    private TextView btnTabAutoCache, btnTabManualCache;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();

    private SwitchCompat swOfflineOn;
    private ProgressBar progressOffline;
    private TextView tvOfflineStats, tvOfflineAutoStatus, tvOfflineProgress, tvOfflineEmpty, tvOfflineSpaceNote;
    private TextView btnStartCache, btnPauseCache, btnStopCache, btnCleanCount, btnClearOffline, btnOfflineParams;
    private RecyclerView offlineList;
    private TweetAdapter adapter;
    private final List<Tweet> items = new ArrayList<>();
    private final Handler scrollSaveHandler = new Handler(Looper.getMainLooper());
    private final Runnable scrollSaveRunnable = this::saveOfflineScrollNow;
    private boolean scrollRestored = false;
    private boolean pendingScrollRestore = false;
    private int scrollRestoreToken = 0;
    private String lastSavedScrollAnchor = null;
    private int lastSavedScrollPos = -1;
    private int lastSavedScrollOff = Integer.MIN_VALUE;
    private boolean firstResume = true;
    private boolean enginePreparing = false;
    private boolean netMonitorAcquired = false;
    private final Runnable netChangeListener = () -> runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        // Background connectivity change only: sync pending actions when a link returns.
        if (OfflineNetworkMonitor.hasConnectivity(this)) {
            OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(), () -> {
                if (isFinishing() || isDestroyed()) return;
                if (cacheTab == CACHE_TAB_AUTO && !manager.isRunning()) updateStats(store.load());
                else if (cacheTab == CACHE_TAB_MANUAL && !manualManager.isRunning()) updateStats(manualStore.load());
            });
        }
    });

    // 悬浮操作面板 / 悬浮球
    private FrameLayout offlineFloatLayer;
    private LinearLayout offlinePanel, offlinePanelHeader;
    private FrameLayout offlineFloatBall;
    private TextView btnFloatLock;
    private ImageView btnCollapsePanel;
    private float density;
    private FloatingBackToTop backToTop;
    private int dataReloadToken = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeManager.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_offline_cache);
        prefs = new Prefs(this);
        store = new OfflineStore(this);
        manualStore = OfflineStore.manual(this);
        images = ImageLoader.get(this);
        manager = OfflineCacheManager.get(this);
        manualManager = ManualCacheManager.get(this);
        manager.terminatePauseIfNotHeldBy(this);
        manager.addListener(this);
        manualManager.addListener(this);
        OfflineActionQueue.startNetworkWatcher(this);
        OfflineAutoCacheScheduler.sync(this);

        bindViews();
        setupList();
        setupFloatControls();
        setupBackToTop();
        setupCacheTabs();

        swOfflineOn.setChecked(prefs.offlineCacheEnabled());
        swOfflineOn.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (manager.isRunning()) {
                swOfflineOn.setChecked(prefs.offlineCacheEnabled());
                return;
            }
            prefs.setOfflineCacheEnabled(isChecked);
            OfflineAutoCacheScheduler.sync(this);
            updateControls();
            updateAutoStatus();
            if (!isChecked) {
                tvOfflineProgress.setText(R.string.offline_disabled_hint);
            } else {
                tvOfflineProgress.setText("");
                updateStats(store.load());
            }
        });

        btnOfflineParams.setOnClickListener(v ->
                SettingsSectionActivity.openSection(this, SettingsSectionActivity.SECTION_OFFLINE));
        btnStartCache.setOnClickListener(v -> startCaching());
        btnPauseCache.setOnClickListener(v -> {
            if (!manager.isRunning()) return;
            if (manager.isPaused()) {
                if (!manager.resumeForSession(this)) {
                    XfwToast.show(this, "暂停已失效，缓存已终止");
                }
            } else {
                manager.pauseForSession(this);
            }
        });
        btnStopCache.setOnClickListener(v -> {
            if (manager.isRunning()) manager.stopCachingAndSavePartial();
        });
        btnCleanCount.setOnClickListener(v -> showBatchCleanDialog());
        btnClearOffline.setOnClickListener(v -> confirmClearAll());
        findViewById(R.id.btnOfflineBack).setOnClickListener(v -> finish());

        if (manager.isRunning()) {
            syncProgressFromManager();
            updateControls();
            // 进入正在缓存的界面时，先显示磁盘上已经可用的帖子，不等整轮结束。
            reloadFromDiskAsync();
        } else {
            refreshFromDiskWithPrune(false);
        }
        updateAutoStatus();
        updateFloatUi();
    }

    private void setupCacheTabs() {
        btnTabAutoCache = findViewById(R.id.btnTabAutoCache);
        btnTabManualCache = findViewById(R.id.btnTabManualCache);
        btnTabAutoCache.setOnClickListener(v -> switchCacheTab(CACHE_TAB_AUTO));
        btnTabManualCache.setOnClickListener(v -> switchCacheTab(CACHE_TAB_MANUAL));
        updateCacheTabUi();
    }

    private OfflineStore activeStore() {
        return cacheTab == CACHE_TAB_MANUAL ? manualStore : store;
    }

    private void updateCacheTabUi() {
        boolean manual = cacheTab == CACHE_TAB_MANUAL;
        if (btnTabAutoCache != null) {
            btnTabAutoCache.setBackgroundResource(manual ? R.drawable.bg_pill_input : R.drawable.bg_pill_blue);
            btnTabAutoCache.setTextColor(manual ? 0xFFE7E9EA : 0xFFFFFFFF);
            btnTabAutoCache.setTypeface(null, manual ? android.graphics.Typeface.NORMAL : android.graphics.Typeface.BOLD);
        }
        if (btnTabManualCache != null) {
            btnTabManualCache.setBackgroundResource(manual ? R.drawable.bg_pill_blue : R.drawable.bg_pill_input);
            btnTabManualCache.setTextColor(manual ? 0xFFFFFFFF : 0xFFE7E9EA);
            btnTabManualCache.setTypeface(null, manual ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        }
        if (tvOfflineSpaceNote != null && prefs != null) {
            if (manual) {
                tvOfflineSpaceNote.setText("手动缓存 · 独立空间：不受离线开关和有效期影响，只能由你手动删除或批量删除。");
            } else {
                tvOfflineSpaceNote.setText("自动缓存 · 有效期 " + prefs.offlineMaxAgeDays()
                        + " 天，过期自动清理；受离线缓存开关与自动任务管理。");
            }
        }
    }

    private void switchCacheTab(int tab) {
        if (tab == cacheTab) return;
        scrollSaveHandler.removeCallbacks(scrollSaveRunnable);
        saveOfflineScrollNow();
        pendingScrollRestore = false;
        scrollRestoreToken++;
        dataReloadToken++;
        cacheTab = tab;
        scrollRestored = false;
        lastSavedScrollAnchor = null;
        lastSavedScrollPos = -1;
        lastSavedScrollOff = Integer.MIN_VALUE;
        updateCacheTabUi();
        items.clear();
        adapter.setItems(new ArrayList<>());
        tvOfflineEmpty.setText(tab == CACHE_TAB_MANUAL ? R.string.manual_empty : R.string.offline_empty);
        tvOfflineEmpty.setVisibility(View.VISIBLE);
        progressOffline.setVisibility(View.GONE);
        if (tab == CACHE_TAB_MANUAL) {
            if (manualManager.isRunning()) {
                syncManualProgress();
            } else {
                tvOfflineProgress.setText(manualManager.getLastMessage().isEmpty()
                        ? getString(R.string.manual_progress_hint) : manualManager.getLastMessage());
            }
            updateControls();
            reloadFromDiskAsync();
        } else {
            if (manager.isRunning()) {
                syncProgressFromManager();
                updateControls();
                reloadFromDiskAsync();
            } else {
                updateControls();
                refreshFromDiskWithPrune(false);
            }
        }
        updateAutoStatus();
        updateFloatUi();
    }

    private void bindViews() {
        swOfflineOn = findViewById(R.id.swOfflineOn);
        progressOffline = findViewById(R.id.progressOffline);
        tvOfflineStats = findViewById(R.id.tvOfflineStats);
        tvOfflineAutoStatus = findViewById(R.id.tvOfflineAutoStatus);
        tvOfflineProgress = findViewById(R.id.tvOfflineProgress);
        tvOfflineEmpty = findViewById(R.id.tvOfflineEmpty);
        tvOfflineSpaceNote = findViewById(R.id.tvOfflineSpaceNote);
        offlineList = findViewById(R.id.offlineList);
        btnStartCache = findViewById(R.id.btnStartCache);
        btnPauseCache = findViewById(R.id.btnPauseCache);
        btnStopCache = findViewById(R.id.btnStopCache);
        btnCleanCount = findViewById(R.id.btnCleanCount);
        btnClearOffline = findViewById(R.id.btnClearOffline);
        btnOfflineParams = findViewById(R.id.btnOfflineParams);
    }

    private void setupList() {
        adapter = new TweetAdapter(this);
        offlineList.setLayoutManager(new LinearLayoutManager(this));
        offlineList.setAdapter(adapter);
        offlineList.setItemAnimator(null);
        adapter.setItems(new ArrayList<>());
        offlineList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@androidx.annotation.NonNull RecyclerView rv, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    scrollSaveHandler.removeCallbacks(scrollSaveRunnable);
                    saveOfflineScrollNow();
                }
            }
            @Override
            public void onScrolled(@androidx.annotation.NonNull RecyclerView rv, int dx, int dy) {
                if (dx != 0 || dy != 0) scheduleSaveOfflineScroll();
            }
        });
    }

    private void scheduleSaveOfflineScroll() {
        if (!scrollRestored || pendingScrollRestore) return;
        scrollSaveHandler.removeCallbacks(scrollSaveRunnable);
        scrollSaveHandler.postDelayed(scrollSaveRunnable, 250);
    }

    private void saveOfflineScrollNow() {
        if (!scrollRestored || pendingScrollRestore || items.isEmpty()) return;
        LinearLayoutManager lm = (LinearLayoutManager) offlineList.getLayoutManager();
        if (lm == null) return;
        int pos = lm.findFirstVisibleItemPosition();
        if (pos < 0 || pos >= items.size()) return;
        View v = lm.findViewByPosition(pos);
        int off = v == null ? 0 : v.getTop() - offlineList.getPaddingTop();
        String anchor = items.get(pos).id == null ? "" : items.get(pos).id;
        if (anchor.equals(lastSavedScrollAnchor) && pos == lastSavedScrollPos && off == lastSavedScrollOff) {
            return;
        }
        saveScrollForCurrentTab(anchor, pos, off);
        lastSavedScrollAnchor = anchor;
        lastSavedScrollPos = pos;
        lastSavedScrollOff = off;
        LogBus.add("offline scroll save tab=" + cacheTab + " anchor=" + anchor + " pos=" + pos
                + " off=" + off + " size=" + items.size());
    }

    private void saveScrollForCurrentTab(String anchor, int pos, int off) {
        if (cacheTab == CACHE_TAB_MANUAL) prefs.saveManualScroll(anchor, pos, off);
        else prefs.saveOfflineScroll(anchor, pos, off);
    }

    private String savedScrollAnchor() {
        return cacheTab == CACHE_TAB_MANUAL ? prefs.manualScrollAnchor() : prefs.offlineScrollAnchor();
    }

    private int savedScrollPos() {
        return cacheTab == CACHE_TAB_MANUAL ? prefs.manualScrollPos() : prefs.offlineScrollPos();
    }

    private int savedScrollOff() {
        return cacheTab == CACHE_TAB_MANUAL ? prefs.manualScrollOff() : prefs.offlineScrollOff();
    }

    /** 按帖子 ID 锚点恢复滚动位置；找不到锚点时退回保存的序号。 */
    private void scrollToAnchor(String anchor, int fallbackPos, int off) {
        if (items.isEmpty()) return;
        int idx = -1;
        if (anchor != null && !anchor.isEmpty()) {
            for (int i = 0; i < items.size(); i++) {
                Tweet t = items.get(i);
                if (t != null && anchor.equals(t.id)) { idx = i; break; }
            }
        }
        if (idx < 0) idx = Math.max(0, Math.min(fallbackPos, items.size() - 1));
        final int target = idx;
        final int targetOff = off;
        pendingScrollRestore = true;
        final int restoreToken = ++scrollRestoreToken;
        // Do not let an onPause/scroll callback before the first layout overwrite the stored anchor.
        offlineList.post(() -> {
            if (isFinishing() || isDestroyed()) {
                if (restoreToken == scrollRestoreToken) pendingScrollRestore = false;
                return;
            }
            LinearLayoutManager lm = (LinearLayoutManager) offlineList.getLayoutManager();
            if (lm != null) lm.scrollToPositionWithOffset(target, targetOff);
            offlineList.postDelayed(() -> {
                if (restoreToken != scrollRestoreToken) return;
                if (isFinishing() || isDestroyed()) { pendingScrollRestore = false; return; }
                LinearLayoutManager check = (LinearLayoutManager) offlineList.getLayoutManager();
                int actual = check == null ? -1 : check.findFirstVisibleItemPosition();
                pendingScrollRestore = false;
                LogBus.add("offline scroll restore target=" + target + " actual=" + actual
                        + " off=" + targetOff + " size=" + items.size());
            }, 220);
        });
    }

    private void setupBackToTop() {
        View ball = findViewById(R.id.backToTopBall);
        FrameLayout root = findViewById(R.id.offlineRoot);
        if (ball == null || root == null) return;
        backToTop = new FloatingBackToTop(ball, root, this::scrollOfflineToTop);
        backToTop.setVisible(prefs.backToTopEnabled());
    }

    private void scrollOfflineToTop() {
        if (offlineList == null || items.isEmpty()) return;
        pendingScrollRestore = false;
        scrollRestoreToken++;
        String anchor = items.get(0).id == null ? "" : items.get(0).id;
        saveScrollForCurrentTab(anchor, 0, 0);
        lastSavedScrollAnchor = anchor;
        lastSavedScrollPos = 0;
        lastSavedScrollOff = 0;
        offlineList.stopScroll();
        offlineList.smoothScrollToPosition(0);
    }

    private void setupFloatControls() {
        density = getResources().getDisplayMetrics().density;
        offlineFloatLayer = findViewById(R.id.offlineFloatLayer);
        offlinePanel = findViewById(R.id.offlinePanel);
        offlinePanelHeader = findViewById(R.id.offlinePanelHeader);
        offlineFloatBall = findViewById(R.id.offlineFloatBall);
        btnFloatLock = findViewById(R.id.btnFloatLock);
        btnCollapsePanel = findViewById(R.id.btnCollapsePanel);

        btnCollapsePanel.setOnClickListener(v -> {
            prefs.setOfflineFloatCollapsed(true);
            updateFloatUi();
        });
        btnFloatLock.setOnClickListener(v -> {
            boolean locked = !prefs.offlineFloatLocked();
            prefs.setOfflineFloatLocked(locked);
            updateFloatUi();
            XfwToast.show(this, locked ? "悬浮面板已锁定位置" : "悬浮面板已解锁，可拖动");
        });

        offlinePanelHeader.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY, startTx, startTy;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startTx = offlinePanel.getTranslationX();
                        startTy = offlinePanel.getTranslationY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (prefs.offlineFloatLocked()) return true;
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        if (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4)) moved = true;
                        if (moved) setPanelTranslation(startTx + dx, startTy + dy);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (!prefs.offlineFloatLocked() && moved) {
                            prefs.setOfflinePanelTx(Math.round(offlinePanel.getTranslationX()));
                            prefs.setOfflinePanelTy(Math.round(offlinePanel.getTranslationY()));
                        }
                        return true;
                }
                return false;
            }
        });

        offlineFloatBall.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY, startTx, startTy;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startTx = offlineFloatBall.getTranslationX();
                        startTy = offlineFloatBall.getTranslationY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (prefs.offlineFloatLocked()) return true;
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        if (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4)) moved = true;
                        if (moved) setBallTranslation(startTx + dx, startTy + dy);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (moved) {
                            if (!prefs.offlineFloatLocked()) {
                                prefs.setOfflineBallTx(Math.round(offlineFloatBall.getTranslationX()));
                                prefs.setOfflineBallTy(Math.round(offlineFloatBall.getTranslationY()));
                            }
                        } else if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                            prefs.setOfflineFloatCollapsed(false);
                            updateFloatUi();
                        }
                        return true;
                }
                return false;
            }
        });

        offlineFloatLayer.post(this::applyFloatPositions);
    }

    private float dp(float v) {
        return v * density;
    }

    private void setPanelTranslation(float tx, float ty) {
        if (offlineFloatLayer == null || offlinePanel == null) return;
        float margin = dp(12);
        float topBase = dp(112);
        int layerW = offlineFloatLayer.getWidth();
        int layerH = offlineFloatLayer.getHeight();
        int panelW = offlinePanel.getWidth();
        int panelH = offlinePanel.getHeight();
        if (layerW <= 0 || panelW <= 0) return;
        float minTx = -margin;
        float maxTx = Math.max(minTx, layerW - panelW - margin);
        float minTy = -topBase;
        float maxTy = Math.max(minTy, layerH - topBase - panelH);
        tx = Math.max(minTx, Math.min(maxTx, tx));
        ty = Math.max(minTy, Math.min(maxTy, ty));
        offlinePanel.setTranslationX(tx);
        offlinePanel.setTranslationY(ty);
    }

    private void setBallTranslation(float tx, float ty) {
        if (offlineFloatLayer == null || offlineFloatBall == null) return;
        float margin = dp(12);
        float topBase = dp(112);
        int layerW = offlineFloatLayer.getWidth();
        int layerH = offlineFloatLayer.getHeight();
        int ballW = offlineFloatBall.getWidth();
        int ballH = offlineFloatBall.getHeight();
        if (layerW <= 0 || ballW <= 0) return;
        float baseLeft = layerW - margin - ballW;
        float minTx = -baseLeft;
        float maxTx = margin;
        float minTy = -topBase;
        float maxTy = Math.max(minTy, layerH - topBase - ballH);
        tx = Math.max(minTx, Math.min(maxTx, tx));
        ty = Math.max(minTy, Math.min(maxTy, ty));
        offlineFloatBall.setTranslationX(tx);
        offlineFloatBall.setTranslationY(ty);
    }

    private void applyFloatPositions() {
        if (offlineFloatLayer == null) return;
        boolean collapsed = prefs.offlineFloatCollapsed();
        if (!collapsed && offlinePanel.getVisibility() == View.VISIBLE) {
            setPanelTranslation(prefs.offlinePanelTx(), prefs.offlinePanelTy());
        }
        if (collapsed && offlineFloatBall.getVisibility() == View.VISIBLE) {
            setBallTranslation(prefs.offlineBallTx(), prefs.offlineBallTy());
        }
    }

    private void updateFloatUi() {
        if (offlinePanel == null) return;
        boolean collapsed = prefs.offlineFloatCollapsed();
        boolean locked = prefs.offlineFloatLocked();
        offlinePanel.setVisibility(collapsed ? View.GONE : View.VISIBLE);
        offlineFloatBall.setVisibility(collapsed ? View.VISIBLE : View.GONE);
        btnFloatLock.setText(locked ? "已锁定" : "锁定");
        btnFloatLock.setTextColor(locked ? 0xFFFFB020 : ThemeManager.accent(this));
        if (offlineFloatLayer != null) {
            offlineFloatLayer.post(this::applyFloatPositions);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!netMonitorAcquired) {
            netMonitorAcquired = true;
            OfflineNetworkMonitor.addListener(netChangeListener);
            OfflineNetworkMonitor.acquire(this);
        }
        OfflineAutoCacheScheduler.sync(this);
        updateAutoStatus();
        updateFloatUi();
        if (backToTop != null) backToTop.setVisible(prefs.backToTopEnabled());
        if (cacheTab == CACHE_TAB_MANUAL) {
            if (manualManager.isRunning()) {
                syncManualProgress();
                updateControls();
                reloadFromDiskAsync();
            } else if (firstResume) {
                updateControls();
            } else {
                updateControls();
                reloadFromDiskAsync();
            }
            firstResume = false;
        } else {
            if (manager.isRunning()) {
                syncProgressFromManager();
                updateControls();
                reloadFromDiskAsync();
                return;
            }
            if (enginePreparing) {
                updateControls();
                return;
            }
            if (firstResume) {
                firstResume = false; // onCreate 已经启动过一次磁盘读取，首次进入不重复重载
            } else {
                refreshFromDiskWithPrune(true);
            }
        }
        final int before = OfflineActionQueue.pendingCount(this);
        OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(), () -> {
            if (isFinishing() || isDestroyed()) return;
            if (cacheTab == CACHE_TAB_AUTO && manager.isRunning()) return;
            if (cacheTab == CACHE_TAB_MANUAL && manualManager.isRunning()) return;
            int now = OfflineActionQueue.pendingCount(this);
            if (now < before) {
                XfwToast.show(this, R.string.offline_queue_synced);
            }
            updateStats(activeStore().load());
        });
    }

    @Override
    protected void onPause() {
        scrollSaveHandler.removeCallbacks(scrollSaveRunnable);
        saveOfflineScrollNow();
        if (netMonitorAcquired) {
            netMonitorAcquired = false;
            OfflineNetworkMonitor.removeListener(netChangeListener);
            OfflineNetworkMonitor.release();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (netMonitorAcquired) {
            netMonitorAcquired = false;
            OfflineNetworkMonitor.removeListener(netChangeListener);
            OfflineNetworkMonitor.release();
        }
        scrollSaveHandler.removeCallbacks(scrollSaveRunnable);
        if (backToTop != null) backToTop.release();
        manager.removeListener(this);
        manualManager.removeListener(this);
        // Pause is owned only by this exact Activity instance. Destroying it terminates a paused
        // build (completed posts are already saved per-post); unpaused background builds keep going.
        manager.releasePauseHolder(this);
        ioPool.shutdown();
        super.onDestroy();
    }

    // ---------------- OfflineCacheManager.Listener ----------------

    @Override
    public void onOfflineStateChanged() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || cacheTab != CACHE_TAB_AUTO) return;
            updateControls();
            if (manager.isRunning()) {
                progressOffline.setVisibility(View.VISIBLE);
            }
        });
    }

    @Override
    public void onOfflineProgress(int pct, String text) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || cacheTab != CACHE_TAB_AUTO) return;
            progressOffline.setVisibility(View.VISIBLE);
            progressOffline.setProgress(pct);
            tvOfflineProgress.setText(text == null ? "" : text);
        });
    }

    @Override
    public void onOfflineFinished(String message, boolean success) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || cacheTab != CACHE_TAB_AUTO) return;
            updateControls();
            reloadFromDisk();
            progressOffline.setVisibility(View.GONE);
            tvOfflineProgress.setText(message);
            if (message != null && !message.isEmpty()) {
                XfwToast.show(this, message, Toast.LENGTH_LONG);
            }
        });
    }

    @Override
    public void onOfflineDataChanged() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || cacheTab != CACHE_TAB_AUTO) return;
            // 运行中每完成一帖就刷新；结束后由 onOfflineFinished 统一刷新并显示总结。
            if (manager.isRunning()) reloadFromDiskAsync();
        });
    }

    // ---------------- ManualCacheManager.Listener ----------------

    @Override
    public void onManualStateChanged() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || cacheTab != CACHE_TAB_MANUAL) return;
            updateControls();
            if (manualManager.isRunning()) {
                progressOffline.setVisibility(View.VISIBLE);
                progressOffline.setProgress(manualManager.getLastProgressPct());
            }
        });
    }

    @Override
    public void onManualProgress(int pct, String text) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || cacheTab != CACHE_TAB_MANUAL) return;
            progressOffline.setVisibility(View.VISIBLE);
            progressOffline.setProgress(pct);
            tvOfflineProgress.setText(text == null ? "" : text);
        });
    }

    @Override
    public void onManualFinished(String message, boolean success) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || cacheTab != CACHE_TAB_MANUAL) return;
            updateControls();
            reloadFromDiskAsync();
            if (manualManager.isRunning()) {
                syncManualProgress();
            } else {
                progressOffline.setVisibility(View.GONE);
                if (message != null && !message.isEmpty()) tvOfflineProgress.setText(message);
            }
        });
    }

    @Override
    public void onManualDataChanged() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || cacheTab != CACHE_TAB_MANUAL) return;
            reloadFromDiskAsync();
        });
    }

    private void syncManualProgress() {
        progressOffline.setVisibility(View.VISIBLE);
        progressOffline.setProgress(manualManager.getLastProgressPct());
        String txt = manualManager.getLastProgressText();
        if (txt != null && !txt.isEmpty()) tvOfflineProgress.setText(txt);
    }

    private void syncProgressFromManager() {
        progressOffline.setVisibility(View.VISIBLE);
        progressOffline.setProgress(manager.getLastProgressPct());
        String txt = manager.getLastProgressText();
        if (txt != null && !txt.isEmpty()) tvOfflineProgress.setText(txt);
    }

    // ---------------- 读取、过期清理与统计 ----------------

    private void refreshFromDiskWithPrune(boolean notify) {
        final long ttlMs = prefs.offlineMaxAgeDays() * 24L * 3600L * 1000L;
        ioPool.execute(() -> {
            OfflineStore.PruneResult pr = store.pruneExpired(ttlMs);
            if (pr.removedTweets > 0 || pr.removedDetails > 0) {
                if (!pr.removedIds.isEmpty()) {
                    removeQueuedActionsNotInOtherStore(pr.removedIds, manualStore);
                }
                OfflineStore.Data left = store.load();
                manager.cleanupOrphanImages(left);
                LogBus.add("offline cache expired: tweets=" + pr.removedTweets + " details=" + pr.removedDetails);
            }
            final OfflineStore.Data data = store.load();
            main.post(() -> {
                if (isFinishing() || isDestroyed() || manager.isRunning()
                        || cacheTab != CACHE_TAB_AUTO) return;
                loadListFromData(data);
                if (notify && pr.removedTweets > 0) {
                    XfwToast.show(this, getString(R.string.offline_expired_pruned, pr.removedTweets));
                }
            });
        });
    }

    /** 后台读盘刷新；若只是新增已完成的帖子则直接追加，不打断当前浏览位置。 */
    private void reloadFromDiskAsync() {
        final int token = ++dataReloadToken;
        final int tabAtRequest = cacheTab;
        final OfflineStore target = activeStore();
        ioPool.execute(() -> {
            OfflineStore.Data data = target.load();
            main.post(() -> {
                if (token != dataReloadToken || tabAtRequest != cacheTab
                        || isFinishing() || isDestroyed()) return;
                applyLoadedData(data);
            });
        });
    }

    private void applyLoadedData(OfflineStore.Data data) {
        if (data == null) data = new OfflineStore.Data();
        List<Tweet> clean = data.tweets == null ? new ArrayList<>() : TweetDedupe.dedupe(data.tweets);
        if (!items.isEmpty() && clean.size() > items.size() && isIdPrefix(items, clean)) {
            List<Tweet> added = new ArrayList<>(clean.subList(items.size(), clean.size()));
            items.clear();
            items.addAll(clean);
            adapter.appendItems(added);
            tvOfflineEmpty.setVisibility(View.GONE);
            updateStats(data);
            updateControls();
            return;
        }
        loadListFromData(data);
    }

    private static boolean isIdPrefix(List<Tweet> oldItems, List<Tweet> newItems) {
        if (oldItems == null || newItems == null || oldItems.size() >= newItems.size()) return false;
        for (int i = 0; i < oldItems.size(); i++) {
            Tweet a = oldItems.get(i);
            Tweet b = newItems.get(i);
            if (a == null || b == null || a.id == null || !a.id.equals(b.id)) return false;
        }
        return true;
    }

    private void loadListFromData(OfflineStore.Data data) {
        dataReloadToken++;
        // 界面存活期间重载数据（返回前台、删单条等）时保留当前看到的位置；
        // 首次进入则按持久化锚点恢复上次离开时的位置。
        String keepAnchor = null;
        int keepFallbackPos = -1;
        int keepOff = 0;
        if (scrollRestored && !items.isEmpty()) {
            LinearLayoutManager lm = (LinearLayoutManager) offlineList.getLayoutManager();
            if (lm != null) {
                int p = lm.findFirstVisibleItemPosition();
                if (p >= 0 && p < items.size()) {
                    keepAnchor = items.get(p).id == null ? "" : items.get(p).id;
                    keepFallbackPos = p;
                    View v = lm.findViewByPosition(p);
                    keepOff = v == null ? 0 : v.getTop() - offlineList.getPaddingTop();
                }
            }
        }
        items.clear();
        if (data != null && data.tweets != null) items.addAll(TweetDedupe.dedupe(data.tweets));
        adapter.setItems(new ArrayList<>(items));
        adapter.pauseAutoplay();
        tvOfflineEmpty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        updateStats(data);
        updateControls();
        if (items.isEmpty()) return;
        if (!scrollRestored) {
            scrollRestored = true;
            scrollToAnchor(savedScrollAnchor(), savedScrollPos(), savedScrollOff());
        } else if (keepAnchor != null) {
            scrollToAnchor(keepAnchor, keepFallbackPos, keepOff);
        }
    }

    private void reloadFromDisk() {
        OfflineStore.Data data = activeStore().load();
        loadListFromData(data);
    }

    private void updateStats(OfflineStore.Data data) {
        if (data == null) data = new OfflineStore.Data();
        int[] cnt = new int[4];
        int totalScore = 0;
        List<Tweet> clean = TweetDedupe.dedupe(data.tweets);
        for (Tweet t : clean) {
            cnt[PostScoring.typeOf(t)]++;
            totalScore += PostScoring.scoreOf(t);
        }
        int comments = 0;
        for (OfflineStore.Detail d : data.details.values()) {
            if (d != null) comments += d.replies.size();
        }
        if (cacheTab == CACHE_TAB_MANUAL) {
            tvOfflineStats.setText(getString(R.string.manual_stats, cnt[PostScoring.TYPE_TEXT],
                    cnt[PostScoring.TYPE_IMAGE], cnt[PostScoring.TYPE_VIDEO],
                    cnt[PostScoring.TYPE_MIXED], comments));
            if (!manualManager.isRunning()) {
                if (data.ts > 0) {
                    String when = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                            .format(new Date(data.ts));
                    String msg = manualManager.getLastMessage();
                    tvOfflineProgress.setText("最近手动缓存：" + when + " · 共 " + clean.size() + " 条"
                            + (msg.isEmpty() ? "" : "\n" + msg));
                } else {
                    tvOfflineProgress.setText(manualManager.getLastMessage().isEmpty()
                            ? getString(R.string.manual_progress_hint) : manualManager.getLastMessage());
                }
            }
            return;
        }
        int pending = OfflineActionQueue.pendingCount(this);
        String line1 = getString(R.string.offline_stats, cnt[PostScoring.TYPE_TEXT], cnt[PostScoring.TYPE_IMAGE],
                cnt[PostScoring.TYPE_VIDEO], cnt[PostScoring.TYPE_MIXED],
                totalScore, prefs.offlineScoreLimit(), comments, pending);
        String line2 = getString(R.string.offline_expired_stats, prefs.offlineMaxAgeDays())
                + " · 仅在本界面查看 · 详情右上角可删单条";
        tvOfflineStats.setText(line1 + "\n" + line2);
        updateAutoStatus();
        if (!manager.isRunning()) {
            if (data.ts > 0) {
                String when = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(data.ts));
                tvOfflineProgress.setText("上次缓存：" + when + " · 共 " + clean.size() + " 条");
            } else {
                tvOfflineProgress.setText(prefs.offlineCacheEnabled() ? "" : getString(R.string.offline_disabled_hint));
            }
        }
    }

    private void updateAutoStatus() {
        if (tvOfflineAutoStatus == null || prefs == null) return;
        if (!prefs.offlineCacheEnabled()) {
            tvOfflineAutoStatus.setText("WiFi 自动更新：需先开启离线缓存");
        } else if (prefs.offlineAutoWifi()) {
            tvOfflineAutoStatus.setText("WiFi 自动更新：已开启 · 有效期前 " + prefs.offlineAutoLeadHours()
                    + " 小时或过期后自动刷新（仅未计费 WiFi）");
        } else {
            tvOfflineAutoStatus.setText("WiFi 自动更新：关闭（可在参数中开启）");
        }
    }

    private void updateControls() {
        final int count = items.size();
        if (cacheTab == CACHE_TAB_MANUAL) {
            swOfflineOn.setVisibility(View.GONE);
            tvOfflineAutoStatus.setVisibility(View.GONE);
            btnOfflineParams.setVisibility(View.GONE);
            btnStartCache.setVisibility(View.GONE);
            btnPauseCache.setVisibility(View.GONE);
            btnStopCache.setVisibility(View.GONE);
            btnCleanCount.setText(R.string.manual_batch_btn);
            btnClearOffline.setText(R.string.manual_clear);
            boolean manualRunning = manualManager.isRunning();
            btnCleanCount.setEnabled(!manualRunning && count > 0);
            btnCleanCount.setAlpha((!manualRunning && count > 0) ? 1f : 0.4f);
            btnClearOffline.setEnabled(!manualRunning && count > 0);
            btnClearOffline.setAlpha((!manualRunning && count > 0) ? 1f : 0.4f);
            if (manualRunning) {
                progressOffline.setVisibility(View.VISIBLE);
                progressOffline.setProgress(manualManager.getLastProgressPct());
            } else {
                progressOffline.setVisibility(View.GONE);
            }
            return;
        }
        swOfflineOn.setVisibility(View.VISIBLE);
        tvOfflineAutoStatus.setVisibility(View.VISIBLE);
        btnOfflineParams.setVisibility(View.VISIBLE);
        btnStartCache.setVisibility(View.VISIBLE);
        btnCleanCount.setText(R.string.offline_clean_count);
        btnClearOffline.setText(R.string.offline_clear);
        boolean enabled = prefs.offlineCacheEnabled();
        boolean running = manager.isRunning();
        if (enginePreparing) {
            progressOffline.setVisibility(View.VISIBLE);
            btnStartCache.setText("正在启动独立缓存引擎…");
            btnStartCache.setAlpha(0.5f);
            btnStartCache.setEnabled(false);
            btnPauseCache.setVisibility(View.GONE);
            btnStopCache.setVisibility(View.GONE);
            swOfflineOn.setEnabled(false);
            return;
        }
        if (running) {
            boolean paused = manager.isPaused();
            btnStartCache.setText(paused ? R.string.offline_paused : R.string.offline_running);
            btnStartCache.setAlpha(0.5f);
            btnStartCache.setEnabled(false);
            btnPauseCache.setVisibility(View.VISIBLE);
            btnPauseCache.setEnabled(true);
            btnPauseCache.setText(paused ? R.string.offline_resume : R.string.offline_pause);
            btnStopCache.setVisibility(View.VISIBLE);
            btnStopCache.setEnabled(true);
            btnOfflineParams.setEnabled(false);
            btnOfflineParams.setAlpha(0.4f);
            btnCleanCount.setEnabled(false);
            btnCleanCount.setAlpha(0.4f);
            btnClearOffline.setEnabled(false);
            btnClearOffline.setAlpha(0.4f);
            swOfflineOn.setEnabled(false);
            progressOffline.setVisibility(View.VISIBLE);
            return;
        }
        progressOffline.setVisibility(View.GONE);
        btnPauseCache.setVisibility(View.GONE);
        btnStopCache.setVisibility(View.GONE);
        swOfflineOn.setEnabled(true);
        btnOfflineParams.setEnabled(true);
        btnOfflineParams.setAlpha(1f);
        btnStartCache.setText(count > 0 ? R.string.offline_retry : R.string.offline_start);
        btnStartCache.setEnabled(enabled);
        btnStartCache.setAlpha(enabled ? 1f : 0.45f);
        btnCleanCount.setEnabled(count > 0);
        btnCleanCount.setAlpha(count > 0 ? 1f : 0.4f);
        btnClearOffline.setEnabled(count > 0 || OfflineActionQueue.pendingCount(this) > 0);
        btnClearOffline.setAlpha((count > 0 || OfflineActionQueue.pendingCount(this) > 0) ? 1f : 0.4f);
    }

    // ---------------- 开始缓存 ----------------

    private void startCaching() {
        if (manager.isRunning() || enginePreparing) return;
        if (!prefs.offlineCacheEnabled()) {
            XfwToast.show(this, R.string.offline_disabled_hint);
            return;
        }
        final Context appCtx = getApplicationContext();
        requestNotificationPermissionIfNeeded();
        enginePreparing = true;
        tvOfflineProgress.setText("正在启动独立缓存引擎（独立 WebView，不影响主页）…");
        updateControls();
        // Use a dedicated second WebView so the offline crawler has its own page session,
        // timeline cursor and cached responses instead of reusing the home feed.
        OfflineEngineHost.ensure(this, (engine, error) -> {
            enginePreparing = false;
            if (!isFinishing() && !isDestroyed()) updateControls();
            if (error != null || engine == null) {
                String msg = error == null ? "独立缓存引擎不可用" : error;
                LogBus.add("offline manual start failed: " + msg);
                if (!isFinishing() && !isDestroyed()) {
                    tvOfflineProgress.setText(msg);
                    XfwToast.show(this, msg);
                }
                return;
            }
            if (manager.isRunning()) return;
            String err = manager.start(engine, "manual");
            if (err != null) {
                OfflineEngineHost.releaseFor(engine);
                LogBus.add("offline manual start rejected: " + err);
                if (!isFinishing() && !isDestroyed()) {
                    tvOfflineProgress.setText(err);
                    XfwToast.show(this, err);
                    updateControls();
                }
                return;
            }
            OfflineCacheService.start(appCtx);
            if (!isFinishing() && !isDestroyed()) {
                syncProgressFromManager();
                updateControls();
            }
        });
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 911); } catch (Throwable ignored) {}
        }
    }

    // ---------------- 手动清理与单条删除 ----------------

    private void showBatchCleanDialog() {
        final boolean manual = cacheTab == CACHE_TAB_MANUAL;
        if (manual ? manualManager.isRunning() : manager.isRunning()) return;
        final int total = items.size();
        if (total <= 0) {
            XfwToast.show(this, manual ? R.string.manual_empty : R.string.offline_empty);
            return;
        }
        int defaultCount = Math.min(total, 20);
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (18 * d);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, (int) (8 * d), pad, 0);
        TextView tv = new TextView(this);
        tv.setText(manual ? getString(R.string.manual_batch_msg, total)
                : getString(R.string.offline_clean_count_msg, total));
        tv.setTextColor(0xFFE7E9EA);
        tv.setTextSize(13f);
        tv.setLineSpacing(0, 1.15f);
        box.addView(tv);
        EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setFilters(new InputFilter[]{
                new InputFilter.LengthFilter(4),
                DigitsKeyListener.getInstance("0123456789")
        });
        et.setText(String.valueOf(defaultCount));
        et.setTextColor(0xFFE7E9EA);
        et.setTextSize(15f);
        et.setGravity(Gravity.CENTER);
        et.setBackgroundResource(R.drawable.bg_pill_input);
        et.setPadding((int) (10 * d), 0, (int) (10 * d), 0);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (42 * d));
        elp.topMargin = (int) (10 * d);
        box.addView(et, elp);

        AlertDialog dialog = new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle(manual ? R.string.manual_batch_title : R.string.offline_clean_count_title)
                .setView(box)
                .setPositiveButton(R.string.offline_clean_confirm, null)
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnShowListener(dv -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String raw = et.getText() == null ? "" : et.getText().toString().trim();
                    int count = -1;
                    if (raw.matches("[0-9]{1,4}")) {
                        try { count = Integer.parseInt(raw); } catch (Throwable ignored) {}
                    }
                    if (count < 1 || count > total) {
                        XfwToast.show(this, getString(R.string.offline_clean_invalid, total));
                        return;
                    }
                    dialog.dismiss();
                    deleteOldestCount(count);
                }));
        dialog.show();
    }

    private void removeQueuedActionsNotInOtherStore(List<String> removed, OfflineStore other) {
        if (removed == null || removed.isEmpty()) return;
        Set<String> keep = new LinkedHashSet<>();
        try {
            OfflineStore.Data data = other.load();
            for (Tweet t : data.tweets) {
                if (t != null && t.id != null) keep.add(t.id);
            }
        } catch (Throwable ignored) {}
        List<String> drop = new ArrayList<>();
        for (String id : removed) {
            if (id != null && !keep.contains(id)) drop.add(id);
        }
        if (!drop.isEmpty()) OfflineActionQueue.removeForTweets(this, drop);
    }

    private void deleteOldestCount(final int count) {
        final int tab = cacheTab;
        final boolean manual = tab == CACHE_TAB_MANUAL;
        final OfflineStore target = activeStore();
        ioPool.execute(() -> {
            List<String> removed = target.deleteOldest(count);
            if (!removed.isEmpty()) {
                removeQueuedActionsNotInOtherStore(removed, manual ? store : manualStore);
            }
            OfflineStore.Data left = target.load();
            manager.cleanupOrphanImages(left, manual);
            LogBus.i(LogSpec.Module.CACHE_UI,
                    manual ? "MANUAL_CACHE_DELETE_OLDEST" : "OFFLINE_CACHE_DELETE_OLDEST",
                    "count=" + removed.size());
            main.post(() -> {
                if (isFinishing() || isDestroyed() || cacheTab != tab) return;
                if (manual ? manualManager.isRunning() : manager.isRunning()) return;
                loadListFromData(left);
                XfwToast.show(this, manual ? getString(R.string.manual_clean_done, removed.size())
                        : getString(R.string.offline_clean_done, removed.size()));
            });
        });
    }

    private void confirmDeleteSingle(final Tweet t) {
        if (t == null || t.id == null) return;
        final boolean manual = cacheTab == CACHE_TAB_MANUAL;
        if (manual && manualManager.isRunning()) {
            XfwToast.show(this, R.string.manual_busy_delete);
            return;
        }
        new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle(manual ? R.string.manual_delete_title : R.string.offline_delete_title)
                .setMessage(manual ? R.string.manual_delete_msg : R.string.offline_delete_msg)
                .setPositiveButton(R.string.offline_clean_confirm, (d, w) -> deleteSingle(t.id))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void deleteSingle(final String id) {
        final int tab = cacheTab;
        final boolean manual = tab == CACHE_TAB_MANUAL;
        if (manual && manualManager.isRunning()) {
            XfwToast.show(this, R.string.manual_busy_delete);
            return;
        }
        final OfflineStore target = activeStore();
        ioPool.execute(() -> {
            boolean removed = target.deleteTweet(id);
            if (removed) {
                removeQueuedActionsNotInOtherStore(Collections.singletonList(id),
                        manual ? store : manualStore);
            }
            OfflineStore.Data left = target.load();
            manager.cleanupOrphanImages(left, manual);
            main.post(() -> {
                if (isFinishing() || isDestroyed() || cacheTab != tab) return;
                if (manual ? manualManager.isRunning() : manager.isRunning()) return;
                loadListFromData(left);
                if (removed) {
                    XfwToast.show(this, manual ? R.string.manual_delete_done
                            : R.string.offline_delete_done);
                }
            });
        });
    }

    private void confirmClearAll() {
        final boolean manual = cacheTab == CACHE_TAB_MANUAL;
        if (manual ? manualManager.isRunning() : manager.isRunning()) return;
        new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle(manual ? R.string.manual_clear : R.string.offline_clear)
                .setMessage(manual ? R.string.manual_clear_msg : R.string.offline_clear_msg)
                .setPositiveButton(R.string.confirm, (d, w) -> clearAllOffline())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void clearAllOffline() {
        final int tab = cacheTab;
        final boolean manual = tab == CACHE_TAB_MANUAL;
        if (manual) {
            prefs.saveManualScroll("", 0, 0);
        } else {
            prefs.saveOfflineScroll("", 0, 0);
        }
        lastSavedScrollAnchor = "";
        lastSavedScrollPos = 0;
        lastSavedScrollOff = 0;
        pendingScrollRestore = false;
        scrollRestoreToken++;
        scrollRestored = true;
        final OfflineStore target = activeStore();
        ioPool.execute(() -> {
            OfflineStore.Data before = target.load();
            List<String> removed = new ArrayList<>();
            for (Tweet t : before.tweets) {
                if (t != null && t.id != null) removed.add(t.id);
            }
            target.clear();
            if (!manual) {
                if (manualStore.load().tweets.isEmpty()) {
                    OfflineActionQueue.clear(this);
                } else if (!removed.isEmpty()) {
                    removeQueuedActionsNotInOtherStore(removed, manualStore);
                }
            } else if (!removed.isEmpty()) {
                removeQueuedActionsNotInOtherStore(removed, store);
            }
            // 默认缓存与手动缓存共用离线媒体目录：只清理两边都不再引用的媒体文件。
            manager.cleanupOrphanImages(new OfflineStore.Data(), manual);
            LogBus.i(LogSpec.Module.CACHE_UI,
                    manual ? "MANUAL_CACHE_CLEAR" : "OFFLINE_CACHE_CLEAR",
                    "removed=" + removed.size());
            main.post(() -> {
                if (isFinishing() || isDestroyed() || cacheTab != tab) return;
                if (manual ? manualManager.isRunning() : manager.isRunning()) return;
                loadListFromData(new OfflineStore.Data());
                XfwToast.show(this, manual ? R.string.manual_cleared : R.string.offline_cleared);
            });
        });
    }

    // ---------------- TweetAdapter.Listener ----------------

    @Override
    public void onOpen(Tweet t) {
        if (t == null) return;
        if (t.isUser) { onProfile(t); return; }
        Intent i = new Intent(this, TweetDetailActivity.class);
        i.putExtra("tweet_json", t.toJson().toString());
        i.putExtra("offline_mode", true);
        if (cacheTab == CACHE_TAB_MANUAL) i.putExtra("manual_cache_mode", true);
        i.putExtra("focus_reply", false);
        startActivity(i);
    }

    @Override
    public void onProfile(Tweet t) {
        if (t == null) return;
        String sn = t.screenName == null ? "" : t.screenName.trim();
        if (sn.isEmpty()) {
            XfwToast.show(this, "这条离线缓存未保留作者信息");
            return;
        }
        Intent i = new Intent(this, ProfileActivity.class);
        i.putExtra(ProfileActivity.EXTRA_SCREEN_NAME, sn);
        ProfileActivity.putSeedExtras(i, t);
        startActivity(i);
    }

    @Override
    public void onReply(Tweet t) {
        if (t == null) return;
        if (!OfflineNetworkMonitor.hasConnectivity(this) && !prefs.offlineInteractions()) {
            XfwToast.show(this, R.string.offline_comment_disabled);
            return;
        }
        Intent i = new Intent(this, TweetDetailActivity.class);
        i.putExtra("tweet_json", t.toJson().toString());
        i.putExtra("offline_mode", true);
        if (cacheTab == CACHE_TAB_MANUAL) i.putExtra("manual_cache_mode", true);
        i.putExtra("focus_reply", true);
        startActivity(i);
    }

    @Override
    public void onMedia(Tweet t, int index) {
        if (t == null || t.media == null || t.media.isEmpty()) return;
        Intent i = new Intent(this, MediaViewerActivity.class);
        i.putExtra("tweet_json", t.toJson().toString());
        i.putExtra("index", index);
        i.putExtra("offline_mode", true);
        if (cacheTab == CACHE_TAB_MANUAL) i.putExtra("manual_cache_mode", true);
        startActivity(i);
    }

    @Override
    public void onLink(Tweet t, String url) {
        if (url == null || url.isEmpty()) return;
        Intent i = new Intent(this, WebBrowserActivity.class);
        i.putExtra("url", url);
        startActivity(i);
    }

    @Override
    public void onTranslate(Tweet t) {
        XfwToast.show(this, "离线缓存模式暂不支持翻译");
    }

    @Override
    public void onShare(Tweet t) {
        if (t == null) return;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, t.statusUrl());
        startActivity(Intent.createChooser(i, getString(R.string.share)));
    }

    @Override
    public void onMore(Tweet t, View anchor) {
        if (t == null) return;
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, "查看离线详情");
        menu.getMenu().add(0, 2, 1, "复制帖子链接");
        menu.getMenu().add(0, 3, 2, R.string.offline_more_delete);
        if (cacheTab == CACHE_TAB_AUTO) {
            menu.getMenu().add(0, 4, 3, R.string.manual_move_menu);
        }
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 4) {
                ManualCacheManager.cacheFromMenu(this, t);
                return true;
            } else if (item.getItemId() == 1) {
                onOpen(t);
                return true;
            } else if (item.getItemId() == 2) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("x", t.statusUrl()));
                XfwToast.show(this, "已复制链接");
                return true;
            } else if (item.getItemId() == 3) {
                confirmDeleteSingle(t);
                return true;
            }
            return false;
        });
        menu.show();
    }

    @Override
    public void onLike(Tweet t) {
        if (t == null || t.id == null) return;
        boolean connected = OfflineNetworkMonitor.hasConnectivity(this);
        if (!connected && !prefs.offlineInteractions()) {
            XfwToast.show(this, R.string.offline_like_disabled);
            return;
        }
        boolean want = !t.favorited;
        applyLocal(t, "like", want);
        int pos = adapter.indexOfId(t.id);
        if (pos >= 0) adapter.notifyItemChanged(pos);
        boolean queued = OfflineActionQueue.enqueueLike(this, t.id, want);
        if (!queued) {
            applyLocal(t, "like", !want);
            if (pos >= 0) adapter.notifyItemChanged(pos);
            XfwToast.show(this, R.string.offline_queue_full);
            return;
        }
        activeStore().updateTweetAction(t.id, "like", want);
        updateStats(activeStore().load());
        XfwToast.show(this, "已点赞并加入同步队列");
        OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(),
                () -> updateStats(activeStore().load()));
    }

    @Override
    public void onRetweet(Tweet t) {
        XfwToast.show(this, R.string.offline_only_like_reply);
    }

    @Override
    public void onBookmark(Tweet t) {
        if (t == null || t.id == null) return;
        boolean connected = OfflineNetworkMonitor.hasConnectivity(this);
        if (!connected) {
            // No connectivity: keep the original offline rule (like + reply only).
            if (!prefs.offlineInteractions()) {
                XfwToast.show(this, R.string.offline_like_disabled);
            } else {
                XfwToast.show(this, R.string.offline_only_like_reply);
            }
            return;
        }
        boolean want = !t.bookmarked;
        applyLocal(t, "bookmark", want);
        int pos = adapter.indexOfId(t.id);
        if (pos >= 0) adapter.notifyItemChanged(pos);
        boolean queued = OfflineActionQueue.enqueueBookmark(this, t.id, want);
        if (!queued) {
            applyLocal(t, "bookmark", !want);
            if (pos >= 0) adapter.notifyItemChanged(pos);
            XfwToast.show(this, R.string.offline_queue_full);
            return;
        }
        activeStore().updateTweetAction(t.id, "bookmark", want);
        updateStats(activeStore().load());
        XfwToast.show(this, "已收藏并加入同步队列");
        OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(),
                () -> updateStats(activeStore().load()));
    }

    // ---------------- 工具 ----------------

    private void applyLocal(Tweet t, String kind, boolean want) {
        if ("like".equals(kind)) {
            if (t.favorited != want) {
                t.favorited = want;
                t.likeCount = Math.max(0, t.likeCount + (want ? 1 : -1));
            }
        } else if ("bookmark".equals(kind)) {
            if (t.bookmarked != want) {
                t.bookmarked = want;
                t.bookmarkCount = Math.max(0, t.bookmarkCount + (want ? 1 : -1));
            }
        }
    }
}
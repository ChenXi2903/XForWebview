package com.xfw.webview;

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
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.OfflineStore;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;
import com.xfw.webview.ui.ImageLoader;
import com.xfw.webview.ui.TweetAdapter;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.util.OfflineVideoStore;
import com.xfw.webview.web.EngineBus;
import com.xfw.webview.web.EngineController;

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
 * 构建/抓取状态由应用级 OfflineCacheManager 持有，因此退出界面后后台仍会继续缓存；
 * 此界面只负责展示、参数设置、清理与可收起/可拖动的悬浮操作面板。
 */
public class OfflineCacheActivity extends AppCompatActivity
        implements TweetAdapter.Listener, OfflineCacheManager.Listener {

    private Prefs prefs;
    private OfflineStore store;
    private ImageLoader images;
    private OfflineCacheManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();

    private SwitchCompat swOfflineOn;
    private ProgressBar progressOffline;
    private TextView tvOfflineStats, tvOfflineAutoStatus, tvOfflineProgress, tvOfflineEmpty;
    private TextView btnStartCache, btnStopCache, btnCleanCount, btnClearOffline, btnOfflineParams;
    private RecyclerView offlineList;
    private TweetAdapter adapter;
    private final List<Tweet> items = new ArrayList<>();

    // 悬浮操作面板 / 悬浮球
    private FrameLayout offlineFloatLayer;
    private LinearLayout offlinePanel, offlinePanelHeader;
    private FrameLayout offlineFloatBall;
    private TextView btnFloatLock;
    private ImageView btnCollapsePanel;
    private float density;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_offline_cache);
        prefs = new Prefs(this);
        store = new OfflineStore(this);
        images = ImageLoader.get(this);
        manager = OfflineCacheManager.get(this);
        manager.addListener(this);
        OfflineActionQueue.startNetworkWatcher(this);
        OfflineAutoCacheScheduler.sync(this);

        bindViews();
        setupList();
        setupFloatControls();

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

        btnOfflineParams.setOnClickListener(v -> showParamsDialog());
        btnStartCache.setOnClickListener(v -> startCaching());
        btnStopCache.setOnClickListener(v -> {
            if (manager.isRunning()) manager.stopCachingAndSavePartial();
        });
        btnCleanCount.setOnClickListener(v -> showBatchCleanDialog());
        btnClearOffline.setOnClickListener(v -> confirmClearAll());
        findViewById(R.id.btnOfflineBack).setOnClickListener(v -> finish());

        if (manager.isRunning()) {
            syncProgressFromManager();
            updateControls();
        } else {
            refreshFromDiskWithPrune(false);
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
        offlineList = findViewById(R.id.offlineList);
        btnStartCache = findViewById(R.id.btnStartCache);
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
            Toast.makeText(this, locked ? "悬浮面板已锁定位置" : "悬浮面板已解锁，可拖动", Toast.LENGTH_SHORT).show();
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
        float topBase = dp(64);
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
        float topBase = dp(64);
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
        btnFloatLock.setTextColor(locked ? 0xFFFFB020 : 0xFF1D9BF0);
        if (offlineFloatLayer != null) {
            offlineFloatLayer.post(this::applyFloatPositions);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        OfflineAutoCacheScheduler.sync(this);
        updateAutoStatus();
        updateFloatUi();
        if (manager.isRunning()) {
            syncProgressFromManager();
            updateControls();
            return;
        }
        refreshFromDiskWithPrune(true);
        final int before = OfflineActionQueue.pendingCount(this);
        OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(), () -> {
            if (manager.isRunning() || isFinishing() || isDestroyed()) return;
            int now = OfflineActionQueue.pendingCount(this);
            if (now < before) {
                Toast.makeText(this, R.string.offline_queue_synced, Toast.LENGTH_SHORT).show();
            }
            updateStats(store.load());
        });
    }

    @Override
    protected void onDestroy() {
        manager.removeListener(this);
        ioPool.shutdown();
        super.onDestroy();
    }

    // ---------------- OfflineCacheManager.Listener ----------------

    @Override
    public void onOfflineStateChanged() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            updateControls();
            if (manager.isRunning()) {
                progressOffline.setVisibility(View.VISIBLE);
            }
        });
    }

    @Override
    public void onOfflineProgress(int pct, String text) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            progressOffline.setVisibility(View.VISIBLE);
            progressOffline.setProgress(pct);
            tvOfflineProgress.setText(text == null ? "" : text);
        });
    }

    @Override
    public void onOfflineFinished(String message, boolean success) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            updateControls();
            reloadFromDisk();
            progressOffline.setVisibility(View.GONE);
            tvOfflineProgress.setText(message);
            if (message != null && !message.isEmpty()) {
                Toast.makeText(this, message, success ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    public void onOfflineDataChanged() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (!manager.isRunning()) reloadFromDisk();
        });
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
                if (!pr.removedIds.isEmpty()) OfflineActionQueue.removeForTweets(this, pr.removedIds);
                OfflineStore.Data left = store.load();
                manager.cleanupOrphanImages(left);
                LogBus.add("offline cache expired: tweets=" + pr.removedTweets + " details=" + pr.removedDetails);
            }
            final OfflineStore.Data data = store.load();
            main.post(() -> {
                if (isFinishing() || isDestroyed() || manager.isRunning()) return;
                loadListFromData(data);
                if (notify && pr.removedTweets > 0) {
                    Toast.makeText(this, getString(R.string.offline_expired_pruned, pr.removedTweets),
                            Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void loadListFromData(OfflineStore.Data data) {
        items.clear();
        if (data != null && data.tweets != null) items.addAll(data.tweets);
        adapter.setItems(new ArrayList<>(items));
        adapter.pauseAutoplay();
        tvOfflineEmpty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        updateStats(data);
        updateControls();
    }

    private void reloadFromDisk() {
        OfflineStore.Data data = store.load();
        loadListFromData(data);
    }

    private void updateStats(OfflineStore.Data data) {
        if (data == null) data = new OfflineStore.Data();
        int media = 0, text = 0, comments = 0;
        for (Tweet t : data.tweets) {
            if (OfflineCacheManager.hasMedia(t)) media++;
            else text++;
        }
        for (OfflineStore.Detail d : data.details.values()) {
            if (d != null) comments += d.replies.size();
        }
        int pending = OfflineActionQueue.pendingCount(this);
        String line1 = getString(R.string.offline_stats, media, prefs.offlineMediaLimit(),
                text, prefs.offlineTextLimit(), comments, pending);
        String line2 = getString(R.string.offline_expired_stats, prefs.offlineMaxAgeDays())
                + " · 仅在本界面查看 · 详情右上角可删单条";
        tvOfflineStats.setText(line1 + "\n" + line2);
        updateAutoStatus();
        if (!manager.isRunning()) {
            if (data.ts > 0) {
                String when = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(data.ts));
                tvOfflineProgress.setText("上次缓存：" + when + " · 共 " + data.tweets.size() + " 条");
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
        boolean enabled = prefs.offlineCacheEnabled();
        boolean running = manager.isRunning();
        if (running) {
            btnStartCache.setText(R.string.offline_running);
            btnStartCache.setAlpha(0.5f);
            btnStartCache.setEnabled(false);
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
        if (manager.isRunning()) return;
        if (!prefs.offlineCacheEnabled()) {
            Toast.makeText(this, R.string.offline_disabled_hint, Toast.LENGTH_SHORT).show();
            return;
        }
        EngineController engine = EngineBus.getEngine();
        String err = manager.start(engine, "manual");
        if (err != null) {
            Toast.makeText(this, err, Toast.LENGTH_SHORT).show();
            return;
        }
        requestNotificationPermissionIfNeeded();
        OfflineCacheService.start(this);
        syncProgressFromManager();
        updateControls();
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 911); } catch (Throwable ignored) {}
        }
    }

    // ---------------- 参数对话框 ----------------

    private void showParamsDialog() {
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (18 * d);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        TextView tip = new TextView(this);
        tip.setText("数值只接受限定范围内的整数。媒体帖 / 文本帖数量可设为 0；评论数量 1–200；有效期 1–30 天；自动更新提前量 1–24 小时。\n离线内容独立于主界面，不会写入主界面普通缓存。图片 / 头像 / 缩略图会持久缓存；视频与 GIF 本体也会完整下载（优先最高画质，可能占用较多空间）。\n退出此界面后缓存仍在后台进行（通知栏可停止），仅主动停止或进程被杀时结束。");
        tip.setTextColor(0xFF71767B);
        tip.setTextSize(12f);
        tip.setLineSpacing(0, 1.15f);
        box.addView(tip, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        EditText etMedia = addNumRow(box, getString(R.string.offline_param_media), prefs.offlineMediaLimit(),
                Prefs.MIN_OFFLINE_MEDIA_LIMIT, Prefs.MAX_OFFLINE_MEDIA_LIMIT, d);
        EditText etText = addNumRow(box, getString(R.string.offline_param_text), prefs.offlineTextLimit(),
                Prefs.MIN_OFFLINE_TEXT_LIMIT, Prefs.MAX_OFFLINE_TEXT_LIMIT, d);
        EditText etAge = addNumRow(box, getString(R.string.offline_param_max_age), prefs.offlineMaxAgeDays(),
                Prefs.MIN_OFFLINE_MAX_AGE_DAYS, Prefs.MAX_OFFLINE_MAX_AGE_DAYS, d);
        SwitchCompat swAutoWifi = addSwitch(box, "WiFi 下自动更新缓存", prefs.offlineAutoWifi(), d);
        EditText etLead = addNumRow(box, "自动更新提前小时数（有效期前）", prefs.offlineAutoLeadHours(),
                Prefs.MIN_OFFLINE_AUTO_LEAD_HOURS, Prefs.MAX_OFFLINE_AUTO_LEAD_HOURS, d);

        SwitchCompat swKeep = addSwitch(box, getString(R.string.offline_param_comments), prefs.offlineKeepComments(), d);
        EditText etComment = addNumRow(box, getString(R.string.offline_param_comment_limit),
                prefs.offlineCommentLimit(), Prefs.MIN_OFFLINE_COMMENT_LIMIT,
                Prefs.MAX_OFFLINE_COMMENT_LIMIT, d);
        SwitchCompat swAll = addSwitch(box, getString(R.string.offline_param_all_comments), prefs.offlineAllComments(), d);
        SwitchCompat swAuthor = addSwitch(box, getString(R.string.offline_param_author), prefs.offlineIncludeAuthor(), d);
        SwitchCompat swInteractions = addSwitch(box, getString(R.string.offline_param_interactions),
                prefs.offlineInteractions(), d);
        TextView note = new TextView(this);
        note.setText(R.string.offline_interactions_limit + "\nWiFi 自动更新仅在未计费 WiFi 下触发：到达有效期前设定小时数，或缓存已过期时会自动刷新。");
        note.setTextColor(0xFF71767B);
        note.setTextSize(11f);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = (int) (2 * d);
        nlp.bottomMargin = (int) (10 * d);
        box.addView(note, nlp);

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle(R.string.offline_params_title)
                .setView(sv)
                .setPositiveButton("保存", null)
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnShowListener(dv -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    int media = parseBounded(etMedia, Prefs.MIN_OFFLINE_MEDIA_LIMIT, Prefs.MAX_OFFLINE_MEDIA_LIMIT,
                            "媒体帖数量");
                    if (media < 0) return;
                    int text = parseBounded(etText, Prefs.MIN_OFFLINE_TEXT_LIMIT, Prefs.MAX_OFFLINE_TEXT_LIMIT,
                            "文本帖数量");
                    if (text < 0) return;
                    int age = parseBounded(etAge, Prefs.MIN_OFFLINE_MAX_AGE_DAYS, Prefs.MAX_OFFLINE_MAX_AGE_DAYS,
                            "缓存有效期");
                    if (age < 0) return;
                    int lead = parseBounded(etLead, Prefs.MIN_OFFLINE_AUTO_LEAD_HOURS,
                            Prefs.MAX_OFFLINE_AUTO_LEAD_HOURS, "自动更新提前小时数");
                    if (lead < 0) return;
                    int comments = parseBounded(etComment, Prefs.MIN_OFFLINE_COMMENT_LIMIT,
                            Prefs.MAX_OFFLINE_COMMENT_LIMIT, "评论数量");
                    if (comments < 0) return;
                    if (media == 0 && text == 0) {
                        Toast.makeText(this, "媒体帖和文本帖数量不能同时为 0", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    prefs.setOfflineMediaLimit(media);
                    prefs.setOfflineTextLimit(text);
                    prefs.setOfflineMaxAgeDays(age);
                    prefs.setOfflineAutoWifi(swAutoWifi.isChecked());
                    prefs.setOfflineAutoLeadHours(lead);
                    prefs.setOfflineKeepComments(swKeep.isChecked());
                    prefs.setOfflineCommentLimit(comments);
                    prefs.setOfflineAllComments(swAll.isChecked());
                    prefs.setOfflineIncludeAuthor(swAuthor.isChecked());
                    prefs.setOfflineInteractions(swInteractions.isChecked());
                    OfflineAutoCacheScheduler.sync(this);
                    Toast.makeText(this, R.string.offline_saved, Toast.LENGTH_SHORT).show();
                    dialog.dismiss();
                    updateStats(store.load());
                    updateAutoStatus();
                    updateControls();
                }));
        dialog.show();
    }

    private EditText addNumRow(LinearLayout box, String labelText, int value, int min, int max, float d) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = (int) (8 * d);
        row.setLayoutParams(rlp);

        TextView label = new TextView(this);
        label.setText(labelText + "\n范围 " + min + "–" + max);
        label.setTextColor(0xFFE7E9EA);
        label.setTextSize(13f);
        label.setLineSpacing(0, 1.1f);
        row.addView(label, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setFilters(new InputFilter[]{
                new InputFilter.LengthFilter(4),
                DigitsKeyListener.getInstance("0123456789")
        });
        et.setText(String.valueOf(value));
        et.setTextColor(0xFFE7E9EA);
        et.setTextSize(14f);
        et.setGravity(Gravity.CENTER);
        et.setBackgroundResource(R.drawable.bg_pill_input);
        et.setPadding((int) (8 * d), 0, (int) (8 * d), 0);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams((int) (84 * d), (int) (40 * d));
        elp.leftMargin = (int) (10 * d);
        row.addView(et, elp);
        box.addView(row);
        return et;
    }

    private SwitchCompat addSwitch(LinearLayout box, String text, boolean checked, float d) {
        SwitchCompat sw = new SwitchCompat(this);
        sw.setText(text);
        sw.setTextColor(0xFFE7E9EA);
        sw.setTextSize(13f);
        sw.setChecked(checked);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (4 * d);
        lp.bottomMargin = (int) (4 * d);
        box.addView(sw, lp);
        return sw;
    }

    private int parseBounded(EditText et, int min, int max, String label) {
        String raw = et.getText() == null ? "" : et.getText().toString().trim();
        if (!raw.matches("[0-9]{1,4}")) {
            Toast.makeText(this, label + " 只能填写整数", Toast.LENGTH_SHORT).show();
            et.requestFocus();
            et.selectAll();
            return -1;
        }
        int v;
        try { v = Integer.parseInt(raw); } catch (Throwable t) { v = -1; }
        if (v < min || v > max) {
            Toast.makeText(this, label + " 需在 " + min + "–" + max + " 之间", Toast.LENGTH_SHORT).show();
            et.requestFocus();
            et.selectAll();
            return -1;
        }
        return v;
    }

    // ---------------- 手动清理与单条删除 ----------------

    private void showBatchCleanDialog() {
        if (manager.isRunning()) return;
        final int total = items.size();
        if (total <= 0) {
            Toast.makeText(this, R.string.offline_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        int defaultCount = Math.min(total, 20);
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (18 * d);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, (int) (8 * d), pad, 0);
        TextView tv = new TextView(this);
        tv.setText(getString(R.string.offline_clean_count_msg, total));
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
                .setTitle(R.string.offline_clean_count_title)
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
                        Toast.makeText(this, getString(R.string.offline_clean_invalid, total),
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    dialog.dismiss();
                    deleteOldestCount(count);
                }));
        dialog.show();
    }

    private void deleteOldestCount(int count) {
        ioPool.execute(() -> {
            List<String> removed = store.deleteOldest(count);
            if (!removed.isEmpty()) OfflineActionQueue.removeForTweets(this, removed);
            OfflineStore.Data left = store.load();
            manager.cleanupOrphanImages(left);
            LogBus.add("offline cache: manual delete oldest count=" + removed.size());
            main.post(() -> {
                if (isFinishing() || isDestroyed() || manager.isRunning()) return;
                loadListFromData(left);
                Toast.makeText(this, getString(R.string.offline_clean_done, removed.size()),
                        Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void confirmDeleteSingle(final Tweet t) {
        if (t == null || t.id == null) return;
        new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle(R.string.offline_delete_title)
                .setMessage(R.string.offline_delete_msg)
                .setPositiveButton(R.string.offline_clean_confirm, (d, w) -> deleteSingle(t.id))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void deleteSingle(final String id) {
        ioPool.execute(() -> {
            boolean removed = store.deleteTweet(id);
            if (removed) OfflineActionQueue.removeForTweets(this, Collections.singletonList(id));
            OfflineStore.Data left = store.load();
            manager.cleanupOrphanImages(left);
            main.post(() -> {
                if (isFinishing() || isDestroyed() || manager.isRunning()) return;
                loadListFromData(left);
                if (removed) Toast.makeText(this, R.string.offline_delete_done, Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void confirmClearAll() {
        if (manager.isRunning()) return;
        new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle(R.string.offline_clear)
                .setMessage(R.string.offline_clear_msg)
                .setPositiveButton(R.string.confirm, (d, w) -> clearAllOffline())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void clearAllOffline() {
        ioPool.execute(() -> {
            store.clear();
            OfflineActionQueue.clear(this);
            images.clearOfflineCache();
            OfflineVideoStore.clear(this);
            main.post(() -> {
                if (isFinishing() || isDestroyed() || manager.isRunning()) return;
                loadListFromData(new OfflineStore.Data());
                Toast.makeText(this, R.string.offline_cleared, Toast.LENGTH_SHORT).show();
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
        i.putExtra("focus_reply", false);
        startActivity(i);
    }

    @Override
    public void onProfile(Tweet t) {
        if (t == null) return;
        String sn = t.screenName == null ? "" : t.screenName.trim();
        if (sn.isEmpty()) {
            Toast.makeText(this, "这条离线缓存未保留作者信息", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(this, ProfileActivity.class);
        i.putExtra(ProfileActivity.EXTRA_SCREEN_NAME, sn);
        startActivity(i);
    }

    @Override
    public void onReply(Tweet t) {
        if (t == null) return;
        Intent i = new Intent(this, TweetDetailActivity.class);
        i.putExtra("tweet_json", t.toJson().toString());
        i.putExtra("offline_mode", true);
        i.putExtra("focus_reply", true);
        startActivity(i);
    }

    @Override
    public void onMedia(Tweet t, int index) {
        if (t == null || t.media == null || t.media.isEmpty()) return;
        Intent i = new Intent(this, MediaViewerActivity.class);
        i.putExtra("tweet_json", t.toJson().toString());
        i.putExtra("index", index);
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
        Toast.makeText(this, "离线缓存模式暂不支持翻译", Toast.LENGTH_SHORT).show();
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
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) {
                onOpen(t);
                return true;
            } else if (item.getItemId() == 2) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("x", t.statusUrl()));
                Toast.makeText(this, "已复制链接", Toast.LENGTH_SHORT).show();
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
        if (!prefs.offlineInteractions()) {
            Toast.makeText(this, R.string.offline_like_disabled, Toast.LENGTH_SHORT).show();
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
            Toast.makeText(this, R.string.offline_queue_full, Toast.LENGTH_SHORT).show();
            return;
        }
        store.updateTweetAction(t.id, "like", want);
        updateStats(store.load());
        Toast.makeText(this, "已点赞并加入同步队列", Toast.LENGTH_SHORT).show();
        OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(), () -> updateStats(store.load()));
    }

    @Override
    public void onRetweet(Tweet t) {
        Toast.makeText(this, R.string.offline_only_like_reply, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onBookmark(Tweet t) {
        Toast.makeText(this, R.string.offline_only_like_reply, Toast.LENGTH_SHORT).show();
    }

    // ---------------- 工具 ----------------

    private void applyLocal(Tweet t, String kind, boolean want) {
        if ("like".equals(kind)) {
            if (t.favorited != want) {
                t.favorited = want;
                t.likeCount = Math.max(0, t.likeCount + (want ? 1 : -1));
            }
        }
    }
}
package com.xfw.webview;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.method.DigitsKeyListener;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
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
import com.xfw.webview.web.EngineBus;
import com.xfw.webview.web.EngineController;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 离线下载（测试功能）的独立界面。
 *
 * 数据严格存放在 OfflineStore，不会写入 FeedStore，也不与主界面普通缓存合并。
 * 支持：按媒体/文本配额抓取主页、可配置评论抓取、作者信息开关、图片持久缓存、
 * 有效期自动清理、按条数从末尾清理、单条删除，以及实验性的离线点赞/回复队列。
 */
public class OfflineCacheActivity extends AppCompatActivity
        implements TweetAdapter.Listener, EngineBus.HomeListener, EngineBus.DetailListener {

    private static final int MAX_HOME_PAGES = 25;
    private static final int MAX_DETAIL_PAGES = 20;
    private static final long DETAIL_TIMEOUT_MS = 12000L;

    private Prefs prefs;
    private OfflineStore store;
    private ImageLoader images;
    private EngineController engine;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private ExecutorService imagePool;

    private SwitchCompat swOfflineOn;
    private ProgressBar progressOffline;
    private TextView tvOfflineStats, tvOfflineProgress, tvOfflineEmpty;
    private TextView btnStartCache, btnStopCache, btnCleanCount, btnClearOffline, btnOfflineParams;
    private RecyclerView offlineList;
    private TweetAdapter adapter;
    private final List<Tweet> items = new ArrayList<>();

    // ---- 构建状态（仅主线程读写） ----
    private boolean running = false;
    private volatile boolean cancelRequested = false;
    private int runSeq = 0;
    private boolean collectingHome = false;
    private final LinkedHashMap<String, Tweet> pool = new LinkedHashMap<>();
    private String pendingHomeReqTag = "";
    private boolean gotHomePayload = false;
    private String latestCursor = "";
    private int homePages = 0;
    private int homeReqToken = 0;
    private int refreshRetries = 0;
    private int lastHomePayloadAdded = 0;

    private OfflineStore.Data buildingData;
    private List<Tweet> detailQueue = new ArrayList<>();
    private int detailIndex = 0;
    private int detailFailures = 0;
    private int detailFailureStreak = 0;
    private int detailSuccess = 0;
    private int detailTotalComments = 0;
    private int detailToken = 0;
    private String waitingDetailId = "";
    private final List<Tweet> capturedReplies = new ArrayList<>();
    private final Set<String> capturedReplyIds = new HashSet<>();
    private String capturedCursor = "";
    private int capturedPages = 0;
    private int detailPageStartReplyCount = 0;
    private boolean detailGotPayload = false;
    private boolean detailAnyPayload = false;
    private int detailOriginalLimit = 15;
    private boolean detailAllComments = false;
    private Runnable detailTimeout;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_offline_cache);
        prefs = new Prefs(this);
        store = new OfflineStore(this);
        images = ImageLoader.get(this);
        engine = EngineBus.getEngine();
        imagePool = Executors.newFixedThreadPool(3);

        bindViews();
        setupList();

        swOfflineOn.setChecked(prefs.offlineCacheEnabled());
        swOfflineOn.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (running) {
                swOfflineOn.setChecked(prefs.offlineCacheEnabled());
                return;
            }
            prefs.setOfflineCacheEnabled(isChecked);
            updateControls();
            if (!isChecked) {
                tvOfflineProgress.setText(R.string.offline_disabled_hint);
            } else {
                tvOfflineProgress.setText("");
                updateStats(store.load());
            }
        });

        btnOfflineParams.setOnClickListener(v -> showParamsDialog());
        btnStartCache.setOnClickListener(v -> startCaching());
        btnStopCache.setOnClickListener(v -> stopCachingAndSavePartial());
        btnCleanCount.setOnClickListener(v -> showBatchCleanDialog());
        btnClearOffline.setOnClickListener(v -> confirmClearAll());

        EngineBus.setHomeListener(this);
        EngineBus.setDetailListener(this);
        OfflineActionQueue.startNetworkWatcher(this);
        if (!running) {
            refreshFromDiskWithPrune(false);
        }
    }

    private void bindViews() {
        swOfflineOn = findViewById(R.id.swOfflineOn);
        progressOffline = findViewById(R.id.progressOffline);
        tvOfflineStats = findViewById(R.id.tvOfflineStats);
        tvOfflineProgress = findViewById(R.id.tvOfflineProgress);
        tvOfflineEmpty = findViewById(R.id.tvOfflineEmpty);
        offlineList = findViewById(R.id.offlineList);
        btnStartCache = findViewById(R.id.btnStartCache);
        btnStopCache = findViewById(R.id.btnStopCache);
        btnCleanCount = findViewById(R.id.btnCleanCount);
        btnClearOffline = findViewById(R.id.btnClearOffline);
        btnOfflineParams = findViewById(R.id.btnOfflineParams);
        findViewById(R.id.btnOfflineBack).setOnClickListener(v -> {
            if (running) {
                finish();
            } else {
                finish();
            }
        });
    }

    private void setupList() {
        adapter = new TweetAdapter(this);
        offlineList.setLayoutManager(new LinearLayoutManager(this));
        offlineList.setAdapter(adapter);
        offlineList.setItemAnimator(null);
        adapter.setItems(new ArrayList<>());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (running) return;
        refreshFromDiskWithPrune(true);
        final int before = OfflineActionQueue.pendingCount(this);
        OfflineActionQueue.flushIfPossible(this, EngineBus.getEngine(), () -> {
            if (running) return;
            int now = OfflineActionQueue.pendingCount(this);
            if (now < before) {
                Toast.makeText(this, R.string.offline_queue_synced, Toast.LENGTH_SHORT).show();
            }
            updateStats(store.load());
        });
    }

    @Override
    protected void onDestroy() {
        if (running) {
            stopCachingAndSavePartial();
        }
        EngineBus.clearHomeListener(this);
        EngineBus.clearDetailListener(this);
        if (imagePool != null) imagePool.shutdownNow();
        ioPool.shutdown();
        super.onDestroy();
    }

    // ---------------- 读取、过期清理与统计 ----------------

    private void refreshFromDiskWithPrune(boolean notify) {
        final long ttlMs = prefs.offlineMaxAgeDays() * 24L * 3600L * 1000L;
        ioPool.execute(() -> {
            OfflineStore.PruneResult pr = store.pruneExpired(ttlMs);
            if (pr.removedTweets > 0 || pr.removedDetails > 0) {
                if (!pr.removedIds.isEmpty()) OfflineActionQueue.removeForTweets(this, pr.removedIds);
                OfflineStore.Data left = store.load();
                cleanupOrphanImages(left);
                LogBus.add("offline cache expired: tweets=" + pr.removedTweets + " details=" + pr.removedDetails);
            }
            final OfflineStore.Data data = store.load();
            main.post(() -> {
                if (isFinishing() || isDestroyed() || running) return;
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
        items.addAll(data.tweets);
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
            if (hasMedia(t)) media++;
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
        if (!running) {
            if (data.ts > 0) {
                String when = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(data.ts));
                tvOfflineProgress.setText("上次缓存：" + when + " · 共 " + data.tweets.size() + " 条");
            } else {
                tvOfflineProgress.setText(prefs.offlineCacheEnabled() ? "" : getString(R.string.offline_disabled_hint));
            }
        }
    }

    private void updateControls() {
        final int count = items.size();
        boolean enabled = prefs.offlineCacheEnabled();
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

    // ---------------- 开始缓存：抓主页 ----------------

    private void startCaching() {
        if (running) return;
        if (!prefs.offlineCacheEnabled()) {
            Toast.makeText(this, R.string.offline_disabled_hint, Toast.LENGTH_SHORT).show();
            return;
        }
        engine = EngineBus.getEngine();
        if (engine == null || !engine.isHookReady() || !EngineController.hasAuthCookie()
                || !OfflineActionQueue.isOnline(this)) {
            Toast.makeText(this, R.string.offline_need_engine, Toast.LENGTH_SHORT).show();
            return;
        }
        if (prefs.offlineMediaLimit() == 0 && prefs.offlineTextLimit() == 0) {
            Toast.makeText(this, "媒体帖和文本帖数量都为 0，请先在缓存参数中设置数量", Toast.LENGTH_SHORT).show();
            return;
        }

        final int seq = ++runSeq;
        running = true;
        cancelRequested = false;
        collectingHome = true;
        pool.clear();
        pendingHomeReqTag = "";
        gotHomePayload = false;
        latestCursor = "";
        homePages = 0;
        homeReqToken++;
        refreshRetries = 0;
        lastHomePayloadAdded = 0;
        buildingData = new OfflineStore.Data();
        buildingData.ts = System.currentTimeMillis();
        detailQueue = new ArrayList<>();
        detailIndex = 0;
        detailFailures = 0;
        detailFailureStreak = 0;
        detailSuccess = 0;
        detailTotalComments = 0;
        detailToken++;
        waitingDetailId = "";
        capturedReplies.clear();
        capturedReplyIds.clear();
        capturedCursor = "";
        capturedPages = 0;
        detailGotPayload = false;
        cancelDetailTimeout();

        updateControls();
        setProgress(1, getString(R.string.offline_caching_posts));
        LogBus.add("offline cache: start build media=" + prefs.offlineMediaLimit()
                + " text=" + prefs.offlineTextLimit() + " comments=" + prefs.offlineKeepComments()
                + " limit=" + prefs.offlineCommentLimit() + " all=" + prefs.offlineAllComments()
                + " author=" + prefs.offlineIncludeAuthor() + " maxAgeDays=" + prefs.offlineMaxAgeDays());

        requestHomeRefresh(seq);
    }

    private void requestHomeRefresh(final int seq) {
        if (!checkRunning(seq)) return;
        gotHomePayload = false;
        lastHomePayloadAdded = 0;
        final int token = ++homeReqToken;
        pendingHomeReqTag = engine.refreshHome((ok, err, method) -> {
            if (seq != runSeq || token != homeReqToken || cancelRequested) return;
            main.postDelayed(() -> afterHomeRequest(seq, token, ok, err, true), 280);
        });
        scheduleHomeTimeout(seq, token);
    }

    private void requestLoadMore(final int seq) {
        if (!checkRunning(seq)) return;
        gotHomePayload = false;
        lastHomePayloadAdded = 0;
        final int token = ++homeReqToken;
        homePages++;
        pendingHomeReqTag = engine.loadMoreHome((ok, err, method) -> {
            if (seq != runSeq || token != homeReqToken || cancelRequested) return;
            main.postDelayed(() -> afterHomeRequest(seq, token, ok, err, false), 280);
        });
        scheduleHomeTimeout(seq, token);
    }

    private void scheduleHomeTimeout(final int seq, final int token) {
        main.postDelayed(() -> {
            if (seq != runSeq || token != homeReqToken || !running || cancelRequested) return;
            if (!gotHomePayload && collectedCount() == 0) {
                failRun(seq, "主页请求超时，请检查网络后重试");
            } else {
                homeReqToken++; // 让迟到的回调失效，避免重复推进
                onHomeStageDone(seq);
            }
        }, 15000);
    }

    private void afterHomeRequest(final int seq, final int token, boolean ok, String err, boolean isRefresh) {
        if (seq != runSeq || token != homeReqToken || !running) return;
        if (cancelRequested) {
            stopCachingAndSavePartial();
            return;
        }
        if (!ok && !gotHomePayload) {
            if (isRefresh && refreshRetries < 1) {
                refreshRetries++;
                main.postDelayed(() -> requestHomeRefresh(seq), 800);
                return;
            }
            if (collectedCount() == 0) {
                failRun(seq, "获取主页失败：" + (err == null ? "未知错误" : err));
                return;
            }
            // 后续翻页失败时保留已抓到的帖子，直接收尾，避免空转。
            collectingHome = false;
            onPostsCollected(seq);
            return;
        }
        onHomeStageDone(seq);
    }

    private void onHomeStageDone(final int seq) {
        if (!checkRunning(seq)) return;
        updateHomeProgressText();
        if (quotaReached()) {
            collectingHome = false;
            onPostsCollected(seq);
            return;
        }
        if (latestCursor == null || latestCursor.isEmpty() || homePages >= MAX_HOME_PAGES) {
            collectingHome = false;
            onPostsCollected(seq);
            return;
        }
        // 本轮追加没有带来新帖（全是重复或空页）时收尾，防止游标不前进导致空转。
        if (homePages > 0 && lastHomePayloadAdded == 0) {
            collectingHome = false;
            onPostsCollected(seq);
            return;
        }
        main.postDelayed(() -> requestLoadMore(seq), 80);
    }

    private void failRun(int seq, String message) {
        if (seq != runSeq) return;
        running = false;
        collectingHome = false;
        waitingDetailId = "";
        cancelDetailTimeout();
        runSeq++;
        main.post(() -> {
            updateControls();
            tvOfflineProgress.setText(message);
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            reloadFromDisk();
        });
    }

    private void onPostsCollected(final int seq) {
        if (!checkRunning(seq)) return;
        List<Tweet> selected = selectPosts();
        if (selected.isEmpty()) {
            failRun(seq, "没有抓取到符合条件的帖子，请稍后重试");
            return;
        }
        buildingData.tweets = selected;
        long now = System.currentTimeMillis();
        for (Tweet t : selected) buildingData.savedAt.put(t.id, now);

        updateHomeProgressText();
        setProgress(12, "已选中 " + selected.size() + " 条帖子，准备缓存图片…");
        Set<String> urls = new LinkedHashSet<>();
        for (Tweet t : selected) collectImageUrls(t, urls, prefs.offlineIncludeAuthor());
        LogBus.add("offline cache: selected=" + selected.size() + " media=" + countMedia(selected)
                + " text=" + (selected.size() - countMedia(selected)) + " images=" + urls.size());
        runImagePass(seq, new ArrayList<>(urls), 12, 10, () -> startComments(seq));
    }

    private List<Tweet> selectPosts() {
        final int mediaLimit = prefs.offlineMediaLimit();
        final int textLimit = prefs.offlineTextLimit();
        final boolean includeAuthor = prefs.offlineIncludeAuthor();
        int media = 0, text = 0;
        List<Tweet> out = new ArrayList<>();
        for (Tweet t : pool.values()) {
            if (t == null || t.id == null || t.id.isEmpty() || t.isUser) continue;
            boolean isMedia = hasMedia(t);
            if (isMedia) {
                if (media >= mediaLimit) continue;
                media++;
            } else {
                if (text >= textLimit) continue;
                text++;
            }
            if (!includeAuthor) stripAuthor(t);
            out.add(t);
            if (media >= mediaLimit && text >= textLimit) break;
        }
        return out;
    }

    private boolean quotaReached() {
        int mediaLimit = prefs.offlineMediaLimit();
        int textLimit = prefs.offlineTextLimit();
        int media = 0, text = 0;
        for (Tweet t : pool.values()) {
            if (t == null || t.isUser) continue;
            if (hasMedia(t)) media++; else text++;
        }
        return media >= mediaLimit && text >= textLimit;
    }

    private int collectedCount() { return pool.size(); }

    private void updateHomeProgressText() {
        int media = 0, text = 0;
        for (Tweet t : pool.values()) {
            if (t == null || t.isUser) continue;
            if (hasMedia(t)) media++; else text++;
        }
        int pct = 2 + Math.min(8, homePages);
        setProgress(pct, "正在获取主页帖子… 已发现 媒体 " + Math.min(media, prefs.offlineMediaLimit())
                + "/" + prefs.offlineMediaLimit() + " · 文本 " + Math.min(text, prefs.offlineTextLimit())
                + "/" + prefs.offlineTextLimit() + "（第 " + Math.max(1, homePages + 1) + " 页）");
    }

    // ---------------- 评论抓取 ----------------

    private void startComments(final int seq) {
        if (!checkRunning(seq)) return;
        detailQueue = new ArrayList<>(buildingData.tweets);
        detailIndex = 0;
        detailFailures = 0;
        detailFailureStreak = 0;
        detailSuccess = 0;
        detailTotalComments = 0;
        detailOriginalLimit = prefs.offlineCommentLimit();
        detailAllComments = prefs.offlineAllComments();
        boolean keep = prefs.offlineKeepComments();
        if (!keep || detailQueue.isEmpty()) {
            afterComments(seq);
            return;
        }
        LogBus.add("offline cache: comments start posts=" + detailQueue.size()
                + " mode=" + (detailAllComments ? "all(cap " + Prefs.OFFLINE_ALL_COMMENTS_HARD_MAX + ")" : String.valueOf(detailOriginalLimit)));
        fetchNextDetail(seq);
    }

    private void fetchNextDetail(final int seq) {
        if (!checkRunning(seq)) return;
        if (detailIndex >= detailQueue.size() || detailFailureStreak >= 8) {
            if (detailFailureStreak >= 8) {
                LogBus.add("offline cache: stop comments after " + detailFailureStreak + " consecutive failures");
            }
            afterComments(seq);
            return;
        }
        final Tweet t = detailQueue.get(detailIndex);
        if (t == null || t.id == null || t.id.isEmpty()) {
            detailIndex++;
            fetchNextDetail(seq);
            return;
        }
        waitingDetailId = t.id;
        capturedReplies.clear();
        capturedReplyIds.clear();
        capturedCursor = "";
        capturedPages = 0;
        detailGotPayload = false;
        detailAnyPayload = false;

        int done = detailIndex;
        int total = detailQueue.size();
        setProgress(22 + (int) (68.0 * done / Math.max(1, total)),
                getString(R.string.offline_caching_comments, done + 1, total)
                        + "（已成功 " + detailSuccess + " · 失败 " + detailFailures + "）");
        requestDetailPage(seq, null);
    }

    private void requestDetailPage(final int seq, String cursor) {
        if (!checkRunning(seq)) return;
        final String id = waitingDetailId;
        if (id.isEmpty()) return;
        final int token = ++detailToken;
        capturedPages++;
        detailPageStartReplyCount = capturedReplies.size();
        if (cursor != null && !cursor.isEmpty()) detailGotPayload = false;
        cancelDetailTimeout();
        detailTimeout = () -> {
            if (seq != runSeq || token != detailToken || !running) return;
            // 超时后把已抓到的部分存下，直接进入下一帖，避免一帖卡死整个队列。
            LogBus.add("offline cache: detail timeout " + id + " page=" + capturedPages);
            finishDetailOrAdvance(seq, token, false);
        };
        main.postDelayed(detailTimeout, DETAIL_TIMEOUT_MS);
        engine.fetchDetail(id, cursor, (ok, err, method) -> {
            if (seq != runSeq || token != detailToken || !running) return;
            main.postDelayed(() -> finishDetailOrAdvance(seq, token, ok),
                    detailGotPayload ? 120 : 260);
        });
    }

    @Override
    public void onDetailPayload(JSONObject payload) {
        if (!running || waitingDetailId.isEmpty() || payload == null) return;
        String fid = payload.optString("focalId", "");
        if (!fid.isEmpty() && !fid.equals(waitingDetailId)) return;
        JSONArray arr = payload.optJSONArray("tweets");
        if (arr == null) return;
        boolean containsFocal = false;
        List<Tweet> parsed = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Tweet t = Tweet.fromJson(o);
            if (t == null || t.id == null) continue;
            if (t.id.equals(waitingDetailId)) containsFocal = true;
            parsed.add(t);
        }
        if (!fid.isEmpty() && !fid.equals(waitingDetailId)) return;
        if (fid.isEmpty() && !containsFocal) {
            // 无法确认归属时忽略，避免把别的详情页混入当前帖。
            return;
        }
        for (Tweet t : parsed) {
            if (t.id.equals(waitingDetailId)) continue;
            if (capturedReplyIds.add(t.id)) capturedReplies.add(t);
        }
        String bc = payload.optString("bottomCursor", "");
        capturedCursor = bc == null ? "" : bc;
        detailGotPayload = true;
        detailAnyPayload = true;
    }

    private void finishDetailOrAdvance(int seq, int token, boolean ok) {
        if (!checkRunning(seq) || token != detailToken) return;
        cancelDetailTimeout();
        detailToken++; // 使本轮迟到的引擎回调失效
        if (!detailGotPayload) {
            if (detailAnyPayload && !capturedReplies.isEmpty()) {
                // 后续分页失败/超时：保留前面已经抓到的评论，避免整帖丢弃。
                finalizeDetail(seq, false, false);
                return;
            }
            detailFailures++;
            detailFailureStreak++;
            detailIndex++;
            waitingDetailId = "";
            LogBus.add("offline cache: detail fetch failed " + (detailIndex) + " ok=" + ok);
            main.postDelayed(() -> fetchNextDetail(seq), 200);
            return;
        }
        // 无论“指定条数”还是“全部加载”，只要还没到目标上限且还有游标就继续翻页。
        final int wantedCap = detailAllComments ? Prefs.OFFLINE_ALL_COMMENTS_HARD_MAX : detailOriginalLimit;
        final boolean pageAddedNothing = capturedPages > 1
                && capturedReplies.size() <= detailPageStartReplyCount;
        boolean canPage = capturedCursor != null && !capturedCursor.isEmpty()
                && capturedPages < MAX_DETAIL_PAGES
                && capturedReplies.size() < wantedCap
                && !pageAddedNothing;
        if (canPage && ok) {
            requestDetailPage(seq, capturedCursor);
            return;
        }
        finalizeDetail(seq, ok || !capturedReplies.isEmpty(),
                capturedReplies.size() >= wantedCap || pageAddedNothing);
    }

    private void finalizeDetail(int seq, boolean success, boolean hardCapped) {
        if (!checkRunning(seq)) return;
        String id = waitingDetailId;
        Tweet focal = detailQueue.get(detailIndex);
        List<Tweet> replies = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        seen.add(id);
        for (Tweet r : capturedReplies) {
            if (r == null || r.id == null || !seen.add(r.id)) continue;
            if (!prefs.offlineIncludeAuthor()) stripAuthor(r);
            replies.add(r);
        }
        int cap = detailAllComments ? Prefs.OFFLINE_ALL_COMMENTS_HARD_MAX : detailOriginalLimit;
        if (replies.size() > cap) replies = new ArrayList<>(replies.subList(0, cap));

        OfflineStore.Detail det = new OfflineStore.Detail();
        det.id = id;
        det.focal = focal;
        det.replies = replies;
        det.ts = System.currentTimeMillis();
        int finalCap = detailAllComments ? Prefs.OFFLINE_ALL_COMMENTS_HARD_MAX : detailOriginalLimit;
        boolean reachedCap = replies.size() >= finalCap;
        det.complete = success && (reachedCap || capturedCursor == null || capturedCursor.isEmpty() || hardCapped);
        buildingData.details.put(id, det);
        detailTotalComments += replies.size();
        if (success) {
            detailSuccess++;
            detailFailureStreak = 0;
        } else {
            detailFailures++;
            detailFailureStreak++;
        }
        detailIndex++;
        waitingDetailId = "";
        capturedReplies.clear();
        capturedReplyIds.clear();
        int total = detailQueue.size();
        setProgress(22 + (int) (68.0 * detailIndex / Math.max(1, total)),
                getString(R.string.offline_caching_comments, Math.min(detailIndex + 1, total), total)
                        + "（已成功 " + detailSuccess + " · 失败 " + detailFailures + "）");
        main.postDelayed(() -> fetchNextDetail(seq), 260);
    }

    private void afterComments(final int seq) {
        if (!checkRunning(seq)) return;
        waitingDetailId = "";
        cancelDetailTimeout();
        detailToken++;
        // 缓存评论中的头像/媒体，然后写入磁盘。
        Set<String> urls = new LinkedHashSet<>();
        boolean includeAuthor = prefs.offlineIncludeAuthor();
        for (OfflineStore.Detail det : buildingData.details.values()) {
            if (det == null) continue;
            if (det.focal != null) collectImageUrls(det.focal, urls, includeAuthor);
            for (Tweet r : det.replies) collectImageUrls(r, urls, includeAuthor);
        }
        runImagePass(seq, new ArrayList<>(urls), 90, 8, () -> saveFinished(seq, false));
    }

    // ---------------- 图片缓存 ----------------

    private interface Step { void run(); }

    private void runImagePass(final int seq, final List<String> urls,
                              final int basePct, final int pctSpan, final Step next) {
        if (!checkRunning(seq)) return;
        final List<String> clean = new ArrayList<>();
        Set<String> dedupe = new LinkedHashSet<>();
        for (String u : urls) {
            if (u != null && !u.trim().isEmpty() && dedupe.add(u)) clean.add(u);
        }
        if (clean.isEmpty()) {
            main.post(next::run);
            return;
        }
        final int total = clean.size();
        final AtomicInteger done = new AtomicInteger(0);
        final AtomicInteger ok = new AtomicInteger(0);
        final AtomicInteger fail = new AtomicInteger(0);
        setProgress(basePct, getString(R.string.offline_caching_images, 0, total));
        for (final String u : clean) {
            imagePool.execute(() -> {
                if (cancelRequested) {
                    fail.incrementAndGet();
                } else {
                    boolean archived = images.cacheForOffline(u);
                    if (archived) ok.incrementAndGet(); else fail.incrementAndGet();
                }
                int d = done.incrementAndGet();
                main.post(() -> {
                    if (seq != runSeq || !running) return;
                    setProgress(basePct + (int) (pctSpan * (double) d / Math.max(1, total)),
                            getString(R.string.offline_caching_images, d, total)
                                    + (fail.get() > 0 ? "（失败 " + fail.get() + "）" : ""));
                    if (d >= total) {
                        LogBus.add("offline cache: images done ok=" + ok.get() + " fail=" + fail.get());
                        if (checkRunning(seq)) main.post(next::run);
                    }
                });
            });
        }
    }

    // ---------------- 保存与完成 ----------------

    private void saveFinished(final int seq, final boolean cancelled) {
        if (seq != runSeq || !running) return;
        running = false;
        collectingHome = false;
        waitingDetailId = "";
        cancelDetailTimeout();
        final OfflineStore.Data data = buildingData;
        if (data == null || data.tweets == null || data.tweets.isEmpty()) {
            failRun(seq, "没有可保存的离线缓存");
            return;
        }
        setProgress(99, getString(R.string.offline_saving));
        final int seqAtSave = seq;
        ioPool.execute(() -> {
            store.save(data);
            cleanupOrphanImages(data);
            final int total = data.tweets.size();
            final int comments = detailTotalComments;
            LogBus.add("offline cache: saved tweets=" + total + " comments=" + comments + " cancelled=" + cancelled);
            main.post(() -> {
                if (seqAtSave != runSeq) return;
                runSeq++;
                if (isFinishing() || isDestroyed()) return;
                updateControls();
                reloadFromDisk();
                progressOffline.setVisibility(View.GONE);
                String summary = (cancelled ? getString(R.string.offline_cancelled) : getString(R.string.offline_done))
                        + "：" + total + " 条帖子" + (prefs.offlineKeepComments() ? " · 评论 " + comments + " 条" : "")
                        + (detailFailures > 0 ? " · 评论失败/超时 " + detailFailures + " 帖"
                                + (detailFailureStreak >= 8 ? "（连续失败，后续已跳过）" : "") : "");
                tvOfflineProgress.setText(summary);
                Toast.makeText(this, summary, Toast.LENGTH_LONG).show();
            });
        });
    }

    private void stopCachingAndSavePartial() {
        if (!running) return;
        cancelRequested = true;
        int seq = runSeq;
        // 若帖子已选中则保留已抓取部分；否则直接结束，不覆盖旧缓存。
        if (buildingData == null || buildingData.tweets.isEmpty()) {
            boolean hadPool = !pool.isEmpty();
            if (hadPool && buildingData != null) {
                List<Tweet> sel = selectPosts();
                if (!sel.isEmpty()) {
                    buildingData.tweets = sel;
                    long now = System.currentTimeMillis();
                    for (Tweet t : sel) buildingData.savedAt.put(t.id, now);
                }
            }
        }
        if (buildingData != null && buildingData.tweets != null && !buildingData.tweets.isEmpty()) {
            saveFinished(seq, true);
        } else {
            running = false;
            collectingHome = false;
            waitingDetailId = "";
            cancelDetailTimeout();
            runSeq++;
            main.post(() -> {
                updateControls();
                reloadFromDisk();
                Toast.makeText(this, R.string.offline_cancelled, Toast.LENGTH_SHORT).show();
            });
        }
    }

    private boolean checkRunning(int seq) {
        if (seq != runSeq || !running) return false;
        if (cancelRequested) {
            stopCachingAndSavePartial();
            return false;
        }
        return true;
    }

    private void setProgress(int pct, String text) {
        progressOffline.setVisibility(View.VISIBLE);
        progressOffline.setProgress(Math.max(0, Math.min(100, pct)));
        tvOfflineProgress.setText(text);
    }

    private void cancelDetailTimeout() {
        if (detailTimeout != null) {
            main.removeCallbacks(detailTimeout);
            detailTimeout = null;
        }
    }

    // ---------------- EngineBus 回调 ----------------

    @Override
    public void onHomePayload(JSONObject payload) {
        if (!running || !collectingHome || payload == null) return;
        String tag = payload.optString("reqTag", "");
        if (!pendingHomeReqTag.isEmpty() && !tag.isEmpty() && !tag.equals(pendingHomeReqTag)) {
            return;
        }
        JSONArray arr = payload.optJSONArray("tweets");
        int added = 0;
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Tweet t = Tweet.fromJson(o);
                if (t == null || t.id == null || t.id.isEmpty() || t.isUser) continue;
                if (!pool.containsKey(t.id)) {
                    pool.put(t.id, t);
                    added++;
                }
            }
        }
        lastHomePayloadAdded += added;
        String bc = payload.optString("bottomCursor", "");
        latestCursor = bc == null ? "" : bc;
        gotHomePayload = true;
        updateHomeProgressText();
    }

    // ---------------- 参数对话框 ----------------

    private void showParamsDialog() {
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (18 * d);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        TextView tip = new TextView(this);
        tip.setText("数值只接受限定范围内的整数。媒体帖 / 文本帖数量可设为 0；评论数量 1–200；有效期 1–30 天。\n离线内容独立于主界面，不会被主界面的普通缓存读取或合并。图片 / 头像 / 缩略图会持久缓存；视频与 GIF 本体不整段下载。");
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

        SwitchCompat swKeep = addSwitch(box, getString(R.string.offline_param_comments), prefs.offlineKeepComments(), d);
        EditText etComment = addNumRow(box, getString(R.string.offline_param_comment_limit),
                prefs.offlineCommentLimit(), Prefs.MIN_OFFLINE_COMMENT_LIMIT,
                Prefs.MAX_OFFLINE_COMMENT_LIMIT, d);
        SwitchCompat swAll = addSwitch(box, getString(R.string.offline_param_all_comments), prefs.offlineAllComments(), d);
        SwitchCompat swAuthor = addSwitch(box, getString(R.string.offline_param_author), prefs.offlineIncludeAuthor(), d);
        SwitchCompat swInteractions = addSwitch(box, getString(R.string.offline_param_interactions),
                prefs.offlineInteractions(), d);
        TextView note = new TextView(this);
        note.setText(R.string.offline_interactions_limit);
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
                    prefs.setOfflineKeepComments(swKeep.isChecked());
                    prefs.setOfflineCommentLimit(comments);
                    prefs.setOfflineAllComments(swAll.isChecked());
                    prefs.setOfflineIncludeAuthor(swAuthor.isChecked());
                    prefs.setOfflineInteractions(swInteractions.isChecked());
                    Toast.makeText(this, R.string.offline_saved, Toast.LENGTH_SHORT).show();
                    dialog.dismiss();
                    updateStats(store.load());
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
        if (running) return;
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
            cleanupOrphanImages(left);
            LogBus.add("offline cache: manual delete oldest count=" + removed.size());
            main.post(() -> {
                if (isFinishing() || isDestroyed() || running) return;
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
            if (removed) OfflineActionQueue.removeForTweets(this, java.util.Collections.singletonList(id));
            OfflineStore.Data left = store.load();
            cleanupOrphanImages(left);
            main.post(() -> {
                if (isFinishing() || isDestroyed() || running) return;
                loadListFromData(left);
                if (removed) Toast.makeText(this, R.string.offline_delete_done, Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void confirmClearAll() {
        if (running) return;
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
            main.post(() -> {
                if (isFinishing() || isDestroyed() || running) return;
                loadListFromData(new OfflineStore.Data());
                Toast.makeText(this, R.string.offline_cleared, Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void cleanupOrphanImages(OfflineStore.Data data) {
        Set<String> keep = new LinkedHashSet<>();
        if (data != null) {
            // 清理时按现有数据实际引用的 URL 判断，避免用户改了“保留作者信息”开关后误删旧缓存仍在用的头像。
            for (Tweet t : data.tweets) collectImageUrls(t, keep, true);
            for (OfflineStore.Detail det : data.details.values()) {
                if (det == null) continue;
                if (det.focal != null) collectImageUrls(det.focal, keep, true);
                for (Tweet r : det.replies) collectImageUrls(r, keep, true);
            }
        }
        images.retainOnlyOffline(keep);
    }

    // ---------------- TweetAdapter.Listener ----------------

    @Override
    public void onOpen(Tweet t) {
        if (t == null) return;
        Intent i = new Intent(this, TweetDetailActivity.class);
        i.putExtra("tweet_json", t.toJson().toString());
        i.putExtra("offline_mode", true);
        i.putExtra("focus_reply", false);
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
        OfflineStore.Data data = store.load();
        // 同步更新离线帖子和详情里的本地状态（不改缓存时间）。
        store.updateTweetAction(t.id, "like", want);
        updateStats(data);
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

    private static boolean hasMedia(Tweet t) {
        if (t == null) return false;
        if (t.media != null && !t.media.isEmpty()) return true;
        return t.quoted != null && t.quoted.media != null && !t.quoted.media.isEmpty();
    }

    private static int countMedia(List<Tweet> list) {
        int n = 0;
        for (Tweet t : list) if (hasMedia(t)) n++;
        return n;
    }

    private static void stripAuthor(Tweet t) {
        if (t == null) return;
        t.avatar = "";
        t.name = "";
        t.screenName = "";
        t.verified = false;
        if (t.quoted != null) stripAuthor(t.quoted);
    }

    private static void collectImageUrls(Tweet t, Set<String> out, boolean includeAuthor) {
        if (t == null) return;
        if (includeAuthor && t.avatar != null && !t.avatar.isEmpty()) out.add(t.avatar);
        collectMediaImageUrls(t, out);
        if (t.quoted != null) {
            if (includeAuthor && t.quoted.avatar != null && !t.quoted.avatar.isEmpty()) out.add(t.quoted.avatar);
            collectMediaImageUrls(t.quoted, out);
        }
    }

    private static void collectMediaImageUrls(Tweet t, Set<String> out) {
        if (t == null || t.media == null) return;
        for (Tweet.Media m : t.media) {
            if (m == null) continue;
            if (m.thumb != null && !m.thumb.isEmpty()) {
                out.add(m.thumb);
            } else if (m.url != null && !m.url.isEmpty() && !isPlayableType(m.type)) {
                out.add(m.url);
            }
        }
    }

    private static boolean isPlayableType(String type) {
        if (type == null) return false;
        return "video".equalsIgnoreCase(type) || "gif".equalsIgnoreCase(type)
                || "animated_gif".equalsIgnoreCase(type);
    }
}
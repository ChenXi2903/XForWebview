package com.xfw.webview;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.xfw.webview.data.FeedStore;
import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.OfflineStore;
import com.xfw.webview.data.PostScoring;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;
import com.xfw.webview.data.TweetDedupe;
import com.xfw.webview.ui.ImageLoader;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.util.OfflineVideoStore;
import com.xfw.webview.web.EngineBus;
import com.xfw.webview.web.EngineController;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Application-scoped offline cache builder.
 *
 * Each selected post is now built as an independent pipeline: comments → images → videos/GIF,
 * and is written to disk immediately after all of its assets finish. Progress is reported as a
 * post count (e.g. 3/40); stopping mid-run keeps every already-completed post intact and usable.
 */
public class OfflineCacheManager {

    public interface Listener {
        void onOfflineStateChanged();
        void onOfflineProgress(int pct, String text);
        void onOfflineFinished(String message, boolean success);
        void onOfflineDataChanged();
    }

    private static final int MAX_HOME_PAGES = 25;
    private static final int MAX_DETAIL_PAGES = 20;
    private static final long DETAIL_TIMEOUT_MS = 25000L;

    private static volatile OfflineCacheManager instance;

    private final Context ctx;
    private final Prefs prefs;
    private final OfflineStore store;
    private final ImageLoader images;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private final ExecutorService imagePool = Executors.newFixedThreadPool(3);
    // Cached pool so a cancelled run's in-flight video download never blocks a fresh run.
    private final ExecutorService videoPool = Executors.newCachedThreadPool();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    public static OfflineCacheManager get(Context c) {
        if (instance == null) {
            synchronized (OfflineCacheManager.class) {
                if (instance == null) instance = new OfflineCacheManager(c.getApplicationContext());
            }
        }
        return instance;
    }

    private OfflineCacheManager(Context app) {
        ctx = app;
        prefs = new Prefs(ctx);
        store = new OfflineStore(ctx);
        images = ImageLoader.get(ctx);
        // Offline crawling now uses its own dedicated WebView host (or auto job's headless
        // WebView), which calls onHomePayload/onDetailPayload directly. The manager no longer
        // subscribes to the main home engine, so home payloads never leak into offline cache.
        OfflineActionQueue.startNetworkWatcher(ctx);
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        if (l != null) listeners.remove(l);
    }

    // ---- 构建状态（仅主线程读写） ----
    private boolean running = false;
    private volatile boolean cancelRequested = false;
    private volatile boolean paused = false;
    private Object pauseOwner = null;
    private int runSeq = 0;
    private boolean collectingHome = false;
    private final LinkedHashMap<String, Tweet> pool = new LinkedHashMap<>();
    // Tweet ids + content fingerprints already in the pool (dedupe safety net).
    private final Set<String> poolKeys = new HashSet<>();
    // Every raw tweet id seen across timeline pages in this run (keeps cursor-loop detection stable
    // even when pages are fully filtered out by the home-feed exclusion).
    private final Set<String> rawSeenIds = new HashSet<>();
    // Tweet ids + content fingerprints present in the home feed; excluded from offline cache.
    private final Set<String> homeExcludedKeys = new HashSet<>();
    private int excludedHomeCount = 0;
    private int duplicateFingerprintSkips = 0;
    private String pendingHomeReqTag = "";
    private boolean gotHomePayload = false;
    private String latestCursor = "";
    private int homePages = 0;
    private int homeReqToken = 0;
    private int refreshRetries = 0;
    private int lastHomePayloadAdded = 0;
    private int lastHomePageRaw = 0;
    private String trigger = "manual";

    private EngineController engine;
    private OfflineStore.Data buildingData;

    // Per-post pipeline state
    private List<Tweet> postQueue = new ArrayList<>();
    private int postIndex = 0;
    private int postTotal = 0;
    private int postDone = 0;
    private Tweet currentPost;
    private OfflineStore.Detail currentPostDetail;
    private boolean postMediaFinishing = false;
    private int currentImgTotal = 0;
    private int currentImgDone = 0;
    private int currentVideoTotal = 0;
    private int currentVideoDone = 0;
    private double currentVideoFraction = 0.0;
    private boolean currentImagesDone = true;
    private boolean currentVideosDone = true;
    private int mediaToken = 0;

    private int detailFailures = 0;
    private int detailFailureStreak = 0;
    private int detailSuccess = 0;
    private int detailTotalComments = 0;
    private int videoFailures = 0;
    private int videoOk = 0;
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

    private int lastProgressPct = 0;
    private String lastProgressText = "";
    private String lastMessage = "";
    private boolean lastSuccess = false;
    private long lastFinishedAt = 0L;
    private String timelineOp = "";

    public boolean isRunning() { return running; }
    public boolean isPaused() { return paused; }
    public int getLastProgressPct() { return lastProgressPct; }
    public String getLastProgressText() { return lastProgressText; }
    public String getLastMessage() { return lastMessage; }
    public boolean getLastSuccess() { return lastSuccess; }
    public long getLastFinishedAt() { return lastFinishedAt; }
    public String getTrigger() { return trigger; }
    /** Number of posts fully built and persisted in the current/most recent run. */
    public int getPostDone() { return postDone; }
    /** Total posts selected for the current/most recent run (0 before selection). */
    public int getPostTotal() { return postTotal; }

    /**
     * Starts a cache build. Returns null on success, or a user-readable rejection reason.
     */
    public String start(EngineController e, String source) {
        if (running) return "正在缓存中";
        if (!prefs.offlineCacheEnabled()) return ctx.getString(R.string.offline_disabled_hint);
        if (e == null || !e.isHookReady() || !EngineController.hasAuthCookie()
                || !OfflineActionQueue.isOnline(ctx)) {
            return ctx.getString(R.string.offline_need_engine);
        }
        if (prefs.offlineScoreLimit() <= 0) {
            return "离线缓存分数上限必须大于 0，请先在缓存参数中设置";
        }

        engine = e;
        // Use the OPPOSITE timeline from the one currently shown on the home screen. Combined
        // with excluding every post already in the home feed caches, this keeps offline content
        // distinct from what the user is browsing in the main WebView.
        timelineOp = prefs.homeTimelineTab() == 0 ? "HomeTimeline" : "HomeLatestTimeline";
        trigger = source == null ? "manual" : source;
        final int seq = ++runSeq;
        running = true;
        cancelRequested = false;
        paused = false;
        pauseOwner = null;
        collectingHome = true;
        pool.clear();
        poolKeys.clear();
        rawSeenIds.clear();
        excludedHomeCount = 0;
        duplicateFingerprintSkips = 0;
        lastHomePageRaw = 0;
        loadHomeExcludedKeys();
        pendingHomeReqTag = "";
        gotHomePayload = false;
        latestCursor = "";
        homePages = 0;
        homeReqToken++;
        refreshRetries = 0;
        lastHomePayloadAdded = 0;
        buildingData = new OfflineStore.Data();
        buildingData.ts = System.currentTimeMillis();

        postQueue = new ArrayList<>();
        postIndex = 0;
        postTotal = 0;
        postDone = 0;
        currentPost = null;
        currentPostDetail = null;
        postMediaFinishing = false;
        currentImgTotal = 0;
        currentImgDone = 0;
        currentVideoTotal = 0;
        currentVideoDone = 0;
        currentVideoFraction = 0.0;
        currentImagesDone = true;
        currentVideosDone = true;
        mediaToken++;
        detailFailures = 0;
        detailFailureStreak = 0;
        detailSuccess = 0;
        detailTotalComments = 0;
        videoFailures = 0;
        videoOk = 0;
        detailToken++;
        waitingDetailId = "";
        capturedReplies.clear();
        capturedReplyIds.clear();
        capturedCursor = "";
        capturedPages = 0;
        detailGotPayload = false;
        detailAnyPayload = false;
        detailOriginalLimit = prefs.offlineCommentLimit();
        detailAllComments = prefs.offlineAllComments();
        cancelDetailTimeout();
        lastMessage = "";
        lastSuccess = false;

        notifyStateChanged();
        setProgress(1, ctx.getString(R.string.offline_caching_posts));
        LogBus.add("offline cache: start build trigger=" + trigger + " timeline=" + timelineOp
                + " dedupe=id+fingerprint homeExclude=" + homeExcludedKeys.size()
                + " score_limit=" + prefs.offlineScoreLimit()
                + " media_limit=" + prefs.offlineMediaLimit() + " text_limit=" + prefs.offlineTextLimit()
                + " score_rule=text1/image2/video5/mixed6 comments=" + prefs.offlineKeepComments()
                + " limit=" + prefs.offlineCommentLimit() + " all=" + prefs.offlineAllComments()
                + " author=" + prefs.offlineIncludeAuthor() + " maxAgeDays=" + prefs.offlineMaxAgeDays()
                + " mode=per-post-complete");

        requestHomeRefresh(seq);
        return null;
    }

    private void requestHomeRefresh(final int seq) {
        if (!checkRunning(seq)) return;
        gotHomePayload = false;
        lastHomePayloadAdded = 0;
        lastHomePageRaw = 0;
        final int token = ++homeReqToken;
        if (engine == null) { failRun(seq, "后台引擎已失效，请回到主页重新打开 XFW 后再试"); return; }
        pendingHomeReqTag = engine.refreshHome(timelineOp, (ok, err, method) -> {
            if (seq != runSeq || token != homeReqToken || cancelRequested) return;
            main.postDelayed(() -> afterHomeRequest(seq, token, ok, err, true), 280);
        });
        scheduleHomeTimeout(seq, token);
    }

    private void requestLoadMore(final int seq) {
        if (!checkRunning(seq)) return;
        gotHomePayload = false;
        lastHomePayloadAdded = 0;
        lastHomePageRaw = 0;
        final int token = ++homeReqToken;
        homePages++;
        if (engine == null) { failRun(seq, "后台引擎已失效"); return; }
        pendingHomeReqTag = engine.loadMoreHome(latestCursor, timelineOp, (ok, err, method) -> {
            if (seq != runSeq || token != homeReqToken || cancelRequested) return;
            main.postDelayed(() -> afterHomeRequest(seq, token, ok, err, false), 280);
        });
        scheduleHomeTimeout(seq, token);
    }

    private void scheduleHomeTimeout(final int seq, final int token) {
        main.postDelayed(() -> {
            if (seq != runSeq || token != homeReqToken || !running || cancelRequested || paused) return;
            if (!gotHomePayload && collectedCount() == 0) {
                failRun(seq, "主页请求超时，请检查网络后重试");
            } else {
                homeReqToken++;
                onHomeStageDone(seq);
            }
        }, 25000);
    }

    private void afterHomeRequest(final int seq, final int token, boolean ok, String err, boolean isRefresh) {
        if (seq != runSeq || token != homeReqToken || !running || paused) return;
        if (cancelRequested) {
            stopCachingAndSavePartial();
            return;
        }
        if (!ok && !gotHomePayload) {
            if (isRefresh && refreshRetries < 1) {
                refreshRetries++;
                final int retryToken = homeReqToken;
                main.postDelayed(() -> {
                    if (seq == runSeq && running && !paused && homeReqToken == retryToken) {
                        requestHomeRefresh(seq);
                    }
                }, 800);
                return;
            }
            if (collectedCount() == 0) {
                failRun(seq, "获取主页失败：" + (err == null ? "未知错误" : err));
                return;
            }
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
        // Only stop when a page yielded no new raw posts at all; pages whose posts were all
        // filtered out because they overlap the home feed should still advance the cursor.
        if (homePages > 0 && lastHomePageRaw == 0) {
            collectingHome = false;
            onPostsCollected(seq);
            return;
        }
        final int stageToken = homeReqToken;
        main.postDelayed(() -> {
            if (seq == runSeq && running && !paused && homeReqToken == stageToken) {
                requestLoadMore(seq);
            }
        }, 80);
    }

    private void failRun(int seq, String message) {
        if (seq != runSeq) return;
        running = false;
        paused = false;
        pauseOwner = null;
        collectingHome = false;
        waitingDetailId = "";
        cancelDetailTimeout();
        detailToken++;
        mediaToken++;
        runSeq++;
        lastMessage = message;
        lastSuccess = false;
        lastFinishedAt = System.currentTimeMillis();
        LogBus.add("offline cache: failed: " + message);
        notifyStateChanged();
        notifyFinished(message, false);
        notifyDataChanged();
        releaseDedicatedEngine();
    }

    private void onPostsCollected(final int seq) {
        if (!checkRunning(seq)) return;
        List<Tweet> selected = selectPosts();
        if (selected.isEmpty()) {
            failRun(seq, "没有抓取到符合条件的帖子，请稍后重试");
            return;
        }
        postQueue = new ArrayList<>(selected);
        postIndex = 0;
        postTotal = postQueue.size();
        postDone = 0;
        buildingData.tweets = new ArrayList<>();
        buildingData.details.clear();
        buildingData.savedAt.clear();

        int[] cnt = countCategories(selected);
        LogBus.add("offline cache: selected=" + postTotal + " text=" + cnt[PostScoring.TYPE_TEXT]
                + " image=" + cnt[PostScoring.TYPE_IMAGE] + " video=" + cnt[PostScoring.TYPE_VIDEO]
                + " mixed=" + cnt[PostScoring.TYPE_MIXED] + " score=" + scoreTweets(selected)
                + "/" + prefs.offlineScoreLimit() + " (per-post complete download)");
        setProgress(6, "已选中 " + postTotal + " 条帖子，开始逐帖完整缓存");
        processNextPost(seq);
    }

    private void loadHomeExcludedKeys() {
        homeExcludedKeys.clear();
        try {
            homeExcludedKeys.addAll(EngineBus.getHomePostKeys());
        } catch (Throwable ignored) {}
        try {
            FeedStore fs = new FeedStore(ctx);
            for (String key : new String[]{"follow", "foryou"}) {
                FeedStore.FeedCache cache = fs.loadFeed(key);
                if (cache == null || cache.tweets == null) continue;
                for (Tweet t : cache.tweets) TweetDedupe.mark(homeExcludedKeys, t);
            }
        } catch (Throwable ignored) {}
        LogBus.add("offline cache: home exclusion keys=" + homeExcludedKeys.size()
                + " timeline=" + timelineOp);
    }

    private boolean isHomeExcluded(Tweet t) {
        if (t == null) return false;
        String id = TweetDedupe.idKey(t);
        String fp = TweetDedupe.fingerprintKey(t);
        if (!id.isEmpty() && homeExcludedKeys.contains(id)) return true;
        if (!fp.isEmpty() && homeExcludedKeys.contains(fp)) return true;
        Set<String> live = EngineBus.getHomePostKeys();
        if (live != null && !live.isEmpty()) {
            if (!id.isEmpty() && live.contains(id)) return true;
            if (!fp.isEmpty() && live.contains(fp)) return true;
        }
        return false;
    }

    private List<Tweet> selectPosts() {
        final int scoreLimit = prefs.offlineScoreLimit();
        final int mediaLimit = prefs.offlineMediaLimit();
        final int textLimit = prefs.offlineTextLimit();
        final boolean includeAuthor = prefs.offlineIncludeAuthor();
        int total = 0, mediaCount = 0, textCount = 0;
        List<Tweet> out = new ArrayList<>();
        Set<String> selectedKeys = new HashSet<>();
        for (Tweet t : pool.values()) {
            if (t == null || t.id == null || t.id.isEmpty() || t.isUser) continue;
            if (isHomeExcluded(t)) continue;
            if (TweetDedupe.isDuplicate(selectedKeys, t)) continue;
            boolean isText = PostScoring.typeOf(t) == PostScoring.TYPE_TEXT;
            if (isText) {
                if (textLimit > 0 && textCount >= textLimit) continue;
            } else {
                if (mediaLimit > 0 && mediaCount >= mediaLimit) continue;
            }
            int s = PostScoring.scoreOf(t);
            if (total + s > scoreLimit) continue;
            if (!includeAuthor) stripAuthor(t);
            out.add(t);
            total += s;
            if (isText) textCount++; else mediaCount++;
            if (total >= scoreLimit) break;
            if (textLimit > 0 && mediaLimit > 0
                    && textCount >= textLimit && mediaCount >= mediaLimit) break;
        }
        return out;
    }

    private boolean quotaReached() {
        int[] st = selectableStats();
        if (st[0] >= prefs.offlineScoreLimit()) return true;
        int mediaLimit = prefs.offlineMediaLimit();
        int textLimit = prefs.offlineTextLimit();
        // 只有两类条数都设了上限且都装满时才提前结束抓取；0 表示不限，继续按预算/页数限制抓取。
        return mediaLimit > 0 && textLimit > 0 && st[1] >= textLimit && st[2] >= mediaLimit;
    }

    /** Score that selectPosts() can actually pick from the current pool under the budget + type limits. */
    private int selectableScore() {
        return selectableStats()[0];
    }

    /** [score, textCount, mediaCount] selectable from the current pool under budget + per-type limits. */
    private int[] selectableStats() {
        final int scoreLimit = prefs.offlineScoreLimit();
        final int mediaLimit = prefs.offlineMediaLimit();
        final int textLimit = prefs.offlineTextLimit();
        int total = 0, mediaCount = 0, textCount = 0;
        Set<String> selectedKeys = new HashSet<>();
        for (Tweet t : pool.values()) {
            if (t == null || t.id == null || t.id.isEmpty() || t.isUser) continue;
            if (isHomeExcluded(t)) continue;
            if (TweetDedupe.isDuplicate(selectedKeys, t)) continue;
            boolean isText = PostScoring.typeOf(t) == PostScoring.TYPE_TEXT;
            if (isText) {
                if (textLimit > 0 && textCount >= textLimit) continue;
            } else {
                if (mediaLimit > 0 && mediaCount >= mediaLimit) continue;
            }
            int s = PostScoring.scoreOf(t);
            if (total + s > scoreLimit) continue;
            total += s;
            if (isText) textCount++; else mediaCount++;
            if (total >= scoreLimit) break;
            if (textLimit > 0 && mediaLimit > 0
                    && textCount >= textLimit && mediaCount >= mediaLimit) break;
        }
        return new int[]{total, textCount, mediaCount};
    }

    private int scorePool() {
        int total = 0;
        for (Tweet t : pool.values()) {
            if (t == null || t.isUser || isHomeExcluded(t)) continue;
            total += PostScoring.scoreOf(t);
        }
        return total;
    }

    private static int scoreTweets(List<Tweet> list) {
        int total = 0;
        if (list != null) for (Tweet t : list) total += PostScoring.scoreOf(t);
        return total;
    }

    private static int[] countCategories(List<Tweet> list) {
        int[] cnt = new int[4];
        if (list != null) {
            for (Tweet t : list) {
                if (t == null || t.isUser) continue;
                cnt[PostScoring.typeOf(t)]++;
            }
        }
        return cnt;
    }

    private int collectedCount() { return pool.size(); }

    private void updateHomeProgressText() {
        List<Tweet> eligible = new ArrayList<>();
        for (Tweet t : pool.values()) {
            if (t != null && !t.isUser && !isHomeExcluded(t)) eligible.add(t);
        }
        int[] cnt = countCategories(eligible);
        int score = selectableScore();
        int limit = prefs.offlineScoreLimit();
        int pct = 1 + Math.min(5, homePages);
        String extra = excludedHomeCount > 0 ? " · 已排除主页重复 " + excludedHomeCount + " 条" : "";
        setProgress(pct, "正在获取独立时间线帖子… 已发现 文本 " + cnt[PostScoring.TYPE_TEXT]
                + " · 图片 " + cnt[PostScoring.TYPE_IMAGE] + " · 视频 " + cnt[PostScoring.TYPE_VIDEO]
                + " · 混合 " + cnt[PostScoring.TYPE_MIXED]
                + " · " + Math.min(score, limit) + "/" + limit + " 分（第 " + Math.max(1, homePages + 1) + " 页）" + extra);
    }

    // ---------------- 逐帖缓存流水线 ----------------

    private void processNextPost(final int seq) {
        if (!checkRunning(seq)) return;
        if (postIndex >= postQueue.size() || postIndex >= postTotal) {
            saveFinished(seq);
            return;
        }
        mediaToken++;
        currentPost = postQueue.get(postIndex);
        currentPostDetail = null;
        postMediaFinishing = false;
        currentImgTotal = 0;
        currentImgDone = 0;
        currentVideoTotal = 0;
        currentVideoDone = 0;
        currentVideoFraction = 0.0;
        currentImagesDone = true;
        currentVideosDone = true;
        detailOriginalLimit = prefs.offlineCommentLimit();
        detailAllComments = prefs.offlineAllComments();

        updatePostProgress(0, "准备缓存");
        boolean keepComments = prefs.offlineKeepComments()
                && detailFailureStreak < 8
                && currentPost != null && currentPost.id != null && !currentPost.id.isEmpty();
        if (keepComments) {
            startPostComments(seq);
        } else {
            onPostCommentsDone(seq);
        }
    }

    private void startPostComments(final int seq) {
        if (!checkRunning(seq)) return;
        waitingDetailId = currentPost.id;
        capturedReplies.clear();
        capturedReplyIds.clear();
        capturedCursor = "";
        capturedPages = 0;
        detailGotPayload = false;
        detailAnyPayload = false;
        LogBus.add("offline cache: post " + (postIndex + 1) + "/" + postTotal
                + " comments start id=" + waitingDetailId);
        updatePostProgress(0.02, "获取评论");
        requestDetailPage(seq, null);
    }

    private void requestDetailPage(final int seq, String cursor) {
        if (!checkRunning(seq)) return;
        final String id = waitingDetailId;
        if (id.isEmpty()) return;
        if (engine == null) { failRun(seq, "后台引擎已失效"); return; }
        final int token = ++detailToken;
        capturedPages++;
        detailPageStartReplyCount = capturedReplies.size();
        if (cursor != null && !cursor.isEmpty()) detailGotPayload = false;
        cancelDetailTimeout();
        detailTimeout = () -> {
            if (seq != runSeq || token != detailToken || !running) return;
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

    public void onDetailPayload(JSONObject payload) {
        if (!running || paused || waitingDetailId.isEmpty() || payload == null) return;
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
        if (fid.isEmpty() && !containsFocal) return;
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
        detailToken++;
        if (!detailGotPayload) {
            if (detailAnyPayload && !capturedReplies.isEmpty()) {
                finalizePostDetail(seq, false, false);
                return;
            }
            detailFailures++;
            detailFailureStreak++;
            waitingDetailId = "";
            LogBus.add("offline cache: post detail failed index=" + (postIndex + 1)
                    + " ok=" + ok + " streak=" + detailFailureStreak);
            final int failedToken = detailToken;
            main.postDelayed(() -> {
                if (detailToken == failedToken && checkRunning(seq)) onPostCommentsDone(seq);
            }, 200);
            return;
        }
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
        finalizePostDetail(seq, ok || !capturedReplies.isEmpty(),
                capturedReplies.size() >= wantedCap || pageAddedNothing);
    }

    private void finalizePostDetail(int seq, boolean success, boolean hardCapped) {
        if (!checkRunning(seq)) return;
        String id = waitingDetailId;
        Tweet focal = currentPost;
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
        currentPostDetail = det;
        detailTotalComments += replies.size();
        if (success) {
            detailSuccess++;
            detailFailureStreak = 0;
        } else {
            detailFailures++;
            detailFailureStreak++;
        }
        waitingDetailId = "";
        capturedReplies.clear();
        capturedReplyIds.clear();
        LogBus.add("offline cache: post " + (postIndex + 1) + "/" + postTotal
                + " comments done replies=" + replies.size() + " success=" + success);
        onPostCommentsDone(seq);
    }

    private void onPostCommentsDone(final int seq) {
        if (!checkRunning(seq)) return;
        waitingDetailId = "";
        cancelDetailTimeout();
        detailToken++;

        boolean includeAuthor = prefs.offlineIncludeAuthor();
        Set<String> imgSet = new LinkedHashSet<>();
        collectImageUrls(currentPost, imgSet, includeAuthor);
        Set<String> vidSet = new LinkedHashSet<>();
        OfflineVideoStore.collectVideoUrls(ctx, currentPost, vidSet);
        if (currentPostDetail != null) {
            if (currentPostDetail.focal != null) {
                collectImageUrls(currentPostDetail.focal, imgSet, includeAuthor);
            }
            for (Tweet r : currentPostDetail.replies) {
                collectImageUrls(r, imgSet, includeAuthor);
                OfflineVideoStore.collectVideoUrls(ctx, r, vidSet);
            }
        }
        List<String> imgUrls = cleanUrls(imgSet);
        List<String> vidUrls = cleanUrls(vidSet);

        currentImgTotal = imgUrls.size();
        currentImgDone = 0;
        currentVideoTotal = vidUrls.size();
        currentVideoDone = 0;
        currentVideoFraction = 0.0;
        currentImagesDone = imgUrls.isEmpty();
        currentVideosDone = vidUrls.isEmpty();
        postMediaFinishing = false;
        final int token = ++mediaToken;

        LogBus.add("offline cache: post " + (postIndex + 1) + "/" + postTotal
                + " media images=" + currentImgTotal + " videos=" + currentVideoTotal);

        if (currentImagesDone && currentVideosDone) {
            finishCurrentPost(seq);
            return;
        }
        updatePostProgress(0.08, mediaSummaryText());
        if (!currentImagesDone) startPostImages(seq, token, imgUrls);
        if (!currentVideosDone) startPostVideos(seq, token, vidUrls);
    }

    private static List<String> cleanUrls(Set<String> source) {
        List<String> clean = new ArrayList<>();
        Set<String> dedupe = new LinkedHashSet<>();
        if (source != null) {
            for (String u : source) {
                if (u != null) {
                    String t = u.trim();
                    if (!t.isEmpty() && dedupe.add(t)) clean.add(t);
                }
            }
        }
        return clean;
    }

    private void startPostImages(final int seq, final int token, final List<String> urls) {
        final int total = urls.size();
        final AtomicInteger done = new AtomicInteger(0);
        final AtomicInteger ok = new AtomicInteger(0);
        final AtomicInteger fail = new AtomicInteger(0);
        for (final String u : urls) {
            imagePool.execute(() -> {
                boolean archived = false;
                if (!cancelRequested && !paused && seq == runSeq && token == mediaToken && running) {
                    try {
                        archived = images.cacheForOffline(u,
                                () -> cancelRequested || paused || seq != runSeq
                                        || token != mediaToken || !running);
                    } catch (Throwable ignored) {}
                }
                if (archived) ok.incrementAndGet(); else fail.incrementAndGet();
                final int d = done.incrementAndGet();
                final int failCount = fail.get();
                final int okCount = ok.get();
                main.post(() -> {
                    if (seq != runSeq || token != mediaToken || !running || cancelRequested || paused) return;
                    currentImgDone = d;
                    updatePostProgress(0.08 + 0.86 * mediaFraction(),
                            "图片 " + d + "/" + total
                                    + (failCount > 0 ? "（失败 " + failCount + "）" : ""));
                    if (d >= total) {
                        currentImagesDone = true;
                        LogBus.add("offline cache: post images done post=" + (postIndex + 1) + "/" + postTotal
                                + " ok=" + okCount + " fail=" + failCount);
                        maybeFinishMedia(seq, token);
                    }
                });
            });
        }
    }

    private void startPostVideos(final int seq, final int token, final List<String> urls) {
        final int total = urls.size();
        videoPool.execute(() -> {
            final int[] counts = new int[2]; // [0]=ok, [1]=fail
            OfflineVideoStore.StopCheck stopCheck = () -> seq != runSeq || token != mediaToken
                    || cancelRequested || paused || !running;
            for (int i = 0; i < total; i++) {
                if (stopCheck.shouldStop()) return;
                final int idx = i;
                final String url = urls.get(i);
                boolean downloaded = false;
                try {
                    downloaded = OfflineVideoStore.download(ctx, url, (downloadedBytes, size) -> {
                        final double fraction = size > 0
                                ? Math.max(0.0, Math.min(1.0, (double) downloadedBytes / size))
                                : 0.0;
                        final int filePct = (int) Math.round(fraction * 100);
                        final long kb = downloadedBytes / 1024;
                        main.post(() -> {
                            if (seq != runSeq || token != mediaToken || !running || cancelRequested || paused) return;
                            currentVideoFraction = idx + fraction;
                            updatePostProgress(0.08 + 0.86 * mediaFraction(),
                                    "视频 " + (idx + 1) + "/" + total
                                            + (size > 0 ? " · " + filePct + "%" : " · " + kb + " KB"));
                        });
                    }, stopCheck);
                    // OfflineVideoStore handles reconnect wait + Range resume + bounded retries internally.
                } catch (Throwable ignored) {}
                if (downloaded) counts[0]++; else counts[1]++;
                final int completed = idx + 1;
                main.post(() -> {
                    if (seq != runSeq || token != mediaToken || !running || cancelRequested || paused) return;
                    currentVideoDone = completed;
                    currentVideoFraction = completed;
                    updatePostProgress(0.08 + 0.86 * mediaFraction(), "视频 " + completed + "/" + total);
                });
            }
            main.post(() -> {
                if (seq != runSeq || token != mediaToken || !running || cancelRequested || paused) return;
                videoOk += counts[0];
                videoFailures += counts[1];
                currentVideosDone = true;
                currentVideoDone = total;
                currentVideoFraction = total;
                LogBus.add("offline cache: post videos done post=" + (postIndex + 1) + "/" + postTotal
                        + " ok=" + counts[0] + " fail=" + counts[1]);
                maybeFinishMedia(seq, token);
            });
        });
    }

    private void maybeFinishMedia(final int seq, final int token) {
        if (!checkRunning(seq) || token != mediaToken) return;
        if (postMediaFinishing) return;
        if (currentImagesDone && currentVideosDone) {
            postMediaFinishing = true;
            finishCurrentPost(seq);
        }
    }

    private double mediaFraction() {
        int units = currentImgTotal + currentVideoTotal;
        if (units <= 0) return 1.0;
        double vf = Math.max(0.0, Math.min(currentVideoTotal, currentVideoFraction));
        return Math.max(0.0, Math.min(1.0, (currentImgDone + vf) / (double) units));
    }

    private String mediaSummaryText() {
        if (currentImgTotal > 0 && currentVideoTotal > 0) {
            return "图片 0/" + currentImgTotal + " · 视频 0/" + currentVideoTotal;
        }
        if (currentImgTotal > 0) return "图片 0/" + currentImgTotal;
        return "视频 0/" + currentVideoTotal;
    }

    private void finishCurrentPost(final int seq) {
        if (!checkRunning(seq)) return;
        final Tweet doneTweet = currentPost;
        if (doneTweet == null) return;
        final OfflineStore.Detail doneDetail = currentPostDetail;
        long now = System.currentTimeMillis();
        if (doneTweet.id != null && !doneTweet.id.isEmpty()) {
            buildingData.tweets.add(doneTweet);
            buildingData.savedAt.put(doneTweet.id, now);
            if (doneDetail != null) buildingData.details.put(doneTweet.id, doneDetail);
        } else {
            buildingData.tweets.add(doneTweet);
        }
        postDone++;
        postIndex++;
        currentPost = null;
        currentPostDetail = null;
        mediaToken++;
        final int saveToken = mediaToken;
        LogBus.add("offline cache: post complete " + postDone + "/" + postTotal
                + " comments=" + (doneDetail == null ? 0 : doneDetail.replies.size()));
        setProgress(postOverallPct(0), "已完整缓存 " + postDone + "/" + postTotal + " 帖");

        final int saveSeq = seq;
        final OfflineStore.Data saveData = buildingData;
        ioPool.execute(() -> {
            store.save(saveData);
            main.post(() -> {
                // Every completed post is immediately available on disk; notify the cache UI
                // so it can refresh incrementally instead of waiting for the whole run.
                notifyDataChanged();
                if (saveSeq != runSeq || saveToken != mediaToken || !running
                        || cancelRequested || paused) return;
                if (postIndex >= postQueue.size() || postIndex >= postTotal) {
                    saveFinished(saveSeq);
                } else {
                    processNextPost(saveSeq);
                }
            });
        });
    }

    // ---------------- 进度与保存 ----------------

    private int postOverallPct(double withinPostFraction) {
        double within = Math.max(0.0, Math.min(1.0, withinPostFraction));
        double completed = postDone + within;
        double ratio = Math.min(1.0, completed / Math.max(1, postTotal));
        return 6 + (int) Math.round(92.0 * ratio);
    }

    private void updatePostProgress(double withinPostFraction, String phase) {
        StringBuilder sb = new StringBuilder();
        sb.append("正在缓存帖子 ").append(Math.min(postTotal, postDone + 1)).append("/").append(postTotal);
        if (phase != null && !phase.isEmpty()) sb.append(" · ").append(phase);
        setProgress(postOverallPct(withinPostFraction), sb.toString());
    }

    private void saveFinished(final int seq) {
        if (seq != runSeq || !running) return;
        final OfflineStore.Data data = buildingData;
        if (data == null || data.tweets == null || data.tweets.isEmpty()) {
            failRun(seq, "没有可保存的离线缓存");
            return;
        }
        running = false;
        paused = false;
        pauseOwner = null;
        collectingHome = false;
        waitingDetailId = "";
        cancelDetailTimeout();
        detailToken++;
        mediaToken++;
        setProgress(99, ctx.getString(R.string.offline_saving));
        final int seqAtSave = seq;
        final int totalFinal = data.tweets.size();
        final int commentsFinal = detailTotalComments;
        final int failuresFinal = detailFailures;
        final int streakFinal = detailFailureStreak;
        final int videoFailFinal = videoFailures;
        final int videoOkFinal = videoOk;
        ioPool.execute(() -> {
            store.save(data);
            cleanupOrphanImages(data);
            LogBus.add("offline cache: saved trigger=" + trigger + " posts=" + totalFinal
                    + " comments=" + commentsFinal + " videosOk=" + videoOkFinal + " videosFail=" + videoFailFinal);
            main.post(() -> {
                if (seqAtSave != runSeq) return;
                runSeq++;
                String summary = (("auto-wifi".equals(trigger)) ? "WiFi 自动更新完成" : ctx.getString(R.string.offline_done))
                        + "：" + totalFinal + " 条帖子"
                        + (prefs.offlineKeepComments() ? " · 评论 " + commentsFinal + " 条" : "")
                        + (failuresFinal > 0 ? " · 评论失败/超时 " + failuresFinal + " 帖"
                                + (streakFinal >= 8 ? "（连续失败，后续已跳过）" : "") : "")
                        + (videoFailFinal > 0 ? " · 视频失败 " + videoFailFinal + " 个" : "");
                lastMessage = summary;
                lastSuccess = true;
                lastFinishedAt = System.currentTimeMillis();
                notifyStateChanged();
                notifyDataChanged();
                notifyFinished(summary, true);
                releaseDedicatedEngine();
            });
        });
    }

    /**
     * Stops the current run. Every post already completed has been persisted incrementally and
     * stays untouched; the in-progress post is discarded instead of being saved half-built.
     */
    public void stopCachingAndSavePartial() {
        stopCachingInternal("已停止缓存");
    }

    /**
     * Called by the owning Activity when it is destroyed. A pause only lives as long as the exact
     * Activity instance that requested it; if that holder disappears the run is terminated.
     */
    public void releasePauseHolder(Object owner) {
        if (!running || !paused || owner == null || pauseOwner != owner) return;
        LogBus.add("offline cache: pause holder destroyed, terminating run");
        stopCachingInternal("已终止缓存");
    }

    /**
     * Session-scoped pause: no pause flag is persisted to disk. It is valid only while the exact
     * owner Activity instance stays alive; process death or Activity destruction drops it and the
     * next launch sees a terminated/stopped cache state.
     */
    public boolean pauseForSession(Object owner) {
        if (!running || paused || owner == null) return false;
        paused = true;
        pauseOwner = owner;
        // Invalidate in-flight callbacks and abort media polling. Completed posts are already on
        // disk; the current incomplete post will be rebuilt on resume.
        homeReqToken++;
        detailToken++;
        mediaToken++;
        cancelDetailTimeout();
        waitingDetailId = "";
        capturedReplies.clear();
        capturedReplyIds.clear();
        currentPost = null;
        currentPostDetail = null;
        postMediaFinishing = false;
        currentImgTotal = 0;
        currentImgDone = 0;
        currentVideoTotal = 0;
        currentVideoDone = 0;
        currentVideoFraction = 0.0;
        currentImagesDone = true;
        currentVideosDone = true;

        boolean homeStage = collectingHome && postTotal == 0;
        String text;
        if (homeStage) {
            text = "已暂停：正在获取主页帖子（关闭本界面将终止缓存）";
        } else {
            int done = Math.min(postDone, postTotal);
            text = "已暂停：" + done + "/" + postTotal + " 帖已完成，续传从第 "
                    + Math.min(Math.max(1, postTotal), done + 1) + " 帖继续（关闭本界面将终止）";
        }
        LogBus.add("offline cache: paused session posts=" + postDone + "/" + postTotal
                + " homeStage=" + homeStage);
        setProgress(lastProgressPct, text);
        notifyStateChanged();
        return true;
    }

    public boolean resumeForSession(Object owner) {
        if (!running || !paused || owner == null || pauseOwner != owner) return false;
        paused = false;
        pauseOwner = null;
        final int seq = runSeq;
        homeReqToken++;
        detailToken++;
        mediaToken++;
        cancelDetailTimeout();
        LogBus.add("offline cache: resumed by session holder at " + postDone + "/" + postTotal);
        if (collectingHome && postTotal == 0) {
            // No posts selected yet: restart home discovery from page 1 on resume.
            pool.clear();
            poolKeys.clear();
            rawSeenIds.clear();
            excludedHomeCount = 0;
            duplicateFingerprintSkips = 0;
            lastHomePageRaw = 0;
            loadHomeExcludedKeys();
            homePages = 0;
            gotHomePayload = false;
            latestCursor = "";
            lastHomePayloadAdded = 0;
            refreshRetries = 0;
            pendingHomeReqTag = "";
            setProgress(1, ctx.getString(R.string.offline_caching_posts));
            notifyStateChanged();
            requestHomeRefresh(seq);
        } else {
            setProgress(postOverallPct(0), "正在继续缓存帖子 "
                    + Math.min(Math.max(1, postTotal), postDone + 1) + "/" + postTotal);
            notifyStateChanged();
            processNextPost(seq);
        }
        return true;
    }

    public boolean isPausedBy(Object owner) {
        return running && paused && owner != null && pauseOwner == owner;
    }

    /** A newly opened cache screen cannot inherit another Activity's pause token. */
    public void terminatePauseIfNotHeldBy(Object currentOwner) {
        if (running && paused && pauseOwner != currentOwner) {
            LogBus.add("offline cache: pause held by another/old Activity, terminating");
            stopCachingInternal("已终止缓存");
        }
    }

    private void stopCachingInternal(String actionLabel) {
        if (!running) return;
        cancelRequested = true;
        paused = false;
        pauseOwner = null;
        final int done = postDone;
        final int total = postTotal;
        final OfflineStore.Data data = buildingData;
        final int commentsFinal = detailTotalComments;
        final int failuresFinal = detailFailures;
        final int videoFailFinal = videoFailures;

        runSeq++;
        running = false;
        collectingHome = false;
        waitingDetailId = "";
        cancelDetailTimeout();
        detailToken++;
        mediaToken++;
        final int stopSeq = runSeq;
        final String prefix = actionLabel == null || actionLabel.isEmpty() ? "已停止缓存" : actionLabel;

        notifyStateChanged();
        if (done > 0 && data != null && data.tweets != null && !data.tweets.isEmpty()) {
            final String summary = prefix + "：已完整保存 " + done + "/" + total + " 条帖子"
                    + (prefs.offlineKeepComments() && commentsFinal > 0 ? " · 评论 " + commentsFinal + " 条" : "")
                    + (failuresFinal > 0 ? " · 评论失败 " + failuresFinal + " 帖" : "")
                    + (videoFailFinal > 0 ? " · 视频失败 " + videoFailFinal + " 个" : "");
            setProgress(99, "正在保存已完成的 " + done + " 条帖子…");
            LogBus.add("offline cache: " + prefix + ", keeping complete posts " + done + "/" + total);
            ioPool.execute(() -> {
                store.save(data);
                cleanupOrphanImages(data);
                main.post(() -> {
                    if (stopSeq != runSeq) return;
                    lastMessage = summary;
                    lastSuccess = true;
                    lastFinishedAt = System.currentTimeMillis();
                    notifyStateChanged();
                    notifyDataChanged();
                    notifyFinished(summary, true);
                    releaseDedicatedEngine();
                });
            });
        } else {
            final String summary = prefix + "：本次没有完整保存的帖子";
            LogBus.add("offline cache: " + prefix + ", no complete posts to save");
            lastMessage = summary;
            lastSuccess = false;
            lastFinishedAt = System.currentTimeMillis();
            notifyStateChanged();
            notifyDataChanged();
            notifyFinished(summary, false);
            releaseDedicatedEngine();
        }
    }

    private void releaseDedicatedEngine() {
        EngineController e = engine;
        if (e != null) OfflineEngineHost.releaseFor(e);
    }

    private boolean checkRunning(int seq) {
        if (seq != runSeq || !running) return false;
        if (cancelRequested) {
            stopCachingAndSavePartial();
            return false;
        }
        if (paused) return false;
        return true;
    }

    private void setProgress(int pct, String text) {
        lastProgressPct = Math.max(0, Math.min(100, pct));
        lastProgressText = text == null ? "" : text;
        for (Listener l : listeners) {
            try { l.onOfflineProgress(lastProgressPct, lastProgressText); } catch (Throwable ignored) {}
        }
    }

    private void cancelDetailTimeout() {
        if (detailTimeout != null) {
            main.removeCallbacks(detailTimeout);
            detailTimeout = null;
        }
    }

    public void onHomePayload(JSONObject payload) {
        if (!running || paused || !collectingHome || payload == null) return;
        String tag = payload.optString("reqTag", "");
        if (!pendingHomeReqTag.isEmpty() && !tag.isEmpty() && !tag.equals(pendingHomeReqTag)) {
            return;
        }
        String payloadOp = payload.optString("homeOp", payload.optString("op", ""));
        if (timelineOp != null && !timelineOp.isEmpty() && !payloadOp.isEmpty()
                && !timelineOp.equals(payloadOp)) {
            return;
        }
        JSONArray arr = payload.optJSONArray("tweets");
        int added = 0;
        int rawNew = 0;
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Tweet t = Tweet.fromJson(o);
                if (t == null || t.id == null || t.id.isEmpty() || t.isUser) continue;
                if (!rawSeenIds.add(t.id)) continue;
                rawNew++;
                if (isHomeExcluded(t)) {
                    excludedHomeCount++;
                    continue;
                }
                if (pool.containsKey(t.id)) continue;
                if (TweetDedupe.isDuplicate(poolKeys, t)) {
                    duplicateFingerprintSkips++;
                    continue;
                }
                pool.put(t.id, t);
                added++;
            }
        }
        lastHomePayloadAdded = added;
        lastHomePageRaw = rawNew;
        String bc = payload.optString("bottomCursor", "");
        latestCursor = bc == null ? "" : bc;
        gotHomePayload = true;
        updateHomeProgressText();
    }

    private void notifyStateChanged() {
        for (Listener l : listeners) {
            try { l.onOfflineStateChanged(); } catch (Throwable ignored) {}
        }
    }

    private void notifyDataChanged() {
        for (Listener l : listeners) {
            try { l.onOfflineDataChanged(); } catch (Throwable ignored) {}
        }
    }

    private void notifyFinished(String message, boolean success) {
        for (Listener l : listeners) {
            try { l.onOfflineFinished(message, success); } catch (Throwable ignored) {}
        }
    }

    // ---------------- 工具 ----------------

    public void cleanupOrphanImages(OfflineStore.Data data) {
        cleanupOrphanImages(data, false);
    }

    /**
     * @param fromManualSpace true 表示由手动缓存空间发起。默认缓存与手动缓存共用离线媒体目录，
     *                        若另一空间正在下载（文件尚未写入 JSON 索引），本次跳过清理，避免误删。
     */
    public void cleanupOrphanImages(OfflineStore.Data data, boolean fromManualSpace) {
        if (fromManualSpace) {
            if (isRunning()) return;
        } else {
            if (ManualCacheManager.peekRunning()) return;
        }
        Set<String> keep = new LinkedHashSet<>();
        Set<String> keepVideos = new LinkedHashSet<>();
        // 默认缓存与手动缓存共用离线图片/视频目录：清理时必须同时保留两边仍在引用的媒体，
        // 否则清空或过期清理默认缓存会误删手动缓存里的资源。
        collectKeepMedia(data, keep, keepVideos);
        try { collectKeepMedia(store.load(), keep, keepVideos); } catch (Throwable ignored) {}
        try { collectKeepMedia(OfflineStore.manual(ctx).load(), keep, keepVideos); } catch (Throwable ignored) {}
        images.retainOnlyOffline(keep);
        OfflineVideoStore.retainOnly(ctx, keepVideos);
    }

    private void collectKeepMedia(OfflineStore.Data data, Set<String> keep, Set<String> keepVideos) {
        if (data == null) return;
        for (Tweet t : data.tweets) {
            collectImageUrls(t, keep, true);
            OfflineVideoStore.collectCachedVideoUrls(ctx, t, keepVideos);
        }
        for (OfflineStore.Detail det : data.details.values()) {
            if (det == null) continue;
            if (det.focal != null) {
                collectImageUrls(det.focal, keep, true);
                OfflineVideoStore.collectCachedVideoUrls(ctx, det.focal, keepVideos);
            }
            for (Tweet r : det.replies) {
                collectImageUrls(r, keep, true);
                OfflineVideoStore.collectCachedVideoUrls(ctx, r, keepVideos);
            }
        }
    }

    public static boolean hasMedia(Tweet t) {
        if (t == null) return false;
        if (t.media != null && !t.media.isEmpty()) return true;
        return t.quoted != null && t.quoted.media != null && !t.quoted.media.isEmpty();
    }

    public static int countMedia(List<Tweet> list) {
        int n = 0;
        for (Tweet t : list) if (hasMedia(t)) n++;
        return n;
    }

    public static void stripAuthor(Tweet t) {
        if (t == null) return;
        t.avatar = "";
        t.name = "";
        t.screenName = "";
        t.verified = false;
        if (t.quoted != null) stripAuthor(t.quoted);
    }

    public static void collectImageUrls(Tweet t, Set<String> out, boolean includeAuthor) {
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
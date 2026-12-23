package com.xfw.webview;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.OfflineStore;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;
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
 * Keeping crawl state here (instead of inside OfflineCacheActivity) means leaving the cache
 * screen or destroying its UI does not pause/cancel an in-progress cache build.
 */
public class OfflineCacheManager implements EngineBus.HomeListener, EngineBus.DetailListener {

    public interface Listener {
        void onOfflineStateChanged();
        void onOfflineProgress(int pct, String text);
        void onOfflineFinished(String message, boolean success);
        void onOfflineDataChanged();
    }

    private static final int MAX_HOME_PAGES = 25;
    private static final int MAX_DETAIL_PAGES = 20;
    private static final long DETAIL_TIMEOUT_MS = 12000L;

    private static volatile OfflineCacheManager instance;

    private final Context ctx;
    private final Prefs prefs;
    private final OfflineStore store;
    private final ImageLoader images;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private final ExecutorService imagePool = Executors.newFixedThreadPool(3);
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
        EngineBus.setHomeListener(this);
        EngineBus.setDetailListener(this);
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
    private String trigger = "manual";

    private EngineController engine;
    private OfflineStore.Data buildingData;
    private List<Tweet> detailQueue = new ArrayList<>();
    private int detailIndex = 0;
    private int detailFailures = 0;
    private int detailFailureStreak = 0;
    private int detailSuccess = 0;
    private int detailTotalComments = 0;
    private int videoFailures = 0;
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

    public boolean isRunning() { return running; }
    public int getLastProgressPct() { return lastProgressPct; }
    public String getLastProgressText() { return lastProgressText; }
    public String getLastMessage() { return lastMessage; }
    public boolean getLastSuccess() { return lastSuccess; }
    public long getLastFinishedAt() { return lastFinishedAt; }
    public String getTrigger() { return trigger; }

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
        if (prefs.offlineMediaLimit() == 0 && prefs.offlineTextLimit() == 0) {
            return "媒体帖和文本帖数量都为 0，请先在缓存参数中设置数量";
        }

        engine = e;
        trigger = source == null ? "manual" : source;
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
        videoFailures = 0;
        detailToken++;
        waitingDetailId = "";
        capturedReplies.clear();
        capturedReplyIds.clear();
        capturedCursor = "";
        capturedPages = 0;
        detailGotPayload = false;
        cancelDetailTimeout();
        lastMessage = "";
        lastSuccess = false;

        notifyStateChanged();
        setProgress(1, ctx.getString(R.string.offline_caching_posts));
        LogBus.add("offline cache: start build trigger=" + trigger + " media=" + prefs.offlineMediaLimit()
                + " text=" + prefs.offlineTextLimit() + " comments=" + prefs.offlineKeepComments()
                + " limit=" + prefs.offlineCommentLimit() + " all=" + prefs.offlineAllComments()
                + " author=" + prefs.offlineIncludeAuthor() + " maxAgeDays=" + prefs.offlineMaxAgeDays());

        requestHomeRefresh(seq);
        return null;
    }

    private void requestHomeRefresh(final int seq) {
        if (!checkRunning(seq)) return;
        gotHomePayload = false;
        lastHomePayloadAdded = 0;
        final int token = ++homeReqToken;
        if (engine == null) { failRun(seq, "后台引擎已失效，请回到主页重新打开 XFW 后再试"); return; }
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
        if (engine == null) { failRun(seq, "后台引擎已失效"); return; }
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
                homeReqToken++;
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
        lastMessage = message;
        lastSuccess = false;
        lastFinishedAt = System.currentTimeMillis();
        LogBus.add("offline cache: failed: " + message);
        notifyStateChanged();
        notifyFinished(message, false);
        notifyDataChanged();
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
                ctx.getString(R.string.offline_caching_comments, done + 1, total)
                        + "（已成功 " + detailSuccess + " · 失败 " + detailFailures + "）");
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
                ctx.getString(R.string.offline_caching_comments, Math.min(detailIndex + 1, total), total)
                        + "（已成功 " + detailSuccess + " · 失败 " + detailFailures + "）");
        main.postDelayed(() -> fetchNextDetail(seq), 260);
    }

    private void afterComments(final int seq) {
        if (!checkRunning(seq)) return;
        waitingDetailId = "";
        cancelDetailTimeout();
        detailToken++;
        Set<String> urls = new LinkedHashSet<>();
        boolean includeAuthor = prefs.offlineIncludeAuthor();
        for (OfflineStore.Detail det : buildingData.details.values()) {
            if (det == null) continue;
            if (det.focal != null) collectImageUrls(det.focal, urls, includeAuthor);
            for (Tweet r : det.replies) collectImageUrls(r, urls, includeAuthor);
        }
        runImagePass(seq, new ArrayList<>(urls), 90, 3, () -> startVideoPass(seq));
    }

    // ---------------- 视频 / GIF 缓存 ----------------

    private void startVideoPass(final int seq) {
        if (!checkRunning(seq)) return;
        Set<String> urls = new LinkedHashSet<>();
        for (Tweet t : buildingData.tweets) OfflineVideoStore.collectVideoUrls(t, urls);
        for (OfflineStore.Detail det : buildingData.details.values()) {
            if (det == null) continue;
            if (det.focal != null) OfflineVideoStore.collectVideoUrls(det.focal, urls);
            for (Tweet r : det.replies) OfflineVideoStore.collectVideoUrls(r, urls);
        }
        final List<String> clean = new ArrayList<>();
        Set<String> dedupe = new LinkedHashSet<>();
        for (String u : urls) {
            if (u != null && !u.trim().isEmpty() && dedupe.add(u.trim())) clean.add(u.trim());
        }
        if (clean.isEmpty()) {
            LogBus.add("offline cache: videos none");
            saveFinished(seq, false);
            return;
        }
        LogBus.add("offline cache: videos start count=" + clean.size());
        setProgress(93, "正在缓存视频 0/" + clean.size());
        downloadNextVideo(seq, clean, 0, 0, 0);
    }

    private void downloadNextVideo(final int seq, final List<String> urls, final int index,
                                   final int okCount, final int failCount) {
        if (!checkRunning(seq)) return;
        final int total = urls.size();
        if (index >= total) {
            videoFailures = failCount;
            LogBus.add("offline cache: videos done ok=" + okCount + " fail=" + failCount);
            setProgress(98, "视频缓存完成 · 成功 " + okCount
                    + (failCount > 0 ? " · 失败 " + failCount : ""));
            saveFinished(seq, false);
            return;
        }
        final String url = urls.get(index);
        final int itemIndex = index;
        imagePool.execute(() -> {
            boolean ok = false;
            if (!cancelRequested) {
                ok = OfflineVideoStore.download(ctx, url, (downloaded, size) -> {
                    int filePct = size > 0 ? (int) Math.max(0, Math.min(100, downloaded * 100 / size)) : 0;
                    double overall = (itemIndex + filePct / 100.0) / Math.max(1, total);
                    int pct = 93 + (int) (5.0 * overall);
                    String text = "正在缓存视频 " + (itemIndex + 1) + "/" + total
                            + (size > 0 ? " · " + filePct + "%" : " · " + (downloaded / 1024) + " KB");
                    main.post(() -> {
                        if (seq == runSeq && running && !cancelRequested) setProgress(pct, text);
                    });
                });
            }
            final boolean archived = ok;
            main.post(() -> {
                if (seq != runSeq || !running) return;
                downloadNextVideo(seq, urls, index + 1,
                        archived ? okCount + 1 : okCount,
                        archived ? failCount : failCount + 1);
            });
        });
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
        setProgress(basePct, ctx.getString(R.string.offline_caching_images, 0, total));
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
                            ctx.getString(R.string.offline_caching_images, d, total)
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
        setProgress(99, ctx.getString(R.string.offline_saving));
        final int seqAtSave = seq;
        final int commentsFinal = detailTotalComments;
        final int failuresFinal = detailFailures;
        final int streakFinal = detailFailureStreak;
        ioPool.execute(() -> {
            store.save(data);
            cleanupOrphanImages(data);
            final int total = data.tweets.size();
            LogBus.add("offline cache: saved trigger=" + trigger + " tweets=" + total
                    + " comments=" + commentsFinal + " cancelled=" + cancelled);
            main.post(() -> {
                if (seqAtSave != runSeq) return;
                runSeq++;
                String summary = (cancelled ? ctx.getString(R.string.offline_cancelled)
                        : (("auto-wifi".equals(trigger)) ? "WiFi 自动更新完成" : ctx.getString(R.string.offline_done)))
                        + "：" + total + " 条帖子" + (prefs.offlineKeepComments() ? " · 评论 " + commentsFinal + " 条" : "")
                        + (failuresFinal > 0 ? " · 评论失败/超时 " + failuresFinal + " 帖"
                                + (streakFinal >= 8 ? "（连续失败，后续已跳过）" : "") : "")
                        + (videoFailures > 0 ? " · 视频失败 " + videoFailures + " 个" : "");
                lastMessage = summary;
                lastSuccess = true;
                lastFinishedAt = System.currentTimeMillis();
                notifyStateChanged();
                notifyDataChanged();
                notifyFinished(summary, true);
            });
        });
    }

    public void stopCachingAndSavePartial() {
        if (!running) return;
        cancelRequested = true;
        int seq = runSeq;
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
            lastMessage = ctx.getString(R.string.offline_cancelled);
            lastSuccess = false;
            lastFinishedAt = System.currentTimeMillis();
            notifyStateChanged();
            notifyDataChanged();
            notifyFinished(lastMessage, false);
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
        Set<String> keep = new LinkedHashSet<>();
        Set<String> keepVideos = new LinkedHashSet<>();
        if (data != null) {
            for (Tweet t : data.tweets) {
                collectImageUrls(t, keep, true);
                OfflineVideoStore.collectVideoUrls(t, keepVideos);
            }
            for (OfflineStore.Detail det : data.details.values()) {
                if (det == null) continue;
                if (det.focal != null) {
                    collectImageUrls(det.focal, keep, true);
                    OfflineVideoStore.collectVideoUrls(det.focal, keepVideos);
                }
                for (Tweet r : det.replies) {
                    collectImageUrls(r, keep, true);
                    OfflineVideoStore.collectVideoUrls(r, keepVideos);
                }
            }
        }
        images.retainOnlyOffline(keep);
        OfflineVideoStore.retainOnly(ctx, keepVideos);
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
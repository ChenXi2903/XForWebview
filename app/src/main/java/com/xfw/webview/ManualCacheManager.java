package com.xfw.webview;

import com.xfw.webview.util.XfwToast;
import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;

import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.OfflineStore;
import com.xfw.webview.data.Tweet;
import com.xfw.webview.ui.ImageLoader;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.util.LogSpec;
import com.xfw.webview.util.OfflineVideoStore;
import com.xfw.webview.web.EngineBus;
import com.xfw.webview.web.EngineController;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 手动缓存管理器：从帖子右上角“…”菜单把单条帖子缓存到独立的手动缓存空间。
 *
 * 与 {@link OfflineCacheManager} 完全独立：
 * - 不占用/不暂停默认离线缓存任务，不依赖离线缓存总开关；
 * - 不参与默认缓存的有效期清理、分数预算、自动更新；
 * - 只有用户手动打开缓存界面右侧“手动缓存”标签后才能删除或批量删除；
 * - 数据写入 manual_cache.json，媒体文件与默认缓存共用离线媒体目录但清理时会同时保留两边引用。
 */
public final class ManualCacheManager {

    public interface Listener {
        void onManualStateChanged();
        void onManualProgress(int pct, String text);
        void onManualFinished(String message, boolean success);
        void onManualDataChanged();
    }

    public interface RequestCallback {
        void onRequestResult(boolean accepted, String message);
        void onCacheFinished(boolean success, String message);
    }

    private static final int MANUAL_COMMENT_LIMIT = 30;
    private static final long DETAIL_WAIT_MS = 9000L;
    private static volatile ManualCacheManager instance;

    private final Context ctx;
    private final OfflineStore store;
    private final ImageLoader images;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private final Set<String> pendingIds = new HashSet<>();
    private volatile int activeJobs = 0;
    private volatile boolean running = false;
    private volatile int lastProgressPct = 0;
    private volatile String lastProgressText = "";
    private volatile String lastMessage = "";
    private volatile boolean lastSuccess = false;

    // 用于接收主引擎的 TweetDetail 原始 payload，仅取首页评论做尽力而为的离线详情。
    private final Object detailLock = new Object();
    private String detailWaitId = "";
    private final List<Tweet> detailReplies = new ArrayList<>();
    private final Set<String> detailReplyIds = new HashSet<>();
    private boolean detailPayloadSeen = false;
    private boolean detailRequestDone = false;
    private int detailGen = 0;

    private ManualCacheManager(Context c) {
        ctx = c.getApplicationContext();
        store = OfflineStore.manual(ctx);
        images = ImageLoader.get(ctx);
        EngineBus.setDetailListener(this::onDetailPayload);
    }

    public static ManualCacheManager get(Context c) {
        ManualCacheManager m = instance;
        if (m == null) {
            synchronized (ManualCacheManager.class) {
                m = instance;
                if (m == null) {
                    m = new ManualCacheManager(c.getApplicationContext());
                    instance = m;
                }
            }
        }
        return m;
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        if (l != null) listeners.remove(l);
    }

    public static boolean peekRunning() {
        ManualCacheManager m = instance;
        return m != null && m.running;
    }

    public boolean isRunning() { return running; }
    public int getPendingCount() { return activeJobs; }
    public int getLastProgressPct() { return lastProgressPct; }
    public String getLastProgressText() { return lastProgressText == null ? "" : lastProgressText; }
    public String getLastMessage() { return lastMessage == null ? "" : lastMessage; }
    public boolean wasLastSuccess() { return lastSuccess; }

    /** 三个点菜单的统一入口：立即提示是否受理，完成后在发起页面存活时再提示一次。 */
    public static void cacheFromMenu(final Activity activity, final Tweet tweet) {
        if (activity == null || tweet == null) return;
        final WeakReference<Activity> ref = new WeakReference<>(activity);
        get(activity).enqueue(tweet, new RequestCallback() {
            @Override
            public void onRequestResult(boolean accepted, String message) {
                Activity a = ref.get();
                if (a != null && !a.isFinishing() && !a.isDestroyed()) {
                    XfwToast.show(a, message);
                }
            }

            @Override
            public void onCacheFinished(boolean success, String message) {
                Activity a = ref.get();
                if (a != null && !a.isFinishing() && !a.isDestroyed()) {
                    XfwToast.show(a, message, Toast.LENGTH_LONG);
                }
            }
        });
    }

    public void enqueue(final Tweet tweet, final RequestCallback cb) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> enqueue(tweet, cb));
            return;
        }
        if (tweet == null || tweet.id == null || tweet.id.trim().isEmpty() || tweet.isUser) {
            reject(cb, "这条帖子无法手动缓存");
            return;
        }
        final String id = tweet.id.trim();
        if (pendingIds.contains(id)) {
            reject(cb, "这条帖子正在缓存中");
            return;
        }
        if (hasStored(id)) {
            reject(cb, "这条帖子已在手动缓存中");
            return;
        }
        if (!OfflineActionQueue.isOnline(ctx)) {
            reject(cb, "当前没有网络，无法缓存到手动缓存");
            return;
        }
        final Tweet copy = cloneTweet(tweet);
        copy.id = id;
        pendingIds.add(id);
        activeJobs++;
        running = true;
        lastProgressPct = 2;
        lastProgressText = "准备缓存…";
        lastMessage = "";
        LogBus.i(LogSpec.Module.CACHE, "MANUAL_CACHE_ENQUEUE", "id=" + id
                + " pending=" + activeJobs + " online=" + OfflineActionQueue.isOnline(ctx));
        notifyStateChanged();
        if (cb != null) cb.onRequestResult(true, "已开始缓存到手动缓存");
        worker.execute(() -> executeJob(copy, cb));
    }

    private void reject(RequestCallback cb, String message) {
        LogBus.w(LogSpec.Module.CACHE, "MANUAL_CACHE_REJECT", "msg=" + message);
        if (cb != null) cb.onRequestResult(false, message);
    }

    private boolean hasStored(String id) {
        try {
            OfflineStore.Data data = store.load();
            for (Tweet t : data.tweets) {
                if (t != null && id.equals(t.id)) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void executeJob(final Tweet tweet, final RequestCallback cb) {
        final String id = tweet.id;
        boolean success = false;
        String message = "手动缓存失败";
        try {
            postProgress(3, "获取帖子详情");
            List<Tweet> replies = new ArrayList<>();
            try {
                if (OfflineActionQueue.isOnline(ctx)) replies = fetchDetailReplies(id);
            } catch (Throwable ignored) {}

            Set<String> imgSet = new LinkedHashSet<>();
            OfflineCacheManager.collectImageUrls(tweet, imgSet, true);
            for (Tweet r : replies) {
                if (r != null && r.avatar != null && !r.avatar.isEmpty()) imgSet.add(r.avatar);
            }
            Set<String> vidSet = new LinkedHashSet<>();
            OfflineVideoStore.collectVideoUrls(ctx, tweet, vidSet);
            for (Tweet r : replies) {
                if (r != null) OfflineVideoStore.collectVideoUrls(ctx, r, vidSet);
            }
            List<String> imgs = cleanUrls(imgSet);
            List<String> vids = cleanUrls(vidSet);
            final int totalUnits = imgs.size() + vids.size();
            int doneUnits = 0;
            int failed = 0;

            for (int i = 0; i < imgs.size(); i++) {
                final String url = imgs.get(i);
                postProgress(jobPct(doneUnits, totalUnits, 0.0),
                        "缓存图片 " + (i + 1) + "/" + imgs.size());
                boolean ok = false;
                try { ok = images.cacheForOffline(url, null); } catch (Throwable ignored) {}
                if (!ok) failed++;
                doneUnits++;
            }
            for (int i = 0; i < vids.size(); i++) {
                final String url = vids.get(i);
                final int idx = i;
                final int baseDone = doneUnits;
                postProgress(jobPct(baseDone, totalUnits, 0.0),
                        "缓存视频 " + (i + 1) + "/" + vids.size());
                boolean ok = false;
                try {
                    final int[] lastPct = { -1 };
                    ok = OfflineVideoStore.download(ctx, url, (downloadedBytes, size) -> {
                        double within = size > 0
                                ? Math.max(0.0, Math.min(1.0, downloadedBytes / (double) size)) : 0.0;
                        int fp = (int) Math.round(within * 100.0);
                        if (fp == lastPct[0]) return;
                        lastPct[0] = fp;
                        postProgress(jobPct(baseDone, totalUnits, within),
                                "缓存视频 " + (idx + 1) + "/" + vids.size()
                                        + (size > 0 ? " · " + fp + "%" : ""));
                    }, null);
                } catch (Throwable ignored) {}
                if (!ok) failed++;
                doneUnits++;
            }

            postProgress(97, "写入手动缓存");
            OfflineStore.Data data = store.load();
            data.tweets.removeIf(x -> x != null && id.equals(x.id));
            data.tweets.add(0, tweet);
            long now = System.currentTimeMillis();
            data.savedAt.put(id, now);
            OfflineStore.Detail det = new OfflineStore.Detail();
            det.id = id;
            det.focal = tweet;
            det.replies = new ArrayList<>(replies);
            det.ts = now;
            // 评论只取第一页作为离线补充；联网打开详情时仍可在线补全。
            det.complete = false;
            data.details.put(id, det);
            data.ts = now;
            store.save(data);
            try { OfflineCacheManager.get(ctx).cleanupOrphanImages(data, true); } catch (Throwable ignored) {}
            LogBus.i(LogSpec.Module.CACHE, "MANUAL_CACHE_SAVE", "id=" + id
                    + " images=" + imgs.size() + " videos=" + vids.size()
                    + " media_fails=" + failed + " replies=" + replies.size());
            success = true;
            message = failed > 0
                    ? "已缓存到手动缓存（" + failed + " 项媒体未缓存成功）"
                    : "已缓存到手动缓存";
        } catch (Throwable t) {
            LogBus.e(LogSpec.Module.CACHE, "MANUAL_CACHE_FAIL", "id=" + id + " err=" + t);
            message = "手动缓存失败：" + (t.getMessage() == null
                    ? t.getClass().getSimpleName() : t.getMessage());
        }
        finishJob(id, cb, success, message);
    }

    private static int jobPct(int doneUnits, int totalUnits, double within) {
        if (totalUnits <= 0) return 92;
        double frac = Math.max(0.0, Math.min(1.0, (doneUnits + within) / (double) totalUnits));
        return 6 + (int) Math.round(88.0 * frac);
    }

    private void finishJob(final String id, final RequestCallback cb,
                           final boolean success, final String message) {
        final String msg = message == null ? "" : message;
        main.post(() -> {
            pendingIds.remove(id);
            activeJobs = Math.max(0, activeJobs - 1);
            boolean still = activeJobs > 0;
            running = still;
            lastSuccess = success;
            lastMessage = msg;
            if (!still) {
                if (success) lastProgressPct = 100;
                lastProgressText = msg;
            }
            if (success) notifyDataChanged();
            notifyStateChanged();
            notifyFinished(msg, success);
            if (cb != null) cb.onCacheFinished(success, msg);
        });
    }

    private void postProgress(final int pct, final String text) {
        final int p = Math.max(0, Math.min(100, pct));
        final String t = text == null ? "" : text;
        main.post(() -> {
            lastProgressPct = p;
            lastProgressText = t;
            for (Listener l : listeners) {
                try { l.onManualProgress(p, t); } catch (Throwable ignored) {}
            }
        });
    }

    private void notifyStateChanged() {
        for (Listener l : listeners) {
            try { l.onManualStateChanged(); } catch (Throwable ignored) {}
        }
    }

    private void notifyDataChanged() {
        for (Listener l : listeners) {
            try { l.onManualDataChanged(); } catch (Throwable ignored) {}
        }
    }

    private void notifyFinished(String message, boolean success) {
        for (Listener l : listeners) {
            try { l.onManualFinished(message, success); } catch (Throwable ignored) {}
        }
    }

    // ---------------- 详情评论（尽力而为） ----------------

    private void onDetailPayload(JSONObject payload) {
        if (payload == null) return;
        JSONArray arr = payload.optJSONArray("tweets");
        if (arr == null) return;
        String fid = payload.optString("focalId", "");
        List<Tweet> parsed = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Tweet t = Tweet.fromJson(o);
            if (t != null && t.id != null && !t.id.isEmpty()) parsed.add(t);
        }
        synchronized (detailLock) {
            if (detailWaitId == null || detailWaitId.isEmpty()) return;
            if (!fid.isEmpty() && !fid.equals(detailWaitId)) return;
            if (fid.isEmpty()) {
                boolean contains = false;
                for (Tweet t : parsed) {
                    if (detailWaitId.equals(t.id)) { contains = true; break; }
                }
                if (!contains) return;
            }
            for (Tweet t : parsed) {
                if (t.id.equals(detailWaitId)) continue;
                if (detailReplyIds.add(t.id)) detailReplies.add(t);
            }
            detailPayloadSeen = true;
            detailLock.notifyAll();
        }
    }

    private List<Tweet> fetchDetailReplies(final String id) {
        EngineController engine = EngineBus.getEngine();
        if (engine == null || !engine.isHookReady() || !EngineController.hasAuthCookie()) {
            return new ArrayList<>();
        }
        final int gen;
        synchronized (detailLock) {
            detailGen++;
            gen = detailGen;
            detailWaitId = id;
            detailReplies.clear();
            detailReplyIds.clear();
            detailPayloadSeen = false;
            detailRequestDone = false;
        }
        try {
            main.post(() -> {
                try {
                    engine.fetchDetail(id, null, (ok, err, method) -> {
                        synchronized (detailLock) {
                            if (gen == detailGen) {
                                detailRequestDone = true;
                                detailLock.notifyAll();
                            }
                        }
                    });
                } catch (Throwable t) {
                    synchronized (detailLock) {
                        if (gen == detailGen) {
                            detailRequestDone = true;
                            detailLock.notifyAll();
                        }
                    }
                }
            });
            long deadline = SystemClock.uptimeMillis() + DETAIL_WAIT_MS;
            long payloadAt = 0L;
            long reqDoneAt = 0L;
            synchronized (detailLock) {
                while (true) {
                    long now = SystemClock.uptimeMillis();
                    if (now >= deadline) break;
                    if (detailPayloadSeen && payloadAt == 0L) payloadAt = now;
                    if (detailRequestDone && reqDoneAt == 0L) reqDoneAt = now;
                    if (detailPayloadSeen && (detailRequestDone || now - payloadAt >= 350L)) break;
                    if (detailRequestDone && !detailPayloadSeen && now - reqDoneAt >= 800L) break;
                    try {
                        detailLock.wait(50L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                List<Tweet> out = new ArrayList<>(detailReplies);
                detailWaitId = "";
                if (gen == detailGen) detailGen++;
                detailLock.notifyAll();
                if (out.size() > MANUAL_COMMENT_LIMIT) {
                    out = new ArrayList<>(out.subList(0, MANUAL_COMMENT_LIMIT));
                }
                return out;
            }
        } catch (Throwable t) {
            synchronized (detailLock) {
                if (gen == detailGen) {
                    detailWaitId = "";
                    detailGen++;
                    detailLock.notifyAll();
                }
            }
            return new ArrayList<>();
        }
    }

    // ---------------- 工具 ----------------

    private static Tweet cloneTweet(Tweet t) {
        try {
            return Tweet.fromJson(new JSONObject(t.toJson().toString()));
        } catch (Throwable ignored) {
            return t;
        }
    }

    private static List<String> cleanUrls(Set<String> source) {
        List<String> clean = new ArrayList<>();
        Set<String> dedupe = new LinkedHashSet<>();
        if (source != null) {
            for (String u : source) {
                if (u == null) continue;
                String s = u.trim();
                if (!s.isEmpty() && dedupe.add(s)) clean.add(s);
            }
        }
        return clean;
    }
}
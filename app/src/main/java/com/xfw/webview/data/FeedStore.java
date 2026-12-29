package com.xfw.webview.data;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.xfw.webview.util.LogBus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Local persistence for the home feed and tweet detail replies so that
 * relaunching the app shows the previous posts immediately (no blank screen).
 */
public class FeedStore {
    /** 主页缓存预算：文本 1 分、图片 2 分、视频 5 分、图片+视频混合 6 分；满 420 分删最旧 40 条。 */
    public static final int HOME_DELETE_BATCH = 40;
    private static final int MAX_CACHED_DETAILS = 40;
    private final Prefs prefs;

    /** 文本 1 分 / 图片 2 分 / 视频 5 分 / 图片+视频混合 6 分，与离线缓存共用同一口径。 */
    public int tweetScore(Tweet t) {
        if (t == null) return 0;
        return PostScoring.scoreOf(t);
    }

    public int totalScore(List<Tweet> tweets) {
        if (tweets == null) return 0;
        int sum = 0;
        for (Tweet t : tweets) sum += tweetScore(t);
        return sum;
    }

    /**
     * 分数达到设置上限时从列表尾部（最旧）删除 40 条，直到低于预算。
     * 返回是否发生了删除。
     */
    public boolean trimToBudget(List<Tweet> tweets) {
        if (tweets == null) return false;
        boolean removed = false;
        int guard = 0;
        int limit = prefs.homeScoreLimit();
        while (totalScore(tweets) >= limit && tweets.size() > 0 && guard++ < 64) {
            int cut = Math.min(HOME_DELETE_BATCH, tweets.size());
            for (int i = 0; i < cut; i++) tweets.remove(tweets.size() - 1);
            removed = true;
            if (tweets.isEmpty()) break;
        }
        return removed;
    }

    private final File dir;
    private final File detailFile;
    private final Handler io = new Handler(Looper.getMainLooper());

    public FeedStore(Context c) {
        prefs = new Prefs(c);
        dir = c.getApplicationContext().getFilesDir();
        detailFile = new File(dir, "detail_cache.json");
        migrateLegacyHomeCache();
    }

    /**
     * Before the two-tab home feed, feed_cache.json was the single HomeTimeline (For You)
     * cache. On upgrade, move it to feed_cache_foryou.json only when the new tab preference
     * has never been written, so an existing new-version cache is never reclassified.
     */
    private synchronized void migrateLegacyHomeCache() {
        if (prefs.feedTabsMigrated() || prefs.hasHomeTimelineTab()) return;
        try {
            File legacy = new File(dir, "feed_cache.json");
            File foryou = new File(dir, "feed_cache_foryou.json");
            if (!foryou.exists() && legacy.exists() && legacy.length() > 0) {
                File parent = foryou.getParentFile();
                if (parent != null && !parent.exists()) //noinspection ResultOfMethodCallIgnored
                    parent.mkdirs();
                boolean moved = legacy.renameTo(foryou);
                if (!moved) {
                    // Fallback copy if rename is unavailable.
                    byte[] raw = readBytes(legacy);
                    if (raw != null && raw.length > 0) {
                        FileOutputStream out = new FileOutputStream(foryou);
                        try { out.write(raw); } finally { out.close(); }
                        //noinspection ResultOfMethodCallIgnored
                        legacy.delete();
                    }
                }
                LogBus.add("feed cache migrated: legacy feed_cache.json -> feed_cache_foryou.json");
            }
        } catch (Throwable t) {
            LogBus.add("feed cache migration skipped: " + t);
        } finally {
            prefs.setFeedTabsMigrated(true);
        }
    }

    private static byte[] readBytes(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 两份主页缓存按时间线分开存：follow = 正在关注（沿用旧 feed_cache.json），foryou = 向你推荐。 */
    private File feedFile(String timelineKey) {
        if ("foryou".equals(timelineKey)) return new File(dir, "feed_cache_foryou.json");
        return new File(dir, "feed_cache.json");
    }

    public static class FeedCache {
        public long ts = 0;
        public List<Tweet> tweets = new ArrayList<>();
    }

    public static class DetailCache {
        public long ts = 0;
        public Tweet focal = null;
        public List<Tweet> replies = new ArrayList<>();
        public String bottomCursor = "";
    }

    public synchronized FeedCache loadFeed() {
        return loadFeed("follow");
    }

    public synchronized FeedCache loadFeed(String timelineKey) {
        FeedCache fc = new FeedCache();
        try {
            File f = feedFile(timelineKey);
            if (!f.exists()) return fc;
            String raw = read(f);
            JSONObject o = new JSONObject(raw);
            fc.ts = o.optLong("ts", 0);
            JSONArray arr = o.optJSONArray("tweets");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject t = arr.optJSONObject(i);
                    if (t != null) fc.tweets.add(Tweet.fromJson(t));
                }
            }
            // Old cache files may contain duplicates from previous versions; sanitize on read.
            fc.tweets = TweetDedupe.dedupe(TweetDedupe.dropLegacyRetweets(fc.tweets));
        } catch (Exception ignored) {}
        return fc;
    }

    public synchronized void saveFeed(List<Tweet> tweets) {
        saveFeed(tweets, "follow");
    }

    public synchronized void saveFeed(List<Tweet> tweets, String timelineKey) {
        try {
            JSONObject o = new JSONObject();
            o.put("ts", System.currentTimeMillis());
            JSONArray arr = new JSONArray();
            List<Tweet> clean = TweetDedupe.dedupe(tweets);
            for (int i = 0; i < clean.size(); i++) arr.put(clean.get(i).toJson());
            o.put("tweets", arr);
            write(feedFile(timelineKey), o.toString());
        } catch (Exception ignored) {}
    }

    public synchronized void clearFeed() {
        //noinspection ResultOfMethodCallIgnored
        feedFile("follow").delete();
        //noinspection ResultOfMethodCallIgnored
        feedFile("foryou").delete();
    }

    private JSONObject readDetails() {
        try {
            if (detailFile.exists()) {
                return new JSONObject(read(detailFile));
            }
        } catch (Exception ignored) {}
        return new JSONObject();
    }

    public synchronized DetailCache loadDetail(String id) {
        DetailCache dc = new DetailCache();
        try {
            JSONObject root = readDetails();
            JSONObject o = root.optJSONObject(id);
            if (o == null) return dc;
            dc.ts = o.optLong("ts", 0);
            dc.bottomCursor = o.optString("bottomCursor", "");
            JSONObject f = o.optJSONObject("focal");
            if (f != null) dc.focal = Tweet.fromJson(f);
            JSONArray arr = o.optJSONArray("replies");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject t = arr.optJSONObject(i);
                    if (t != null) dc.replies.add(Tweet.fromJson(t));
                }
            }
        } catch (Exception ignored) {}
        return dc;
    }

    public synchronized void saveDetail(String id, Tweet focal, List<Tweet> replies, String bottomCursor) {
        try {
            JSONObject root = readDetails();
            JSONObject o = new JSONObject();
            o.put("ts", System.currentTimeMillis());
            if (focal != null) o.put("focal", focal.toJson());
            JSONArray arr = new JSONArray();
            int n = Math.min(replies.size(), 150);
            for (int i = 0; i < n; i++) arr.put(replies.get(i).toJson());
            o.put("replies", arr);
            if (bottomCursor != null) o.put("bottomCursor", bottomCursor);
            root.put(id, o);
            // Trim oldest entries.
            if (root.length() > MAX_CACHED_DETAILS) {
                String oldestKey = null;
                long oldestTs = Long.MAX_VALUE;
                Iterator<String> it = root.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    long ts = root.optJSONObject(k) != null ? root.optJSONObject(k).optLong("ts", 0) : 0;
                    if (ts < oldestTs) { oldestTs = ts; oldestKey = k; }
                }
                if (oldestKey != null) root.remove(oldestKey);
            }
            write(detailFile, root.toString());
        } catch (Exception ignored) {}
    }

    public synchronized void clearDetails() {
        //noinspection ResultOfMethodCallIgnored
        detailFile.delete();
    }

    public synchronized void clearAll() {
        clearFeed();
        clearDetails();
    }

    private static String read(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void write(File f, String content) throws Exception {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
        if (f.exists()) //noinspection ResultOfMethodCallIgnored
            f.delete();
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(f);
    }
}
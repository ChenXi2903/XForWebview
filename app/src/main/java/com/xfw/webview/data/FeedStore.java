package com.xfw.webview.data;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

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
    /** 主页缓存预算：默认媒体帖 5 分、纯文本帖 1 分，满 420 分删最旧 40 条；可通过高级参数调整。 */
    public static final int HOME_DELETE_BATCH = 40;
    private static final int MAX_CACHED_DETAILS = 40;
    private final Prefs prefs;

    private static boolean hasMedia(Tweet t) {
        if (t == null) return false;
        if (t.media != null && !t.media.isEmpty()) return true;
        if (t.quoted != null && t.quoted.media != null && !t.quoted.media.isEmpty()) return true;
        return false;
    }

    /** 图文/媒体帖按设置计分（默认 5 分），纯文本帖按设置计分（默认 1 分）。 */
    public int tweetScore(Tweet t) {
        if (t == null) return 0;
        return hasMedia(t) ? prefs.homeScoreMedia() : prefs.homeScoreText();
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

    private final File feedFile;
    private final File detailFile;
    private final Handler io = new Handler(Looper.getMainLooper());

    public FeedStore(Context c) {
        prefs = new Prefs(c);
        File dir = c.getApplicationContext().getFilesDir();
        feedFile = new File(dir, "feed_cache.json");
        detailFile = new File(dir, "detail_cache.json");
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
        FeedCache fc = new FeedCache();
        try {
            if (!feedFile.exists()) return fc;
            String raw = read(feedFile);
            JSONObject o = new JSONObject(raw);
            fc.ts = o.optLong("ts", 0);
            JSONArray arr = o.optJSONArray("tweets");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject t = arr.optJSONObject(i);
                    if (t != null) fc.tweets.add(Tweet.fromJson(t));
                }
            }
        } catch (Exception ignored) {}
        return fc;
    }

    public synchronized void saveFeed(List<Tweet> tweets) {
        try {
            JSONObject o = new JSONObject();
            o.put("ts", System.currentTimeMillis());
            JSONArray arr = new JSONArray();
            if (tweets != null) {
                for (int i = 0; i < tweets.size(); i++) arr.put(tweets.get(i).toJson());
            }
            o.put("tweets", arr);
            write(feedFile, o.toString());
        } catch (Exception ignored) {}
    }

    public synchronized void clearFeed() {
        //noinspection ResultOfMethodCallIgnored
        feedFile.delete();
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
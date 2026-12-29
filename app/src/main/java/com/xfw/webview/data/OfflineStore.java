package com.xfw.webview.data;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Persistent store for the OPTIONAL offline-download feature.
 *
 * This file is completely separate from {@link FeedStore} (home feed/detail cache):
 * archived posts never get merged into the native home timeline. They are only read by
 * OfflineCacheActivity and TweetDetailActivity's offline_mode.
 */
public class OfflineStore {
    private final File file;

    public static class Data {
        public long ts = 0;
        public List<Tweet> tweets = new ArrayList<>();
        /** per-post cache timestamp (millis), used by the configurable expiry cleanup. */
        public Map<String, Long> savedAt = new LinkedHashMap<>();
        /** key = focal tweet id */
        public Map<String, Detail> details = new LinkedHashMap<>();
    }

    public static class Detail {
        public String id = "";
        public Tweet focal = null;
        public List<Tweet> replies = new ArrayList<>();
        public long ts = 0;
        /** true if comment fetching reached the end / configured cap without an error. */
        public boolean complete = false;
    }

    public OfflineStore(Context c) {
        this(c, "offline_cache.json");
    }

    private OfflineStore(Context c, String fileName) {
        file = new File(c.getApplicationContext().getFilesDir(), fileName);
    }

    /** 独立的手动缓存空间（manual_cache.json），与默认离线缓存互不覆盖、互不清理。 */
    public static OfflineStore manual(Context c) {
        return new OfflineStore(c, "manual_cache.json");
    }

    public synchronized boolean exists() {
        return file.exists() && file.length() > 0;
    }

    public synchronized Data load() {
        Data data = new Data();
        try {
            if (!file.exists()) return data;
            JSONObject o = new JSONObject(read(file));
            data.ts = o.optLong("ts", 0);
            JSONArray arr = o.optJSONArray("tweets");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject t = arr.optJSONObject(i);
                    if (t != null) data.tweets.add(Tweet.fromJson(t));
                }
            }
            data.tweets = TweetDedupe.dedupe(TweetDedupe.dropLegacyRetweets(data.tweets));
            JSONObject saved = o.optJSONObject("savedAt");
            if (saved != null) {
                java.util.Iterator<String> si = saved.keys();
                while (si.hasNext()) {
                    String key = si.next();
                    long at = saved.optLong(key, 0);
                    if (at > 0) data.savedAt.put(key, at);
                }
            }
            JSONObject details = o.optJSONObject("details");
            if (details != null) {
                java.util.Iterator<String> it = details.keys();
                while (it.hasNext()) {
                    String key = it.next();
                    JSONObject d = details.optJSONObject(key);
                    if (d == null) continue;
                    Detail det = new Detail();
                    det.id = d.optString("id", key);
                    JSONObject f = d.optJSONObject("focal");
                    if (f != null) det.focal = Tweet.fromJson(f);
                    det.ts = d.optLong("ts", 0);
                    det.complete = d.optBoolean("complete", false);
                    JSONArray rs = d.optJSONArray("replies");
                    if (rs != null) {
                        for (int i = 0; i < rs.length(); i++) {
                            JSONObject r = rs.optJSONObject(i);
                            if (r != null) det.replies.add(Tweet.fromJson(r));
                        }
                    }
                    det.replies = TweetDedupe.dedupe(TweetDedupe.dropLegacyRetweets(det.replies));
                    data.details.put(key, det);
                }
            }
        } catch (Throwable ignored) {}
        return data;
    }

    public synchronized void save(Data data) {
        if (data == null) return;
        try {
            JSONObject o = new JSONObject();
            o.put("ts", data.ts > 0 ? data.ts : System.currentTimeMillis());
            JSONArray arr = new JSONArray();
            for (Tweet t : TweetDedupe.dedupe(data.tweets)) {
                if (t != null) arr.put(t.toJson());
            }
            o.put("tweets", arr);
            JSONObject saved = new JSONObject();
            for (Map.Entry<String, Long> e : data.savedAt.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    saved.put(e.getKey(), e.getValue());
                }
            }
            o.put("savedAt", saved);
            JSONObject details = new JSONObject();
            for (Map.Entry<String, Detail> e : data.details.entrySet()) {
                Detail det = e.getValue();
                if (det == null) continue;
                JSONObject d = new JSONObject();
                d.put("id", det.id == null ? e.getKey() : det.id);
                if (det.focal != null) d.put("focal", det.focal.toJson());
                d.put("ts", det.ts);
                d.put("complete", det.complete);
                JSONArray rs = new JSONArray();
                for (Tweet r : TweetDedupe.dedupe(det.replies)) {
                    if (r != null) rs.put(r.toJson());
                }
                d.put("replies", rs);
                details.put(e.getKey(), d);
            }
            o.put("details", details);
            writeAtomic(file, o.toString());
        } catch (Throwable ignored) {}
    }

    public synchronized Detail loadDetail(String id) {
        if (id == null || id.isEmpty()) return null;
        return load().details.get(id);
    }

    /** Updates/merges a cached detail and returns the resulting store data. */
    public synchronized void saveDetail(String id, Tweet focal, List<Tweet> replies, boolean complete) {
        if (id == null || id.isEmpty()) return;
        Data data = load();
        Detail det = new Detail();
        det.id = id;
        det.focal = focal;
        det.replies = replies == null ? new ArrayList<>() : new ArrayList<>(replies);
        det.ts = System.currentTimeMillis();
        det.complete = complete;
        data.details.put(id, det);
        save(data);
    }

    /**
     * Applies like/bookmark flags locally in the offline store (used for optimistic UI when
     * offline interactions are enabled). Only the archived copy is touched.
     */
    public synchronized boolean updateTweetAction(String id, String kind, boolean want) {
        if (id == null || id.isEmpty()) return false;
        Data data = load();
        boolean changed = applyAction(data.tweets, id, kind, want);
        for (Detail det : data.details.values()) {
            if (det == null) continue;
            boolean dc = applyAction(new ArrayList<Tweet>() {{
                if (det.focal != null) add(det.focal);
                addAll(det.replies);
            }}, id, kind, want);
            changed = changed || dc;
        }
        if (changed) save(data);
        return changed;
    }

    private static boolean applyAction(List<Tweet> list, String id, String kind, boolean want) {
        boolean changed = false;
        for (Tweet t : list) {
            if (t == null) continue;
            if (id.equals(t.id)) changed = applyOne(t, kind, want) || changed;
            if (t.quoted != null && id.equals(t.quoted.id)) changed = applyOne(t.quoted, kind, want) || changed;
        }
        return changed;
    }

    private static boolean applyOne(Tweet t, String kind, boolean want) {
        if ("like".equals(kind)) {
            if (t.favorited != want) {
                t.favorited = want;
                t.likeCount = Math.max(0, t.likeCount + (want ? 1 : -1));
                return true;
            }
        } else if ("retweet".equals(kind)) {
            if (t.retweeted != want) {
                t.retweeted = want;
                t.retweetCount = Math.max(0, t.retweetCount + (want ? 1 : -1));
                return true;
            }
        } else if ("bookmark".equals(kind)) {
            if (t.bookmarked != want) {
                t.bookmarked = want;
                t.bookmarkCount = Math.max(0, t.bookmarkCount + (want ? 1 : -1));
                return true;
            }
        }
        return false;
    }

    public static long savedAtOf(Data data, String id) {
        if (data == null || id == null) return 0;
        Long at = data.savedAt.get(id);
        if (at != null && at > 0) return at;
        return data.ts;
    }

    public static class PruneResult {
        public int removedTweets = 0;
        public int removedDetails = 0;
        public final List<String> removedIds = new ArrayList<>();
    }

    /**
     * Removes archived posts whose cache timestamp is older than ttlMs, plus their details and
     * orphan details. Caller is responsible for removing matching queued actions / unused images.
     */
    public synchronized PruneResult pruneExpired(long ttlMs) {
        PruneResult result = new PruneResult();
        if (ttlMs <= 0) return result;
        Data data = load();
        long now = System.currentTimeMillis();
        Set<String> keepIds = new HashSet<>();
        List<Tweet> kept = new ArrayList<>();
        for (Tweet t : data.tweets) {
            if (t == null || t.id == null || t.id.isEmpty()) continue;
            long at = savedAtOf(data, t.id);
            boolean expired = at > 0 && now - at > ttlMs;
            if (expired) {
                result.removedTweets++;
                result.removedIds.add(t.id);
            } else {
                kept.add(t);
                keepIds.add(t.id);
            }
        }
        boolean changed = result.removedTweets > 0;
        data.tweets = kept;
        data.savedAt.keySet().retainAll(keepIds);
        List<String> detailKeys = new ArrayList<>(data.details.keySet());
        for (String k : detailKeys) {
            if (!keepIds.contains(k)) {
                data.details.remove(k);
                result.removedDetails++;
                changed = true;
            }
        }
        if (changed) save(data);
        return result;
    }

    /** Deletes the oldest posts from the tail of the cached list (newest-first order). */
    public synchronized List<String> deleteOldest(int count) {
        List<String> removed = new ArrayList<>();
        if (count <= 0) return removed;
        Data data = load();
        int n = Math.min(count, data.tweets.size());
        for (int i = 0; i < n; i++) {
            Tweet t = data.tweets.remove(data.tweets.size() - 1);
            if (t == null || t.id == null) continue;
            removed.add(t.id);
            data.savedAt.remove(t.id);
            data.details.remove(t.id);
        }
        if (!removed.isEmpty()) save(data);
        return removed;
    }

    /** Deletes a single cached post and its comments/detail entry. */
    public synchronized boolean deleteTweet(String id) {
        if (id == null || id.isEmpty()) return false;
        Data data = load();
        boolean removed = data.tweets.removeIf(t -> t != null && id.equals(t.id));
        data.savedAt.remove(id);
        removed = data.details.remove(id) != null || removed;
        if (removed) save(data);
        return removed;
    }

    public synchronized List<String> removeTweets(Set<String> ids) {
        List<String> removed = new ArrayList<>();
        if (ids == null || ids.isEmpty()) return removed;
        Data data = load();
        List<Tweet> kept = new ArrayList<>();
        for (Tweet t : data.tweets) {
            if (t != null && t.id != null && ids.contains(t.id)) {
                removed.add(t.id);
                data.savedAt.remove(t.id);
                data.details.remove(t.id);
            } else {
                kept.add(t);
            }
        }
        for (String id : ids) {
            if (data.details.remove(id) != null && !removed.contains(id)) removed.add(id);
            data.savedAt.remove(id);
        }
        if (!removed.isEmpty()) {
            data.tweets = kept;
            save(data);
        }
        return removed;
    }

    public synchronized int count() {
        return load().tweets.size();
    }

    /** Removes an optimistic local reply after it has been successfully sent to X. */
    public synchronized void removeReply(String focalId, String replyId) {
        if (focalId == null || replyId == null) return;
        Data data = load();
        Detail det = data.details.get(focalId);
        if (det == null || det.replies == null) return;
        boolean removed = det.replies.removeIf(t -> t != null && replyId.equals(t.id));
        if (removed) {
            det.ts = System.currentTimeMillis();
            save(data);
        }
    }

    public synchronized void clear() {
        //noinspection ResultOfMethodCallIgnored
        file.delete();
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

    private static void writeAtomic(File target, String text) throws Exception {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
            try { out.getFD().sync(); } catch (Throwable ignored) {}
        }
        if (target.exists() && !target.delete()) {
            // fall through: renameTo may still replace on some providers
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream out = new FileOutputStream(target)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }
}
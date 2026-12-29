package com.xfw.webview.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;

import com.xfw.webview.util.LogBus;
import com.xfw.webview.web.EngineBus;
import com.xfw.webview.web.EngineController;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Durable bounded queue for offline interactions.
 * "like", "bookmark" and "reply" are queued. Likes/bookmarks for the same tweet are coalesced;
 * replies are kept in order. Queue is capped at Prefs.OFFLINE_ACTION_QUEUE_MAX (50) and flushed
 * sequentially once the app is online and the background engine is ready.
 */
public class OfflineActionQueue {
    private static final String FILE_NAME = "offline_actions.json";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean flushing = false;
    private static ConnectivityManager.NetworkCallback networkCallback;

    public static class Action {
        public String type = "";       // like | bookmark | reply
        public String tweetId = "";
        public boolean want = true;    // like/bookmark
        public String text = "";       // reply
        public String localId = "";    // optimistic reply id
        public long ts = 0;
    }

    public static synchronized List<Action> load(Context c) {
        List<Action> out = new ArrayList<>();
        try {
            File f = file(c);
            if (!f.exists()) return out;
            String raw = read(f);
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Action a = new Action();
                a.type = o.optString("type", "");
                a.tweetId = o.optString("tweetId", "");
                a.want = o.optBoolean("want", true);
                a.text = o.optString("text", "");
                a.localId = o.optString("localId", "");
                a.ts = o.optLong("ts", 0);
                if (!a.tweetId.isEmpty() && ("like".equals(a.type) || "bookmark".equals(a.type)
                        || "reply".equals(a.type))) out.add(a);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static synchronized void save(Context c, List<Action> actions) {
        try {
            JSONArray arr = new JSONArray();
            for (Action a : actions) {
                JSONObject o = new JSONObject();
                o.put("type", a.type);
                o.put("tweetId", a.tweetId);
                o.put("want", a.want);
                o.put("text", a.text);
                o.put("localId", a.localId);
                o.put("ts", a.ts);
                arr.put(o);
            }
            File f = file(c);
            File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (f.exists()) //noinspection ResultOfMethodCallIgnored
                f.delete();
            if (!tmp.renameTo(f)) {
                try (FileOutputStream out = new FileOutputStream(f)) {
                    out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Throwable ignored) {}
    }

    public static synchronized int pendingCount(Context c) {
        return load(c).size();
    }

    /** @return true if queued (or coalesced into an existing queued like). */
    public static synchronized boolean enqueueLike(Context c, String tweetId, boolean want) {
        return enqueueToggle(c, "like", tweetId, want);
    }

    public static synchronized boolean enqueueBookmark(Context c, String tweetId, boolean want) {
        return enqueueToggle(c, "bookmark", tweetId, want);
    }

    private static synchronized boolean enqueueToggle(Context c, String type, String tweetId, boolean want) {
        if (tweetId == null || tweetId.trim().isEmpty()) return false;
        List<Action> list = load(c);
        for (int i = list.size() - 1; i >= 0; i--) {
            Action a = list.get(i);
            if (type.equals(a.type) && tweetId.equals(a.tweetId)) {
                a.want = want;
                a.ts = System.currentTimeMillis();
                save(c, list);
                return true;
            }
        }
        if (list.size() >= Prefs.OFFLINE_ACTION_QUEUE_MAX) return false;
        Action a = new Action();
        a.type = type;
        a.tweetId = tweetId;
        a.want = want;
        a.ts = System.currentTimeMillis();
        list.add(a);
        save(c, list);
        return true;
    }

    /** @return action localId when queued, null when full/invalid. */
    public static synchronized String enqueueReply(Context c, String focalId, String text) {
        String body = text == null ? "" : text.trim();
        if (focalId == null || focalId.trim().isEmpty() || body.isEmpty()) return null;
        List<Action> list = load(c);
        if (list.size() >= Prefs.OFFLINE_ACTION_QUEUE_MAX) return null;
        Action a = new Action();
        a.type = "reply";
        a.tweetId = focalId;
        a.text = body;
        a.ts = System.currentTimeMillis();
        a.localId = "local-" + a.ts;
        list.add(a);
        save(c, list);
        return a.localId;
    }

    /** Drops queued actions that referenced deleted/expired offline posts. */
    public static synchronized int removeForTweets(Context c, java.util.Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return 0;
        java.util.Set<String> set = new java.util.HashSet<>(ids);
        List<Action> list = load(c);
        int before = list.size();
        list.removeIf(a -> a != null && set.contains(a.tweetId));
        int removed = before - list.size();
        if (removed > 0) save(c, list);
        return removed;
    }

    public static synchronized void clear(Context c) {
        //noinspection ResultOfMethodCallIgnored
        file(c).delete();
    }

    public static void startNetworkWatcher(Context c) {
        if (networkCallback != null) return;
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getApplicationContext()
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    MAIN.post(() -> flushIfPossible(c.getApplicationContext(), EngineBus.getEngine(), null));
                }
            };
            cm.registerDefaultNetworkCallback(networkCallback);
        } catch (Throwable ignored) {}
    }

    public static boolean isOnline(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getApplicationContext()
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Sequential flush. Safe to call frequently; no-op while offline, engine not ready, queue empty,
     * or another flush is running. onChanged runs on the main thread after every processed item.
     */
    public static void flushIfPossible(Context c, EngineController engine, Runnable onChanged) {
        if (c == null) return;
        final Context ctx = c.getApplicationContext();
        if (flushing) return;
        if (engine == null || !engine.isHookReady() || !EngineController.hasAuthCookie()) return;
        if (!isOnline(ctx)) return;
        List<Action> queue = load(ctx);
        if (queue.isEmpty()) return;
        flushing = true;
        flushNext(ctx, engine, onChanged);
    }

    private static void flushNext(Context ctx, EngineController engine, Runnable onChanged) {
        List<Action> queue = load(ctx);
        if (queue.isEmpty()) {
            flushing = false;
            notifyChanged(onChanged);
            return;
        }
        Action a = queue.get(0);
        EngineController.TxCallback cb = (ok, err, method) -> MAIN.post(() -> {
            if (ok) {
                List<Action> now = load(ctx);
                int match = matchIndex(now, a);
                if (match >= 0) {
                    Action removed = now.remove(match);
                    save(ctx, now);
                    if ("reply".equals(removed.type) && !removed.localId.isEmpty()) {
                        new OfflineStore(ctx).removeReply(removed.tweetId, removed.localId);
                    }
                    LogBus.add("offline queue synced: " + removed.type + " tweet=" + removed.tweetId
                            + " remaining=" + now.size());
                }
                notifyChanged(onChanged);
                MAIN.postDelayed(() -> flushNext(ctx, engine, onChanged), 350);
            } else {
                LogBus.add("offline queue paused (" + a.type + " " + a.tweetId + "): " + err);
                flushing = false;
                notifyChanged(onChanged);
            }
        });
        if ("like".equals(a.type)) {
            engine.like(a.tweetId, a.want, cb);
        } else if ("bookmark".equals(a.type)) {
            engine.bookmark(a.tweetId, a.want, cb);
        } else if ("reply".equals(a.type)) {
            engine.reply(a.tweetId, a.text, cb);
        } else {
            List<Action> now = load(ctx);
            if (!now.isEmpty()) now.remove(0);
            save(ctx, now);
            mainPostNext(ctx, engine, onChanged);
        }
    }

    /** Matches the exact in-flight action even if the queue was edited/deleted concurrently. */
    private static int matchIndex(List<Action> queue, Action target) {
        if (queue == null || target == null) return -1;
        for (int i = 0; i < queue.size(); i++) {
            Action b = queue.get(i);
            if (b == null || !target.type.equals(b.type) || !target.tweetId.equals(b.tweetId)) continue;
            if ("reply".equals(target.type)) {
                if (target.localId.equals(b.localId)) return i;
            } else if ("like".equals(target.type) || "bookmark".equals(target.type)) {
                if (target.want == b.want) return i;
            }
        }
        return -1;
    }

    private static void mainPostNext(Context ctx, EngineController engine, Runnable onChanged) {
        MAIN.postDelayed(() -> flushNext(ctx, engine, onChanged), 50);
    }

    private static void notifyChanged(Runnable onChanged) {
        if (onChanged != null) MAIN.post(onChanged);
    }

    private static File file(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), FILE_NAME);
    }

    private static String read(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int r;
            while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
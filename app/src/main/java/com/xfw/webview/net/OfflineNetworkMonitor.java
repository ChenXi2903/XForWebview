package com.xfw.webview.net;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.util.LogBus;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Background connectivity probe used while offline-cache screens are in the foreground.
 * Every 15 seconds it writes a single boolean mark (connected / unreachable) to the background
 * log; it never opens a dialog or exposes a status label in the UI.
 */
public final class OfflineNetworkMonitor {
    public static final long INTERVAL_MS = 15000L;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private static Context appContext;
    private static int refs = 0;
    private static ScheduledExecutorService executor;
    private static ScheduledFuture<?> task;
    private static volatile boolean connected = false;
    private static volatile long lastProbeAt = 0L;
    private static volatile boolean lastNotified = false;

    private OfflineNetworkMonitor() {}

    public static void acquire(Context c) {
        if (c == null) return;
        final Context app = c.getApplicationContext();
        synchronized (LOCK) {
            appContext = app;
            refs++;
            if (refs == 1) {
                lastProbeAt = 0L;
                connected = false;
                lastNotified = false;
                startLocked(app);
            }
        }
    }

    public static void release() {
        synchronized (LOCK) {
            if (refs > 0) refs--;
            if (refs == 0) stopLocked();
        }
    }

    public static void addListener(Runnable r) {
        if (r != null && !listeners.contains(r)) listeners.add(r);
    }

    public static void removeListener(Runnable r) {
        if (r != null) listeners.remove(r);
    }

    /**
     * True only when the background probe confirms connectivity; before the first probe completes
     * (or when no offline screen is active) falls back to the fast system capability check.
     */
    public static boolean hasConnectivity(Context c) {
        boolean useProbe;
        boolean value;
        synchronized (LOCK) {
            useProbe = refs > 0 && lastProbeAt > 0L;
            value = connected;
        }
        if (useProbe) return value;
        return c != null && OfflineActionQueue.isOnline(c);
    }

    private static void startLocked(Context ctx) {
        stopLocked();
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "xfw-offline-net");
            t.setDaemon(true);
            return t;
        });
        task = executor.scheduleWithFixedDelay(() -> probe(ctx), 0L, INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private static void stopLocked() {
        if (task != null) {
            try { task.cancel(true); } catch (Throwable ignored) {}
            task = null;
        }
        if (executor != null) {
            try { executor.shutdownNow(); } catch (Throwable ignored) {}
            executor = null;
        }
    }

    private static void probe(Context ctx) {
        boolean ok = false;
        try {
            ok = OfflineActionQueue.isOnline(ctx) && reachable(ctx);
        } catch (Throwable ignored) {}
        synchronized (LOCK) {
            connected = ok;
            lastProbeAt = System.currentTimeMillis();
        }
        // Background marker only: one value per 15s probe; no UI toast/dialog/status text.
        LogBus.add("offline net mark=" + (ok ? "1" : "0"));
        boolean changed;
        synchronized (LOCK) {
            changed = lastNotified != ok;
            lastNotified = ok;
        }
        if (changed) {
            MAIN.post(() -> {
                for (Runnable r : listeners) {
                    try { r.run(); } catch (Throwable ignored) {}
                }
            });
        }
    }

    /** Lightweight reachability check to X endpoints (HEAD/GET without reading the body). */
    private static boolean reachable(Context ctx) {
        String ua = Prefs.defaultUa(ctx);
        String[] targets = {"https://x.com/home", "https://abs.twimg.com/favicon.ico"};
        for (String target : targets) {
            HttpURLConnection c = null;
            try {
                URL url = new URL(target);
                c = (HttpURLConnection) url.openConnection();
                c.setConnectTimeout(3500);
                c.setReadTimeout(3500);
                c.setInstanceFollowRedirects(false);
                c.setRequestMethod("GET");
                c.setRequestProperty("User-Agent", ua);
                c.setRequestProperty("Range", "bytes=0-0");
                int code = c.getResponseCode();
                if (code > 0) return true;
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.disconnect();
            }
        }
        return false;
    }
}

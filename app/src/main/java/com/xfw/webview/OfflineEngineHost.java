package com.xfw.webview;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.ContextThemeWrapper;
import android.webkit.WebView;

import com.xfw.webview.data.Prefs;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.web.EngineController;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A dedicated headless WebView used ONLY by the offline cache builder.
 *
 * It shares the login cookies with the main WebView, but has its own page session, network
 * cache and timeline cursor, so caching never consumes or mutates the home timeline. The host
 * is independent of any Activity (kept alive by static references) so leaving the cache screen
 * keeps the crawl running. It is released when the run ends/stops/fails.
 */
public final class OfflineEngineHost {
    public interface ReadyCallback {
        void onReady(EngineController engine, String error);
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final List<ReadyCallback> waiters = new ArrayList<>();
    private static WebView web;
    private static EngineController engine;
    private static boolean ready = false;
    private static boolean starting = false;
    private static Runnable timeoutRunnable;

    private OfflineEngineHost() {}

    public static void ensure(Context context, ReadyCallback cb) {
        if (context == null) {
            if (cb != null) cb.onReady(null, "上下文不可用");
            return;
        }
        final Context app = context.getApplicationContext();
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> ensure(app, cb));
            return;
        }
        if (engine != null && ready && engine.isHookReady()) {
            if (cb != null) cb.onReady(engine, null);
            return;
        }
        if (cb != null) waiters.add(cb);
        if (starting) return;
        starting = true;
        final EngineController[] holder = new EngineController[1];
        try {
            Context themed = new ContextThemeWrapper(app, R.style.Theme_XFW);
            web = new WebView(themed);
            final EngineController e = new EngineController(app, new Prefs(app));
            holder[0] = e;
            engine = e;
            final boolean[] settled = {false};
            e.setListener(new EngineController.Listener() {
                @Override
                public void onEngineReady(String url, boolean hasAuth) {
                    if (settled[0]) return;
                    settled[0] = true;
                    if (timeoutRunnable != null) {
                        main.removeCallbacks(timeoutRunnable);
                        timeoutRunnable = null;
                    }
                    if (!hasAuth) {
                        failAll("独立缓存引擎未登录，请先在主页登录 X 后再试", e);
                        return;
                    }
                    LogBus.add("offline engine ready: url=" + url);
                    try { e.requestScriptsNow(); } catch (Throwable ignored) {}
                    if (engine != e) return;
                    // Give the document-start hook a brief moment to receive the query-id scan
                    // before the cache manager issues its first explicit timeline request.
                    main.postDelayed(() -> {
                        if (engine != e) return;
                        ready = true;
                        starting = false;
                        List<ReadyCallback> callbacks = new ArrayList<>(waiters);
                        waiters.clear();
                        for (ReadyCallback callback : callbacks) {
                            try { callback.onReady(e, null); } catch (Throwable ignored) {}
                        }
                    }, 2500);
                }

                @Override
                public void onGraphQLData(String op, JSONObject payload) {
                    try {
                        OfflineCacheManager manager = OfflineCacheManager.get(app);
                        if ("HomeTimeline".equals(op) || "HomeLatestTimeline".equals(op)) {
                            manager.onHomePayload(payload);
                        } else if ("TweetDetail".equals(op)) {
                            manager.onDetailPayload(payload);
                        }
                    } catch (Throwable t) {
                        LogBus.add("offline engine payload error: " + t);
                    }
                }

                @Override
                public void onEngineAction(String txId, boolean ok, String method, String error) {}

                @Override
                public void onQueriesChanged(Map<String, String> ops) {}
            });
            e.attach(web);
            e.loadHome();
            timeoutRunnable = () -> {
                if (engine == holder[0] && !settled[0]) {
                    failAll("独立缓存引擎初始化超时，请检查网络后重试", holder[0]);
                }
            };
            main.postDelayed(timeoutRunnable, 35000);
            LogBus.add("offline engine: starting dedicated headless WebView");
        } catch (Throwable t) {
            failAll("无法启动独立缓存引擎（" + t.getClass().getSimpleName() + "）", engine);
        }
    }

    private static void failAll(String message, EngineController e) {
        if (timeoutRunnable != null) {
            main.removeCallbacks(timeoutRunnable);
            timeoutRunnable = null;
        }
        List<ReadyCallback> callbacks = new ArrayList<>(waiters);
        waiters.clear();
        LogBus.add("offline engine: " + message);
        if (engine != null && (e == null || e == engine)) {
            releaseFor(engine);
        } else {
            starting = false;
            if (web != null) {
                try {
                    web.stopLoading();
                    web.loadUrl("about:blank");
                    web.destroy();
                } catch (Throwable ignored) {}
                web = null;
            }
        }
        for (ReadyCallback callback : callbacks) {
            try { callback.onReady(null, message); } catch (Throwable ignored) {}
        }
    }

    /** Releases the dedicated engine if it is still the one owned by the host. */
    public static void releaseFor(EngineController e) {
        if (e == null || e != engine) return;
        release();
    }

    public static void release() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(OfflineEngineHost::release);
            return;
        }
        if (timeoutRunnable != null) {
            main.removeCallbacks(timeoutRunnable);
            timeoutRunnable = null;
        }
        final EngineController e = engine;
        engine = null;
        web = null;
        ready = false;
        starting = false;
        // Pending waiters (if any) are failed by callers only; normally none remain here.
        if (e != null) {
            try { e.stopLoading(); } catch (Throwable ignored) {}
            try { e.destroy(); } catch (Throwable ignored) {}
        }
        LogBus.add("offline engine: released");
    }
}

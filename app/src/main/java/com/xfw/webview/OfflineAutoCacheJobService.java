package com.xfw.webview;

import android.annotation.SuppressLint;
import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.ContextThemeWrapper;
import android.webkit.WebView;

import com.xfw.webview.data.Prefs;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.web.EngineBus;
import com.xfw.webview.web.EngineController;

import org.json.JSONObject;

/**
 * Periodic unmetered-network job. If the app is already alive it reuses the main engine; otherwise
 * it spins up a short-lived headless WebView engine just for this automatic cache update.
 */
public class OfflineAutoCacheJobService extends JobService implements OfflineCacheManager.Listener {

    private final Handler main = new Handler(Looper.getMainLooper());
    private JobParameters params;
    private boolean jobActive = false;
    private boolean crawlStarted = false;
    private OfflineCacheManager manager;
    private WebView headlessWeb;
    private EngineController headlessEngine;
    private Runnable startupTimeout;
    private Runnable kickRunnable;

    @Override
    public boolean onStartJob(JobParameters jobParameters) {
        Prefs prefs = new Prefs(this);
        if (!prefs.offlineCacheEnabled() || !prefs.offlineAutoWifi()) return false;
        if (!OfflineAutoCacheScheduler.isWifiUnmetered(this)) return false;
        if (!EngineController.hasAuthCookie()) return false;
        if (!OfflineAutoCacheScheduler.isEligible(this)) return false;

        manager = OfflineCacheManager.get(this);
        if (manager.isRunning()) return false;

        EngineController existing = EngineBus.getEngine();
        if (existing != null && existing.isHookReady()) {
            params = jobParameters;
            jobActive = true;
            manager.addListener(this);
            String err = manager.start(existing, "auto-wifi");
            if (err != null) {
                LogBus.add("auto-wifi: rejected: " + err);
                finishJob();
                return false;
            }
            crawlStarted = true;
            LogBus.add("auto-wifi: started with running engine");
            return true;
        }

        params = jobParameters;
        jobActive = true;
        crawlStarted = false;
        manager.addListener(this);
        LogBus.add("auto-wifi: starting headless engine");
        startHeadlessEngine();
        return true;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void startHeadlessEngine() {
        try {
            Context themed = new ContextThemeWrapper(this, R.style.Theme_XFW);
            headlessWeb = new WebView(themed);
            headlessEngine = new EngineController(this, new Prefs(this));
            headlessEngine.setListener(new EngineController.Listener() {
                @Override
                public void onEngineReady(String url, boolean hasAuth) {
                    if (!jobActive || crawlStarted) return;
                    LogBus.add("auto-wifi: headless ready auth=" + hasAuth + " url=" + url);
                    if (!hasAuth) {
                        failJob("自动缓存：登录状态不可用");
                        return;
                    }
                    if (kickRunnable != null) main.removeCallbacks(kickRunnable);
                    kickRunnable = () -> {
                        if (!jobActive || crawlStarted) return;
                        String err = manager.start(headlessEngine, "auto-wifi");
                        if (err != null) {
                            failJob("自动缓存未启动：" + err);
                            return;
                        }
                        crawlStarted = true;
                        if (startupTimeout != null) main.removeCallbacks(startupTimeout);
                        LogBus.add("auto-wifi: headless cache build started");
                    };
                    main.postDelayed(kickRunnable, 3000);
                }

                @Override
                public void onGraphQLData(String op, JSONObject payload) {
                    if (manager == null) return;
                    if ("HomeTimeline".equals(op) || "HomeLatestTimeline".equals(op)) {
                        manager.onHomePayload(payload);
                    } else if ("TweetDetail".equals(op)) {
                        manager.onDetailPayload(payload);
                    }
                }

                @Override
                public void onEngineAction(String txId, boolean ok, String method, String error) {}

                @Override
                public void onQueriesChanged(java.util.Map<String, String> ops) {}
            });
            headlessEngine.attach(headlessWeb);
            headlessEngine.loadHome();
            startupTimeout = () -> {
                if (jobActive && !crawlStarted) failJob("自动缓存：后台引擎初始化超时");
            };
            main.postDelayed(startupTimeout, 32000);
        } catch (Throwable t) {
            failJob("自动缓存：无法启动后台引擎（" + t.getClass().getSimpleName() + "）");
        }
    }

    private void failJob(String reason) {
        LogBus.add("auto-wifi: " + reason);
        finishJob();
    }

    private void finishJob() {
        if (!jobActive) return;
        jobActive = false;
        if (startupTimeout != null) main.removeCallbacks(startupTimeout);
        if (kickRunnable != null) main.removeCallbacks(kickRunnable);
        startupTimeout = null;
        kickRunnable = null;
        if (manager != null) manager.removeListener(this);
        if (headlessEngine != null) {
            try { headlessEngine.stopLoading(); } catch (Throwable ignored) {}
            headlessEngine = null;
        }
        if (headlessWeb != null) {
            try {
                headlessWeb.stopLoading();
                headlessWeb.loadUrl("about:blank");
                headlessWeb.destroy();
            } catch (Throwable ignored) {}
            headlessWeb = null;
        }
        JobParameters p = params;
        params = null;
        crawlStarted = false;
        if (p != null) jobFinished(p, false);
    }

    @Override
    public void onOfflineStateChanged() {}

    @Override
    public void onOfflineProgress(int pct, String text) {}

    @Override
    public void onOfflineFinished(String message, boolean success) {
        LogBus.add("auto-wifi: finished success=" + success + " msg=" + message);
        finishJob();
    }

    @Override
    public void onOfflineDataChanged() {}

    @Override
    public boolean onStopJob(JobParameters jobParameters) {
        LogBus.add("auto-wifi: job stopped by system");
        if (manager != null && crawlStarted && manager.isRunning()) {
            manager.stopCachingAndSavePartial();
        }
        finishJob();
        return false;
    }
}
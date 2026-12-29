package com.xfw.webview;

import android.app.Application;
import android.webkit.WebView;

import com.xfw.webview.util.LogBus;
import com.xfw.webview.util.LogEngine;
import com.xfw.webview.util.LogSpec;

public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        // Initialize the streaming log engine first so startup/crash/storage failures are captured.
        LogEngine.init(this);
        boolean debuggable = (getApplicationInfo().flags
                & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        LogBus.i(LogSpec.Module.APP, "APP_CREATE", "debuggable=" + debuggable);
        try {
            if (debuggable) {
                WebView.setWebContentsDebuggingEnabled(true);
            }
        } catch (Throwable t) {
            LogBus.w(LogSpec.Module.APP, "WEBVIEW_DEBUG_SETUP_FAILED", "err=" + t);
        }
        try {
            OfflineAutoCacheScheduler.sync(this);
        } catch (Throwable t) {
            LogBus.w(LogSpec.Module.APP, "AUTO_CACHE_SYNC_FAILED", "err=" + t);
        }
    }
}
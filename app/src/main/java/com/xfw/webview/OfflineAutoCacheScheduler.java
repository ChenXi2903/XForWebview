package com.xfw.webview;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import com.xfw.webview.data.OfflineStore;
import com.xfw.webview.data.Prefs;

/** Schedules WiFi-only auto refresh of the offline cache when it is expired or inside the lead window. */
public final class OfflineAutoCacheScheduler {

    private static final int JOB_ID = 4202;
    private static final long PERIOD_MS = 15L * 60L * 1000L;

    private OfflineAutoCacheScheduler() {}

    public static void sync(Context ctx) {
        if (ctx == null) return;
        Prefs prefs = new Prefs(ctx);
        if (prefs.offlineCacheEnabled() && prefs.offlineAutoWifi()) schedule(ctx);
        else cancel(ctx);
    }

    public static void schedule(Context ctx) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            if (js.getPendingJob(JOB_ID) != null) return;
            ComponentName cmp = new ComponentName(ctx, OfflineAutoCacheJobService.class);
            JobInfo job = new JobInfo.Builder(JOB_ID, cmp)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                    .setPeriodic(PERIOD_MS)
                    .setPersisted(true)
                    .build();
            js.schedule(job);
        } catch (Throwable ignored) {}
    }

    public static void cancel(Context ctx) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) js.cancel(JOB_ID);
        } catch (Throwable ignored) {}
    }

    public static boolean isWifiUnmetered(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            return caps != null
                    && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        } catch (Throwable t) {
            return false;
        }
    }

    /** True when cache is empty, expired, or within the configured lead-hours window. */
    public static boolean isEligible(Context ctx) {
        Prefs prefs = new Prefs(ctx);
        if (!prefs.offlineCacheEnabled() || !prefs.offlineAutoWifi()) return false;
        OfflineStore.Data data = new OfflineStore(ctx).load();
        if (data == null || data.tweets == null || data.tweets.isEmpty()) return true;
        long last = data.ts;
        for (Long ts : data.savedAt.values()) {
            if (ts != null && ts > last) last = ts;
        }
        if (last <= 0L) return true;
        long ttl = prefs.offlineMaxAgeDays() * 24L * 3600L * 1000L;
        long lead = prefs.offlineAutoLeadHours() * 3600L * 1000L;
        long threshold = Math.max(0L, ttl - lead);
        return System.currentTimeMillis() - last >= threshold;
    }
}
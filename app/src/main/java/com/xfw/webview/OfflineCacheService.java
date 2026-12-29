package com.xfw.webview;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;

import androidx.annotation.Nullable;

import java.lang.reflect.Method;

/** Foreground service that keeps an in-progress offline cache build alive after leaving the UI. */
public class OfflineCacheService extends Service implements OfflineCacheManager.Listener {

    // v2: a fresh channel id so an older IMPORTANCE_LOW channel cannot keep the
    // progress/live-update notification downgraded on upgraded installs.
    private static final String CHANNEL_ID = "xfw_offline_cache_live_v2";
    private static final String LEGACY_CHANNEL_ID = "xfw_offline_cache";
    private static final int NOTIF_ID = 4201;
    private static final String ACTION_STOP = "com.xfw.webview.action.STOP_OFFLINE_CACHE";

    private OfflineCacheManager manager;

    public static void start(Context ctx) {
        if (ctx == null) return;
        Intent i = new Intent(ctx, OfflineCacheService.class);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) {
            try { ctx.startService(i); } catch (Throwable ignored2) {}
        }
    }

    public static void stop(Context ctx) {
        if (ctx == null) return;
        try { ctx.stopService(new Intent(ctx, OfflineCacheService.class)); } catch (Throwable ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        manager = OfflineCacheManager.get(this);
        manager.addListener(this);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            if (manager != null) manager.stopCachingAndSavePartial();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (manager == null || !manager.isRunning()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification n = buildNotification(manager.getLastProgressText());
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable t) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        // IMPORTANCE_HIGH + ongoing + CATEGORY_PROGRESS is what lets Android 15+
        // (and OEM live-update / dynamic-island implementations) promote this
        // foreground-service progress notification. Sound/vibration stay off so
        // frequent progress updates do not keep alerting the user.
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "离线缓存进度", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("XFW 离线缓存后台进度（实时更新/焦点通知）");
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.enableLights(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
        try { nm.deleteNotificationChannel(LEGACY_CHANNEL_ID); } catch (Throwable ignored) {}
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, OfflineCacheActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, OfflineCacheService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String body = text == null || text.isEmpty() ? "正在后台缓存离线内容…" : text;
        int pct = manager == null ? 0 : Math.max(0, Math.min(100, manager.getLastProgressPct()));
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_refresh)
                .setContentTitle("XFW 离线缓存")
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body).setSummaryText(pct + "%"))
                .setContentIntent(pi)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setColor(0xFF1D9BF0)
                .setProgress(100, pct, false)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_pause), "停止缓存", stopPi).build());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        try {
            // Framework key read by Android's promoted-ongoing / Live Updates pipeline.
            // (Notification.Builder#setRequestPromotedOngoing only exists from API 36.1.)
            Bundle promoted = new Bundle();
            promoted.putBoolean("android.requestPromotedOngoing", true);
            b.addExtras(promoted);
        } catch (Throwable ignored) {}
        applyLiveUpdateFlags(b, pct);
        return b.build();
    }

    /** Android 15 (API 35) live-updates promotion, invoked reflectively so compileSdk 34 still builds. */
    private void applyLiveUpdateFlags(Notification.Builder b, int pct) {
        try {
            Method m = findMethod(b.getClass(), "setRequestPromotedOngoing", 1);
            if (m != null) m.invoke(b, true);
        } catch (Throwable ignored) {}
        try {
            Method m = findMethod(b.getClass(), "setShortCriticalText", 1);
            if (m != null) {
                String shortText = pct + "%";
                if (manager != null && manager.isPaused()) {
                    shortText = "暂停";
                } else if (manager != null && manager.getPostTotal() > 0) {
                    shortText = Math.min(manager.getPostDone(), manager.getPostTotal())
                            + "/" + manager.getPostTotal();
                }
                m.invoke(b, shortText);
            }
        } catch (Throwable ignored) {}
    }

    private static Method findMethod(Class<?> cls, String name, int paramCount) {
        try {
            for (Method m : cls.getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == paramCount) return m;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void updateNotification() {
        if (manager == null) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification(manager.getLastProgressText()));
    }

    @Override
    public void onOfflineStateChanged() {
        if (manager != null && manager.isRunning()) updateNotification();
    }

    @Override
    public void onOfflineProgress(int pct, String text) {
        if (manager != null && manager.isRunning()) updateNotification();
    }

    @Override
    public void onOfflineFinished(String message, boolean success) {
        stopForeground(true);
        stopSelf();
    }

    @Override
    public void onOfflineDataChanged() {
        // UI reloads itself through its own listener.
    }

    @Override
    public void onDestroy() {
        if (manager != null) manager.removeListener(this);
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
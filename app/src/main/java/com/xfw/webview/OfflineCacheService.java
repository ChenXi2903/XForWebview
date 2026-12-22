package com.xfw.webview;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

/** Foreground service that keeps an in-progress offline cache build alive after leaving the UI. */
public class OfflineCacheService extends Service implements OfflineCacheManager.Listener {

    private static final String CHANNEL_ID = "xfw_offline_cache";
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
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "离线缓存", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("XFW 离线缓存后台任务");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, OfflineCacheActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, OfflineCacheService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String body = text == null || text.isEmpty() ? "正在后台缓存离线内容…" : text;
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_refresh)
                .setContentTitle("XFW 离线缓存")
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(R.drawable.ic_pause, "停止缓存", stopPi)
                .build();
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
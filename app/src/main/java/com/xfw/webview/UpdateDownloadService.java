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
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.annotation.Nullable;
import com.xfw.webview.data.Prefs;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Foreground downloader for app updates.
 * - Focus progress notification (high importance, progress bar + percent + promoted-ongoing extra)
 * - APK saved to private filesDir/updates/xfw_update.apk (no storage permission needed)
 * - On completion: updates the focus notification to "下载完成" and posts a separate normal
 *   completion notification, then launches the install confirmation dialog activity.
 */
public class UpdateDownloadService extends Service {

    private static final String CH_PROGRESS = "xfw_update_progress_v1";
    private static final String CH_DONE = "xfw_update_done_v1";
    private static final int NOTIF_PROGRESS_ID = 5201;
    private static final int NOTIF_DONE_ID = 5202;

    private static final String ACTION_START = "com.xfw.webview.action.START_UPDATE_DOWNLOAD";
    private static final String ACTION_CANCEL = "com.xfw.webview.action.CANCEL_UPDATE_DOWNLOAD";
    private static final String EXTRA_URL = "url";
    private static final String EXTRA_VERSION = "version";
    private static final String EXTRA_SHA256 = "sha256";

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean cancelled = false;
    private volatile boolean running = false;
    private Thread worker;
    private String version = "";
    private String expectedSha = "";

    public static void start(Context ctx, String url, String version) {
        start(ctx, url, version, "");
    }

    public static void start(Context ctx, String url, String version, String sha256) {
        if (ctx == null || url == null || url.trim().isEmpty()) return;
        Intent i = new Intent(ctx, UpdateDownloadService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_URL, url.trim())
                .putExtra(EXTRA_VERSION, version == null ? "" : version)
                .putExtra(EXTRA_SHA256, sha256 == null ? "" : sha256);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) {
            try {
                ctx.startService(i);
            } catch (Throwable ignored2) {
                UpdateManager.setDownloading(false, version, 0);
            }
        }
    }

    public static void cancel(Context ctx) {
        if (ctx == null) return;
        try { ctx.startService(new Intent(ctx, UpdateDownloadService.class).setAction(ACTION_CANCEL)); } catch (Throwable ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            cancelled = true;
            cleanupAndStop(false);
            return START_NOT_STICKY;
        }
        String url = intent == null ? "" : intent.getStringExtra(EXTRA_URL);
        version = intent == null ? "" : intent.getStringExtra(EXTRA_VERSION);
        if (version == null) version = "";
        expectedSha = intent == null ? "" : intent.getStringExtra(EXTRA_SHA256);
        if (expectedSha == null) expectedSha = "";
        if (url == null || url.trim().isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) {
            // A duplicate start intent must not tear down the active download.
            return START_NOT_STICKY;
        }
        running = true;
        cancelled = false;
        UpdateManager.setDownloading(true, version, 0);
        Notification n = buildProgressNotification(0, "正在连接服务器…", true);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_PROGRESS_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_PROGRESS_ID, n);
            }
        } catch (Throwable t) {
            UpdateManager.setDownloading(false, version, 0);
            stopSelf();
            return START_NOT_STICKY;
        }
        final String finalUrl = url.trim();
        worker = new Thread(() -> download(finalUrl), "xfw-update-download");
        worker.start();
        return START_NOT_STICKY;
    }

    private void download(String url) {
        HttpURLConnection conn = null;
        File part = new File(UpdateManager.updateDir(this), "xfw_update.apk.part");
        if (part.exists()) //noinspection ResultOfMethodCallIgnored
            part.delete();
        try {
            URL current = new URL(url);
            for (int hop = 0; hop < 8; hop++) {
                if (cancelled) { cleanupAndStop(false); return; }
                conn = (HttpURLConnection) current.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent", Prefs.safeUa(this));
                conn.setRequestProperty("Accept", "application/vnd.android.package-archive,*/*");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.isEmpty()) throw new Exception("无效重定向");
                    current = new URL(current, loc);
                    continue;
                }
                if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
                long total = conn.getContentLengthLong();
                long done = 0;
                int lastPct = -1;
                long lastUi = 0;
                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(part)) {
                    byte[] buf = new byte[32768];
                    int r;
                    while ((r = in.read(buf)) > 0) {
                        if (cancelled) { cleanupAndStop(false); return; }
                        out.write(buf, 0, r);
                        done += r;
                        int pct = total > 0 ? (int) Math.max(0, Math.min(100, done * 100 / total)) : 0;
                        long now = System.currentTimeMillis();
                        if (pct != lastPct && (now - lastUi >= 150 || pct == 100)) {
                            lastPct = pct;
                            lastUi = now;
                            final int fp = pct;
                            final long fd = done, ft = total;
                            main.post(() -> {
                                if (!running || cancelled) return;
                                UpdateManager.setDownloadProgress(fp, version);
                                String text = ft > 0
                                        ? ("新版本 v" + version + " · " + fp + "% · " + fmtBytes(fd) + " / " + fmtBytes(ft))
                                        : ("新版本 v" + version + " · " + fmtBytes(fd));
                                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                                if (nm != null) nm.notify(NOTIF_PROGRESS_ID,
                                        buildProgressNotification(fp, text, ft <= 0));
                            });
                        }
                    }
                    out.flush();
                }
                if (part.length() <= 0) throw new Exception("下载内容为空");
                if (total > 0 && part.length() != total) throw new Exception("下载不完整");
                if (!expectedSha.isEmpty()) {
                    String actual = sha256(part);
                    if (!expectedSha.equalsIgnoreCase(actual)) throw new Exception("安装包 SHA-256 校验失败");
                }
                File target = UpdateManager.apkFile(this);
                if (target.exists()) //noinspection ResultOfMethodCallIgnored
                    target.delete();
                if (!part.renameTo(target)) {
                    if (!copy(part, target)) throw new Exception("保存安装包失败");
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                }
                UpdateManager.setDownloadProgress(100, version);
                UpdateManager.markDownloaded(this, version);
                main.post(() -> onDownloadSuccess(target));
                return;
            }
            throw new Exception("重定向次数过多");
        } catch (Throwable t) {
            final String msg = t.getMessage() == null ? t.toString() : t.getMessage();
            main.post(() -> onDownloadFailed(msg));
        } finally {
            if (conn != null) conn.disconnect();
            if (part.exists() && !UpdateManager.hasDownloadedApk(this)) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }
        }
    }

    private void onDownloadSuccess(File apk) {
        running = false;
        UpdateManager.setDownloading(false, version, 100);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        Notification focusDone = buildFocusDoneNotification(version, apk);
        Notification normalDone = buildNormalDoneNotification(version, apk);
        try {
            stopForeground(STOP_FOREGROUND_DETACH);
        } catch (Throwable ignored) {
            stopForeground(false);
        }
        if (nm != null) {
            nm.notify(NOTIF_PROGRESS_ID, focusDone);
            nm.notify(NOTIF_DONE_ID, normalDone);
        }
        // Prompt whether to install. The dialog's positive button launches the system installer.
        try {
            Intent i = new Intent(this, UpdateInstallActivity.class)
                    .putExtra(UpdateInstallActivity.EXTRA_APK_PATH, apk.getAbsolutePath())
                    .putExtra(UpdateInstallActivity.EXTRA_VERSION, version)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
        } catch (Throwable ignored) {}
        stopSelf();
    }

    private void onDownloadFailed(String msg) {
        running = false;
        UpdateManager.setDownloading(false, version, 0);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        try { stopForeground(true); } catch (Throwable ignored) {}
        if (nm != null) {
            Intent open = new Intent(this, SettingsActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, CH_DONE)
                    .setSmallIcon(R.drawable.ic_refresh)
                    .setContentTitle("XFW 更新下载失败")
                    .setContentText(msg)
                    .setStyle(new Notification.BigTextStyle().bigText(msg))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIF_DONE_ID, n);
        }
        stopSelf();
    }

    private void cleanupAndStop(boolean keepNotification) {
        running = false;
        UpdateManager.setDownloading(false, version, 0);
        File part = new File(UpdateManager.updateDir(this), "xfw_update.apk.part");
        if (part.exists()) //noinspection ResultOfMethodCallIgnored
            part.delete();
        try { stopForeground(keepNotification ? STOP_FOREGROUND_DETACH : STOP_FOREGROUND_REMOVE); }
        catch (Throwable ignored) { stopForeground(false); }
        if (!keepNotification) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_PROGRESS_ID);
        }
        stopSelf();
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel progress = new NotificationChannel(CH_PROGRESS, "应用更新下载进度",
                NotificationManager.IMPORTANCE_HIGH);
        progress.setDescription("XFW 应用更新下载进度（实时更新/焦点通知）");
        progress.setShowBadge(false);
        progress.setSound(null, null);
        progress.enableVibration(false);
        progress.enableLights(false);
        progress.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(progress);

        NotificationChannel done = new NotificationChannel(CH_DONE, "应用更新完成",
                NotificationManager.IMPORTANCE_DEFAULT);
        done.setDescription("XFW 新版本下载完成通知");
        done.setShowBadge(true);
        done.setSound(null, null);
        done.enableVibration(false);
        nm.createNotificationChannel(done);
    }

    private Notification buildProgressNotification(int pct, String text, boolean indeterminate) {
        Intent open = new Intent(this, SettingsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 10, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent cancel = new Intent(this, UpdateDownloadService.class).setAction(ACTION_CANCEL);
        PendingIntent cancelPi = PendingIntent.getService(this, 11, cancel,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CH_PROGRESS)
                .setSmallIcon(R.drawable.ic_refresh)
                .setContentTitle("XFW 正在下载更新")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text).setSummaryText(pct + "%"))
                .setContentIntent(pi)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setColor(0xFF1D9BF0)
                .setProgress(100, indeterminate ? 0 : pct, indeterminate)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_close), "取消", cancelPi).build());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        try {
            Bundle extra = new Bundle();
            extra.putBoolean("android.requestPromotedOngoing", true);
            b.addExtras(extra);
        } catch (Throwable ignored) {}
        if (!indeterminate) {
            try {
                Method m = findMethod(b.getClass(), "setShortCriticalText", 1);
                if (m != null) m.invoke(b, pct + "%");
            } catch (Throwable ignored) {}
        }
        return b.build();
    }

    private Notification buildFocusDoneNotification(String ver, File apk) {
        Intent open = new Intent(this, UpdateInstallActivity.class)
                .putExtra(UpdateInstallActivity.EXTRA_APK_PATH, apk.getAbsolutePath())
                .putExtra(UpdateInstallActivity.EXTRA_VERSION, ver)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 20, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        // Focus notification's "安装" action only opens the update dialog UI; it never installs directly.
        Intent installUi = new Intent(this, UpdateInstallActivity.class)
                .putExtra(UpdateInstallActivity.EXTRA_APK_PATH, apk.getAbsolutePath())
                .putExtra(UpdateInstallActivity.EXTRA_VERSION, ver)
                .putExtra(UpdateInstallActivity.EXTRA_DIALOG_ONLY, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent installPi = PendingIntent.getActivity(this, 21, installUi,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String text = "新版本 v" + ver + " 已下载完成，点击查看";
        Notification.Builder b = new Notification.Builder(this, CH_PROGRESS)
                .setSmallIcon(R.drawable.ic_refresh)
                .setContentTitle("XFW 更新下载完成")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text).setSummaryText("100%"))
                .setContentIntent(pi)
                .setOngoing(false)
                .setAutoCancel(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_STATUS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setColor(0xFF1D9BF0)
                .setProgress(100, 100, false)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_refresh), "安装", installPi).build());
        try {
            Bundle extra = new Bundle();
            extra.putBoolean("android.requestPromotedOngoing", true);
            b.addExtras(extra);
        } catch (Throwable ignored) {}
        return b.build();
    }

    private Notification buildNormalDoneNotification(String ver, File apk) {
        Intent dialog = new Intent(this, UpdateInstallActivity.class)
                .putExtra(UpdateInstallActivity.EXTRA_APK_PATH, apk.getAbsolutePath())
                .putExtra(UpdateInstallActivity.EXTRA_VERSION, ver)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent dialogPi = PendingIntent.getActivity(this, 30, dialog,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        // Separate non-focus completion notification; its "安装" action goes straight to system installer.
        Intent direct = new Intent(this, UpdateInstallActivity.class)
                .putExtra(UpdateInstallActivity.EXTRA_APK_PATH, apk.getAbsolutePath())
                .putExtra(UpdateInstallActivity.EXTRA_VERSION, ver)
                .putExtra(UpdateInstallActivity.EXTRA_AUTO_INSTALL, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent directPi = PendingIntent.getActivity(this, 31, direct,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH_DONE)
                .setSmallIcon(R.drawable.ic_refresh)
                .setContentTitle("XFW 新版本下载完成")
                .setContentText("v" + ver + " 已下载完成，点击安装")
                .setStyle(new Notification.BigTextStyle().bigText("v" + ver + " 已下载完成，点击安装"))
                .setContentIntent(dialogPi)
                .setAutoCancel(true)
                .setOnlyAlertOnce(false)
                .setCategory(Notification.CATEGORY_STATUS)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_refresh), "安装", directPi).build())
                .build();
    }

    private static Method findMethod(Class<?> cls, String name, int count) {
        try {
            for (Method m : cls.getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == count) return m;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String sha256(File f) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[32768];
            int r;
            while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
        }
        byte[] d = md.digest();
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static boolean copy(File src, File dst) {
        try (InputStream in = new java.io.FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[32768];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            return dst.exists() && dst.length() > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String fmtBytes(long b) {
        if (b <= 0) return "0 B";
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f KB", b / 1024.0);
        return String.format(java.util.Locale.US, "%.2f MB", b / 1024.0 / 1024.0);
    }

    @Override
    public void onDestroy() {
        cancelled = true;
        running = false;
        UpdateManager.setDownloading(false, version, UpdateManager.getLastDownloadPct());
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
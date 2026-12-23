package com.xfw.webview;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Update metadata + version comparison.
 *
 * The update manifest is expected at the repository root as update.json and contains:
 *   { "versionName": "1.2.1", "versionCode": 4, "url": "https://github.com/.../XForWebview-1.2.1.apk", "notes": "..." }
 * If that file is unavailable, the GitHub Releases API is used as a fallback so releases without
 * rebuild-time manifest edits still work.
 */
public final class UpdateManager {

    public static final String MANIFEST_URL =
            "https://raw.githubusercontent.com/ChenXi2903/XForWebview/main/update.json";
    public static final String RELEASE_API_URL =
            "https://api.github.com/repos/ChenXi2903/XForWebview/releases/latest";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static class Info {
        public String versionName = "";
        public int versionCode = 0;
        public String downloadUrl = "";
        public String sha256 = "";
        public String notes = "";
    }

    public interface CheckCallback {
        void onDone(Info info, boolean hasUpdate, String error);
    }

    private static volatile Info lastInfo;
    private static volatile boolean lastHasUpdate;
    private static volatile boolean downloading;
    private static volatile int lastDownloadPct;
    private static volatile String lastDownloadVersion = "";

    private UpdateManager() {}

    public static Info getLastInfo() { return lastInfo; }
    public static boolean isLastHasUpdate() { return lastHasUpdate; }
    public static boolean isDownloading() { return downloading; }
    public static int getLastDownloadPct() { return lastDownloadPct; }
    public static String getLastDownloadVersion() { return lastDownloadVersion; }
    public static void setDownloading(boolean v, String version, int pct) {
        downloading = v;
        lastDownloadPct = pct;
        if (version != null) lastDownloadVersion = version;
    }
    public static void setDownloadProgress(int pct, String version) {
        lastDownloadPct = Math.max(0, Math.min(100, pct));
        if (version != null) lastDownloadVersion = version;
    }

    public static String localVersionName(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Throwable t) {
            return "";
        }
    }

    public static int localVersionCode(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    public static void check(Context ctx, CheckCallback cb) {
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            Info info = null;
            String err = null;
            try {
                info = fetchManifest(app);
            } catch (Throwable ignored) {}
            if (info == null || TextUtils.isEmpty(info.versionName) || TextUtils.isEmpty(info.downloadUrl)) {
                try {
                    info = fetchLatestRelease(app);
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.toString() : t.getMessage();
                }
            }
            if (info == null || TextUtils.isEmpty(info.versionName) || TextUtils.isEmpty(info.downloadUrl)) {
                final String finalErr = err == null ? "无法获取更新信息" : err;
                MAIN.post(() -> { if (cb != null) cb.onDone(null, false, finalErr); });
                return;
            }
            final Info finalInfo = info;
            final boolean has = hasUpdate(app, info);
            lastInfo = info;
            lastHasUpdate = has;
            MAIN.post(() -> { if (cb != null) cb.onDone(finalInfo, has, null); });
        }, "xfw-update-check").start();
    }

    public static boolean hasUpdate(Context c, Info remote) {
        if (remote == null) return false;
        String local = localVersionName(c);
        int cmp = compareVersions(remote.versionName, local);
        if (cmp != 0) return cmp > 0;
        return remote.versionCode > 0 && remote.versionCode > localVersionCode(c);
    }

    /** Compares dotted numeric versions; returns >0 when a is newer than b. */
    public static int compareVersions(String a, String b) {
        int[] av = parseVersion(a);
        int[] bv = parseVersion(b);
        int n = Math.max(av.length, bv.length);
        for (int i = 0; i < n; i++) {
            int x = i < av.length ? av[i] : 0;
            int y = i < bv.length ? bv[i] : 0;
            if (x != y) return x > y ? 1 : -1;
        }
        return 0;
    }

    private static int[] parseVersion(String s) {
        if (s == null) return new int[]{0};
        String v = s.trim();
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1);
        int cut = v.indexOf('-');
        if (cut >= 0) v = v.substring(0, cut);
        String[] parts = v.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                String p = parts[i].replaceAll("[^0-9].*$", "");
                out[i] = p.isEmpty() ? 0 : Integer.parseInt(p);
            } catch (Throwable ignored) {
                out[i] = 0;
            }
        }
        return out;
    }

    private static Info fetchManifest(Context c) throws Exception {
        String body = httpGet(MANIFEST_URL, null, c);
        JSONObject o = new JSONObject(body);
        Info info = new Info();
        info.versionName = cleanVersion(o.optString("versionName", o.optString("version", "")));
        info.versionCode = o.optInt("versionCode", o.optInt("version_code", 0));
        info.downloadUrl = firstNonEmpty(o.optString("url", ""), o.optString("downloadUrl", ""),
                o.optString("download_url", ""), o.optString("apk", ""));
        info.notes = o.optString("notes", o.optString("changelog", ""));
        info.sha256 = normalizeSha(o.optString("sha256", o.optString("sha", "")));
        if (info.versionName.isEmpty() || info.downloadUrl.isEmpty()) return null;
        return info;
    }

    private static Info fetchLatestRelease(Context c) throws Exception {
        String body = httpGet(RELEASE_API_URL, "application/vnd.github+json", c);
        JSONObject o = new JSONObject(body);
        Info info = new Info();
        info.versionName = cleanVersion(o.optString("tag_name", o.optString("name", "")));
        info.notes = o.optString("body", "");
        JSONArray assets = o.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "");
                String url = a.optString("browser_download_url", "");
                if (url.isEmpty()) continue;
                if (info.downloadUrl.isEmpty() || name.toLowerCase().endsWith(".apk")) {
                    info.downloadUrl = url;
                    info.sha256 = normalizeSha(a.optString("digest", ""));
                    if (name.toLowerCase().endsWith(".apk")) break;
                }
            }
        }
        if (info.versionName.isEmpty() || info.downloadUrl.isEmpty()) return null;
        return info;
    }

    private static String normalizeSha(String s) {
        if (s == null) return "";
        s = s.trim();
        if (s.toLowerCase().startsWith("sha256:")) s = s.substring(7).trim();
        return s.matches("[0-9a-fA-F]{64}") ? s.toLowerCase() : "";
    }

    private static String cleanVersion(String s) {
        if (s == null) return "";
        s = s.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        return s;
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) if (v != null && !v.trim().isEmpty()) return v.trim();
        return "";
    }

    private static String httpGet(String url, String accept, Context c) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL current = new URL(url);
            for (int hop = 0; hop < 5; hop++) {
                conn = (HttpURLConnection) current.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(12000);
                conn.setRequestProperty("User-Agent", "XFW-Android/" + localVersionName(c));
                if (accept != null) conn.setRequestProperty("Accept", accept);
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.isEmpty()) throw new Exception("HTTP 重定向无效");
                    current = new URL(current, loc);
                    continue;
                }
                if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
                try (InputStream in = conn.getInputStream()) {
                    return readAll(in);
                }
            }
            throw new Exception("重定向次数过多");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        int total = 0;
        while ((r = in.read(buf)) > 0) {
            total += r;
            if (total > 512 * 1024) break;
            out.write(buf, 0, r);
        }
        return out.toString(StandardCharsets.UTF_8.name());
    }

    // ---- downloaded package storage (app-private filesDir/updates) ----

    public static File updateDir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "updates");
        if (!d.exists()) //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        return d;
    }

    public static File apkFile(Context c) {
        return new File(updateDir(c), "xfw_update.apk");
    }

    private static File versionFile(Context c) {
        return new File(updateDir(c), "xfw_update.version");
    }

    public static boolean hasDownloadedApk(Context c) {
        File f = apkFile(c);
        return f.exists() && f.length() > 0;
    }

    public static String downloadedVersion(Context c) {
        try {
            File f = versionFile(c);
            if (!f.exists()) return "";
            String s = new String(readFile(f), StandardCharsets.UTF_8).trim();
            return s;
        } catch (Throwable t) {
            return "";
        }
    }

    public static void markDownloaded(Context c, String version) {
        try {
            File vf = versionFile(c);
            try (FileOutputStream out = new FileOutputStream(vf)) {
                out.write((version == null ? "" : version).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {}
    }

    private static byte[] readFile(File f) throws Exception {
        try (InputStream in = new java.io.FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            return out.toByteArray();
        }
    }
}
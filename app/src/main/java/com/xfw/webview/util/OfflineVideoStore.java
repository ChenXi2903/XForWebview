package com.xfw.webview.util;

import android.content.Context;

import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Persistent on-disk store for cached video/GIF mp4 files.
 * Files live in filesDir/offline_videos (same private storage as offline_images) so the system
 * cache cleaner cannot evict them and no external-storage permission is needed.
 */
public class OfflineVideoStore {

    public interface Progress {
        void onProgress(long downloaded, long total);
    }

    /** Cooperative cancellation check polled while a video download is streaming. */
    public interface StopCheck {
        boolean shouldStop();
    }

    private static File dir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "offline_videos");
        if (!d.exists()) //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        return d;
    }

    public static File fileForUrl(Context c, String url) {
        if (url == null || url.trim().isEmpty()) return null;
        return new File(dir(c), hash(url.trim()));
    }

    public static boolean hasCached(Context c, String url) {
        return isUsableCacheFile(fileForUrl(c, url));
    }

    /**
     * A cache hit must be a real, non-empty MP4 container, not a zero/truncated/HTML file.
     * Old builds only checked existence + length, so a corrupt file could lock playback onto the
     * local path forever and prevent re-download or online fallback.
     */
    public static boolean isUsableCacheFile(File f) {
        if (f == null || !f.exists() || f.length() < 512L) return false;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] head = new byte[64];
            int n = 0;
            while (n < head.length) {
                int r = in.read(head, n, head.length - n);
                if (r < 0) break;
                n += r;
            }
            if (n < 12) return false;
            int limit = Math.min(n - 4, 60);
            for (int i = 0; i <= limit; i++) {
                if (head[i] == 'f' && head[i + 1] == 't' && head[i + 2] == 'y' && head[i + 3] == 'p') {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** Returns a cached local file matching any of the media's variant/videoUrl entries. */
    public static File findCached(Context c, Tweet.Media m) {
        if (c == null || m == null) return null;
        List<String> urls = candidateUrls(m);
        // Prefer the auto-selected quality if it was cached, then fall back to any cached variant.
        String auto = preferredUrl(c, m);
        if (!auto.isEmpty()) {
            File af = fileForUrl(c, auto);
            if (isUsableCacheFile(af)) return af;
        }
        for (String u : urls) {
            File f = fileForUrl(c, u);
            if (isUsableCacheFile(f)) return f;
        }
        return null;
    }

    /**
     * Picks the single video URL that the offline builder should download.
     * Uses the same automatic resolution matching as playback (720p/1080p-1.3K/2K+ device bands).
     */
    public static String preferredUrl(Context c, Tweet.Media m) {
        String picked = VideoQuality.pickUrl(c, m);
        if (picked != null && !picked.trim().isEmpty()) return picked.trim();
        // Extreme fallback (should normally be handled by VideoQuality.variantsOf).
        if (m == null) return "";
        if (m.videoUrl != null && !m.videoUrl.trim().isEmpty()) return m.videoUrl.trim();
        if (m.variants != null) {
            for (Tweet.Media.Variant v : m.variants) {
                if (v != null && v.url != null && !v.url.trim().isEmpty()) return v.url.trim();
            }
        }
        return "";
    }

    public static List<String> candidateUrls(Tweet.Media m) {
        List<String> out = new ArrayList<>();
        if (m == null) return out;
        if (m.videoUrl != null && !m.videoUrl.trim().isEmpty()) out.add(m.videoUrl.trim());
        if (m.variants != null) {
            for (Tweet.Media.Variant v : m.variants) {
                if (v != null && v.url != null && !v.url.trim().isEmpty()) {
                    String u = v.url.trim();
                    if (!out.contains(u)) out.add(u);
                }
            }
        }
        return out;
    }

    /** Collects the exact URLs the offline downloader would save for this tweet tree. */
    public static void collectVideoUrls(Context c, Tweet t, Set<String> out) {
        if (t == null || out == null) return;
        collectMediaVideoUrls(c, t, out);
        if (t.quoted != null) collectMediaVideoUrls(c, t.quoted, out);
    }

    private static void collectMediaVideoUrls(Context c, Tweet t, Set<String> out) {
        if (t == null || t.media == null) return;
        for (Tweet.Media m : t.media) {
            if (m == null || !isPlayableType(m.type)) continue;
            String u = preferredUrl(c, m);
            if (!u.isEmpty()) out.add(u);
        }
    }

    /**
     * Keeps any already-cached variant URL for offline posts during orphan cleanup, even if the
     * device quality band changed and the current auto pick is a different variant.
     */
    public static void collectCachedVideoUrls(Context c, Tweet t, Set<String> out) {
        if (c == null || t == null || out == null) return;
        collectMediaCachedVideoUrls(c, t, out);
        if (t.quoted != null) collectMediaCachedVideoUrls(c, t.quoted, out);
    }

    private static void collectMediaCachedVideoUrls(Context c, Tweet t, Set<String> out) {
        if (t == null || t.media == null) return;
        for (Tweet.Media m : t.media) {
            if (m == null || !isPlayableType(m.type)) continue;
            for (String u : candidateUrls(m)) {
                if (hasCached(c, u)) out.add(u);
            }
        }
    }

    private static boolean isPlayableType(String type) {
        if (type == null) return false;
        return "video".equalsIgnoreCase(type) || "gif".equalsIgnoreCase(type)
                || "animated_gif".equalsIgnoreCase(type);
    }

    /**
     * Downloads a full video file into private storage. Blocking; call from a worker thread.
     * Writes to a .part file first so an interrupted download never looks like a valid cache hit.
     */
    public static boolean download(Context c, String url, Progress progress) {
        return download(c, url, progress, null);
    }

    public static boolean download(Context c, String url, Progress progress, StopCheck stop) {
        if (c == null || url == null || url.trim().isEmpty()) return false;
        if (stop != null && stop.shouldStop()) return false;
        String clean = url.trim();
        File target = fileForUrl(c, clean);
        if (target == null) return false;
        File part = new File(target.getAbsolutePath() + ".part");
        if (isUsableCacheFile(target)) {
            if (part.exists()) //noinspection ResultOfMethodCallIgnored
                part.delete();
            return true;
        }
        if (target.exists()) //noinspection ResultOfMethodCallIgnored
            target.delete(); // corrupt legacy cache: force a fresh download
        final NetworkRecovery net = new NetworkRecovery(c);
        final NetworkRecovery.StopCheck stopAdapter = () -> stop != null && stop.shouldStop();
        int consecutiveFailures = 0;
        int restartFailures = 0;
        int attempt = 0;
        boolean forceRestart = false;
        long knownTotal = -1L;
        HttpURLConnection conn = null;
        try {
            while (!stopAdapter.shouldStop()) {
                if (!net.isOnline()) {
                    long partial = part.exists() ? part.length() : 0L;
                    LogBus.w(LogSpec.Module.MEDIA, "OFFLINE_VIDEO_WAIT_NET",
                            "partial=" + partial + " known_total=" + knownTotal);
                    if (progress != null && knownTotal > 0) progress.onProgress(partial, knownTotal);
                    if (!net.awaitOnline(0L, stopAdapter)) return false;
                    LogBus.i(LogSpec.Module.MEDIA, "OFFLINE_VIDEO_NET_RESTORED",
                            "partial=" + (part.exists() ? part.length() : 0L));
                    continue;
                }
                if (forceRestart) {
                    forceRestart = false;
                    if (part.exists()) //noinspection ResultOfMethodCallIgnored
                        part.delete();
                }
                attempt++;
                long attemptStart = part.exists() ? part.length() : 0L;
                boolean progressed = false;
                try {
                    URL current = new URL(clean);
                    for (int hop = 0; hop < 6; hop++) {
                        if (stopAdapter.shouldStop()) return false;
                        conn = (HttpURLConnection) current.openConnection();
                        conn.setInstanceFollowRedirects(false);
                        conn.setConnectTimeout(15000);
                        conn.setReadTimeout(20000);
                        conn.setRequestProperty("User-Agent", Prefs.safeUa(c));
                        conn.setRequestProperty("Accept", "video/*,*/*");
                        if (attemptStart > 0) conn.setRequestProperty("Range", "bytes=" + attemptStart + "-");
                        net.attach(conn);
                        int code = conn.getResponseCode();
                        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                            String loc = conn.getHeaderField("Location");
                            net.detach(conn);
                            conn.disconnect();
                            conn = null;
                            if (loc == null || loc.isEmpty()) return false;
                            current = new URL(current, loc);
                            continue;
                        }
                        if (code == 416 && attemptStart > 0) {
                            throw new Retryable("HTTP 416 Range 越界", true);
                        }
                        if (code < 200 || code >= 300) {
                            if (code >= 500 || code == 408 || code == 429) {
                                throw new Retryable("HTTP " + code, false);
                            }
                            LogBus.e(LogSpec.Module.MEDIA, "OFFLINE_VIDEO_FAIL",
                                    "attempt=" + attempt + " http=" + code + " url=" + shorten(clean));
                            return false;
                        }
                        String ctype = conn.getContentType();
                        if (ctype != null) {
                            String lc = ctype.toLowerCase(java.util.Locale.US);
                            if (lc.startsWith("text/") || lc.contains("html") || lc.contains("json") || lc.contains("xml")) {
                                LogBus.e(LogSpec.Module.MEDIA, "OFFLINE_VIDEO_FAIL",
                                        "attempt=" + attempt + " bad_content_type=" + ctype + " url=" + shorten(clean));
                                return false; // CDN error page, not a video stream
                            }
                        }
                        boolean append;
                        long total;
                        if (code == 206 && attemptStart > 0) {
                            String cr = conn.getHeaderField("Content-Range");
                            long crStart = parseRangeStart(cr);
                            long crTotal = parseRangeTotal(cr);
                            if (crStart < 0 || crStart != attemptStart) {
                                throw new Retryable("续传区间不匹配", true);
                            }
                            append = true;
                            long cl = conn.getContentLengthLong();
                            total = crTotal > 0 ? crTotal : (cl > 0 ? attemptStart + cl : -1L);
                        } else {
                            append = false;
                            attemptStart = 0;
                            total = conn.getContentLengthLong();
                        }
                        if (total > 0) knownTotal = total;
                        long done = append ? attemptStart : 0L;
                        if (progress != null) progress.onProgress(done, knownTotal > 0 ? knownTotal : total);
                        try (InputStream in = conn.getInputStream();
                             FileOutputStream out = new FileOutputStream(part, append)) {
                            byte[] buf = new byte[16384];
                            int r;
                            long lastReport = 0;
                            while ((r = in.read(buf)) > 0) {
                                if (stopAdapter.shouldStop()) return false;
                                out.write(buf, 0, r);
                                done += r;
                                progressed = true;
                                long now = System.currentTimeMillis();
                                long displayTotal = knownTotal > 0 ? knownTotal : total;
                                if (progress != null && (now - lastReport >= 200 || (displayTotal > 0 && done >= displayTotal))) {
                                    lastReport = now;
                                    progress.onProgress(done, displayTotal);
                                }
                            }
                            out.flush();
                        } finally {
                            net.detach(conn);
                            try { conn.disconnect(); } catch (Throwable ignored) {}
                            conn = null;
                        }
                        if (stopAdapter.shouldStop()) return false;
                        long fileLen = part.length();
                        if (fileLen <= 0) throw new Retryable("下载内容为空", false);
                        if (knownTotal > 0 && fileLen < knownTotal) {
                            throw new Retryable("连接中断 " + fileLen + "/" + knownTotal, false);
                        }
                        if (knownTotal > 0 && fileLen > knownTotal) {
                            throw new Retryable("下载长度异常", true);
                        }
                        if (progress != null) progress.onProgress(fileLen, knownTotal > 0 ? knownTotal : fileLen);
                        if (target.exists()) //noinspection ResultOfMethodCallIgnored
                            target.delete();
                        if (!part.renameTo(target)) {
                            // Fallback copy if rename fails on a filesystem edge case.
                            if (!copy(part, target)) throw new Retryable("保存视频文件失败", false);
                            //noinspection ResultOfMethodCallIgnored
                            part.delete();
                        }
                        if (!isUsableCacheFile(target)) {
                            //noinspection ResultOfMethodCallIgnored
                            target.delete();
                            throw new Retryable("视频文件校验失败", true);
                        }
                        return true;
                    }
                    return false;
                } catch (Retryable rt) {
                    if (stopAdapter.shouldStop()) return false;
                    if (rt.restartFromZero) {
                        forceRestart = true;
                        restartFailures++;
                    }
                    String err = rt.getMessage();
                    long partial = part.exists() ? part.length() : 0L;
                    if (!net.isOnline()) {
                        LogBus.w(LogSpec.Module.MEDIA, "OFFLINE_VIDEO_WAIT_NET",
                                "attempt=" + attempt + " partial=" + partial + " err=" + err);
                        if (progress != null && knownTotal > 0) progress.onProgress(partial, knownTotal);
                        if (!net.awaitOnline(0L, stopAdapter)) return false;
                        LogBus.i(LogSpec.Module.MEDIA, "OFFLINE_VIDEO_NET_RESTORED",
                                "attempt=" + attempt + " partial=" + (part.exists() ? part.length() : 0L));
                        continue;
                    }
                    if (rt.restartFromZero) {
                        consecutiveFailures++;
                    } else if (progressed || partial > attemptStart) {
                        consecutiveFailures = 0;
                    } else {
                        consecutiveFailures++;
                    }
                    if (consecutiveFailures >= 6 || restartFailures > 2) {
                        LogBus.e(LogSpec.Module.MEDIA, "OFFLINE_VIDEO_FAIL",
                                "attempt=" + attempt + " retry=" + consecutiveFailures + " err=" + err + " url=" + shorten(clean));
                        return false;
                    }
                    long backoff = Math.min(6000L, 800L * (1L << Math.min(3, Math.max(0, consecutiveFailures - 1))));
                    LogBus.w(LogSpec.Module.MEDIA, "OFFLINE_VIDEO_RETRY",
                            "attempt=" + attempt + " retry=" + consecutiveFailures + "/6 backoff_ms=" + backoff
                                    + " partial=" + partial + " err=" + err);
                    if (!net.waitForRetry(backoff, stopAdapter)) return false;
                } catch (Throwable t) {
                    if (conn != null) {
                        net.detach(conn);
                        try { conn.disconnect(); } catch (Throwable ignored) {}
                        conn = null;
                    }
                    if (stopAdapter.shouldStop()) return false;
                    String err = t.getMessage() == null ? t.toString() : t.getMessage();
                    long partial = part.exists() ? part.length() : 0L;
                    if (!net.isOnline()) {
                        LogBus.w(LogSpec.Module.MEDIA, "OFFLINE_VIDEO_WAIT_NET",
                                "attempt=" + attempt + " partial=" + partial + " err=" + err);
                        if (!net.awaitOnline(0L, stopAdapter)) return false;
                        LogBus.i(LogSpec.Module.MEDIA, "OFFLINE_VIDEO_NET_RESTORED",
                                "attempt=" + attempt + " partial=" + (part.exists() ? part.length() : 0L));
                        continue;
                    }
                    if (progressed || partial > attemptStart) consecutiveFailures = 0;
                    else consecutiveFailures++;
                    if (consecutiveFailures >= 6) {
                        LogBus.e(LogSpec.Module.MEDIA, "OFFLINE_VIDEO_FAIL",
                                "attempt=" + attempt + " err=" + err + " url=" + shorten(clean));
                        return false;
                    }
                    long backoff = Math.min(6000L, 800L * (1L << Math.min(3, Math.max(0, consecutiveFailures - 1))));
                    LogBus.w(LogSpec.Module.MEDIA, "OFFLINE_VIDEO_RETRY",
                            "attempt=" + attempt + " retry=" + consecutiveFailures + "/6 backoff_ms=" + backoff
                                    + " partial=" + partial + " err=" + err);
                    if (!net.waitForRetry(backoff, stopAdapter)) return false;
                }
            }
            return false;
        } finally {
            if (conn != null) {
                net.detach(conn);
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
            net.close();
            // On pause/stop keep the .part for a later Range resume; on a real failure clean it up.
            if (part.exists() && !stopAdapter.shouldStop() && (!target.exists() || target.length() == 0)) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }
        }
    }

    private static long parseRangeStart(String header) {
        try {
            if (header == null) return -1;
            String h = header.trim();
            int sp = h.indexOf(' ');
            if (sp >= 0) h = h.substring(sp + 1).trim();
            int dash = h.indexOf('-');
            if (dash <= 0) return -1;
            return Long.parseLong(h.substring(0, dash).trim());
        } catch (Throwable ignored) { return -1; }
    }

    private static long parseRangeTotal(String header) {
        try {
            if (header == null) return -1;
            int slash = header.lastIndexOf('/');
            if (slash < 0) return -1;
            String tail = header.substring(slash + 1).trim();
            if ("*".equals(tail)) return -1;
            return Long.parseLong(tail);
        } catch (Throwable ignored) { return -1; }
    }

    private static final class Retryable extends Exception {
        final boolean restartFromZero;
        Retryable(String msg, boolean restartFromZero) {
            super(msg);
            this.restartFromZero = restartFromZero;
        }
    }

    private static String shorten(String u) {
        if (u == null) return "";
        int q = u.indexOf('?');
        String base = q > 0 ? u.substring(0, q) : u;
        return base.length() > 90 ? "…" + base.substring(base.length() - 90) : base;
    }

    public static void retainOnly(Context c, Set<String> urls) {
        File d = new File(c.getApplicationContext().getFilesDir(), "offline_videos");
        if (!d.exists()) return;
        Set<String> keep = new java.util.HashSet<>();
        if (urls != null) {
            for (String u : urls) {
                if (u != null && !u.trim().isEmpty()) keep.add(hash(u.trim()));
            }
        }
        File[] files = d.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f == null) continue;
            if (!keep.contains(f.getName())) //noinspection ResultOfMethodCallIgnored
                f.delete();
        }
    }

    public static void clear(Context c) {
        deleteRecursively(new File(c.getApplicationContext().getFilesDir(), "offline_videos"));
    }

    public static long totalSize(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "offline_videos");
        return sizeOf(d);
    }

    private static long sizeOf(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long n = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) n += sizeOf(k);
        return n;
    }

    private static boolean copy(File src, File dst) {
        try (InputStream in = new java.io.FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            return dst.exists() && dst.length() > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursively(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static String hash(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return String.valueOf(s.hashCode());
        }
    }
}
package com.xfw.webview.util;

import android.content.Context;

import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;

import java.io.File;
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
        File f = fileForUrl(c, url);
        return f != null && f.exists() && f.length() > 0;
    }

    /** Returns a cached local file matching any of the media's variant/videoUrl entries. */
    public static File findCached(Context c, Tweet.Media m) {
        if (c == null || m == null) return null;
        List<String> urls = candidateUrls(m);
        for (String u : urls) {
            File f = fileForUrl(c, u);
            if (f != null && f.exists() && f.length() > 0) return f;
        }
        return null;
    }

    /**
     * Picks the single video URL that the offline builder should download.
     * Prefers the hook-selected videoUrl (highest bitrate), then the highest-bitrate variant.
     */
    public static String preferredUrl(Tweet.Media m) {
        if (m == null) return "";
        if (m.videoUrl != null && !m.videoUrl.trim().isEmpty()) return m.videoUrl.trim();
        Tweet.Media.Variant best = null;
        if (m.variants != null) {
            for (Tweet.Media.Variant v : m.variants) {
                if (v == null || v.url == null || v.url.trim().isEmpty()) continue;
                if (best == null || v.bitrate > best.bitrate) best = v;
            }
        }
        return best != null ? best.url.trim() : "";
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
    public static void collectVideoUrls(Tweet t, Set<String> out) {
        if (t == null || out == null) return;
        collectMediaVideoUrls(t, out);
        if (t.quoted != null) collectMediaVideoUrls(t.quoted, out);
    }

    private static void collectMediaVideoUrls(Tweet t, Set<String> out) {
        if (t == null || t.media == null) return;
        for (Tweet.Media m : t.media) {
            if (m == null || !isPlayableType(m.type)) continue;
            String u = preferredUrl(m);
            if (!u.isEmpty()) out.add(u);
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
        if (c == null || url == null || url.trim().isEmpty()) return false;
        String clean = url.trim();
        File target = fileForUrl(c, clean);
        if (target == null) return false;
        if (target.exists() && target.length() > 0) return true;
        File part = new File(target.getAbsolutePath() + ".part");
        if (part.exists()) //noinspection ResultOfMethodCallIgnored
            part.delete();
        HttpURLConnection conn = null;
        try {
            URL current = new URL(clean);
            for (int hop = 0; hop < 6; hop++) {
                conn = (HttpURLConnection) current.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent", Prefs.safeUa(c));
                conn.setRequestProperty("Accept", "video/*,*/*");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.isEmpty()) return false;
                    current = new URL(current, loc);
                    continue;
                }
                if (code < 200 || code >= 300) return false;
                long total = conn.getContentLengthLong();
                long done = 0;
                if (progress != null) progress.onProgress(0, total);
                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(part)) {
                    byte[] buf = new byte[16384];
                    int r;
                    long lastReport = 0;
                    while ((r = in.read(buf)) > 0) {
                        out.write(buf, 0, r);
                        done += r;
                        long now = System.currentTimeMillis();
                        if (progress != null && (now - lastReport >= 200 || (total > 0 && done >= total))) {
                            lastReport = now;
                            progress.onProgress(done, total);
                        }
                    }
                    out.flush();
                }
                if (progress != null) progress.onProgress(done, total > 0 ? total : done);
                if (part.length() <= 0) return false;
                if (target.exists()) //noinspection ResultOfMethodCallIgnored
                    target.delete();
                if (!part.renameTo(target)) {
                    // Fallback copy if rename fails on a filesystem edge case.
                    if (!copy(part, target)) return false;
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                }
                return target.exists() && target.length() > 0;
            }
            return false;
        } catch (Throwable t) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
            if (part.exists() && (!target.exists() || target.length() == 0)) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }
        }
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
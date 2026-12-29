package com.xfw.webview.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import androidx.core.graphics.drawable.RoundedBitmapDrawable;
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory;

import com.xfw.webview.data.Prefs;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.util.LogSpec;
import com.xfw.webview.util.NetworkRecovery;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Tiny dependency-free image loader with memory + disk cache (keeps cached feed images viewable offline). */
public class ImageLoader {
    private static volatile ImageLoader instance;

    public interface StopCheck {
        boolean shouldStop();
    }

    private final LruCache<String, Bitmap> mem;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context appCtx;
    private final File diskDir;
    private final File offlineDir;
    private final String ua;

    private ImageLoader(Context c) {
        Context ctx = c.getApplicationContext();
        appCtx = ctx;
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 8);
        mem = new LruCache<String, Bitmap>(Math.max(4096, maxKb)) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
        diskDir = new File(ctx.getCacheDir(), "imgcache");
        if (!diskDir.exists()) //noinspection ResultOfMethodCallIgnored
            diskDir.mkdirs();
        // Persistent image store used ONLY by the offline-download feature. It lives in filesDir
        // so the system cache cleaner won't evict archived media, and is independent from imgcache.
        offlineDir = new File(ctx.getFilesDir(), "offline_images");
        ua = Prefs.defaultUa(ctx);
    }

    public static ImageLoader get(Context c) {
        if (instance == null) {
            synchronized (ImageLoader.class) {
                if (instance == null) instance = new ImageLoader(c);
            }
        }
        return instance;
    }

    public void load(String url, ImageView iv, boolean circle) {
        load(url, iv, circle, null);
    }

    public void load(String url, ImageView iv, boolean circle, Runnable onDone) {
        if (iv == null) return;
        iv.setTag(url);
        if (url == null || url.isEmpty()) {
            iv.setImageDrawable(null);
            if (onDone != null) main.post(onDone);
            return;
        }
        Bitmap cached = mem.get(url);
        if (cached != null && !cached.isRecycled()) {
            apply(url, iv, cached, circle);
            if (onDone != null) main.post(onDone);
            return;
        }
        if (url.startsWith("asset://")) {
            // Bundled demo media: decode straight from APK assets, never touch network/disk cache.
            pool.execute(() -> {
                Bitmap bmp = decodeAsset(url);
                if (bmp != null) mem.put(url, bmp);
                final Bitmap result = bmp;
                main.post(() -> {
                    if (result != null) apply(url, iv, result, circle);
                    if (onDone != null) onDone.run();
                });
            });
            return;
        }
        pool.execute(() -> {
            Bitmap bmp = null;
            try {
                File f = new File(diskDir, hash(url));
                // Prefer the persistent offline archive first: archived images must stay
                // readable even after the system clears cacheDir or when offline.
                File offline = offlineFile(url);
                boolean hadOfflineFile = offline != null && offline.exists();
                if (hadOfflineFile) {
                    bmp = BitmapFactory.decodeFile(offline.getAbsolutePath());
                    if (bmp == null) {
                        // Corrupt archived image: self-heal instead of staying stuck on the bad file.
                        LogBus.add("image offline decode failed, removing: " + shorten(url));
                        //noinspection ResultOfMethodCallIgnored
                        offline.delete();
                    }
                }
                if (bmp == null && f.exists()) {
                    bmp = BitmapFactory.decodeFile(f.getAbsolutePath());
                    if (bmp == null) //noinspection ResultOfMethodCallIgnored
                        f.delete();
                }
                if (bmp == null) {
                    bmp = download(url);
                    if (bmp != null) {
                        try (FileOutputStream out = new FileOutputStream(f)) {
                            bmp.compress(Bitmap.CompressFormat.JPEG, 88, out);
                        } catch (Throwable ignored) {}
                    }
                }
                if (bmp != null && hadOfflineFile && offline != null && !offline.exists()) {
                    // Rebuild the damaged archive entry from the fresh bitmap/disk cache.
                    File parent = offline.getParentFile();
                    if (parent != null && !parent.exists()) //noinspection ResultOfMethodCallIgnored
                        parent.mkdirs();
                    try (FileOutputStream out = new FileOutputStream(offline)) {
                        bmp.compress(Bitmap.CompressFormat.JPEG, 88, out);
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
            if (bmp != null) mem.put(url, bmp);
            final Bitmap result = bmp;
            main.post(() -> {
                if (result != null) apply(url, iv, result, circle);
                if (onDone != null) onDone.run();
            });
        });
    }

    private void apply(String url, ImageView iv, Bitmap bmp, boolean circle) {
        if (!url.equals(String.valueOf(iv.getTag()))) return;
        if (circle) {
            RoundedBitmapDrawable d = RoundedBitmapDrawableFactory.create(iv.getResources(), bmp);
            d.setCircular(true);
            d.setAntiAlias(true);
            iv.setImageDrawable(d);
        } else {
            iv.setImageBitmap(bmp);
        }
    }

    private File offlineFile(String url) {
        if (url == null || url.isEmpty()) return null;
        return new File(offlineDir, hash(url));
    }

    private Bitmap decodeAsset(String url) {
        try {
            String path = url.substring("asset://".length());
            while (path.startsWith("/")) path = path.substring(1);
            try (InputStream in = appCtx.getAssets().open(path)) {
                return BitmapFactory.decodeStream(in);
            }
        } catch (Throwable t) {
            LogBus.w(LogSpec.Module.IMAGE, "IMAGE_ASSET_FAIL", "url=" + shorten(url) + " err=" + t);
            return null;
        }
    }

    /**
     * True when this exact URL key already exists in the offline archive or normal disk cache.
     * MediaViewer uses this to pick the original archived URL key instead of rewriting it to
     * ?name=orig (which would hash to a different file and spin forever offline).
     */
    public boolean hasCachedOrOffline(String url) {
        if (url == null || url.isEmpty()) return false;
        if (url.startsWith("asset://")) return true;
        File offline = offlineFile(url);
        if (offline != null && offline.exists() && offline.length() > 0) return true;
        File disk = new File(diskDir, hash(url));
        return disk.exists() && disk.length() > 0;
    }

    /**
     * Downloads an image into the persistent offline store (and the normal disk cache when available).
     * Called from the offline-cache builder on a worker thread. Returns true when the image is archived.
     */
    public boolean cacheForOffline(String url) {
        return cacheForOffline(url, null);
    }

    /**
     * 离线缓存图片：网络断开时等待恢复（不弹窗），恢复后立即重试；最多 4 次在线失败重试。
     */
    public boolean cacheForOffline(String url, StopCheck stop) {
        if (url == null || url.trim().isEmpty()) return true;
        if (url.startsWith("asset://")) return true;
        File target = offlineFile(url);
        if (target == null) return false;
        if (isValidImageFile(target)) return true;
        if (target.exists()) //noinspection ResultOfMethodCallIgnored
            target.delete(); // corrupt archived image: re-download instead of treating it as a hit
        File cached = new File(diskDir, hash(url));
        if (isValidImageFile(cached)) {
            if (copyFile(cached, target) && isValidImageFile(target)) return true;
            if (target.exists()) //noinspection ResultOfMethodCallIgnored
                target.delete();
        } else if (cached.exists()) {
            //noinspection ResultOfMethodCallIgnored
            cached.delete();
        }
        final NetworkRecovery net = new NetworkRecovery(appCtx);
        final NetworkRecovery.StopCheck stopAdapter = () -> stop != null && stop.shouldStop();
        int failures = 0;
        try {
            while (!stopAdapter.shouldStop()) {
                if (!net.isOnline()) {
                    LogBus.w(LogSpec.Module.IMAGE, "IMAGE_OFFLINE_WAIT_NET", "url=" + shorten(url));
                    if (!net.awaitOnline(0L, stopAdapter)) return false;
                    LogBus.i(LogSpec.Module.IMAGE, "IMAGE_OFFLINE_NET_RESTORED", "url=" + shorten(url));
                    continue;
                }
                Bitmap bmp = downloadForOffline(url, net, stopAdapter);
                if (bmp != null) return saveOfflineBitmap(url, target, cached, bmp);
                if (stopAdapter.shouldStop()) return false;
                if (!net.isOnline()) {
                    LogBus.w(LogSpec.Module.IMAGE, "IMAGE_OFFLINE_WAIT_NET",
                            "attempt=" + (failures + 1) + " url=" + shorten(url));
                    if (!net.awaitOnline(0L, stopAdapter)) return false;
                    LogBus.i(LogSpec.Module.IMAGE, "IMAGE_OFFLINE_NET_RESTORED", "url=" + shorten(url));
                    continue;
                }
                failures++;
                if (failures >= 4) {
                    LogBus.e(LogSpec.Module.IMAGE, "IMAGE_OFFLINE_FAIL",
                            "attempt=" + failures + " url=" + shorten(url));
                    return false;
                }
                long backoff = 600L * failures;
                LogBus.w(LogSpec.Module.IMAGE, "IMAGE_OFFLINE_RETRY",
                        "retry=" + failures + "/4 backoff_ms=" + backoff + " url=" + shorten(url));
                if (!net.waitForRetry(backoff, stopAdapter)) return false;
            }
            return false;
        } finally {
            net.close();
        }
    }

    private boolean saveOfflineBitmap(String url, File target, File cached, Bitmap bmp) {
        if (!offlineDir.exists()) //noinspection ResultOfMethodCallIgnored
            offlineDir.mkdirs();
        try (FileOutputStream out = new FileOutputStream(target)) {
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, out);
        } catch (Throwable t) {
            return false;
        }
        try (FileOutputStream out = new FileOutputStream(cached)) {
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, out);
        } catch (Throwable ignored) {}
        mem.put(url, bmp);
        return isValidImageFile(target);
    }

    private Bitmap downloadForOffline(String url, NetworkRecovery net, NetworkRecovery.StopCheck stop) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(url);
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("Accept", "image/*,*/*");
            net.attach(c);
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (InputStream in = c.getInputStream();
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) > 0) {
                    if (stop != null && stop.shouldStop()) return null;
                    bos.write(buf, 0, r);
                    if (bos.size() > 32 * 1024 * 1024) return null;
                }
                byte[] data = bos.toByteArray();
                return BitmapFactory.decodeByteArray(data, 0, data.length);
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) {
                net.detach(c);
                try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    /** Verifies that an image file has a decodable header (not HTML/empty/truncated junk). */
    public static boolean isValidImageFile(File f) {
        if (f == null || !f.exists() || f.length() < 32L) return false;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            return o.outWidth > 0 && o.outHeight > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String shorten(String u) {
        if (u == null) return "";
        int q = u.indexOf('?');
        String base = q > 0 ? u.substring(0, q) : u;
        return base.length() > 90 ? "…" + base.substring(base.length() - 90) : base;
    }

    /** Deletes archived images that are no longer referenced by any remaining cached post/detail. */
    public void retainOnlyOffline(Set<String> urls) {
        if (!offlineDir.exists()) return;
        Set<String> keep = new HashSet<>();
        if (urls != null) {
            for (String u : urls) {
                if (u != null && !u.isEmpty()) keep.add(hash(u));
            }
        }
        File[] files = offlineDir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f == null) continue;
            if (!keep.contains(f.getName())) //noinspection ResultOfMethodCallIgnored
                f.delete();
        }
    }

    public void clearOfflineCache() {
        deleteRecursively(offlineDir);
        mem.evictAll();
    }

    private static boolean copyFile(File src, File dst) {
        try {
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            try (InputStream in = new java.io.FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            }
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

    private Bitmap download(String url) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(url);
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("Accept", "image/*,*/*");
            if (c.getResponseCode() >= 200 && c.getResponseCode() < 300) {
                try (InputStream in = c.getInputStream()) {
                    return BitmapFactory.decodeStream(in);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
        return null;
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
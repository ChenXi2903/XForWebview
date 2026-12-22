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

    private final LruCache<String, Bitmap> mem;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final File diskDir;
    private final File offlineDir;
    private final String ua;

    private ImageLoader(Context c) {
        Context ctx = c.getApplicationContext();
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
        pool.execute(() -> {
            Bitmap bmp = null;
            try {
                File f = new File(diskDir, hash(url));
                if (f.exists()) {
                    bmp = BitmapFactory.decodeFile(f.getAbsolutePath());
                }
                if (bmp == null) {
                    File offline = offlineFile(url);
                    if (offline != null && offline.exists()) {
                        bmp = BitmapFactory.decodeFile(offline.getAbsolutePath());
                    }
                }
                if (bmp == null) {
                    bmp = download(url);
                    if (bmp != null) {
                        try (FileOutputStream out = new FileOutputStream(f)) {
                            bmp.compress(Bitmap.CompressFormat.JPEG, 88, out);
                        } catch (Throwable ignored) {}
                    }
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

    /**
     * Downloads an image into the persistent offline store (and the normal disk cache when available).
     * Called from the offline-cache builder on a worker thread. Returns true when the image is archived.
     */
    public boolean cacheForOffline(String url) {
        if (url == null || url.trim().isEmpty()) return true;
        File target = offlineFile(url);
        if (target == null) return false;
        if (target.exists() && target.length() > 0) return true;
        File cached = new File(diskDir, hash(url));
        if (cached.exists() && cached.length() > 0) {
            if (copyFile(cached, target)) return true;
        }
        Bitmap bmp = download(url);
        if (bmp == null) return false;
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
        return target.exists() && target.length() > 0;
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
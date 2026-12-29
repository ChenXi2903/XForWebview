package com.xfw.webview.util;

import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

import com.xfw.webview.data.Tweet;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Automatic video quality matching shared by the player and the offline cache builder.
 *
 * Device class is based on the short side of the real display:
 *  - 720P class  : target 720p
 *  - 1080P class : target 1080p, accepts non-standard 1.2K/1.3K variants up to ~1366p
 *  - 2K+ class   : target display short side (clamped 1440..2160), allows 2K/4K
 * Non-standard variants such as 1216p/1280p/1344p are parsed from width/height, URL or label and
 * compared by their effective short side. If resolution cannot be identified, selection falls
 * back to a 1080p target.
 */
public final class VideoQuality {

    public static final int FALLBACK_TARGET = 1080;

    private static final Pattern DIM_PATTERN = Pattern.compile(
            "(?:^|[^0-9])(\\d{3,4})\\s*[xX×]\\s*(\\d{3,4})(?:$|[^0-9])");
    private static final Pattern P_LABEL_PATTERN = Pattern.compile(
            "(?:^|[^0-9])(\\d{3,4})\\s*[pP](?:$|[^a-zA-Z])");

    private VideoQuality() {}

    /** Real display short side in pixels, with 1080 fallback when unavailable. */
    public static int deviceShortSide(Context c) {
        if (c == null) return FALLBACK_TARGET;
        int w = 0, h = 0;
        try {
            WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Rect b = wm.getMaximumWindowMetrics().getBounds();
                    w = b.width();
                    h = b.height();
                } else {
                    Display d = wm.getDefaultDisplay();
                    DisplayMetrics dm = new DisplayMetrics();
                    d.getRealMetrics(dm);
                    w = dm.widthPixels;
                    h = dm.heightPixels;
                }
            }
        } catch (Throwable ignored) {}
        if (w <= 0 || h <= 0) {
            try {
                DisplayMetrics dm = c.getResources().getDisplayMetrics();
                w = dm.widthPixels;
                h = dm.heightPixels;
            } catch (Throwable ignored) {}
        }
        if (w <= 0 || h <= 0) return FALLBACK_TARGET;
        return Math.min(w, h);
    }

    public static final class Band {
        public final int deviceShort;
        public final int minH;
        public final int maxH;
        public final int target;
        public final String name;

        Band(int deviceShort, int minH, int maxH, int target, String name) {
            this.deviceShort = deviceShort;
            this.minH = minH;
            this.maxH = maxH;
            this.target = target;
            this.name = name;
        }
    }

    public static Band bandFor(int deviceShortSide) {
        int s = deviceShortSide > 0 ? deviceShortSide : FALLBACK_TARGET;
        if (s < 925) {
            return new Band(s, 400, 924, 720, "720P");
        }
        if (s < 1400) {
            return new Band(s, 925, 1399, clamp(s, 1080, 1366), "1080P–1.3K");
        }
        return new Band(s, 1400, 2300, clamp(s, 1400, 2160), "2K+");
    }

    public static Band deviceBand(Context c) {
        return bandFor(deviceShortSide(c));
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static void fillDims(Tweet.Media.Variant v) {
        if (v == null) return;
        if (v.width > 0 && v.height > 0) return;
        int[] dims = parseDims(v.url);
        if (dims == null) dims = parseDims(v.label);
        if (dims != null) {
            v.width = dims[0];
            v.height = dims[1];
            return;
        }
        int lh = parseLabelHeight(v.label);
        if (lh > 0) v.height = lh;
    }

    /** Effective quality height (short side for portrait/landscape, raw height for non-standard). */
    public static int effectiveHeight(Tweet.Media.Variant v) {
        if (v == null) return 0;
        if (v.width > 0 && v.height > 0) return Math.min(v.width, v.height);
        int[] d = parseDims(v.url);
        if (d != null) return Math.min(d[0], d[1]);
        if (v.height > 0) return v.height;
        d = parseDims(v.label);
        if (d != null) return Math.min(d[0], d[1]);
        int lh = parseLabelHeight(v.label);
        return Math.max(0, lh);
    }

    private static int[] parseDims(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            Matcher m = DIM_PATTERN.matcher(s);
            while (m.find()) {
                int w = Integer.parseInt(m.group(1));
                int h = Integer.parseInt(m.group(2));
                if (w >= 144 && h >= 144 && w <= 8000 && h <= 8000) return new int[]{w, h};
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static int parseLabelHeight(String label) {
        if (label == null || label.isEmpty()) return 0;
        try {
            Matcher m = P_LABEL_PATTERN.matcher(label);
            if (m.find()) {
                int h = Integer.parseInt(m.group(1));
                if (h >= 144 && h <= 8000) return h;
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    /** Rough fallback when neither URL nor label exposes resolution: map bitrate to a 1080p-capped tier. */
    private static int estimateFromBitrate(long bitrate) {
        if (bitrate <= 0) return FALLBACK_TARGET;
        if (bitrate < 800_000L) return 480;
        if (bitrate < 2_000_000L) return 720;
        if (bitrate < 4_500_000L) return 1080;
        if (bitrate < 8_000_000L) return 1440;
        return 2160;
    }

    public static List<Tweet.Media.Variant> variantsOf(Tweet.Media m) {
        List<Tweet.Media.Variant> out = new ArrayList<>();
        if (m == null) return out;
        if (m.variants != null) {
            for (Tweet.Media.Variant v : m.variants) {
                if (v != null && v.url != null && !v.url.trim().isEmpty()) {
                    fillDims(v);
                    out.add(v);
                }
            }
        }
        if (out.isEmpty() && m.videoUrl != null && !m.videoUrl.trim().isEmpty()) {
            Tweet.Media.Variant v = new Tweet.Media.Variant();
            v.url = m.videoUrl.trim();
            v.label = "默认";
            fillDims(v);
            out.add(v);
        }
        return out;
    }

    public static int chooseIndex(int deviceShortSide, List<Tweet.Media.Variant> variants) {
        if (variants == null || variants.isEmpty()) return -1;
        Band band = bandFor(deviceShortSide);
        boolean anyKnown = false;
        for (Tweet.Media.Variant v : variants) {
            if (v != null && v.url != null && !v.url.trim().isEmpty() && effectiveHeight(v) > 0) {
                anyKnown = true;
                break;
            }
        }
        // If no variant exposes a usable resolution, downgrade to a 1080p target and estimate by bitrate.
        Band selBand = anyKnown ? band : bandFor(FALLBACK_TARGET);

        int best = -1;
        long bestScore = Long.MAX_VALUE;
        int bestH = Integer.MAX_VALUE;
        long bestBitrate = Long.MAX_VALUE;
        for (int i = 0; i < variants.size(); i++) {
            Tweet.Media.Variant v = variants.get(i);
            if (v == null || v.url == null || v.url.trim().isEmpty()) continue;
            int rawH = effectiveHeight(v);
            boolean known = rawH > 0;
            if (anyKnown && !known) continue;
            int effH = known ? rawH : estimateFromBitrate(v.bitrate);
            boolean inBand = effH >= selBand.minH && effH <= selBand.maxH;
            long score = (inBand ? 0L : 1_000_000L) + Math.abs(effH - selBand.target);
            if (score < bestScore
                    || (score == bestScore && (effH < bestH
                    || (effH == bestH && v.bitrate < bestBitrate)))) {
                best = i;
                bestScore = score;
                bestH = effH;
                bestBitrate = v.bitrate;
            }
        }
        if (best >= 0) return best;
        // Last resort: first playable entry.
        for (int i = 0; i < variants.size(); i++) {
            Tweet.Media.Variant v = variants.get(i);
            if (v != null && v.url != null && !v.url.trim().isEmpty()) return i;
        }
        return -1;
    }

    public static int chooseIndex(Context c, List<Tweet.Media.Variant> variants) {
        return chooseIndex(deviceShortSide(c), variants);
    }

    public static Tweet.Media.Variant choose(Context c, Tweet.Media m) {
        List<Tweet.Media.Variant> list = variantsOf(m);
        int idx = chooseIndex(c, list);
        return idx >= 0 ? list.get(idx) : null;
    }

    public static String pickUrl(Context c, Tweet.Media m) {
        Tweet.Media.Variant v = choose(c, m);
        return v == null ? "" : v.url;
    }

    public static String labelFor(Tweet.Media.Variant v) {
        if (v == null) return "默认";
        int h = effectiveHeight(v);
        String suffix = (v.label != null && v.label.contains("离线")) ? "（离线）" : "";
        if (h > 0) return h + "p" + suffix;
        if (v.label != null && !v.label.trim().isEmpty()) return v.label + suffix;
        return "默认";
    }

    public static String deviceDescription(Context c) {
        Band b = deviceBand(c);
        return "设备短边 " + b.deviceShort + "px · " + b.name + " 档 · 推荐 "
                + b.target + "p（" + b.minH + "–" + b.maxH + "p）";
    }
}
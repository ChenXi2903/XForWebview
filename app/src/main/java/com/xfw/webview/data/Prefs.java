package com.xfw.webview.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.WebSettings;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** Persistent user settings. */
public class Prefs {
    private static final String NAME = "xfw_prefs";
    private static final String K_WEB_MODE = "web_mode";
    private static final String K_PROBE_ON_START = "probe_on_start";
    private static final String K_AUTO_CLASH = "auto_clash";
    private static final String K_CLASH_PKG = "clash_pkg";
    private static final String K_UA = "custom_ua";
    private static final String K_QUERIES = "query_registry";
    private static final String K_SCROLL_POS = "feed_scroll_pos";
    private static final String K_SCROLL_OFF = "feed_scroll_off";
    private static final String K_FORCE_REFRESH = "force_refresh_token";
    private static final String K_TAB_GUARD = "web_tab_guard";
    private static final String K_AUTO_TRANSLATE = "auto_translate";
    // 高级参数（数值均限定范围，输入非法时回退/夹紧）
    private static final String K_HOME_SCORE_LIMIT = "adv_home_score_limit";
    private static final String K_HOME_SCORE_MEDIA = "adv_home_score_media";
    private static final String K_HOME_SCORE_TEXT = "adv_home_score_text";
    private static final String K_VIDEO_DWELL_SEC = "adv_video_dwell_sec";
    private static final String K_VIDEO_START_PCT = "adv_video_start_pct";
    private static final String K_ACTIVE_KEEP_PCT = "adv_active_keep_pct";
    private static final String K_GIF_START_PCT = "adv_gif_start_pct";
    private static final String K_VIDEO_TIMEOUT_SEC = "adv_video_timeout_sec";
    private static final String K_VIDEO_RETRIES = "adv_video_retries";
    private static final String K_GIF_TIMEOUT_SEC = "adv_gif_timeout_sec";
    private static final String K_GIF_RETRIES = "adv_gif_retries";
    private static final String K_TRANSLATE_TIMEOUT_SEC = "adv_translate_timeout_sec";
    private static final String K_TRANSLATE_RETRIES = "adv_translate_retries";
    // 离线缓存（测试功能，默认关闭）
    private static final String K_OFFLINE_ENABLED = "offline_cache_enabled";
    private static final String K_OFFLINE_MEDIA_LIMIT = "offline_media_limit";
    private static final String K_OFFLINE_TEXT_LIMIT = "offline_text_limit";
    private static final String K_OFFLINE_KEEP_COMMENTS = "offline_keep_comments";
    private static final String K_OFFLINE_COMMENT_LIMIT = "offline_comment_limit";
    private static final String K_OFFLINE_ALL_COMMENTS = "offline_all_comments";
    private static final String K_OFFLINE_INCLUDE_AUTHOR = "offline_include_author";
    private static final String K_OFFLINE_INTERACTIONS = "offline_interactions";
    private static final String K_OFFLINE_MAX_AGE_DAYS = "offline_max_age_days";

    public static final String DEFAULT_CLASH_PKG = "com.github.kr328.clash";

    public static final int DEF_HOME_SCORE_LIMIT = 420;
    public static final int MIN_HOME_SCORE_LIMIT = 120;
    public static final int MAX_HOME_SCORE_LIMIT = 2000;
    public static final int DEF_HOME_SCORE_MEDIA = 5;
    public static final int MIN_HOME_SCORE_MEDIA = 1;
    public static final int MAX_HOME_SCORE_MEDIA = 50;
    public static final int DEF_HOME_SCORE_TEXT = 1;
    public static final int MIN_HOME_SCORE_TEXT = 1;
    public static final int MAX_HOME_SCORE_TEXT = 20;
    public static final int DEF_VIDEO_DWELL_SEC = 3;
    public static final int MIN_VIDEO_DWELL_SEC = 1;
    public static final int MAX_VIDEO_DWELL_SEC = 15;
    public static final int DEF_VIDEO_START_PCT = 80;
    public static final int MIN_VIDEO_START_PCT = 50;
    public static final int MAX_VIDEO_START_PCT = 100;
    public static final int DEF_ACTIVE_KEEP_PCT = 10;
    public static final int MIN_ACTIVE_KEEP_PCT = 0;
    public static final int MAX_ACTIVE_KEEP_PCT = 50;
    public static final int DEF_GIF_START_PCT = 35;
    public static final int MIN_GIF_START_PCT = 10;
    public static final int MAX_GIF_START_PCT = 100;
    public static final int DEF_VIDEO_TIMEOUT_SEC = 12;
    public static final int MIN_VIDEO_TIMEOUT_SEC = 3;
    public static final int MAX_VIDEO_TIMEOUT_SEC = 30;
    public static final int DEF_VIDEO_RETRIES = 3;
    public static final int MIN_VIDEO_RETRIES = 0;
    public static final int MAX_VIDEO_RETRIES = 5;
    public static final int DEF_GIF_TIMEOUT_SEC = 8;
    public static final int MIN_GIF_TIMEOUT_SEC = 2;
    public static final int MAX_GIF_TIMEOUT_SEC = 30;
    public static final int DEF_GIF_RETRIES = 5;
    public static final int MIN_GIF_RETRIES = 0;
    public static final int MAX_GIF_RETRIES = 5;
    public static final int DEF_TRANSLATE_TIMEOUT_SEC = 8;
    public static final int MIN_TRANSLATE_TIMEOUT_SEC = 4;
    public static final int MAX_TRANSLATE_TIMEOUT_SEC = 15;
    public static final int DEF_TRANSLATE_RETRIES = 5;
    public static final int MIN_TRANSLATE_RETRIES = 0;
    public static final int MAX_TRANSLATE_RETRIES = 5;

    public static final int DEF_OFFLINE_MEDIA_LIMIT = 40;
    public static final int MIN_OFFLINE_MEDIA_LIMIT = 0;
    public static final int MAX_OFFLINE_MEDIA_LIMIT = 200;
    public static final int DEF_OFFLINE_TEXT_LIMIT = 120;
    public static final int MIN_OFFLINE_TEXT_LIMIT = 0;
    public static final int MAX_OFFLINE_TEXT_LIMIT = 500;
    public static final int DEF_OFFLINE_COMMENT_LIMIT = 15;
    public static final int MIN_OFFLINE_COMMENT_LIMIT = 1;
    public static final int MAX_OFFLINE_COMMENT_LIMIT = 200;
    public static final int OFFLINE_ALL_COMMENTS_HARD_MAX = 300;
    public static final int OFFLINE_ACTION_QUEUE_MAX = 50;
    public static final int DEF_OFFLINE_MAX_AGE_DAYS = 7;
    public static final int MIN_OFFLINE_MAX_AGE_DAYS = 1;
    public static final int MAX_OFFLINE_MAX_AGE_DAYS = 30;

    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public boolean isWebMode() { return sp.getBoolean(K_WEB_MODE, false); }
    public void setWebMode(boolean v) { sp.edit().putBoolean(K_WEB_MODE, v).apply(); }

    public boolean probeOnStart() { return sp.getBoolean(K_PROBE_ON_START, true); }
    public void setProbeOnStart(boolean v) { sp.edit().putBoolean(K_PROBE_ON_START, v).apply(); }

    public boolean autoClash() { return sp.getBoolean(K_AUTO_CLASH, false); }
    public void setAutoClash(boolean v) { sp.edit().putBoolean(K_AUTO_CLASH, v).apply(); }

    public String clashPkg() { return sp.getString(K_CLASH_PKG, DEFAULT_CLASH_PKG); }
    public void setClashPkg(String v) { sp.edit().putString(K_CLASH_PKG, v == null ? "" : v.trim()).apply(); }

    public String customUa() { return sp.getString(K_UA, ""); }
    public void setCustomUa(String v) { sp.edit().putString(K_UA, v == null ? "" : v.trim()).apply(); }

    public String userAgent(Context c) {
        String custom = customUa();
        if (!custom.isEmpty()) return custom;
        return defaultUa(c);
    }

    /** Builds a normal mobile Chrome UA from the actual WebView engine version (strips the "; wv" WebView marker). */
    public static String defaultUa(Context c) {
        String ua;
        try {
            ua = WebSettings.getDefaultUserAgent(c);
        } catch (Throwable t) {
            ua = "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";
        }
        if (ua == null || ua.isEmpty()) {
            ua = "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";
        }
        ua = ua.replace("; wv)", ")").replace("; wv;", ";").replace(" Version/4.0", "");
        return ua;
    }

    public Map<String, String> getQueries() {
        Map<String, String> m = new HashMap<>();
        String raw = sp.getString(K_QUERIES, "");
        if (raw == null || raw.isEmpty()) return m;
        try {
            org.json.JSONObject o = new org.json.JSONObject(raw);
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = o.optString(k, "");
                if (!v.isEmpty()) m.put(k, v);
            }
        } catch (Exception ignored) {}
        return m;
    }

    public void putQueries(Map<String, String> map) {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            for (Map.Entry<String, String> e : map.entrySet()) o.put(e.getKey(), e.getValue());
        } catch (Exception ignored) {}
        sp.edit().putString(K_QUERIES, o.toString()).apply();
    }

    public int feedScrollPos() { return sp.getInt(K_SCROLL_POS, 0); }
    public int feedScrollOff() { return sp.getInt(K_SCROLL_OFF, 0); }
    public void saveFeedScroll(int pos, int off) {
        sp.edit().putInt(K_SCROLL_POS, pos).putInt(K_SCROLL_OFF, off).apply();
    }

    /** When true, non-Chinese posts are automatically translated to Simplified Chinese. */
    public boolean autoTranslate() { return sp.getBoolean(K_AUTO_TRANSLATE, true); }
    public void setAutoTranslate(boolean v) { sp.edit().putBoolean(K_AUTO_TRANSLATE, v).apply(); }

    /** When true, tapping X's own bottom-bar Home/Search inside web-reuse tabs returns to XFW's native Home. */
    public boolean tabGuard() { return sp.getBoolean(K_TAB_GUARD, true); }
    public void setTabGuard(boolean v) { sp.edit().putBoolean(K_TAB_GUARD, v).apply(); }

    private int bounded(String key, int def, int min, int max) {
        int v = sp.getInt(key, def);
        return Math.max(min, Math.min(max, v));
    }

    private void putBounded(String key, int v, int min, int max) {
        sp.edit().putInt(key, Math.max(min, Math.min(max, v))).apply();
    }

    public int homeScoreLimit() { return bounded(K_HOME_SCORE_LIMIT, DEF_HOME_SCORE_LIMIT, MIN_HOME_SCORE_LIMIT, MAX_HOME_SCORE_LIMIT); }
    public void setHomeScoreLimit(int v) { putBounded(K_HOME_SCORE_LIMIT, v, MIN_HOME_SCORE_LIMIT, MAX_HOME_SCORE_LIMIT); }

    public int homeScoreMedia() { return Math.max(homeScoreText(), bounded(K_HOME_SCORE_MEDIA, DEF_HOME_SCORE_MEDIA, MIN_HOME_SCORE_MEDIA, MAX_HOME_SCORE_MEDIA)); }
    public void setHomeScoreMedia(int v) { putBounded(K_HOME_SCORE_MEDIA, Math.max(homeScoreText(), v), MIN_HOME_SCORE_MEDIA, MAX_HOME_SCORE_MEDIA); }

    public int homeScoreText() { return bounded(K_HOME_SCORE_TEXT, DEF_HOME_SCORE_TEXT, MIN_HOME_SCORE_TEXT, MAX_HOME_SCORE_TEXT); }
    public void setHomeScoreText(int v) { putBounded(K_HOME_SCORE_TEXT, v, MIN_HOME_SCORE_TEXT, MAX_HOME_SCORE_TEXT); }

    public int videoDwellSeconds() { return bounded(K_VIDEO_DWELL_SEC, DEF_VIDEO_DWELL_SEC, MIN_VIDEO_DWELL_SEC, MAX_VIDEO_DWELL_SEC); }
    public void setVideoDwellSeconds(int v) { putBounded(K_VIDEO_DWELL_SEC, v, MIN_VIDEO_DWELL_SEC, MAX_VIDEO_DWELL_SEC); }

    public int videoStartPercent() { return bounded(K_VIDEO_START_PCT, DEF_VIDEO_START_PCT, MIN_VIDEO_START_PCT, MAX_VIDEO_START_PCT); }
    public void setVideoStartPercent(int v) { putBounded(K_VIDEO_START_PCT, v, MIN_VIDEO_START_PCT, MAX_VIDEO_START_PCT); }

    public int activeKeepPercent() { return bounded(K_ACTIVE_KEEP_PCT, DEF_ACTIVE_KEEP_PCT, MIN_ACTIVE_KEEP_PCT, MAX_ACTIVE_KEEP_PCT); }
    public void setActiveKeepPercent(int v) { putBounded(K_ACTIVE_KEEP_PCT, v, MIN_ACTIVE_KEEP_PCT, MAX_ACTIVE_KEEP_PCT); }

    public int gifStartPercent() { return bounded(K_GIF_START_PCT, DEF_GIF_START_PCT, MIN_GIF_START_PCT, MAX_GIF_START_PCT); }
    public void setGifStartPercent(int v) { putBounded(K_GIF_START_PCT, v, MIN_GIF_START_PCT, MAX_GIF_START_PCT); }

    public int videoTimeoutSeconds() { return bounded(K_VIDEO_TIMEOUT_SEC, DEF_VIDEO_TIMEOUT_SEC, MIN_VIDEO_TIMEOUT_SEC, MAX_VIDEO_TIMEOUT_SEC); }
    public void setVideoTimeoutSeconds(int v) { putBounded(K_VIDEO_TIMEOUT_SEC, v, MIN_VIDEO_TIMEOUT_SEC, MAX_VIDEO_TIMEOUT_SEC); }

    public int videoMaxRetries() { return bounded(K_VIDEO_RETRIES, DEF_VIDEO_RETRIES, MIN_VIDEO_RETRIES, MAX_VIDEO_RETRIES); }
    public void setVideoMaxRetries(int v) { putBounded(K_VIDEO_RETRIES, v, MIN_VIDEO_RETRIES, MAX_VIDEO_RETRIES); }

    public int gifTimeoutSeconds() { return bounded(K_GIF_TIMEOUT_SEC, DEF_GIF_TIMEOUT_SEC, MIN_GIF_TIMEOUT_SEC, MAX_GIF_TIMEOUT_SEC); }
    public void setGifTimeoutSeconds(int v) { putBounded(K_GIF_TIMEOUT_SEC, v, MIN_GIF_TIMEOUT_SEC, MAX_GIF_TIMEOUT_SEC); }

    public int gifMaxRetries() { return bounded(K_GIF_RETRIES, DEF_GIF_RETRIES, MIN_GIF_RETRIES, MAX_GIF_RETRIES); }
    public void setGifMaxRetries(int v) { putBounded(K_GIF_RETRIES, v, MIN_GIF_RETRIES, MAX_GIF_RETRIES); }

    public int translateTimeoutSeconds() { return bounded(K_TRANSLATE_TIMEOUT_SEC, DEF_TRANSLATE_TIMEOUT_SEC, MIN_TRANSLATE_TIMEOUT_SEC, MAX_TRANSLATE_TIMEOUT_SEC); }
    public void setTranslateTimeoutSeconds(int v) { putBounded(K_TRANSLATE_TIMEOUT_SEC, v, MIN_TRANSLATE_TIMEOUT_SEC, MAX_TRANSLATE_TIMEOUT_SEC); }

    public int translateMaxRetries() { return bounded(K_TRANSLATE_RETRIES, DEF_TRANSLATE_RETRIES, MIN_TRANSLATE_RETRIES, MAX_TRANSLATE_RETRIES); }
    public void setTranslateMaxRetries(int v) { putBounded(K_TRANSLATE_RETRIES, v, MIN_TRANSLATE_RETRIES, MAX_TRANSLATE_RETRIES); }

    /** 离线缓存/离线下载（测试功能）：默认关闭，只在独立离线界面访问缓存内容。 */
    public boolean offlineCacheEnabled() { return sp.getBoolean(K_OFFLINE_ENABLED, false); }
    public void setOfflineCacheEnabled(boolean v) { sp.edit().putBoolean(K_OFFLINE_ENABLED, v).apply(); }

    public int offlineMediaLimit() { return bounded(K_OFFLINE_MEDIA_LIMIT, DEF_OFFLINE_MEDIA_LIMIT, MIN_OFFLINE_MEDIA_LIMIT, MAX_OFFLINE_MEDIA_LIMIT); }
    public void setOfflineMediaLimit(int v) { putBounded(K_OFFLINE_MEDIA_LIMIT, v, MIN_OFFLINE_MEDIA_LIMIT, MAX_OFFLINE_MEDIA_LIMIT); }

    public int offlineTextLimit() { return bounded(K_OFFLINE_TEXT_LIMIT, DEF_OFFLINE_TEXT_LIMIT, MIN_OFFLINE_TEXT_LIMIT, MAX_OFFLINE_TEXT_LIMIT); }
    public void setOfflineTextLimit(int v) { putBounded(K_OFFLINE_TEXT_LIMIT, v, MIN_OFFLINE_TEXT_LIMIT, MAX_OFFLINE_TEXT_LIMIT); }

    public boolean offlineKeepComments() { return sp.getBoolean(K_OFFLINE_KEEP_COMMENTS, true); }
    public void setOfflineKeepComments(boolean v) { sp.edit().putBoolean(K_OFFLINE_KEEP_COMMENTS, v).apply(); }

    public int offlineCommentLimit() { return bounded(K_OFFLINE_COMMENT_LIMIT, DEF_OFFLINE_COMMENT_LIMIT, MIN_OFFLINE_COMMENT_LIMIT, MAX_OFFLINE_COMMENT_LIMIT); }
    public void setOfflineCommentLimit(int v) { putBounded(K_OFFLINE_COMMENT_LIMIT, v, MIN_OFFLINE_COMMENT_LIMIT, MAX_OFFLINE_COMMENT_LIMIT); }

    public boolean offlineAllComments() { return sp.getBoolean(K_OFFLINE_ALL_COMMENTS, false); }
    public void setOfflineAllComments(boolean v) { sp.edit().putBoolean(K_OFFLINE_ALL_COMMENTS, v).apply(); }

    public boolean offlineIncludeAuthor() { return sp.getBoolean(K_OFFLINE_INCLUDE_AUTHOR, true); }
    public void setOfflineIncludeAuthor(boolean v) { sp.edit().putBoolean(K_OFFLINE_INCLUDE_AUTHOR, v).apply(); }

    public boolean offlineInteractions() { return sp.getBoolean(K_OFFLINE_INTERACTIONS, false); }
    public void setOfflineInteractions(boolean v) { sp.edit().putBoolean(K_OFFLINE_INTERACTIONS, v).apply(); }

    /** 离线帖子缓存有效期（天）：超过后进入离线界面时自动清理。 */
    public int offlineMaxAgeDays() { return bounded(K_OFFLINE_MAX_AGE_DAYS, DEF_OFFLINE_MAX_AGE_DAYS, MIN_OFFLINE_MAX_AGE_DAYS, MAX_OFFLINE_MAX_AGE_DAYS); }
    public void setOfflineMaxAgeDays(int v) { putBounded(K_OFFLINE_MAX_AGE_DAYS, v, MIN_OFFLINE_MAX_AGE_DAYS, MAX_OFFLINE_MAX_AGE_DAYS); }

    public int forceRefreshToken() { return sp.getInt(K_FORCE_REFRESH, 0); }
    public void requestForceRefresh() { sp.edit().putInt(K_FORCE_REFRESH, forceRefreshToken() + 1).apply(); }

    public void clearTransient() {
        sp.edit().remove(K_QUERIES).remove(K_SCROLL_POS).remove(K_SCROLL_OFF).apply();
    }
}
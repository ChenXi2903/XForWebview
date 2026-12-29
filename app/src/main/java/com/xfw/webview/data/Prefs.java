package com.xfw.webview.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.WebSettings;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Persistent user settings. */
public class Prefs {
    private static final String NAME = "xfw_prefs";
    private static final String K_WEB_MODE = "web_mode";
    private static final String K_WORK_MODE = "work_mode";
    private static final String K_THEME_ACCENT = "theme_accent";
    private static final String K_THEME_BG = "theme_bg";
    private static final String K_DOCK_GLASS = "dock_liquid_glass";
    private static final String K_DOCK_LABELS = "dock_labels";
    private static final String K_FEED_TEXT_SCALE = "feed_text_scale";
    private static final String K_AUTOPLAY_ENABLED = "feed_autoplay_enabled";
    private static final String K_PROBE_ON_START = "probe_on_start";
    private static final String K_AUTO_CLASH = "auto_clash";
    private static final String K_CLASH_PKG = "clash_pkg";
    private static final String K_UA = "custom_ua";
    private static final String K_QUERIES = "query_registry";
    private static final String K_SEARCH_HISTORY = "search_history";
    private static final String K_SCROLL_POS = "feed_scroll_pos";
    private static final String K_SCROLL_OFF = "feed_scroll_off";
    private static final String K_HOME_TIMELINE_TAB = "home_timeline_tab";
    private static final String K_FEED_TABS_MIGRATED = "feed_tabs_migrated_v1";
    private static final String K_OFFLINE_SCROLL_POS = "offline_scroll_pos";
    private static final String K_OFFLINE_SCROLL_OFF = "offline_scroll_off";
    private static final String K_OFFLINE_SCROLL_ANCHOR = "offline_scroll_anchor";
    private static final String K_MANUAL_SCROLL_POS = "manual_scroll_pos";
    private static final String K_MANUAL_SCROLL_OFF = "manual_scroll_off";
    private static final String K_MANUAL_SCROLL_ANCHOR = "manual_scroll_anchor";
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
    private static final String K_OFFLINE_SCORE_LIMIT = "offline_score_limit";
    private static final String K_OFFLINE_KEEP_COMMENTS = "offline_keep_comments";
    private static final String K_OFFLINE_COMMENT_LIMIT = "offline_comment_limit";
    private static final String K_OFFLINE_ALL_COMMENTS = "offline_all_comments";
    private static final String K_OFFLINE_INCLUDE_AUTHOR = "offline_include_author";
    private static final String K_OFFLINE_INTERACTIONS = "offline_interactions";
    private static final String K_OFFLINE_MAX_AGE_DAYS = "offline_max_age_days";
    private static final String K_OFFLINE_AUTO_WIFI = "offline_auto_wifi";
    private static final String K_OFFLINE_AUTO_LEAD_HOURS = "offline_auto_lead_hours";
    private static final String K_OFFLINE_FLOAT_COLLAPSED = "offline_float_collapsed";
    private static final String K_OFFLINE_FLOAT_LOCKED = "offline_float_locked";
    private static final String K_OFFLINE_BALL_TX = "offline_ball_tx";
    private static final String K_OFFLINE_BALL_TY = "offline_ball_ty";
    private static final String K_OFFLINE_PANEL_TX = "offline_panel_tx";
    private static final String K_OFFLINE_PANEL_TY = "offline_panel_ty";
    private static final String K_BACK_TO_TOP_ENABLED = "back_to_top_enabled";
    private static final String K_SELF_SCREEN_NAME = "self_screen_name";

    public static final String DEFAULT_CLASH_PKG = "com.github.kr328.clash";

    public static final int WORK_MODE_NATIVE = 0;
    public static final int WORK_MODE_WEB = 1;
    public static final int WORK_MODE_DEMO = 2;
    public static final int ACCENT_X_BLUE = 0;
    public static final int ACCENT_ICE = 1;
    public static final int ACCENT_VIOLET = 2;
    public static final int ACCENT_ORANGE = 3;
    public static final int ACCENT_GREEN = 4;
    public static final int BG_AMOLED = 0;
    public static final int BG_DEEP_GREY = 1;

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
    public static final int DEF_OFFLINE_SCORE_LIMIT = 420;
    public static final int MIN_OFFLINE_SCORE_LIMIT = 1;
    public static final int MAX_OFFLINE_SCORE_LIMIT = 5000;
    public static final int DEF_OFFLINE_COMMENT_LIMIT = 15;
    public static final int MIN_OFFLINE_COMMENT_LIMIT = 1;
    public static final int MAX_OFFLINE_COMMENT_LIMIT = 200;
    public static final int OFFLINE_ALL_COMMENTS_HARD_MAX = 300;
    public static final int OFFLINE_ACTION_QUEUE_MAX = 50;
    public static final int DEF_OFFLINE_MAX_AGE_DAYS = 7;
    public static final int MIN_OFFLINE_MAX_AGE_DAYS = 1;
    public static final int MAX_OFFLINE_MAX_AGE_DAYS = 30;
    public static final int DEF_OFFLINE_AUTO_LEAD_HOURS = 24;
    public static final int MIN_OFFLINE_AUTO_LEAD_HOURS = 1;
    public static final int MAX_OFFLINE_AUTO_LEAD_HOURS = 24;

    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    /** 工作模式三选一：原生 / 完整 WebView / 演示。旧版本仅保存 web_mode 时自动迁移。 */
    public int workMode() {
        if (sp.contains(K_WORK_MODE)) return bounded(K_WORK_MODE, WORK_MODE_NATIVE, WORK_MODE_NATIVE, WORK_MODE_DEMO);
        return sp.getBoolean(K_WEB_MODE, false) ? WORK_MODE_WEB : WORK_MODE_NATIVE;
    }

    public void setWorkMode(int mode) {
        mode = Math.max(WORK_MODE_NATIVE, Math.min(WORK_MODE_DEMO, mode));
        sp.edit().putInt(K_WORK_MODE, mode).putBoolean(K_WEB_MODE, mode == WORK_MODE_WEB).apply();
    }

    public boolean isWebMode() { return workMode() == WORK_MODE_WEB; }
    public void setWebMode(boolean v) { setWorkMode(v ? WORK_MODE_WEB : WORK_MODE_NATIVE); }
    public boolean isDemoMode() { return workMode() == WORK_MODE_DEMO; }

    /** 主题强调色：0 X 蓝 / 1 冰蓝 / 2 紫雾 / 3 暖橙 / 4 清新浅绿。 */
    public int themeAccent() { return bounded(K_THEME_ACCENT, ACCENT_X_BLUE, ACCENT_X_BLUE, ACCENT_GREEN); }
    public void setThemeAccent(int v) { putBounded(K_THEME_ACCENT, v, ACCENT_X_BLUE, ACCENT_GREEN); }

    /** 底色：0 AMOLED 纯黑 / 1 深灰。 */
    public int themeBg() { return bounded(K_THEME_BG, BG_AMOLED, BG_AMOLED, BG_DEEP_GREY); }
    public void setThemeBg(int v) { putBounded(K_THEME_BG, v, BG_AMOLED, BG_DEEP_GREY); }

    /** Dock 液态玻璃效果：默认开启，可在设置里关闭以换取更轻的性能开销。 */
    public boolean dockGlassEnabled() { return sp.getBoolean(K_DOCK_GLASS, true); }
    public void setDockGlassEnabled(boolean v) { sp.edit().putBoolean(K_DOCK_GLASS, v).apply(); }

    /** Dock 图标下方的文字标签；关闭后只保留 5 个图标并垂直居中。 */
    public boolean dockLabelsEnabled() { return sp.getBoolean(K_DOCK_LABELS, true); }
    public void setDockLabelsEnabled(boolean v) { sp.edit().putBoolean(K_DOCK_LABELS, v).apply(); }

    /** 信息流帖子文字缩放百分比（85–125，步进 5，100 为原始字号）。 */
    public int feedTextScale() { return bounded(K_FEED_TEXT_SCALE, 100, 85, 125); }
    public void setFeedTextScale(int v) { putBounded(K_FEED_TEXT_SCALE, v, 85, 125); }

    /** 信息流视频/GIF 静音自动播放总开关。 */
    public boolean autoplayEnabled() { return sp.getBoolean(K_AUTOPLAY_ENABLED, true); }
    public void setAutoplayEnabled(boolean v) { sp.edit().putBoolean(K_AUTOPLAY_ENABLED, v).apply(); }

    public String themeSignature() { return themeAccent() + ":" + themeBg(); }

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

    /** Thread-safe UA lookup for background downloaders (WebSettings may require the main thread). */
    public static String safeUa(Context c) {
        try {
            String ua = new Prefs(c).userAgent(c);
            if (ua != null && !ua.trim().isEmpty()) return ua.trim();
        } catch (Throwable ignored) {}
        return "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";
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

    /** 主页时间线：0 = 正在关注（HomeLatestTimeline），1 = 向你推荐（HomeTimeline，默认）。 */
    public int homeTimelineTab() { return bounded(K_HOME_TIMELINE_TAB, 1, 0, 1); }
    public void setHomeTimelineTab(int tab) { putBounded(K_HOME_TIMELINE_TAB, tab, 0, 1); }
    public boolean hasHomeTimelineTab() { return sp.contains(K_HOME_TIMELINE_TAB); }
    public boolean feedTabsMigrated() { return sp.getBoolean(K_FEED_TABS_MIGRATED, false); }
    public void setFeedTabsMigrated(boolean v) { sp.edit().putBoolean(K_FEED_TABS_MIGRATED, v).apply(); }

    /** 离线缓存列表滚动位置：锚点帖子 ID + 列表序号 + 偏移，跨进程持久化。 */
    public String offlineScrollAnchor() { return sp.getString(K_OFFLINE_SCROLL_ANCHOR, ""); }
    public int offlineScrollPos() { return sp.getInt(K_OFFLINE_SCROLL_POS, 0); }
    public int offlineScrollOff() { return sp.getInt(K_OFFLINE_SCROLL_OFF, 0); }
    public void saveOfflineScroll(String anchorId, int pos, int off) {
        // Use commit() so the last viewed position survives an immediate process kill.
        sp.edit().putString(K_OFFLINE_SCROLL_ANCHOR, anchorId == null ? "" : anchorId)
                .putInt(K_OFFLINE_SCROLL_POS, Math.max(0, pos))
                .putInt(K_OFFLINE_SCROLL_OFF, off).commit();
    }
    public String manualScrollAnchor() { return sp.getString(K_MANUAL_SCROLL_ANCHOR, ""); }
    public int manualScrollPos() { return sp.getInt(K_MANUAL_SCROLL_POS, 0); }
    public int manualScrollOff() { return sp.getInt(K_MANUAL_SCROLL_OFF, 0); }
    public void saveManualScroll(String anchorId, int pos, int off) {
        sp.edit().putString(K_MANUAL_SCROLL_ANCHOR, anchorId == null ? "" : anchorId)
                .putInt(K_MANUAL_SCROLL_POS, Math.max(0, pos))
                .putInt(K_MANUAL_SCROLL_OFF, off).commit();
    }

    /** When true, non-Chinese posts are automatically translated to Simplified Chinese. */
    public boolean autoTranslate() { return sp.getBoolean(K_AUTO_TRANSLATE, true); }
    public void setAutoTranslate(boolean v) { sp.edit().putBoolean(K_AUTO_TRANSLATE, v).apply(); }

    /** 主页与离线下载界面的悬浮回顶滑块：默认开启。 */
    public boolean backToTopEnabled() { return sp.getBoolean(K_BACK_TO_TOP_ENABLED, true); }
    public void setBackToTopEnabled(boolean v) { sp.edit().putBoolean(K_BACK_TO_TOP_ENABLED, v).apply(); }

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

    /** 离线缓存预算（分）：文本 1 / 图片 2 / 视频 5 / 图片+视频混合 6，与主页缓存同一口径。 */
    public int offlineScoreLimit() { return bounded(K_OFFLINE_SCORE_LIMIT, DEF_OFFLINE_SCORE_LIMIT, MIN_OFFLINE_SCORE_LIMIT, MAX_OFFLINE_SCORE_LIMIT); }
    public void setOfflineScoreLimit(int v) { putBounded(K_OFFLINE_SCORE_LIMIT, v, MIN_OFFLINE_SCORE_LIMIT, MAX_OFFLINE_SCORE_LIMIT); }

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

    /** WiFi 下自动更新离线缓存：默认关闭。 */
    public boolean offlineAutoWifi() { return sp.getBoolean(K_OFFLINE_AUTO_WIFI, false); }
    public void setOfflineAutoWifi(boolean v) { sp.edit().putBoolean(K_OFFLINE_AUTO_WIFI, v).apply(); }

    /** 提前多少小时进入可自动刷新窗口（1–24 小时）。 */
    public int offlineAutoLeadHours() { return bounded(K_OFFLINE_AUTO_LEAD_HOURS, DEF_OFFLINE_AUTO_LEAD_HOURS, MIN_OFFLINE_AUTO_LEAD_HOURS, MAX_OFFLINE_AUTO_LEAD_HOURS); }
    public void setOfflineAutoLeadHours(int v) { putBounded(K_OFFLINE_AUTO_LEAD_HOURS, v, MIN_OFFLINE_AUTO_LEAD_HOURS, MAX_OFFLINE_AUTO_LEAD_HOURS); }

    public boolean offlineFloatCollapsed() { return sp.getBoolean(K_OFFLINE_FLOAT_COLLAPSED, false); }
    public void setOfflineFloatCollapsed(boolean v) { sp.edit().putBoolean(K_OFFLINE_FLOAT_COLLAPSED, v).apply(); }

    public boolean offlineFloatLocked() { return sp.getBoolean(K_OFFLINE_FLOAT_LOCKED, false); }
    public void setOfflineFloatLocked(boolean v) { sp.edit().putBoolean(K_OFFLINE_FLOAT_LOCKED, v).apply(); }

    public int offlineBallTx() { return sp.getInt(K_OFFLINE_BALL_TX, 0); }
    public int offlineBallTy() { return sp.getInt(K_OFFLINE_BALL_TY, 0); }
    public void setOfflineBallTx(int v) { sp.edit().putInt(K_OFFLINE_BALL_TX, v).apply(); }
    public void setOfflineBallTy(int v) { sp.edit().putInt(K_OFFLINE_BALL_TY, v).apply(); }

    public int offlinePanelTx() { return sp.getInt(K_OFFLINE_PANEL_TX, 0); }
    public int offlinePanelTy() { return sp.getInt(K_OFFLINE_PANEL_TY, 0); }
    public void setOfflinePanelTx(int v) { sp.edit().putInt(K_OFFLINE_PANEL_TX, v).apply(); }
    public void setOfflinePanelTy(int v) { sp.edit().putInt(K_OFFLINE_PANEL_TY, v).apply(); }

    public String selfScreenName() { return sp.getString(K_SELF_SCREEN_NAME, ""); }
    public void setSelfScreenName(String v) {
        String s = v == null ? "" : v.trim();
        if (s.startsWith("@")) s = s.substring(1);
        sp.edit().putString(K_SELF_SCREEN_NAME, s).apply();
    }

    public int forceRefreshToken() { return sp.getInt(K_FORCE_REFRESH, 0); }
    public void requestForceRefresh() { sp.edit().putInt(K_FORCE_REFRESH, forceRefreshToken() + 1).apply(); }

    public void clearTransient() {
        sp.edit().remove(K_QUERIES).remove(K_SCROLL_POS).remove(K_SCROLL_OFF)
                .remove(K_SELF_SCREEN_NAME).apply();
    }

    /** 搜索页本地历史（最多 8 条），空搜索不会写入。 */
    public List<String> searchHistory() {
        List<String> out = new ArrayList<>();
        String raw = sp.getString(K_SEARCH_HISTORY, "");
        if (raw == null || raw.isEmpty()) return out;
        for (String part : raw.split("\n")) {
            String q = part.trim();
            if (!q.isEmpty() && !out.contains(q)) out.add(q);
            if (out.size() >= 8) break;
        }
        return out;
    }

    public void addSearchHistory(String q) {
        String v = q == null ? "" : q.replace("\n", " ").trim();
        if (v.isEmpty()) return;
        List<String> list = searchHistory();
        list.remove(v);
        list.add(0, v);
        while (list.size() > 8) list.remove(list.size() - 1);
        sp.edit().putString(K_SEARCH_HISTORY, android.text.TextUtils.join("\n", list)).apply();
    }

    public void clearSearchHistory() {
        sp.edit().remove(K_SEARCH_HISTORY).apply();
    }
}

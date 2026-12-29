package com.xfw.webview.data;

/** 统一的帖子分类与计分口径：主页缓存与离线缓存共用。 */
public final class PostScoring {
    public static final int TYPE_TEXT = 0;
    public static final int TYPE_IMAGE = 1;
    public static final int TYPE_VIDEO = 2;
    public static final int TYPE_MIXED = 3;

    public static final int SCORE_TEXT = 1;
    public static final int SCORE_IMAGE = 2;
    public static final int SCORE_VIDEO = 5;
    public static final int SCORE_MIXED = 6;

    private PostScoring() {}

    public static int typeOf(Tweet t) {
        boolean image = false;
        boolean video = false;
        Tweet cur = t;
        int guard = 0;
        while (cur != null && guard++ < 4) {
            if (cur.media != null) {
                for (Tweet.Media m : cur.media) {
                    if (m == null) continue;
                    String ty = m.type == null ? "" : m.type.trim().toLowerCase();
                    if ("animated_gif".equals(ty)) ty = "gif";
                    if ("video".equals(ty) || "gif".equals(ty)
                            || (!m.videoUrl.isEmpty() && !"photo".equals(ty))) {
                        video = true;
                    } else if ("photo".equals(ty) || !m.url.isEmpty() || !m.thumb.isEmpty()) {
                        image = true;
                    }
                }
            }
            cur = cur.quoted;
        }
        if (image && video) return TYPE_MIXED;
        if (video) return TYPE_VIDEO;
        if (image) return TYPE_IMAGE;
        return TYPE_TEXT;
    }

    public static int scoreOf(Tweet t) {
        if (t == null) return 0;
        switch (typeOf(t)) {
            case TYPE_IMAGE: return SCORE_IMAGE;
            case TYPE_VIDEO: return SCORE_VIDEO;
            case TYPE_MIXED: return SCORE_MIXED;
            default: return SCORE_TEXT;
        }
    }

    public static String label(int type) {
        switch (type) {
            case TYPE_IMAGE: return "图片";
            case TYPE_VIDEO: return "视频";
            case TYPE_MIXED: return "图片+视频混合";
            default: return "文本";
        }
    }
}
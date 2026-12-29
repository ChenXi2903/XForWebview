package com.xfw.webview.data;

import java.util.ArrayList;
import java.util.List;

/**
 * 演示模式内置内容：完全离线、免登录，不写入真实 FeedStore/OfflineStore。
 * 覆盖文字、单图/多图、视频、引用、转推、译文、作者主页与评论回复等原生渲染效果。
 */
public final class DemoContent {
    private DemoContent() {}

    private static String asset(String name) {
        return "asset:///demo/" + name;
    }

    private static Tweet.Media photo(String name) {
        Tweet.Media m = new Tweet.Media();
        m.type = "photo";
        m.url = asset(name);
        m.thumb = m.url;
        return m;
    }

    private static Tweet.Media video() {
        Tweet.Media m = new Tweet.Media();
        m.type = "video";
        m.thumb = asset("demo_video_thumb.jpg");
        m.url = m.thumb;
        m.videoUrl = asset("demo_clip.mp4");
        Tweet.Media.Variant v = new Tweet.Media.Variant();
        v.url = m.videoUrl;
        v.label = "270p 演示";
        v.bitrate = 180_000;
        v.width = 480;
        v.height = 270;
        m.variants.add(v);
        return m;
    }

    private static Tweet basePost(String id, String sn, String name, String avatar, boolean verified,
                                  String text, String createdAt) {
        Tweet t = new Tweet();
        t.id = id;
        t.conversationId = id;
        t.screenName = sn;
        t.name = name;
        t.avatar = asset(avatar);
        t.verified = verified;
        t.text = text;
        t.createdAt = createdAt;
        t.lang = "zh";
        return t;
    }

    private static Tweet chenxi(String id, String text, String createdAt) {
        return basePost(id, "ChenXi_XFW", "晨曦_ChenXi", "demo_avatar_chenxi.jpg", true, text, createdAt);
    }

    private static Tweet lab(String id, String text, String createdAt) {
        return basePost(id, "xfw_lab", "XFW Lab", "demo_avatar_lab.jpg", true, text, createdAt);
    }

    private static Tweet coast(String id, String text, String createdAt) {
        return basePost(id, "coast_line", "海岸线", "demo_avatar_coast.jpg", false, text, createdAt);
    }

    public static List<Tweet> allTweets() {
        List<Tweet> list = new ArrayList<>();

        // 01 双图 + 功能总览
        Tweet t1 = chenxi("demo-001",
                "XFW 1.4.0 视觉演示：圆角帖子卡片、双图布局、偏好强调色和回到顶部滑块都能在演示模式里直接看效果。\n\n#XFW #UI演示",
                "2026-12-25T17:42:00.000Z");
        t1.media.add(photo("demo_aurora.jpg"));
        t1.media.add(photo("demo_ocean.jpg"));
        t1.likeCount = 128; t1.retweetCount = 34; t1.replyCount = 12; t1.bookmarkCount = 52;
        list.add(t1);

        // 02 视频自动播放
        Tweet t2 = lab("demo-002",
                "内置演示动画（已重绘）：只有约 40KB，不联网也能测试自动播放、静音、倍速、画质和全屏查看。停留几秒后会自动静音播放。",
                "2026-12-25T17:28:00.000Z");
        t2.media.add(video());
        t2.likeCount = 76; t2.retweetCount = 18; t2.replyCount = 9; t2.bookmarkCount = 27;
        list.add(t2);

        // 03 引用帖
        Tweet quoted = chenxi("demo-003-q",
                "个人主页预填：点帖子头像进入作者主页时，头像和昵称会先直接带过去，其余资料再慢慢加载。",
                "2026-12-25T16:55:00.000Z");
        quoted.media.add(photo("demo_aurora.jpg"));
        quoted.likeCount = 42; quoted.replyCount = 3; quoted.retweetCount = 7;
        Tweet t3 = coast("demo-003",
                "转发一下这条：现在进入个人主页不会再先看到一整屏占位了，至少头像和名字先顶上来。",
                "2026-12-25T17:05:00.000Z");
        t3.quoted = quoted;
        t3.media.clear();
        t3.media.add(photo("demo_mountain.jpg"));
        t3.likeCount = 53; t3.retweetCount = 11; t3.replyCount = 5; t3.bookmarkCount = 19;
        list.add(t3);

        // 04 长文案 + 单图 + 链接
        Tweet t4 = chenxi("demo-004",
                "设置里现在可以选 X 蓝 / 冰蓝 / 紫雾三套强调色，也能在 AMOLED 纯黑和深灰底色之间切换。\n" +
                        "演示模式入口在「设置 → 工作模式」三选一里，未登录也能直接看，不读写真实账号数据。\n" +
                        "参考链接：https://github.com/xiaxia-motion/xiaxia-design-skill",
                "2026-12-25T16:20:00.000Z");
        t4.media.add(photo("demo_code.jpg"));
        t4.likeCount = 214; t4.retweetCount = 67; t4.replyCount = 21; t4.bookmarkCount = 96;
        list.add(t4);

        // 05 三图宫格
        Tweet t5 = lab("demo-005",
                "三图宫格布局：图片统一 14dp 圆角，只裁外圈圆角，中间保留细缝。点任意一张可进入媒体查看器。",
                "2026-12-25T15:30:00.000Z");
        t5.media.add(photo("demo_ocean.jpg"));
        t5.media.add(photo("demo_mountain.jpg"));
        t5.media.add(photo("demo_aurora.jpg"));
        t5.likeCount = 61; t5.retweetCount = 9; t5.replyCount = 6; t5.bookmarkCount = 23;
        list.add(t5);

        // 06 四图宫格
        Tweet t6 = coast("demo-006",
                "四宫格展示：四张示例图循环复用，控制包体只增加约 200KB。",
                "2026-12-25T14:40:00.000Z");
        t6.media.add(photo("demo_aurora.jpg"));
        t6.media.add(photo("demo_ocean.jpg"));
        t6.media.add(photo("demo_mountain.jpg"));
        t6.media.add(photo("demo_code.jpg"));
        t6.likeCount = 39; t6.retweetCount = 4; t6.replyCount = 3; t6.bookmarkCount = 12;
        list.add(t6);

        // 07 英文原文 + 内置译文
        Tweet t7 = chenxi("demo-007",
                "XFW's native renderer now keeps the profile header alive with the author's avatar and name from the feed card, then progressively fills in bio, counts and posts.",
                "2026-12-25T13:10:00.000Z");
        t7.lang = "en";
        t7.translation = "XFW 的原生渲染器现在会把帖子卡片里的头像和昵称直接带到个人主页资料头，再渐进补全简介、数据和帖子。";
        t7.translationLang = "en";
        t7.showTranslation = true;
        t7.likeCount = 88; t7.retweetCount = 15; t7.replyCount = 8; t7.bookmarkCount = 31;
        list.add(t7);

        // 08 转推样式
        Tweet t8 = coast("demo-008",
                "转推样式演示：顶部显示转推人，正文和操作栏仍属于原帖；点赞、收藏、转发会在本地直接生效。",
                "2026-12-25T11:30:00.000Z");
        t8.retweetedBy = "ChenXi_XFW";
        t8.retweetedByName = "晨曦_ChenXi";
        t8.likeCount = 47; t8.retweetCount = 6; t8.replyCount = 4; t8.bookmarkCount = 14;
        list.add(t8);

        // 09 宽图 + 提示
        Tweet t9 = chenxi("demo-009",
                "演示模式不连接 X 服务、不需要登录，也不会写入你的真实缓存。要退出演示，回到「设置 → 工作模式」点回原生模式即可。",
                "2026-12-25T09:00:00.000Z");
        t9.media.add(photo("demo_banner.jpg"));
        t9.likeCount = 95; t9.retweetCount = 20; t9.replyCount = 10; t9.bookmarkCount = 44;
        list.add(t9);

        return list;
    }

    /** 演示模式「正在关注」标签页：只取晨曦与 XFW Lab 的示例帖。 */
    public static List<Tweet> followingFrom(List<Tweet> all) {
        List<Tweet> out = new ArrayList<>();
        if (all == null) return out;
        for (Tweet t : all) {
            if (t != null && ("ChenXi_XFW".equalsIgnoreCase(t.screenName) || "xfw_lab".equalsIgnoreCase(t.screenName))) {
                out.add(t);
            }
        }
        return out;
    }

    public static List<Tweet> repliesFor(Tweet focal) {
        List<Tweet> out = new ArrayList<>();
        if (focal == null) return out;
        String base = focal.id == null ? "demo" : focal.id;
        String focusSn = focal.screenName == null ? "" : focal.screenName;
        out.add(reply(base + "-r1", "xiaxia_design", "夏夏设计", "demo_avatar_lab.jpg", true,
                "圆角和层次这次统一得很舒服，深灰底色也比纯黑柔和一点。", focusSn, focal.id));
        out.add(reply(base + "-r2", "coast_line", "海岸线", "demo_avatar_coast.jpg", false,
                "演示视频很小但很流畅，自动播放和倍速都能测试到。", focusSn, focal.id));
        out.add(reply(base + "-r3", "ChenXi_XFW", "晨曦_ChenXi", "demo_avatar_chenxi.jpg", true,
                "个人主页标签筛选也加上了，帖子 / 回复 / 媒体可以本地切换。", focusSn, focal.id));
        if (focal.quoted != null) {
            out.add(reply(base + "-r4", focal.quoted.screenName, focal.quoted.name, "demo_avatar_chenxi.jpg",
                    focal.quoted.verified, "原帖也来评论区露个面，引用卡片圆角效果不错。",
                    focusSn, focal.id));
        }
        return out;
    }

    private static Tweet reply(String id, String sn, String name, String avatar, boolean verified,
                               String text, String replyToSn, String replyToId) {
        Tweet t = basePost(id, sn, name, avatar, verified, text, "2026-12-25T17:44:00.000Z");
        t.inReplyToScreenName = replyToSn;
        t.inReplyToTweetId = replyToId;
        t.conversationId = replyToId;
        t.likeCount = 6;
        return t;
    }

    public static Tweet profileFor(String screenName) {
        String sn = screenName == null ? "" : screenName.trim();
        if (sn.startsWith("@")) sn = sn.substring(1);
        if ("xfw_lab".equalsIgnoreCase(sn)) {
            return profile("demo-user-lab", "xfw_lab", "XFW Lab", "demo_avatar_lab.jpg", true,
                    "XFW 功能演示与界面实验账号。这里的一切内容都来自本地示例数据。",
                    "示例实验室", "https://github.com/xiaxia-motion/xiaxia-design-skill", 128, 36, 48, true);
        }
        if ("coast_line".equalsIgnoreCase(sn)) {
            return profile("demo-user-coast", "coast_line", "海岸线", "demo_avatar_coast.jpg", false,
                    "喜欢海、山和好看的圆角。演示模式里的图片都是离线内置素材。",
                    "演示海岸", "", 86, 124, 31, false);
        }
        if ("xiaxia_design".equalsIgnoreCase(sn)) {
            return profile("demo-user-xiaxia", "xiaxia_design", "夏夏设计", "demo_avatar_lab.jpg", true,
                    "设计系统与界面动效示例账号。", "演示设计室", "https://github.com/xiaxia-motion/xiaxia-design-skill",
                    65, 210, 39, true);
        }
        return profile("demo-user-chenxi", "ChenXi_XFW", "晨曦_ChenXi", "demo_avatar_chenxi.jpg", true,
                "XFW（X for WebView）维护者。演示模式不需要登录，也不会写入真实缓存。",
                "示例城市", "https://github.com/ChenXi2903", 214, 1280, 96, true);
    }

    private static Tweet profile(String id, String sn, String name, String avatar, boolean verified,
                                 String bio, String location, String website, int following,
                                 int followers, int tweets, boolean followingState) {
        Tweet u = new Tweet();
        u.isUser = true;
        u.id = id;
        u.screenName = sn;
        u.name = name;
        u.avatar = asset(avatar);
        u.banner = asset("demo_banner.jpg");
        u.verified = verified;
        u.bio = bio;
        u.location = location;
        u.website = website;
        u.followingCount = following;
        u.followersCount = followers;
        u.tweetCount = tweets;
        u.following = followingState;
        u.canDm = true;
        u.createdAt = "2025-06-18T08:00:00.000Z";
        return u;
    }

    public static List<Tweet> tweetsBy(List<Tweet> all, String screenName) {
        List<Tweet> out = new ArrayList<>();
        if (all == null) return out;
        String sn = screenName == null ? "" : screenName.trim();
        if (sn.startsWith("@")) sn = sn.substring(1);
        for (Tweet t : all) {
            if (t == null || t.isUser) continue;
            if (sn.equalsIgnoreCase(t.screenName)) out.add(t);
        }
        if (out.isEmpty()) {
            // 夏夏设计没有主时间线帖子，给一条本地演示帖，保证标签筛选有内容可看。
            Tweet extra = basePost("demo-profile-extra", sn, sn, "demo_avatar_lab.jpg", true,
                    "这是演示主页里的本地示例帖子：可点赞、收藏、转发，也可继续进入详情查看评论区。",
                    "2026-12-25T17:00:00.000Z");
            extra.likeCount = 18; extra.replyCount = 3; extra.retweetCount = 2; extra.bookmarkCount = 7;
            out.add(extra);
        }
        return out;
    }
}

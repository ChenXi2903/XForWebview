package com.xfw.webview.data;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** A normalized post (tweet) shared by the React bridge, disk cache and native UI. */
public class Tweet {
    public String id = "";
    public String text = "";
    public String createdAt = "";
    public String userId = "";
    public String screenName = "";
    public String name = "";
    public String avatar = "";
    public boolean verified = false;
    public List<Media> media = new ArrayList<>();
    public int likeCount = 0;
    public int retweetCount = 0;
    public int replyCount = 0;
    public int bookmarkCount = 0;
    public boolean favorited = false;
    public boolean retweeted = false;
    public boolean bookmarked = false;
    public String inReplyToScreenName = "";
    public String inReplyToTweetId = "";
    public String conversationId = "";
    public String entryId = "";
    public String lang = "";
    // Retweet attribution: the original tweet is stored under its own id; these keep who reposted it.
    public String retweetedBy = "";
    public String retweetedByName = "";
    public boolean isUser = false;
    // Extended profile fields (filled for user results / native profile screen)
    public String banner = "";
    public String bio = "";
    public String location = "";
    public String website = "";
    public int followersCount = 0;
    public int followingCount = 0;
    public int tweetCount = 0;
    public boolean following = false;
    public boolean canDm = false;
    // Translation state (translation/translationLang are persisted in cache; translating is transient)
    public String translation = "";
    public String translationLang = "";
    public boolean showTranslation = true;
    public boolean translating = false;
    public String translationError = "";
    public Tweet quoted = null;

    public static class Media {
        public String type = "photo"; // photo | video | gif
        public String url = "";
        public String thumb = "";
        public String videoUrl = "";
        public List<Variant> variants = new ArrayList<>();

        public static class Variant {
            public String url = "";
            public String label = "";
            public long bitrate = 0;
            public int width = 0;
            public int height = 0;

            public static Variant fromJson(JSONObject o) {
                Variant v = new Variant();
                if (o == null) return v;
                v.url = o.optString("url", "");
                v.label = o.optString("label", "");
                v.bitrate = o.optLong("bitrate", 0);
                v.width = o.optInt("width", 0);
                v.height = o.optInt("height", 0);
                return v;
            }

            public JSONObject toJson() {
                JSONObject o = new JSONObject();
                try {
                    o.put("url", url);
                    o.put("label", label);
                    o.put("bitrate", bitrate);
                    if (width > 0) o.put("width", width);
                    if (height > 0) o.put("height", height);
                } catch (Exception ignored) {}
                return o;
            }
        }

        public static Media fromJson(JSONObject o) {
            Media m = new Media();
            if (o == null) return m;
            m.type = o.optString("type", "photo");
            m.url = o.optString("url", "");
            m.thumb = o.optString("thumb", m.url);
            m.videoUrl = o.optString("videoUrl", "");
            JSONArray va = o.optJSONArray("variants");
            if (va != null) {
                for (int i = 0; i < va.length(); i++) {
                    Variant v = Variant.fromJson(va.optJSONObject(i));
                    if (!v.url.isEmpty()) m.variants.add(v);
                }
            }
            if (m.videoUrl.isEmpty() && !m.variants.isEmpty()) m.videoUrl = m.variants.get(0).url;
            String ty = m.type == null ? "photo" : m.type.trim().toLowerCase();
            if ("animated_gif".equals(ty)) ty = "gif";
            if (!"photo".equals(ty) && !"video".equals(ty) && !"gif".equals(ty)) {
                ty = (!m.videoUrl.isEmpty() || !m.variants.isEmpty()) ? "video" : "photo";
            }
            m.type = ty;
            return m;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("type", type);
                o.put("url", url);
                o.put("thumb", thumb);
                o.put("videoUrl", videoUrl);
                JSONArray va = new JSONArray();
                for (Variant v : variants) va.put(v.toJson());
                o.put("variants", va);
            } catch (Exception ignored) {}
            return o;
        }
    }

    public static Tweet fromJson(JSONObject o) {
        Tweet t = new Tweet();
        if (o == null) return t;
        t.id = o.optString("id", "");
        t.text = o.optString("text", "");
        t.createdAt = o.optString("createdAt", "");
        t.userId = o.optString("userId", "");
        t.screenName = o.optString("screenName", "");
        t.name = o.optString("name", "");
        t.avatar = o.optString("avatar", "");
        t.verified = o.optBoolean("verified", false);
        t.likeCount = o.optInt("likeCount", 0);
        t.retweetCount = o.optInt("retweetCount", 0);
        t.replyCount = o.optInt("replyCount", 0);
        t.bookmarkCount = o.optInt("bookmarkCount", 0);
        t.favorited = o.optBoolean("favorited", false);
        t.retweeted = o.optBoolean("retweeted", false);
        t.bookmarked = o.optBoolean("bookmarked", false);
        t.inReplyToScreenName = o.optString("inReplyToScreenName", "");
        t.inReplyToTweetId = o.optString("inReplyToTweetId", "");
        t.conversationId = o.optString("conversationId", "");
        t.entryId = o.optString("entryId", "");
        t.lang = o.optString("lang", "");
        t.retweetedBy = o.optString("retweetedBy", "");
        t.retweetedByName = o.optString("retweetedByName", "");
        t.isUser = o.optBoolean("isUser", false);
        t.banner = o.optString("banner", "");
        t.bio = o.optString("bio", "");
        t.location = o.optString("location", "");
        t.website = o.optString("website", "");
        t.followersCount = o.optInt("followersCount", 0);
        t.followingCount = o.optInt("followingCount", 0);
        t.tweetCount = o.optInt("tweetCount", 0);
        t.following = o.optBoolean("following", false);
        t.canDm = o.optBoolean("canDm", false);
        t.translation = o.optString("translation", "");
        t.translationLang = o.optString("translationLang", "");
        JSONArray arr = o.optJSONArray("media");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                t.media.add(Media.fromJson(arr.optJSONObject(i)));
            }
        }
        JSONObject q = o.optJSONObject("quoted");
        if (q != null) t.quoted = Tweet.fromJson(q);
        return t;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("text", text);
            o.put("createdAt", createdAt);
            o.put("userId", userId);
            o.put("screenName", screenName);
            o.put("name", name);
            o.put("avatar", avatar);
            o.put("verified", verified);
            JSONArray arr = new JSONArray();
            for (Media m : media) arr.put(m.toJson());
            o.put("media", arr);
            o.put("likeCount", likeCount);
            o.put("retweetCount", retweetCount);
            o.put("replyCount", replyCount);
            o.put("bookmarkCount", bookmarkCount);
            o.put("favorited", favorited);
            o.put("retweeted", retweeted);
            o.put("bookmarked", bookmarked);
            o.put("inReplyToScreenName", inReplyToScreenName);
            o.put("inReplyToTweetId", inReplyToTweetId);
            o.put("conversationId", conversationId);
            o.put("entryId", entryId);
            o.put("lang", lang);
            if (retweetedBy != null && !retweetedBy.isEmpty()) o.put("retweetedBy", retweetedBy);
            if (retweetedByName != null && !retweetedByName.isEmpty()) o.put("retweetedByName", retweetedByName);
            if (isUser) o.put("isUser", true);
            if (banner != null && !banner.isEmpty()) o.put("banner", banner);
            if (bio != null && !bio.isEmpty()) o.put("bio", bio);
            if (location != null && !location.isEmpty()) o.put("location", location);
            if (website != null && !website.isEmpty()) o.put("website", website);
            if (followersCount != 0) o.put("followersCount", followersCount);
            if (followingCount != 0) o.put("followingCount", followingCount);
            if (tweetCount != 0) o.put("tweetCount", tweetCount);
            if (following) o.put("following", true);
            if (canDm) o.put("canDm", true);
            if (translation != null && !translation.isEmpty()) {
                o.put("translation", translation);
                o.put("translationLang", translationLang);
            }
            if (quoted != null) o.put("quoted", quoted.toJson());
        } catch (Exception ignored) {}
        return o;
    }

    public String statusUrl() {
        if (screenName == null || screenName.isEmpty()) return "https://x.com/i/web/status/" + id;
        return "https://x.com/" + screenName + "/status/" + id;
    }

    public boolean hasMedia() {
        return media != null && !media.isEmpty();
    }
}
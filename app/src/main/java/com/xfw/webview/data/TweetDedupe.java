package com.xfw.webview.data;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Shared de-duplication rules for home feed, offline cache and disk caches.
 *
 * Primary key is the tweet id. As a safety net, identical content (same author, timestamp,
 * normalized text, media set and quoted tweet) is also treated as the same post even if X
 * returned it under a different wrapper id. Retweets are canonicalized in the hook to the
 * original tweet id, so this second key mainly protects against malformed/legacy payloads.
 */
public final class TweetDedupe {
    private TweetDedupe() {}

    public static String idKey(Tweet t) {
        if (t == null) return "";
        String id = t.id == null ? "" : t.id.trim();
        return id.isEmpty() ? "" : "id:" + id;
    }

    public static String fingerprintKey(Tweet t) {
        if (t == null || t.isUser) return "";
        String creator = t.createdAt == null ? "" : t.createdAt.trim();
        // Without a timestamp, don't risk merging two distinct posts that happen to share text.
        if (creator.isEmpty()) return "";
        String sn = t.screenName == null ? "" : t.screenName.trim().toLowerCase(Locale.ROOT);
        String text = t.text == null ? "" : t.text.trim().replaceAll("\\s+", " ");
        StringBuilder media = new StringBuilder();
        if (t.media != null) {
            for (Tweet.Media m : t.media) {
                if (m == null) continue;
                media.append('[').append(m.type == null ? "" : m.type)
                        .append('|').append(m.url == null ? "" : m.url)
                        .append('|').append(m.thumb == null ? "" : m.thumb)
                        .append('|').append(m.videoUrl == null ? "" : m.videoUrl).append(']');
            }
        }
        if (text.isEmpty() && media.length() == 0) return "";
        String quoted = t.quoted == null ? "" : (idKey(t.quoted).isEmpty()
                ? fingerprintKey(t.quoted) : idKey(t.quoted));
        String conv = t.conversationId == null ? "" : t.conversationId.trim();
        String reply = t.inReplyToTweetId == null ? "" : t.inReplyToTweetId.trim();
        return "fp:" + sn + "|" + creator + "|" + conv + "|" + reply + "|" + text
                + "|" + media + "|" + quoted;
    }

    public static void mark(Set<String> seen, Tweet t) {
        if (seen == null || t == null) return;
        String id = idKey(t);
        if (!id.isEmpty()) seen.add(id);
        String fp = fingerprintKey(t);
        if (!fp.isEmpty()) seen.add(fp);
    }

    /** Returns true when t duplicates something already in seen; otherwise records its keys. */
    /**
     * Older app versions stored retweets under the outer wrapper id with text like "RT @author: ..."
     * and no retweetedBy marker. New hook payloads canonicalize retweets to the original tweet and
     * set retweetedBy, so these legacy wrappers are dropped during cache migration instead of
     * lingering as duplicates next to the canonical original.
     */
    public static boolean isLegacyRetweetWrapper(Tweet t) {
        if (t == null || t.isUser) return false;
        if (t.retweetedBy != null && !t.retweetedBy.isEmpty()) return false;
        return t.text != null && t.text.startsWith("RT @");
    }

    /** Filters legacy retweet wrappers out of data loaded from old-version disk caches. */
    public static List<Tweet> dropLegacyRetweets(List<Tweet> in) {
        List<Tweet> out = new ArrayList<>();
        if (in == null) return out;
        for (Tweet t : in) {
            if (t == null || isLegacyRetweetWrapper(t)) continue;
            out.add(t);
        }
        return out;
    }

    public static boolean isDuplicate(Set<String> seen, Tweet t) {
        if (t == null) return true;
        String id = idKey(t);
        String fp = fingerprintKey(t);
        if (id.isEmpty() && fp.isEmpty()) return false;
        if (seen == null) return false;
        if (!id.isEmpty() && seen.contains(id)) return true;
        if (!fp.isEmpty() && seen.contains(fp)) return true;
        if (!id.isEmpty()) seen.add(id);
        if (!fp.isEmpty()) seen.add(fp);
        return false;
    }

    public static List<Tweet> dedupe(List<Tweet> in) {
        List<Tweet> out = new ArrayList<>();
        if (in == null) return out;
        Set<String> seen = new HashSet<>();
        for (Tweet t : in) {
            if (t == null) continue;
            if (isDuplicate(seen, t)) continue;
            out.add(t);
        }
        return out;
    }
}

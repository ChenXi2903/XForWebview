package com.xfw.webview.ui;

import android.graphics.Color;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Spannable;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.text.style.URLSpan;
import android.text.util.Linkify;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.recyclerview.widget.RecyclerView;

import com.xfw.webview.R;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;
import com.xfw.webview.util.ThemeManager;
import com.xfw.webview.data.TweetDedupe;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.util.OfflineVideoStore;
import com.xfw.webview.util.TranslationService;
import com.xfw.webview.util.VideoQuality;
import com.xfw.webview.util.XFormat;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Renders tweets as native cards that closely follow X's own dark-theme layout. */
@OptIn(markerClass = UnstableApi.class)
@SuppressWarnings({"UnstableApiUsage"})
public class TweetAdapter extends RecyclerView.Adapter<TweetAdapter.VH> {

    // ---- 外层列表自动播放（GIF 立即循环；视频停留后静音自动播放，阈值可在高级参数中调整） ----
    private static final long AUTO_FAIL_SKIP_MS = 45000L;
    private static final int AUTO_BUFFER_MIN_MS = 4000;
    private static final int AUTO_BUFFER_MAX_MS = 10000;
    private static final int AUTO_PLAYBACK_START_MS = 1200;
    private static final int AUTO_PLAYBACK_REBUFFER_MS = 2000;

    private final Handler autoMain = new Handler(Looper.getMainLooper());
    private RecyclerView attachedRv;
    private final Set<VH> attachedHolders = new LinkedHashSet<>();
    private ExoPlayer autoPlayer;
    private VH autoHolder;
    private MediaSlot autoSlot;
    private TextureView autoTexture;
    private final List<String> autoUrlList = new ArrayList<>();
    private int autoRetryCount = 0;
    private boolean autoFirstFrame = false;
    private boolean autoIsGif = false;
    private long autoLoadStartAt = 0L;
    private String autoActiveKey = "";
    private final Map<String, Long> autoFailedUntil = new HashMap<>();
    private boolean autoPaused = false;
    private VH pendingDwellHolder;
    private MediaSlot pendingDwellSlot;
    private boolean dwellScheduled = false;
    private Prefs prefs;
    private float autoVideoAspect = 0f;

    private final Runnable autoEvaluateRunnable = new Runnable() {
        @Override public void run() { evaluateAutoplay(); }
    };
    private final Runnable autoDwellRunnable = new Runnable() {
        @Override public void run() {
            VH h = pendingDwellHolder;
            MediaSlot sl = pendingDwellSlot;
            pendingDwellHolder = null;
            pendingDwellSlot = null;
            dwellScheduled = false;
            if (autoPaused || h == null || sl == null) return;
            if (attachedRv == null || attachedRv.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) return;
            if (!attachedHolders.contains(h) || !h.autoSlots.contains(sl)
                    || visibleRatio(h) < videoStartRatio()) {
                scheduleEvaluate(200);
                return;
            }
            if (sl.media != null && !isGifMedia(sl.media)) startAutoplay(h, sl);
        }
    };
    private final Runnable autoLoadTimeoutRunnable = new Runnable() {
        @Override public void run() { onAutoLoadTimeout(); }
    };

    private final Player.Listener autoPlayerListener = new Player.Listener() {
        @Override
        public void onRenderedFirstFrame() {
            if (autoSlot == null || autoPlayer == null) return;
            try { if (autoPlayer.getCurrentMediaItem() == null) return; } catch (Throwable ignored) {}
            if (autoFirstFrame) return;
            autoFirstFrame = true;
            autoMain.removeCallbacks(autoLoadTimeoutRunnable);
            LogBus.add("autoplay first frame: " + (autoIsGif ? "GIF" : "video")
                    + " cost=" + (System.currentTimeMillis() - autoLoadStartAt) + "ms"
                    + " retries=" + autoRetryCount + " key=" + autoActiveKey);
        }

        @Override
        public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
            if (autoSlot == null || autoTexture == null) return;
            float w = videoSize.width * Math.max(0.01f, videoSize.pixelWidthHeightRatio);
            float h = videoSize.height;
            if (w <= 0f || h <= 0f) return;
            autoVideoAspect = w / h;
            applyAutoVideoTransform();
        }

        @Override
        public void onPlaybackStateChanged(int state) {
            if (autoSlot == null) return;
            if (state == Player.STATE_ENDED && !autoIsGif) {
                markAutoFailed(autoActiveKey);
                LogBus.add("autoplay video ended: " + autoActiveKey);
                stopAutoplay(true);
            }
        }

        @Override
        public void onPlayerError(@NonNull PlaybackException error) {
            if (autoSlot == null) return;
            LogBus.add("autoplay error: " + error.getErrorCodeName() + " " + error.getMessage());
            String cur = autoUrlList.isEmpty() ? "" : autoUrlList.get(autoRetryCount % autoUrlList.size());
            boolean localFailed = cur.startsWith("file://");
            if (localFailed && autoUrlList.size() > 1 && autoRetryCount < autoUrlList.size() - 1) {
                // Corrupt archived file: rotate to the next remote URL instead of giving up.
                autoFirstFrame = false;
                autoRetryCount++;
                autoMain.removeCallbacks(autoLoadTimeoutRunnable);
                LogBus.add("autoplay offline file failed, retry online: key=" + autoActiveKey);
                reloadAutoMedia();
                return;
            }
            if (!autoFirstFrame) {
                handleAutoFailure("error");
            } else {
                markAutoFailed(autoActiveKey);
                stopAutoplay(true);
            }
        }
    };

    private final RecyclerView.OnScrollListener autoScrollListener = new RecyclerView.OnScrollListener() {
        @Override
        public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
            if (newState != RecyclerView.SCROLL_STATE_IDLE) {
                // 正在播放的视频/GIF 不在滑动过程中被抢占，等滚动停止后再按阈值判断是否切换
                cancelDwell();
            } else {
                scheduleEvaluate(120);
            }
        }
    };

    public interface Listener {
        void onOpen(Tweet t);
        void onLike(Tweet t);
        void onRetweet(Tweet t);
        void onBookmark(Tweet t);
        void onReply(Tweet t);
        void onShare(Tweet t);
        void onMore(Tweet t, View anchor);
        void onMedia(Tweet t, int index);
        void onLink(Tweet t, String url);
        default void onTranslate(Tweet t) {}
        default void onProfile(Tweet t) {}
    }

    private final List<Tweet> items = new ArrayList<>();
    private final Listener listener;
    private boolean bigHeader = false;

    public TweetAdapter(Listener l) {
        this.listener = l;
    }

    public void setItems(List<Tweet> data) {
        stopAutoplay(false);
        cancelDwell();
        items.clear();
        if (data != null) {
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (Tweet t : data) {
                if (t == null) continue;
                if (TweetDedupe.isDuplicate(seen, t)) continue;
                items.add(t);
            }
        }
        notifyDataSetChanged();
        scheduleEvaluate(350);
    }

    public void appendItems(List<Tweet> data) {
        if (data == null || data.isEmpty()) return;
        // Final safety net: never let a duplicate post reach the RecyclerView,
        // even if a caller forgets to de-duplicate overlapping timeline pages.
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Tweet t : items) TweetDedupe.mark(seen, t);
        List<Tweet> added = new ArrayList<>();
        for (Tweet t : data) {
            if (t == null) continue;
            if (TweetDedupe.isDuplicate(seen, t)) continue;
            added.add(t);
        }
        if (added.isEmpty()) return;
        int start = items.size();
        items.addAll(added);
        notifyItemRangeInserted(start, added.size());
        scheduleEvaluate(350);
    }

    public void pauseAutoplay() {
        autoPaused = true;
        cancelDwell();
        autoMain.removeCallbacks(autoEvaluateRunnable);
        stopAutoplay(false);
    }

    public void resumeAutoplay() {
        autoPaused = false;
        scheduleEvaluate(200);
    }

    public List<Tweet> getItems() {
        return items;
    }

    public void setBigHeader(boolean v) { bigHeader = v; }

    public int indexOfId(String id) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).id.equals(id)) return i;
        }
        return -1;
    }

    public void setBigHeaderPosition(int pos) {
        bigHeaderPos = pos;
    }

    private int bigHeaderPos = -1;

    @Override
    public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onAttachedToRecyclerView(recyclerView);
        attachedRv = recyclerView;
        prefs = new Prefs(recyclerView.getContext());
        recyclerView.addOnScrollListener(autoScrollListener);
    }

    @Override
    public void onDetachedFromRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onDetachedFromRecyclerView(recyclerView);
        recyclerView.removeOnScrollListener(autoScrollListener);
        attachedRv = null;
        attachedHolders.clear();
        cancelDwell();
        autoMain.removeCallbacks(autoEvaluateRunnable);
        stopAutoplay(false);
        if (autoPlayer != null) {
            try {
                autoPlayer.removeListener(autoPlayerListener);
                autoPlayer.release();
            } catch (Throwable ignored) {}
            autoPlayer = null;
        }
    }

    @Override
    public void onViewAttachedToWindow(@NonNull VH holder) {
        super.onViewAttachedToWindow(holder);
        attachedHolders.add(holder);
        if (attachedRv != null && attachedRv.getScrollState() == RecyclerView.SCROLL_STATE_IDLE) {
            scheduleEvaluate(150);
        }
    }

    @Override
    public void onViewDetachedFromWindow(@NonNull VH holder) {
        super.onViewDetachedFromWindow(holder);
        attachedHolders.remove(holder);
        if (autoHolder == holder) stopAutoplay(false);
        if (pendingDwellHolder == holder) cancelDwell();
        scheduleEvaluate(150);
    }

    @Override
    public void onViewRecycled(@NonNull VH holder) {
        super.onViewRecycled(holder);
        if (autoHolder == holder) stopAutoplay(false);
        if (pendingDwellHolder == holder) cancelDwell();
        attachedHolders.remove(holder);
        holder.autoSlots.clear();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_tweet, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        if (autoHolder == h) stopAutoplay(false);
        if (pendingDwellHolder == h) cancelDwell();
        Tweet t = items.get(position);
        int accent = ThemeManager.accent(h.itemView.getContext());
        boolean big = bigHeader && position == bigHeaderPos;
        float density = h.itemView.getResources().getDisplayMetrics().density;

        int avatarSize = (int) ((big ? 46 : 40) * density);
        ViewGroup.LayoutParams alp = h.ivAvatar.getLayoutParams();
        if (alp.width != avatarSize) {
            alp.width = avatarSize;
            alp.height = avatarSize;
            h.ivAvatar.setLayoutParams(alp);
        }
        ImageLoader.get(h.itemView.getContext()).load(t.avatar, h.ivAvatar, true);
        View.OnClickListener profileClick = v -> { if (listener != null) listener.onProfile(t); };
        h.ivAvatar.setOnClickListener(profileClick);
        h.tvName.setOnClickListener(profileClick);
        h.tvHandle.setOnClickListener(profileClick);
        h.ivVerified.setOnClickListener(profileClick);

        if (h.tvRetweeted != null) {
            String rb = t.retweetedByName != null && !t.retweetedByName.isEmpty()
                    ? t.retweetedByName
                    : (t.retweetedBy != null ? "@" + t.retweetedBy : "");
            if (!rb.isEmpty()) {
                h.tvRetweeted.setVisibility(View.VISIBLE);
                h.tvRetweeted.setText(rb + " 转推");
            } else {
                h.tvRetweeted.setVisibility(View.GONE);
            }
        }
        String displayName = !t.name.isEmpty() ? t.name : (!t.screenName.isEmpty() ? t.screenName : "X 用户");
        h.tvName.setText(displayName);
        h.ivVerified.setVisibility(t.verified ? View.VISIBLE : View.GONE);
        h.ivVerified.setColorFilter(accent);
        if (t.screenName != null && !t.screenName.isEmpty()) {
            h.tvHandle.setVisibility(View.VISIBLE);
            h.tvHandle.setText("@" + t.screenName);
        } else {
            h.tvHandle.setVisibility(View.GONE);
        }
        h.tvTime.setText(XFormat.shortTime(t.createdAt));
        if (t.inReplyToScreenName != null && !t.inReplyToScreenName.isEmpty()) {
            h.tvReplyTo.setVisibility(View.VISIBLE);
            h.tvReplyTo.setText("回复 @" + t.inReplyToScreenName);
        } else {
            h.tvReplyTo.setVisibility(View.GONE);
        }

        h.tvText.setTextSize(scaledSp(big ? 17f : 15f));
        setLinkedText(h.tvText, t.text, t);

        // Translation block (below original text, X-style)
        TranslationService.get(h.itemView.getContext()).attachCached(t);
        if (t.translation != null && !t.translation.isEmpty()) {
            String langName = TranslationService.langLabel(t.translationLang);
            if (t.showTranslation) {
                h.tvTranslation.setVisibility(View.VISIBLE);
                h.tvTranslation.setTextSize(scaledSp(big ? 16f : 15f));
                h.tvTranslation.setText(t.translation);
                h.tvTranslationMeta.setVisibility(View.VISIBLE);
                h.tvTranslationMeta.setText("翻译自 " + (langName.isEmpty() ? "原文" : langName) + " · 点按显示原文");
            } else {
                h.tvTranslation.setVisibility(View.GONE);
                h.tvTranslationMeta.setVisibility(View.VISIBLE);
                h.tvTranslationMeta.setText("查看翻译" + (langName.isEmpty() ? "" : "（" + langName + "）"));
            }
        } else if (t.translating) {
            h.tvTranslation.setVisibility(View.GONE);
            h.tvTranslationMeta.setVisibility(View.VISIBLE);
            h.tvTranslationMeta.setText("正在翻译…");
        } else if (t.translationError != null && !t.translationError.isEmpty()) {
            h.tvTranslation.setVisibility(View.GONE);
            h.tvTranslationMeta.setVisibility(View.VISIBLE);
            h.tvTranslationMeta.setText("翻译失败，点按重试");
        } else {
            h.tvTranslation.setVisibility(View.GONE);
            h.tvTranslationMeta.setVisibility(View.GONE);
        }

        // Quoted tweet
        if (t.quoted != null) {
            Tweet q = t.quoted;
            h.quotedBox.setVisibility(View.VISIBLE);
            ImageLoader.get(h.itemView.getContext()).load(q.avatar, h.ivQuotedAvatar, true);
            h.tvQuotedName.setText(!q.name.isEmpty() ? q.name : (!q.screenName.isEmpty() ? q.screenName : "X 用户"));
            h.ivQuotedVerified.setVisibility(q.verified ? View.VISIBLE : View.GONE);
            h.ivQuotedVerified.setColorFilter(accent);
            if (q.screenName != null && !q.screenName.isEmpty()) {
                h.tvQuotedHandle.setVisibility(View.VISIBLE);
                h.tvQuotedHandle.setText("@" + q.screenName);
            } else {
                h.tvQuotedHandle.setVisibility(View.GONE);
            }
            h.tvQuotedText.setTextSize(scaledSp(14f));
            setLinkedText(h.tvQuotedText, q.text, q);
            bindMedia(h.itemView.getContext(), h.quotedMediaContainer, q, true, 0, null);
            View.OnClickListener quotedProfileClick = v -> { if (listener != null) listener.onProfile(q); };
            h.ivQuotedAvatar.setOnClickListener(quotedProfileClick);
            h.tvQuotedName.setOnClickListener(quotedProfileClick);
            h.tvQuotedHandle.setOnClickListener(quotedProfileClick);
            h.quotedBox.setOnClickListener(v -> { if (listener != null) listener.onOpen(q); });
        } else {
            h.quotedBox.setVisibility(View.GONE);
            h.quotedMediaContainer.removeAllViews();
        }

        bindMedia(h.itemView.getContext(), h.mediaContainer, t, false, big ? 1 : 0, h);

        // Actions
        String rc = XFormat.count(t.replyCount);
        h.tvReplyCount.setText(rc.isEmpty() ? "0" : rc);
        h.tvRetweetCount.setText(XFormat.count(t.retweetCount));
        h.tvLikeCount.setText(XFormat.count(t.likeCount));
        h.tvBookmarkCount.setText(XFormat.count(t.bookmarkCount));

        int dim = 0xFF71767B;
        h.ivRetweet.setImageResource(R.drawable.ic_retweet);
        h.ivRetweet.setColorFilter(t.retweeted ? 0xFF00BA7C : dim);
        h.tvRetweetCount.setTextColor(t.retweeted ? 0xFF00BA7C : dim);

        h.ivLike.setImageResource(t.favorited ? R.drawable.ic_heart_filled : R.drawable.ic_heart);
        h.ivLike.setColorFilter(t.favorited ? 0xFFF91880 : dim);
        h.tvLikeCount.setTextColor(t.favorited ? 0xFFF91880 : dim);

        h.ivBookmark.setImageResource(t.bookmarked ? R.drawable.ic_bookmark_filled : R.drawable.ic_bookmark);
        h.ivBookmark.setColorFilter(t.bookmarked ? accent : dim);

        h.ivReply.setColorFilter(dim);
        h.ivShare.setColorFilter(dim);
        if (h.actionRow != null) h.actionRow.setVisibility(t.isUser ? View.GONE : View.VISIBLE);

        h.itemView.setOnClickListener(v -> { if (listener != null) listener.onOpen(t); });
        h.tvText.setOnClickListener(v -> { if (listener != null) listener.onOpen(t); });
        h.tvTranslation.setOnClickListener(v -> { if (listener != null) listener.onOpen(t); });
        h.tvTranslationMeta.setOnClickListener(v -> {
            if (t.translation != null && !t.translation.isEmpty()) {
                t.showTranslation = !t.showTranslation;
                int p = h.getBindingAdapterPosition();
                if (p != RecyclerView.NO_POSITION) notifyItemChanged(p);
            } else if (listener != null) {
                // Tapping while auto-translation is running escalates to the manual fast lane.
                listener.onTranslate(t);
            }
        });
        h.itemReply.setOnClickListener(v -> { if (listener != null) listener.onReply(t); });
        h.itemRetweet.setOnClickListener(v -> { if (listener != null) listener.onRetweet(t); });
        h.itemLike.setOnClickListener(v -> {
            bounce(h.ivLike);
            if (listener != null) listener.onLike(t);
        });
        h.itemBookmark.setOnClickListener(v -> {
            bounce(h.ivBookmark);
            if (listener != null) listener.onBookmark(t);
        });
        h.itemShare.setOnClickListener(v -> { if (listener != null) listener.onShare(t); });
        h.btnMore.setOnClickListener(v -> { if (listener != null) listener.onMore(t, v); });
        if (attachedRv != null && attachedRv.getScrollState() == RecyclerView.SCROLL_STATE_IDLE) {
            scheduleEvaluate(220);
        }
    }

    private static void bounce(View v) {
        if (v == null) return;
        v.animate().cancel();
        v.animate().scaleX(1.22f).scaleY(1.22f).setDuration(90)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(130)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(1.4f)).start())
                .start();
    }

    private void setLinkedText(TextView tv, String text, Tweet owner) {
        tv.setText(text == null ? "" : text);
        try {
            Linkify.addLinks(tv, Linkify.WEB_URLS);
            CharSequence cs = tv.getText();
            if (cs instanceof Spannable) {
                Spannable sp = (Spannable) cs;
                int linkColor = ThemeManager.accent(tv.getContext());
                URLSpan[] spans = sp.getSpans(0, sp.length(), URLSpan.class);
                for (URLSpan s : spans) {
                    String url = s.getURL();
                    int st = sp.getSpanStart(s), en = sp.getSpanEnd(s), fl = sp.getSpanFlags(s);
                    sp.removeSpan(s);
                    sp.setSpan(new InternalLinkSpan(url, owner, linkColor), st, en, fl);
                }
            }
        } catch (Throwable ignored) {}
    }

    private class InternalLinkSpan extends ClickableSpan {
        private final String url;
        private final Tweet owner;
        private final int color;

        InternalLinkSpan(String url, Tweet owner, int color) {
            this.url = url;
            this.owner = owner;
            this.color = color;
        }

        @Override
        public void onClick(@NonNull View widget) {
            if (listener != null) listener.onLink(owner, url);
        }

        @Override
        public void updateDrawState(@NonNull TextPaint ds) {
            super.updateDrawState(ds);
            ds.setColor(color);
            ds.setUnderlineText(false);
        }
    }

    private void bindMedia(android.content.Context ctx, FrameLayout container, Tweet t, boolean compact,
                           int bigMode, VH autoHolder) {
        container.removeAllViews();
        if (autoHolder != null) autoHolder.autoSlots.clear();
        List<Tweet.Media> list = t.media;
        if (list == null || list.isEmpty()) {
            container.setVisibility(View.GONE);
            return;
        }
        container.setVisibility(View.VISIBLE);
        float d = ctx.getResources().getDisplayMetrics().density;
        int n = Math.min(list.size(), 4);
        int gap = (int) (2 * d);
        boolean multi = n > 1;
        if (multi) {
            // 多图：只裁外圈 14dp 圆角，中间保留 2dp 细缝。
            container.setBackgroundResource(R.drawable.bg_round14);
            container.setClipToOutline(true);
        } else {
            container.setBackground(null);
            container.setClipToOutline(false);
        }
        if (n == 1) {
            int h = (int) ((compact ? 120 : (bigMode == 1 ? 240 : 200)) * d);
            container.addView(mediaView(ctx, list.get(0), ViewGroup.LayoutParams.MATCH_PARENT, h, t, 0, autoHolder, true));
        } else if (n == 2) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            int h = (int) ((compact ? 100 : 150) * d);
            for (int i = 0; i < 2; i++) {
                View v = mediaView(ctx, list.get(i), 0, h, t, i, autoHolder, false);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, h, 1f);
                if (i == 1) lp.leftMargin = gap;
                row.addView(v, lp);
            }
            container.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else if (n == 3) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            int total = (int) ((compact ? 120 : 210) * d);
            View left = mediaView(ctx, list.get(0), 0, total, t, 0, autoHolder, false);
            row.addView(left, new LinearLayout.LayoutParams(0, total, 1f));
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            int each = (total - gap) / 2;
            View r1 = mediaView(ctx, list.get(1), 0, each, t, 1, autoHolder, false);
            LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, each);
            l1.leftMargin = gap;
            col.addView(r1, l1);
            View r2 = mediaView(ctx, list.get(2), 0, each, t, 2, autoHolder, false);
            LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, each);
            l2.leftMargin = gap;
            l2.topMargin = gap;
            col.addView(r2, l2);
            row.addView(col, new LinearLayout.LayoutParams(0, total, 1f));
            container.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            int each = (int) ((compact ? 90 : 128) * d);
            for (int rowIdx = 0; rowIdx < 2; rowIdx++) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int colIdx = 0; colIdx < 2; colIdx++) {
                    int idx = rowIdx * 2 + colIdx;
                    View v = mediaView(ctx, list.get(idx), 0, each, t, idx, autoHolder, false);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, each, 1f);
                    if (colIdx == 1) lp.leftMargin = gap;
                    if (rowIdx == 1) lp.topMargin = gap;
                    row.addView(v, lp);
                }
                col.addView(row);
            }
            container.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private View mediaView(android.content.Context ctx, Tweet.Media m, int width, int height,
                           Tweet owner, int index, VH autoHolder, boolean rounded) {
        FrameLayout frame = new FrameLayout(ctx);
        float d = ctx.getResources().getDisplayMetrics().density;
        if (rounded) {
            frame.setBackgroundResource(R.drawable.bg_round14);
            frame.setClipToOutline(true);
        }
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(ThemeManager.surfaceHigh(ctx));
        frame.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        String url = m.thumb != null && !m.thumb.isEmpty() ? m.thumb : m.url;
        ImageLoader.get(ctx).load(url, iv, false);
        if (isPlayableType(m.type)) {
            ImageView play = new ImageView(ctx);
            play.setImageResource(R.drawable.ic_play);
            play.setColorFilter(Color.WHITE);
            play.setBackgroundResource(R.drawable.bg_circle_translucent);
            int sz = (int) (44 * d);
            int pad = (int) (10 * d);
            play.setPadding(pad, pad, pad, pad);
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(sz, sz, Gravity.CENTER);
            frame.addView(play, plp);

            // 视频 / GIF 角标胶囊
            TextView badge = new TextView(ctx);
            badge.setText(isGifMedia(m) ? "GIF" : "视频");
            badge.setTextSize(10f);
            badge.setTextColor(Color.WHITE);
            badge.setBackgroundResource(R.drawable.bg_speed_badge);
            int hpad = (int) (6 * d), vpad = (int) (2 * d);
            badge.setPadding(hpad, vpad, hpad, vpad);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.START);
            blp.leftMargin = (int) (7 * d);
            blp.bottomMargin = (int) (7 * d);
            frame.addView(badge, blp);

            if (autoHolder != null && !resolveAutoUrls(m).isEmpty()) {
                MediaSlot slot = new MediaSlot();
                slot.frame = frame;
                slot.thumb = iv;
                slot.playIcon = play;
                slot.media = m;
                slot.owner = owner;
                slot.index = index;
                autoHolder.autoSlots.add(slot);
            }
        }
        frame.setOnClickListener(v -> { if (listener != null) listener.onMedia(owner, index); });
        return frame;
    }

    private static boolean isPlayableType(String type) {
        if (type == null) return false;
        return "video".equalsIgnoreCase(type) || "gif".equalsIgnoreCase(type)
                || "animated_gif".equalsIgnoreCase(type);
    }

    private static boolean isGifMedia(Tweet.Media m) {
        if (m == null || m.type == null) return false;
        return "gif".equalsIgnoreCase(m.type) || "animated_gif".equalsIgnoreCase(m.type);
    }

    /** 预览优先选择 720p 左右的高质量变体，避免低码率糊片；失败重试时再轮换其他地址。 */
    private static long previewQualityRank(Tweet.Media.Variant v) {
        if (v == null) return 0L;
        int height = VideoQuality.effectiveHeight(v);
        if (height >= 360 && height <= 720) return 1_000_000L + height;
        if (height > 720) return 500_000L + height;
        if (height > 0) return 250_000L + height;
        return v.bitrate > 0 ? Math.min(200_000L, v.bitrate / 10) : 0L;
    }

    /** 预览优先选择 720p 左右的高质量变体，避免低码率糊片；失败重试时再轮换其他地址。 */
    private static List<String> resolveAutoUrls(Tweet.Media m) {
        List<String> urls = new ArrayList<>();
        if (m == null) return urls;
        List<Tweet.Media.Variant> vs = new ArrayList<>();
        if (m.variants != null) {
            for (Tweet.Media.Variant v : m.variants) {
                if (v != null && v.url != null && !v.url.isEmpty()) vs.add(v);
            }
        }
        Collections.sort(vs, (a, b) -> Long.compare(previewQualityRank(b), previewQualityRank(a)));
        for (Tweet.Media.Variant v : vs) {
            if (!urls.contains(v.url)) urls.add(v.url);
        }
        if (m.videoUrl != null && !m.videoUrl.isEmpty() && !urls.contains(m.videoUrl)) {
            urls.add(m.videoUrl);
        }
        return urls;
    }

    // ---------------- Autoplay engine ----------------

    private Prefs prefs() {
        if (prefs == null && attachedRv != null) prefs = new Prefs(attachedRv.getContext());
        return prefs;
    }

    /** 信息流文字字号缩放（85%–125%，在设置 → 内容与播放里调节）。 */
    private float scaledSp(float baseSp) {
        Prefs p = prefs();
        int pct = p == null ? 100 : p.feedTextScale();
        return baseSp * pct / 100f;
    }

    private float videoStartRatio() {
        Prefs p = prefs();
        return (p == null ? Prefs.DEF_VIDEO_START_PCT : p.videoStartPercent()) / 100f;
    }

    private float gifStartRatio() {
        Prefs p = prefs();
        return (p == null ? Prefs.DEF_GIF_START_PCT : p.gifStartPercent()) / 100f;
    }

    private float activeKeepRatio() {
        Prefs p = prefs();
        return (p == null ? Prefs.DEF_ACTIVE_KEEP_PCT : p.activeKeepPercent()) / 100f;
    }

    private long videoDwellMs() {
        Prefs p = prefs();
        return (p == null ? Prefs.DEF_VIDEO_DWELL_SEC : p.videoDwellSeconds()) * 1000L;
    }

    private long autoFirstFrameTimeoutMs() {
        Prefs p = prefs();
        int sec = autoIsGif
                ? (p == null ? Prefs.DEF_GIF_TIMEOUT_SEC : p.gifTimeoutSeconds())
                : (p == null ? Prefs.DEF_VIDEO_TIMEOUT_SEC : p.videoTimeoutSeconds());
        return sec * 1000L;
    }

    private int autoMaxRetries() {
        Prefs p = prefs();
        if (autoIsGif) return p == null ? Prefs.DEF_GIF_RETRIES : p.gifMaxRetries();
        return p == null ? Prefs.DEF_VIDEO_RETRIES : p.videoMaxRetries();
    }

    private void applyAutoVideoTransform() {
        if (autoTexture == null || autoSlot == null || autoSlot.frame == null || autoVideoAspect <= 0f) return;
        int fw = autoSlot.frame.getWidth();
        int fh = autoSlot.frame.getHeight();
        if (fw <= 0 || fh <= 0) {
            autoSlot.frame.post(this::applyAutoVideoTransform);
            return;
        }
        float frameAspect = fw / (float) fh;
        float sx = 1f, sy = 1f;
        // 等比例居中裁切（与封面 CENTER_CROP 一致），避免 TextureView 被拉伸导致比例失调。
        if (autoVideoAspect > frameAspect) sx = autoVideoAspect / frameAspect;
        else if (autoVideoAspect < frameAspect) sy = frameAspect / autoVideoAspect;
        Matrix m = new Matrix();
        m.setScale(sx, sy, fw / 2f, fh / 2f);
        autoTexture.setTransform(m);
    }

    private void scheduleEvaluate(long delayMs) {
        if (autoPaused || attachedRv == null) return;
        autoMain.removeCallbacks(autoEvaluateRunnable);
        autoMain.postDelayed(autoEvaluateRunnable, delayMs);
    }

    private void cancelDwell() {
        pendingDwellHolder = null;
        pendingDwellSlot = null;
        dwellScheduled = false;
        autoMain.removeCallbacks(autoDwellRunnable);
    }

    private float visibleRatio(VH h) {
        if (attachedRv == null || h == null) return 0f;
        View v = h.itemView;
        if (v.getParent() == null) return 0f;
        int top = Math.max(v.getTop(), attachedRv.getPaddingTop());
        int bottom = Math.min(v.getBottom(), attachedRv.getHeight() - attachedRv.getPaddingBottom());
        int visible = bottom - top;
        int total = Math.max(1, v.getHeight());
        return Math.max(0f, Math.min(1f, (float) visible / total));
    }

    private static class Candidate {
        VH holder;
        MediaSlot slot;
    }

    private Candidate findCandidate(boolean wantGif) {
        Candidate best = null;
        float bestRatio = 0f;
        int bestPos = Integer.MAX_VALUE;
        float minRatio = wantGif ? gifStartRatio() : videoStartRatio();
        for (VH h : attachedHolders) {
            if (h == null || h.itemView.getParent() == null) continue;
            float r = visibleRatio(h);
            if (r < minRatio) continue;
            int pos = h.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION) pos = Integer.MAX_VALUE;
            for (MediaSlot sl : h.autoSlots) {
                if (sl == null || sl.media == null || sl.frame == null) continue;
                if (sl.frame.getParent() == null) continue;
                if (isGifMedia(sl.media) != wantGif) continue;
                if (isAutoFailedRecently(sl.key())) continue;
                if (best == null || r > bestRatio + 0.0001f
                        || (Math.abs(r - bestRatio) <= 0.0001f && pos < bestPos)) {
                    best = new Candidate();
                    best.holder = h;
                    best.slot = sl;
                    bestRatio = r;
                    bestPos = pos;
                }
            }
        }
        return best;
    }

    private void markAutoFailed(String key) {
        if (key == null || key.isEmpty()) return;
        long now = System.currentTimeMillis();
        autoFailedUntil.keySet().removeIf(k -> {
            Long until = autoFailedUntil.get(k);
            return until == null || until <= now;
        });
        autoFailedUntil.put(key, now + AUTO_FAIL_SKIP_MS);
        if (autoFailedUntil.size() > 80) {
            java.util.Iterator<Map.Entry<String, Long>> it = autoFailedUntil.entrySet().iterator();
            while (it.hasNext() && autoFailedUntil.size() > 60) { it.next(); it.remove(); }
        }
    }

    private boolean isAutoFailedRecently(String key) {
        if (key == null || key.isEmpty()) return false;
        Long until = autoFailedUntil.get(key);
        if (until == null) return false;
        if (until <= System.currentTimeMillis()) {
            autoFailedUntil.remove(key);
            return false;
        }
        return true;
    }

    private void evaluateAutoplay() {
        if (autoPaused || attachedRv == null) return;
        if (attachedRv.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) return;
        Prefs p = prefs();
        if (p != null && !p.autoplayEnabled()) {
            cancelDwell();
            if (autoSlot != null) stopAutoplay(false);
            return;
        }

        if (autoSlot != null) {
            boolean attached = autoHolder != null
                    && attachedHolders.contains(autoHolder)
                    && autoHolder.itemView.getParent() != null;
            float activeRatio = attached ? visibleRatio(autoHolder) : 0f;
            boolean activeVisible = attached && activeRatio > activeKeepRatio();
            if (activeVisible) {
                if (!autoIsGif) {
                    // 两个视频之间严格保持第一个被唤醒的视频；只有 GIF（始终加载）可以优先切入
                    Candidate gif = findCandidate(true);
                    if (gif != null && gif.slot != autoSlot) {
                        LogBus.add("autoplay switch video->GIF: activeRatio="
                                + String.format(java.util.Locale.US, "%.2f", activeRatio)
                                + " gifKey=" + gif.slot.key());
                        cancelDwell();
                        startAutoplay(gif.holder, gif.slot);
                    }
                }
                return;
            }
            LogBus.add("autoplay release active: ratio="
                    + String.format(java.util.Locale.US, "%.2f", activeRatio)
                    + " key=" + autoActiveKey);
            stopAutoplay(false);
        }

        Candidate gif = findCandidate(true);
        if (gif != null) {
            cancelDwell();
            startAutoplay(gif.holder, gif.slot);
            return;
        }
        Candidate video = findCandidate(false);
        if (video != null) {
            if (pendingDwellHolder == video.holder && pendingDwellSlot == video.slot && dwellScheduled) {
                return;
            }
            cancelDwell();
            pendingDwellHolder = video.holder;
            pendingDwellSlot = video.slot;
            dwellScheduled = true;
            long dwellMs = videoDwellMs();
            LogBus.add("autoplay video dwell start (" + (dwellMs / 1000L) + "s): key=" + video.slot.key());
            autoMain.postDelayed(autoDwellRunnable, dwellMs);
            return;
        }
        cancelDwell();
    }

    private void ensureAutoPlayer() {
        if (autoPlayer != null || attachedRv == null) return;
        prefs = new Prefs(attachedRv.getContext());
        android.content.Context ctx = attachedRv.getContext().getApplicationContext();
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(Prefs.defaultUa(ctx))
                .setConnectTimeoutMs(8000)
                .setReadTimeoutMs(12000)
                .setAllowCrossProtocolRedirects(true);
        DefaultLoadControl load = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(AUTO_BUFFER_MIN_MS, AUTO_BUFFER_MAX_MS,
                        AUTO_PLAYBACK_START_MS, AUTO_PLAYBACK_REBUFFER_MS)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        autoPlayer = new ExoPlayer.Builder(ctx)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(ctx, http)))
                .setLoadControl(load)
                .build();
        autoPlayer.setVolume(0f);
        autoPlayer.addListener(autoPlayerListener);
    }

    private void startAutoplay(VH holder, MediaSlot slot) {
        if (autoPaused || holder == null || slot == null || slot.media == null) return;
        Prefs p = prefs();
        if (p != null && !p.autoplayEnabled()) return;
        String key = slot.key();
        if (isAutoFailedRecently(key)) return;
        if (autoSlot == slot && autoHolder == holder && autoTexture != null) return;
        stopAutoplay(false);
        ensureAutoPlayer();
        if (autoPlayer == null) return;
        List<String> urls = resolveAutoUrls(slot.media);
        File cached = OfflineVideoStore.findCached(holder.itemView.getContext(), slot.media);
        if (cached != null) {
            String localUri = Uri.fromFile(cached).toString();
            urls.remove(localUri);
            urls.add(0, localUri); // keep remote URLs after it for online fallback
        }
        if (urls.isEmpty()) return;
        autoHolder = holder;
        autoSlot = slot;
        autoActiveKey = key;
        autoIsGif = isGifMedia(slot.media);
        autoRetryCount = 0;
        autoFirstFrame = false;
        autoVideoAspect = 0f;
        autoUrlList.clear();
        autoUrlList.addAll(urls);
        autoTexture = new TextureView(holder.itemView.getContext());
        autoTexture.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        slot.frame.addView(autoTexture);
        autoTexture.setTransform(new Matrix());
        slot.playIcon.setVisibility(View.GONE);
        autoPlayer.setVideoTextureView(autoTexture);
        LogBus.add("autoplay start " + (autoIsGif ? "GIF" : "video") + " (muted): key=" + key
                + " urls=" + autoUrlList.size());
        reloadAutoMedia();
    }

    private void reloadAutoMedia() {
        if (autoSlot == null || autoUrlList.isEmpty()) return;
        ensureAutoPlayer();
        if (autoPlayer == null) return;
        autoFirstFrame = false;
        autoLoadStartAt = System.currentTimeMillis();
        autoMain.removeCallbacks(autoLoadTimeoutRunnable);
        autoMain.postDelayed(autoLoadTimeoutRunnable, autoFirstFrameTimeoutMs());
        String url = autoUrlList.get(autoRetryCount % autoUrlList.size());
        try {
            autoPlayer.stop();
            autoPlayer.clearMediaItems();
            autoPlayer.setVideoTextureView(autoTexture);
            autoPlayer.setRepeatMode(autoIsGif ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
            autoPlayer.setVolume(0f);
            autoPlayer.setPlaybackSpeed(1f);
            autoPlayer.setMediaItem(MediaItem.fromUri(Uri.parse(url)));
            autoPlayer.prepare();
            autoPlayer.play();
        } catch (Throwable t) {
            LogBus.add("autoplay load error: " + t);
            autoMain.removeCallbacks(autoLoadTimeoutRunnable);
            handleAutoFailure("exception");
        }
    }

    private void onAutoLoadTimeout() {
        if (autoSlot == null || autoFirstFrame) return;
        LogBus.add("autoplay first-frame timeout: " + (autoIsGif ? "GIF" : "video")
                + " after " + (autoFirstFrameTimeoutMs() / 1000L) + "s retries=" + autoRetryCount
                + " key=" + autoActiveKey);
        handleAutoFailure("timeout");
    }

    private void handleAutoFailure(String reason) {
        if (autoSlot == null || autoFirstFrame) return;
        int max = autoMaxRetries();
        if (autoRetryCount >= max) {
            LogBus.add("autoplay give up after " + autoRetryCount + " retries (" + reason
                    + "): key=" + autoActiveKey);
            markAutoFailed(autoActiveKey);
            stopAutoplay(true);
            return;
        }
        autoRetryCount++;
        LogBus.add("autoplay retry " + autoRetryCount + "/" + max
                + " (" + reason + "): key=" + autoActiveKey);
        reloadAutoMedia();
    }

    private void stopAutoplay(boolean reevaluate) {
        autoMain.removeCallbacks(autoLoadTimeoutRunnable);
        cancelDwell();
        if (autoPlayer != null) {
            try {
                autoPlayer.stop();
                autoPlayer.clearMediaItems();
                autoPlayer.setVideoTextureView(null);
            } catch (Throwable ignored) {}
        }
        if (autoSlot != null) {
            try { autoSlot.playIcon.setVisibility(View.VISIBLE); } catch (Throwable ignored) {}
        }
        if (autoTexture != null) {
            try {
                ViewGroup parent = (ViewGroup) autoTexture.getParent();
                if (parent != null) parent.removeView(autoTexture);
            } catch (Throwable ignored) {}
        }
        autoTexture = null;
        autoHolder = null;
        autoSlot = null;
        autoActiveKey = "";
        autoFirstFrame = false;
        autoVideoAspect = 0f;
        autoRetryCount = 0;
        autoUrlList.clear();
        if (reevaluate) scheduleEvaluate(350);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class MediaSlot {
        FrameLayout frame;
        ImageView thumb;
        ImageView playIcon;
        Tweet.Media media;
        Tweet owner;
        int index;

        String key() {
            String id = owner != null && owner.id != null ? owner.id : "";
            String type = media != null && media.type != null ? media.type : "";
            return id + ":" + index + ":" + type;
        }
    }

    static class VH extends RecyclerView.ViewHolder {
        final ImageView ivAvatar, ivVerified, btnMore;
        final TextView tvRetweeted, tvName, tvHandle, tvTime, tvReplyTo, tvText, tvTranslation, tvTranslationMeta;
        final LinearLayout quotedBox;
        final ImageView ivQuotedAvatar, ivQuotedVerified;
        final TextView tvQuotedName, tvQuotedHandle, tvQuotedText;
        final FrameLayout quotedMediaContainer, mediaContainer;
        final LinearLayout actionRow;
        final LinearLayout itemReply, itemRetweet, itemLike, itemBookmark, itemShare;
        final ImageView ivReply, ivRetweet, ivLike, ivBookmark, ivShare;
        final TextView tvReplyCount, tvRetweetCount, tvLikeCount, tvBookmarkCount;
        final List<MediaSlot> autoSlots = new ArrayList<>();

        VH(@NonNull View v) {
            super(v);
            ivAvatar = v.findViewById(R.id.ivAvatar);
            ivVerified = v.findViewById(R.id.ivVerified);
            btnMore = v.findViewById(R.id.btnMore);
            tvRetweeted = v.findViewById(R.id.tvRetweeted);
            tvName = v.findViewById(R.id.tvName);
            tvHandle = v.findViewById(R.id.tvHandle);
            tvTime = v.findViewById(R.id.tvTime);
            tvReplyTo = v.findViewById(R.id.tvReplyTo);
            tvText = v.findViewById(R.id.tvText);
            tvTranslation = v.findViewById(R.id.tvTranslation);
            tvTranslationMeta = v.findViewById(R.id.tvTranslationMeta);
            quotedBox = v.findViewById(R.id.quotedBox);
            ivQuotedAvatar = v.findViewById(R.id.ivQuotedAvatar);
            ivQuotedVerified = v.findViewById(R.id.ivQuotedVerified);
            tvQuotedName = v.findViewById(R.id.tvQuotedName);
            tvQuotedHandle = v.findViewById(R.id.tvQuotedHandle);
            tvQuotedText = v.findViewById(R.id.tvQuotedText);
            quotedMediaContainer = v.findViewById(R.id.quotedMediaContainer);
            mediaContainer = v.findViewById(R.id.mediaContainer);
            actionRow = v.findViewById(R.id.actionRow);
            itemReply = v.findViewById(R.id.itemReply);
            itemRetweet = v.findViewById(R.id.itemRetweet);
            itemLike = v.findViewById(R.id.itemLike);
            itemBookmark = v.findViewById(R.id.itemBookmark);
            itemShare = v.findViewById(R.id.itemShare);
            ivReply = v.findViewById(R.id.ivReply);
            ivRetweet = v.findViewById(R.id.ivRetweet);
            ivLike = v.findViewById(R.id.ivLike);
            ivBookmark = v.findViewById(R.id.ivBookmark);
            ivShare = v.findViewById(R.id.ivShare);
            tvReplyCount = v.findViewById(R.id.tvReplyCount);
            tvRetweetCount = v.findViewById(R.id.tvRetweetCount);
            tvLikeCount = v.findViewById(R.id.tvLikeCount);
            tvBookmarkCount = v.findViewById(R.id.tvBookmarkCount);
            tvText.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
            tvQuotedText.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
        }
    }
}
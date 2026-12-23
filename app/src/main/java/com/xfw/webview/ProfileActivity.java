package com.xfw.webview;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;
import com.xfw.webview.ui.ImageLoader;
import com.xfw.webview.ui.TweetAdapter;
import com.xfw.webview.util.TranslationService;
import com.xfw.webview.util.XFormat;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.web.EngineController;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Native X-style profile screen. A dedicated hidden WebView loads X's own profile page so the
 * first UserByScreenName / UserTweets response is captured with the exact query ids, headers and
 * feature flags for the current X web build; native UI renders the result and paginates UserTweets.
 */
public class ProfileActivity extends AppCompatActivity
        implements EngineController.Listener, TweetAdapter.Listener {

    public static final String EXTRA_SCREEN_NAME = "screen_name";
    public static final String EXTRA_DISPLAY_NAME = "display_name";

    private Prefs prefs;
    private EngineController engine;
    private TweetAdapter tweetAdapter;
    private HeaderAdapter headerAdapter;
    private SwipeRefreshLayout refreshLayout;
    private RecyclerView list;
    private View stateBox;
    private ProgressBar progress;
    private TextView tvState, btnRetry, tvTitle, tvSubtitle;

    private final List<Tweet> tweets = new ArrayList<>();
    private Tweet profile = new Tweet();
    private String screenName = "";
    private String bottomCursor = "";
    private String pendingAppendTag = "";
    private boolean loadingMore = false;
    private boolean followBusy = false;
    private boolean firstDataShown = false;
    private int moreSeq = 0;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable timeoutRunnable;
    private Runnable moreTimeoutRunnable;
    private Runnable profileFallbackRunnable;
    private int profileFallbackTries = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_profile);
        prefs = new Prefs(this);
        screenName = normalizeScreenName(getIntent().getStringExtra(EXTRA_SCREEN_NAME));
        if (screenName.isEmpty()) {
            screenName = normalizeScreenName(prefs.selfScreenName());
        }

        tvTitle = findViewById(R.id.tvProfileTitle);
        tvSubtitle = findViewById(R.id.tvProfileSubtitle);
        stateBox = findViewById(R.id.profileStateBox);
        progress = findViewById(R.id.profileProgress);
        tvState = findViewById(R.id.tvProfileState);
        btnRetry = findViewById(R.id.btnProfileRetry);
        refreshLayout = findViewById(R.id.profileRefresh);
        list = findViewById(R.id.profileList);
        ImageView btnBack = findViewById(R.id.btnProfileBack);
        ImageView btnRefresh = findViewById(R.id.btnProfileRefresh);

        btnBack.setOnClickListener(v -> finish());
        btnRefresh.setOnClickListener(v -> refreshProfile());
        btnRetry.setOnClickListener(v -> retryLoad());

        headerAdapter = new HeaderAdapter();
        tweetAdapter = new TweetAdapter(this);
        tweetAdapter.setBigHeader(false);
        LinearLayoutManager lm = new LinearLayoutManager(this);
        list.setLayoutManager(lm);
        list.setAdapter(new ConcatAdapter(headerAdapter, tweetAdapter));
        list.setItemAnimator(null);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (dy <= 0) return;
                int total = lm.getItemCount();
                int last = lm.findLastVisibleItemPosition();
                if (total > 0 && last >= total - 4) loadMoreIfNeeded();
            }
        });
        refreshLayout.setOnRefreshListener(this::refreshProfile);
        refreshLayout.setColorSchemeColors(0xFF1D9BF0);

        if (screenName.isEmpty()) {
            tvTitle.setText("个人主页");
            showError("没有可显示的用户名，请从帖子头像或搜索用户重新进入。");
            return;
        }

        tvTitle.setText(screenName);
        tvSubtitle.setVisibility(View.VISIBLE);
        tvSubtitle.setText("@" + screenName);
        showLoading("正在加载个人主页…");
        startEngine();
    }

    private static String normalizeScreenName(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.startsWith("@")) s = s.substring(1);
        int cut = s.indexOf('?');
        if (cut >= 0) s = s.substring(0, cut);
        cut = s.indexOf('/');
        if (cut >= 0) s = s.substring(0, cut);
        return s.trim();
    }

    private void startEngine() {
        android.webkit.WebView web = findViewById(R.id.profileWebView);
        engine = new EngineController(this, prefs);
        engine.setListener(this);
        engine.attach(web);
        engine.loadUrl("https://x.com/" + Uri.encode(screenName));
        armTimeout(28000, "加载个人主页超时");
        LogBus.add("profile: loading @" + screenName);
    }

    private void retryLoad() {
        if (screenName.isEmpty()) return;
        if (engine == null) {
            startEngine();
            return;
        }
        showLoading("正在重新加载个人主页…");
        pendingAppendTag = "";
        bottomCursor = "";
        profile = new Tweet();
        tweets.clear();
        tweetAdapter.setItems(new ArrayList<>());
        firstDataShown = false;
        profileFallbackTries = 0;
        headerAdapter.notifyItemChanged(0);
        if (engine.isLoaded()) engine.reloadCurrent();
        else engine.loadUrl("https://x.com/" + screenName);
        armTimeout(28000, "加载个人主页超时");
    }

    private void refreshProfile() {
        if (engine == null || screenName.isEmpty()) {
            refreshLayout.setRefreshing(false);
            return;
        }
        pendingAppendTag = "";
        bottomCursor = "";
        loadingMore = false;
        profile = new Tweet();
        tweets.clear();
        tweetAdapter.setItems(new ArrayList<>());
        firstDataShown = false;
        profileFallbackTries = 0;
        headerAdapter.notifyItemChanged(0);
        if (engine.isHookReady()) engine.reloadCurrent();
        else engine.loadUrl("https://x.com/" + screenName);
        armTimeout(28000, "刷新个人主页超时");
        LogBus.add("profile: refresh @" + screenName);
    }

    private void armTimeout(long ms, final String message) {
        if (timeoutRunnable != null) main.removeCallbacks(timeoutRunnable);
        timeoutRunnable = () -> {
            if (!firstDataShown) {
                refreshLayout.setRefreshing(false);
                showError(message + "，请检查网络/代理后重试。");
                LogBus.add("profile: timeout @" + screenName);
            }
        };
        main.postDelayed(timeoutRunnable, ms);
    }

    private void cancelTimeout() {
        if (timeoutRunnable != null) {
            main.removeCallbacks(timeoutRunnable);
            timeoutRunnable = null;
        }
    }

    private void showLoading(String text) {
        stateBox.setVisibility(View.VISIBLE);
        progress.setVisibility(View.VISIBLE);
        tvState.setText(text);
        btnRetry.setVisibility(View.GONE);
    }

    private void showError(String text) {
        stateBox.setVisibility(View.VISIBLE);
        progress.setVisibility(View.GONE);
        tvState.setText(text);
        btnRetry.setVisibility(View.VISIBLE);
    }

    private void hideState() {
        if (firstDataShown) stateBox.setVisibility(View.GONE);
    }

    private void applyProfile(Tweet p, boolean fromRefresh, boolean trusted) {
        if (p == null || p.screenName == null || p.screenName.isEmpty()) {
            LogBus.add("profile: apply skipped (empty screenName)");
            return;
        }
        if (!screenName.isEmpty() && !p.screenName.equalsIgnoreCase(screenName)) {
            if (!trusted) {
                LogBus.add("profile: apply skipped mismatch want=@" + screenName + " got=@" + p.screenName);
                return;
            }
            screenName = p.screenName;
        }
        if (profile == null) profile = new Tweet();
        boolean wasFollowing = profile.following;
        Tweet merged = p;
        // Keep optimistic/previous following state if this payload did not provide it.
        if (!p.following && wasFollowing && followBusy) merged.following = true;
        profile = merged;
        firstDataShown = true;
        screenName = profile.screenName;
        LogBus.add("profile: applied @" + profile.screenName + " name=" + profile.name
                + " followers=" + profile.followersCount + " tweets=" + profile.tweetCount
                + " avatar=" + !profile.avatar.isEmpty() + " following=" + profile.following);
        tvTitle.setText(!profile.name.isEmpty() ? profile.name : "@" + profile.screenName);
        String counts = profile.tweetCount > 0 ? (XFormat.count(profile.tweetCount) + " 帖子") : "";
        tvSubtitle.setText(counts.isEmpty() ? ("@" + profile.screenName) : (counts + " · @" + profile.screenName));
        tvSubtitle.setVisibility(View.VISIBLE);
        headerAdapter.notifyItemChanged(0);
        if (!fromRefresh) hideState();
        if (wasFollowing != profile.following && followBusy) {
            followBusy = false;
            headerAdapter.notifyItemChanged(0);
        }
    }

    @Override
    public void onEngineReady(String url, boolean hasAuth) {
        LogBus.add("profile: engine ready auth=" + hasAuth + " url=" + url);
        if (!hasAuth) {
            cancelTimeout();
            showError("登录状态已失效或后台引擎尚未登录，请返回主页重新登录后再试。");
            return;
        }
        if (url != null && (url.contains("/i/flow/login") || url.contains("/login"))) {
            cancelTimeout();
            showError("X 要求重新登录，请返回主页完成登录后再进入个人主页。");
            return;
        }
        if (!firstDataShown) scheduleNativeProfileFetch(1200);
    }

    private void scheduleNativeProfileFetch(long delayMs) {
        if (profileFallbackRunnable != null) main.removeCallbacks(profileFallbackRunnable);
        profileFallbackRunnable = () -> {
            if (firstDataShown || engine == null || !engine.isHookReady() || screenName.isEmpty()) return;
            if (profileFallbackTries >= 3) return;
            profileFallbackTries++;
            LogBus.add("profile: native UserByScreenName fallback #" + profileFallbackTries + " @" + screenName);
            engine.fetchUserByScreenName(screenName, (ok, error, method) -> {
                LogBus.add("profile: native fetch result ok=" + ok + " err=" + (error == null ? "" : error));
                if (!ok && !firstDataShown && profileFallbackTries < 3) {
                    main.postDelayed(() -> scheduleNativeProfileFetch(0), 1800);
                }
            });
            if (!firstDataShown && profileFallbackTries < 3) {
                main.postDelayed(() -> {
                    if (!firstDataShown && profileFallbackTries == 1) scheduleNativeProfileFetch(0);
                }, 2200);
            }
        };
        main.postDelayed(profileFallbackRunnable, delayMs);
    }

    @Override
    public void onGraphQLData(String op, JSONObject payload) {
        if (payload == null) return;
        try {
            JSONObject pj = payload.optJSONObject("profile");
            if (pj != null) {
                Tweet p = Tweet.fromJson(pj);
                boolean trusted = "UserByScreenName".equals(op);
                LogBus.add("profile: gql op=" + op + " profile sn=@" + p.screenName
                        + " isUser=" + p.isUser + " hasTweets=" + (payload.optJSONArray("tweets") != null));
                if (p.isUser && p.screenName != null && !p.screenName.isEmpty()) {
                    applyProfile(p, false, trusted);
                    if ("Viewer".equals(op)) prefs.setSelfScreenName(p.screenName);
                }
            } else if ("UserByScreenName".equals(op)) {
                LogBus.add("profile: gql UserByScreenName without profile field");
                JSONArray us = payload.optJSONArray("users");
                if (us != null && us.length() > 0) {
                    for (int i = 0; i < us.length(); i++) {
                        Tweet p = Tweet.fromJson(us.optJSONObject(i));
                        if (!p.screenName.isEmpty() && p.screenName.equalsIgnoreCase(screenName)) {
                            applyProfile(p, false, true);
                            break;
                        }
                    }
                }
            }

            if ("CreateFriendship".equals(op) || "DestroyFriendship".equals(op)) {
                String uid = payload.optString("followUserId", "");
                if (profile != null && (uid.isEmpty() || uid.equals(profile.id))) {
                    profile.following = "CreateFriendship".equals(op);
                    followBusy = false;
                    headerAdapter.notifyItemChanged(0);
                    Toast.makeText(this, profile.following ? "已关注 @" + profile.screenName : "已取消关注 @" + profile.screenName, Toast.LENGTH_SHORT).show();
                }
            }

            if ("UserTweets".equals(op) || "UserOriginalsTimeline".equals(op)) {
                String tag = payload.optString("reqTag", "");
                boolean append = payload.optBoolean("append", false);
                if (append) {
                    if (pendingAppendTag.isEmpty() || (!tag.isEmpty() && !tag.equals(pendingAppendTag))) return;
                    if (moreTimeoutRunnable != null) {
                        main.removeCallbacks(moreTimeoutRunnable);
                        moreTimeoutRunnable = null;
                    }
                    List<Tweet> incoming = parseTweets(payload.optJSONArray("tweets"));
                    appendTweets(incoming);
                    bottomCursor = payload.optString("bottomCursor", "");
                    loadingMore = false;
                    pendingAppendTag = "";
                } else {
                    List<Tweet> incoming = parseTweets(payload.optJSONArray("tweets"));
                    tweets.clear();
                    tweets.addAll(dedupe(incoming));
                    tweetAdapter.setItems(new ArrayList<>(tweets));
                    bottomCursor = payload.optString("bottomCursor", "");
                    firstDataShown = true;
                    hideState();
                    refreshLayout.setRefreshing(false);
                    cancelTimeout();
                    autoTranslateVisible();
                }
                LogBus.add("profile: timeline op=" + op + " count=" + (payload.optJSONArray("tweets") == null ? 0 : payload.optJSONArray("tweets").length())
                        + " append=" + append + " bottom=" + !bottomCursor.isEmpty());
            }
        } catch (Throwable t) {
            LogBus.add("profile payload error: " + t);
        }
    }

    private List<Tweet> parseTweets(JSONArray arr) {
        List<Tweet> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Tweet t = Tweet.fromJson(o);
            if (t.id != null && !t.id.isEmpty()) out.add(t);
        }
        return out;
    }

    private List<Tweet> dedupe(List<Tweet> in) {
        List<Tweet> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Tweet t : in) {
            if (seen.add(t.id)) out.add(t);
        }
        return out;
    }

    private void appendTweets(List<Tweet> incoming) {
        if (incoming == null || incoming.isEmpty()) return;
        Set<String> seen = new HashSet<>();
        for (Tweet t : tweets) seen.add(t.id);
        List<Tweet> added = new ArrayList<>();
        for (Tweet t : incoming) {
            if (seen.add(t.id)) added.add(t);
        }
        if (!added.isEmpty()) {
            tweets.addAll(added);
            tweetAdapter.appendItems(added);
            autoTranslateVisible();
        }
    }

    private void loadMoreIfNeeded() {
        if (loadingMore || bottomCursor == null || bottomCursor.isEmpty() || engine == null
                || !engine.isHookReady() || profile == null || profile.id == null || profile.id.isEmpty()) return;
        String tag = "pf" + (++moreSeq);
        pendingAppendTag = tag;
        loadingMore = true;
        if (moreTimeoutRunnable != null) main.removeCallbacks(moreTimeoutRunnable);
        moreTimeoutRunnable = () -> {
            if (tag.equals(pendingAppendTag)) {
                loadingMore = false;
                pendingAppendTag = "";
            }
        };
        main.postDelayed(moreTimeoutRunnable, 15000);
        engine.loadMoreUserTweets(profile.id, bottomCursor, tag, (ok, error, method) -> {
            if (!ok) {
                loadingMore = false;
                pendingAppendTag = "";
                if (moreTimeoutRunnable != null) main.removeCallbacks(moreTimeoutRunnable);
                Toast.makeText(this, "加载更多失败：" + (error == null ? "未知错误" : error), Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    public void onEngineAction(String txId, boolean ok, String method, String error) {
        // Individual callbacks are handled by TxCallback; nothing else needed here.
    }

    @Override
    public void onQueriesChanged(java.util.Map<String, String> ops) {
        // ignore
    }

    private void autoTranslateVisible() {
        // Keep profile lightweight: only auto-translate the first few visible items.
        if (!prefs.autoTranslate() || tweets.isEmpty()) return;
        TranslationService ts = TranslationService.get(this);
        if (ts.isAutoPausedGlobally()) return;
        int end = Math.min(tweets.size(), 6);
        for (int i = 0; i < end; i++) {
            Tweet t = tweets.get(i);
            if (!t.isUser && TranslationService.isForeign(t)
                    && (t.translation == null || t.translation.isEmpty())
                    && !t.translating && !ts.isAutoBackoff(t.id)) {
                translateTweet(t, false);
            }
        }
    }

    private void translateTweet(final Tweet t, final boolean userInit) {
        if (t == null || t.text == null || t.text.trim().isEmpty()) {
            if (userInit) Toast.makeText(this, "没有可翻译的文字", Toast.LENGTH_SHORT).show();
            return;
        }
        if (t.translation != null && !t.translation.isEmpty()) {
            t.showTranslation = true;
            tweetAdapter.notifyDataSetChanged();
            return;
        }
        if (t.translating && !userInit) return;
        if (userInit) Toast.makeText(this, "正在翻译…", Toast.LENGTH_SHORT).show();
        t.translating = true;
        t.translationError = "";
        tweetAdapter.notifyDataSetChanged();
        TranslationService.get(this).request(t, userInit, (ok, translated, srcLang, err) -> {
            t.translating = false;
            if (ok) {
                t.translation = translated;
                t.translationLang = srcLang == null ? "" : srcLang;
                t.showTranslation = true;
                t.translationError = "";
            } else {
                t.translationError = err == null ? "未知错误" : err;
                if (userInit) Toast.makeText(this, "翻译失败：" + t.translationError, Toast.LENGTH_SHORT).show();
            }
            tweetAdapter.notifyDataSetChanged();
        });
    }

    private void toggleFollow() {
        if (profile == null || profile.id == null || profile.id.isEmpty()) {
            Toast.makeText(this, "主页信息尚未加载完成", Toast.LENGTH_SHORT).show();
            return;
        }
        if (followBusy) return;
        boolean want = !profile.following;
        followBusy = true;
        headerAdapter.notifyItemChanged(0);
        engine.follow(profile.id, want, (ok, error, method) -> {
            if (!ok) {
                followBusy = false;
                headerAdapter.notifyItemChanged(0);
                Toast.makeText(this, "关注操作失败：" + (error == null ? "未知错误" : error), Toast.LENGTH_SHORT).show();
            } else {
                // Wait briefly for the CreateFriendship / DestroyFriendship response payload to arrive.
                main.postDelayed(() -> {
                    if (followBusy) {
                        profile.following = want;
                        followBusy = false;
                        headerAdapter.notifyItemChanged(0);
                    }
                }, 2500);
            }
        });
    }

    private void openDm() {
        if (profile == null || profile.id == null || profile.id.isEmpty()) {
            Toast.makeText(this, "主页信息尚未加载完成", Toast.LENGTH_SHORT).show();
            return;
        }
        String url = "https://x.com/messages/compose?recipient_id=" + Uri.encode(profile.id);
        Intent i = new Intent(this, WebBrowserActivity.class);
        i.putExtra("url", url);
        i.putExtra("title", "私信 @" + profile.screenName);
        startActivity(i);
    }

    private void openProfile(String snRaw) {
        String sn = normalizeScreenName(snRaw);
        if (sn.isEmpty()) {
            Toast.makeText(this, "这条内容未保存作者信息", Toast.LENGTH_SHORT).show();
            return;
        }
        if (sn.equalsIgnoreCase(screenName)) {
            list.smoothScrollToPosition(0);
            return;
        }
        Intent i = new Intent(this, ProfileActivity.class);
        i.putExtra(EXTRA_SCREEN_NAME, sn);
        startActivity(i);
    }

    // ---------------- TweetAdapter.Listener ----------------

    @Override
    public void onOpen(Tweet t) {
        if (t == null) return;
        if (t.isUser) {
            openProfile(t.screenName);
            return;
        }
        openDetail(t, false);
    }

    private void openDetail(Tweet t, boolean focusReply) {
        Intent i = new Intent(this, TweetDetailActivity.class);
        i.putExtra("tweet_json", t.toJson().toString());
        i.putExtra("focus_reply", focusReply);
        startActivity(i);
    }

    @Override
    public void onReply(Tweet t) {
        openDetail(t, true);
    }

    @Override
    public void onMedia(Tweet t, int index) {
        if (t == null || t.media == null || t.media.isEmpty()) return;
        Intent i = new Intent(this, MediaViewerActivity.class);
        i.putExtra("tweet_json", t.toJson().toString());
        i.putExtra("index", index);
        startActivity(i);
    }

    @Override
    public void onLink(Tweet t, String url) {
        if (url == null || url.isEmpty()) return;
        Intent i = new Intent(this, WebBrowserActivity.class);
        i.putExtra("url", url);
        startActivity(i);
    }

    @Override
    public void onTranslate(Tweet t) {
        translateTweet(t, true);
    }

    @Override
    public void onProfile(Tweet t) {
        if (t != null) openProfile(t.screenName);
    }

    @Override
    public void onShare(Tweet t) {
        if (t == null) return;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, t.statusUrl());
        startActivity(Intent.createChooser(i, getString(R.string.share)));
    }

    @Override
    public void onMore(Tweet t, View anchor) {
        if (t == null) return;
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, R.string.open_in_browser);
        menu.getMenu().add(0, 2, 1, R.string.share);
        menu.getMenu().add(0, 3, 2, "复制帖子链接");
        menu.getMenu().add(0, 4, 3, (t.translation != null && !t.translation.isEmpty() && t.showTranslation) ? "隐藏翻译" : "翻译帖子");
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 4) {
                if (t.translation != null && !t.translation.isEmpty()) {
                    t.showTranslation = !t.showTranslation;
                    tweetAdapter.notifyDataSetChanged();
                } else {
                    onTranslate(t);
                }
                return true;
            } else if (item.getItemId() == 1) {
                Intent ib = new Intent(ProfileActivity.this, WebBrowserActivity.class);
                ib.putExtra("url", t.statusUrl());
                startActivity(ib);
                return true;
            } else if (item.getItemId() == 2) {
                onShare(t);
                return true;
            } else if (item.getItemId() == 3) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("x", t.statusUrl()));
                Toast.makeText(this, "已复制链接", Toast.LENGTH_SHORT).show();
                return true;
            }
            return false;
        });
        menu.show();
    }

    @Override
    public void onLike(Tweet t) {
        if (t == null) return;
        boolean want = !t.favorited;
        boolean before = t.favorited;
        int oldCount = t.likeCount;
        t.favorited = want;
        t.likeCount = Math.max(0, t.likeCount + (want ? 1 : -1));
        tweetAdapter.notifyDataSetChanged();
        engine.like(t.id, want, (ok, error, method) -> {
            if (!ok) {
                t.favorited = before;
                t.likeCount = oldCount;
                tweetAdapter.notifyDataSetChanged();
                Toast.makeText(this, "点赞失败：" + (error == null ? "未知错误" : error), Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    public void onRetweet(Tweet t) {
        if (t == null) return;
        boolean want = !t.retweeted;
        boolean before = t.retweeted;
        int oldCount = t.retweetCount;
        t.retweeted = want;
        t.retweetCount = Math.max(0, t.retweetCount + (want ? 1 : -1));
        tweetAdapter.notifyDataSetChanged();
        engine.retweet(t.id, want, (ok, error, method) -> {
            if (!ok) {
                t.retweeted = before;
                t.retweetCount = oldCount;
                tweetAdapter.notifyDataSetChanged();
                Toast.makeText(this, "转发失败：" + (error == null ? "未知错误" : error), Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    public void onBookmark(Tweet t) {
        if (t == null) return;
        boolean want = !t.bookmarked;
        boolean before = t.bookmarked;
        int oldCount = t.bookmarkCount;
        t.bookmarked = want;
        t.bookmarkCount = Math.max(0, t.bookmarkCount + (want ? 1 : -1));
        tweetAdapter.notifyDataSetChanged();
        engine.bookmark(t.id, want, (ok, error, method) -> {
            if (!ok) {
                t.bookmarked = before;
                t.bookmarkCount = oldCount;
                tweetAdapter.notifyDataSetChanged();
                Toast.makeText(this, "收藏失败：" + (error == null ? "未知错误" : error), Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    protected void onDestroy() {
        cancelTimeout();
        if (moreTimeoutRunnable != null) main.removeCallbacks(moreTimeoutRunnable);
        if (profileFallbackRunnable != null) main.removeCallbacks(profileFallbackRunnable);
        if (tweetAdapter != null) tweetAdapter.pauseAutoplay();
        if (engine != null) engine.destroy();
        super.onDestroy();
    }

    // ---------------- Header adapter ----------------

    private class HeaderAdapter extends RecyclerView.Adapter<HeaderVH> {
        @NonNull
        @Override
        public HeaderVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_profile_header, parent, false);
            return new HeaderVH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull HeaderVH h, int position) {
            h.bind();
        }

        @Override
        public int getItemCount() { return 1; }
    }

    private class HeaderVH extends RecyclerView.ViewHolder {
        final ImageView banner, avatar, verified;
        final TextView name, handle, bio, meta, following, followers, website, header, followBtn, dmBtn;

        HeaderVH(@NonNull View itemView) {
            super(itemView);
            banner = itemView.findViewById(R.id.ivProfileBanner);
            avatar = itemView.findViewById(R.id.ivProfileAvatar);
            verified = itemView.findViewById(R.id.ivProfileVerified);
            name = itemView.findViewById(R.id.tvProfileName);
            handle = itemView.findViewById(R.id.tvProfileHandle);
            bio = itemView.findViewById(R.id.tvProfileBio);
            meta = itemView.findViewById(R.id.tvProfileMeta);
            following = itemView.findViewById(R.id.tvProfileFollowing);
            followers = itemView.findViewById(R.id.tvProfileFollowers);
            website = itemView.findViewById(R.id.tvProfileWebsite);
            header = itemView.findViewById(R.id.tvProfileTweetsHeader);
            followBtn = itemView.findViewById(R.id.btnProfileFollow);
            dmBtn = itemView.findViewById(R.id.btnProfileDm);

            followBtn.setOnClickListener(v -> toggleFollow());
            dmBtn.setOnClickListener(v -> openDm());
            website.setOnClickListener(v -> {
                String u = website.getText() == null ? "" : website.getText().toString().trim();
                if (u.isEmpty()) return;
                if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://" + u;
                Intent i = new Intent(ProfileActivity.this, WebBrowserActivity.class);
                i.putExtra("url", u);
                startActivity(i);
            });
        }

        void bind() {
            if (profile == null) return;
            ImageLoader.get(itemView.getContext()).load(profile.banner, banner, false);
            if (profile.banner == null || profile.banner.isEmpty()) {
                banner.setImageDrawable(null);
                banner.setBackgroundColor(0xFF1E2024);
            }
            ImageLoader.get(itemView.getContext()).load(profile.avatar, avatar, true);

            String displayName = !profile.name.isEmpty() ? profile.name : (!profile.screenName.isEmpty() ? profile.screenName : "X 用户");
            name.setText(displayName);
            verified.setVisibility(profile.verified ? View.VISIBLE : View.GONE);
            verified.setColorFilter(0xFF1D9BF0);
            handle.setText("@" + (profile.screenName == null ? "" : profile.screenName));

            String desc = profile.bio != null ? profile.bio : profile.text;
            if (desc != null && !desc.trim().isEmpty()) {
                bio.setVisibility(View.VISIBLE);
                bio.setText(desc);
            } else {
                bio.setVisibility(View.GONE);
            }

            List<String> metaParts = new ArrayList<>();
            if (profile.location != null && !profile.location.trim().isEmpty()) metaParts.add(profile.location.trim());
            if (profile.createdAt != null && !profile.createdAt.trim().isEmpty()) {
                String d = XFormat.shortTime(profile.createdAt);
                if (!d.isEmpty()) metaParts.add("加入于 " + d);
            }
            View metaRow = meta.getParent() instanceof View ? (View) meta.getParent() : null;
            if (!metaParts.isEmpty()) {
                if (metaRow != null) metaRow.setVisibility(View.VISIBLE);
                meta.setText(TextUtils.join(" · ", metaParts));
            } else if (metaRow != null) {
                metaRow.setVisibility(View.GONE);
            }

            following.setText(XFormat.count(profile.followingCount) + " 正在关注");
            followers.setText(XFormat.count(profile.followersCount) + " 关注者");

            if (profile.website != null && !profile.website.trim().isEmpty()) {
                website.setVisibility(View.VISIBLE);
                website.setText(profile.website.trim());
            } else {
                website.setVisibility(View.GONE);
            }

            boolean isSelf = !prefs.selfScreenName().isEmpty()
                    && profile.screenName != null
                    && prefs.selfScreenName().equalsIgnoreCase(profile.screenName);
            if (isSelf) {
                followBtn.setVisibility(View.GONE);
                dmBtn.setVisibility(View.GONE);
            } else {
                followBtn.setVisibility(View.VISIBLE);
                dmBtn.setVisibility(View.VISIBLE);
                followBtn.setEnabled(!followBusy && profile.id != null && !profile.id.isEmpty());
                if (followBusy) {
                    followBtn.setBackgroundResource(R.drawable.bg_pill_input);
                    followBtn.setTextColor(0xFFE7E9EA);
                    followBtn.setText("处理中…");
                } else if (profile.following) {
                    followBtn.setBackgroundResource(R.drawable.bg_pill_input);
                    followBtn.setTextColor(0xFFE7E9EA);
                    followBtn.setText("正在关注");
                } else {
                    followBtn.setBackgroundResource(R.drawable.bg_pill_blue);
                    followBtn.setTextColor(Color.WHITE);
                    followBtn.setText("关注");
                }
            }
        }
    }
}
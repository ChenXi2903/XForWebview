package com.xfw.webview;


import com.xfw.webview.util.XfwToast;
import com.xfw.webview.util.ThemeManager;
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

import com.xfw.webview.data.DemoContent;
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
    public static final String EXTRA_AVATAR = "avatar";
    public static final String EXTRA_VERIFIED = "verified";

    /** Pass the author fields already held by a feed/detail card so the profile header can
     *  paint avatar + display name on the very first frame instead of a blank placeholder. */
    public static void putSeedExtras(Intent i, Tweet t) {
        if (i == null || t == null) return;
        if (!TextUtils.isEmpty(t.name)) i.putExtra(EXTRA_DISPLAY_NAME, t.name);
        if (!TextUtils.isEmpty(t.avatar)) i.putExtra(EXTRA_AVATAR, t.avatar);
        i.putExtra(EXTRA_VERIFIED, t.verified);
    }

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
    private final List<Tweet> allTweets = new ArrayList<>();
    private final List<Tweet> demoAll = new ArrayList<>();
    private boolean demoMode = false;
    private int profileTab = 0; // 0 帖子 / 1 回复 / 2 媒体 / 3 喜欢
    private Tweet profile = new Tweet();
    private String screenName = "";
    private String bottomCursor = "";
    private String pendingAppendTag = "";
    private boolean loadingMore = false;
    private boolean followBusy = false;
    private boolean firstDataShown = false;
    private boolean hasPrefill = false;
    private int moreSeq = 0;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable timeoutRunnable;
    private Runnable moreTimeoutRunnable;
    private Runnable profileFallbackRunnable;
    private int profileFallbackTries = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeManager.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_profile);
        prefs = new Prefs(this);
        demoMode = getIntent().getBooleanExtra("demo_mode", false);
        screenName = normalizeScreenName(getIntent().getStringExtra(EXTRA_SCREEN_NAME));
        if (screenName.isEmpty() && demoMode) screenName = "ChenXi_XFW";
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
        refreshLayout.setColorSchemeColors(ThemeManager.accent(this));
        refreshLayout.setProgressBackgroundColorSchemeColor(ThemeManager.surface(this));

        if (screenName.isEmpty()) {
            tvTitle.setText("个人主页");
            showError("没有可显示的用户名，请从帖子头像或搜索用户重新进入。");
            return;
        }

        String seedName = getIntent().getStringExtra(EXTRA_DISPLAY_NAME);
        String seedAvatar = getIntent().getStringExtra(EXTRA_AVATAR);
        boolean seedVerified = getIntent().getBooleanExtra(EXTRA_VERIFIED, false);
        seedName = seedName == null ? "" : seedName.trim();
        seedAvatar = seedAvatar == null ? "" : seedAvatar.trim();
        if (!seedName.isEmpty() || !seedAvatar.isEmpty()) {
            hasPrefill = true;
            Tweet seed = new Tweet();
            seed.isUser = true;
            seed.screenName = screenName;
            seed.name = seedName;
            seed.avatar = seedAvatar;
            seed.verified = seedVerified;
            profile = seed;
        }

        if (hasPrefill) {
            // 先用帖子卡片里已有的头像/昵称把资料头撑起来，其余字段和帖子继续异步加载。
            tvTitle.setText(!profile.name.isEmpty() ? profile.name : screenName);
            tvSubtitle.setVisibility(View.VISIBLE);
            tvSubtitle.setText("@" + screenName);
            stateBox.setVisibility(View.GONE);
            refreshLayout.setRefreshing(true);
            LogBus.add("profile: prefilled @" + screenName + " name=" + !profile.name.isEmpty()
                    + " avatar=" + !profile.avatar.isEmpty());
        } else {
            tvTitle.setText(screenName);
            tvSubtitle.setVisibility(View.VISIBLE);
            tvSubtitle.setText("@" + screenName);
            showLoading("正在加载个人主页…");
        }
        if (demoMode) {
            loadDemoProfile();
            return;
        }
        startEngine();
    }

    private void loadDemoProfile() {
        hasPrefill = true;
        demoMode = true;
        profile = DemoContent.profileFor(screenName);
        if (profile.screenName != null && !profile.screenName.isEmpty()) screenName = profile.screenName;
        demoAll.clear();
        demoAll.addAll(DemoContent.allTweets());
        allTweets.clear();
        firstDataShown = true;
        stateBox.setVisibility(View.GONE);
        refreshLayout.setRefreshing(false);
        applyProfile(profile, false, true);
        headerAdapter.notifyItemChanged(0);
        applyCurrentTab();
        LogBus.add("profile: demo local @" + screenName + " tab=" + profileTab);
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
        if (demoMode) {
            loadDemoProfile();
            return;
        }
        if (engine == null) {
            startEngine();
            return;
        }
        showLoading("正在重新加载个人主页…");
        pendingAppendTag = "";
        bottomCursor = "";
        profile = seedOnlyProfile(profile);
        tweets.clear();
        allTweets.clear();
        tweetAdapter.setItems(new ArrayList<>());
        firstDataShown = false;
        profileFallbackTries = 0;
        headerAdapter.notifyItemChanged(0);
        if (engine.isLoaded()) engine.reloadCurrent();
        else engine.loadUrl("https://x.com/" + screenName);
        armTimeout(28000, "加载个人主页超时");
    }

    private void refreshProfile() {
        if (demoMode) {
            refreshLayout.setRefreshing(false);
            applyProfile(profile, true, true);
            XfwToast.show(this, "演示模式使用本地示例资料");
            return;
        }
        if (engine == null || screenName.isEmpty()) {
            refreshLayout.setRefreshing(false);
            return;
        }
        pendingAppendTag = "";
        bottomCursor = "";
        loadingMore = false;
        profile = seedOnlyProfile(profile);
        tweets.clear();
        allTweets.clear();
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

    /** Keep the prefilled identity (avatar/name/verified) across refresh/retry resets. */
    private Tweet seedOnlyProfile(Tweet prev) {
        Tweet t = new Tweet();
        t.isUser = true;
        t.screenName = screenName;
        if (prev != null) {
            t.name = prev.name == null ? "" : prev.name;
            t.avatar = prev.avatar == null ? "" : prev.avatar;
            t.verified = prev.verified;
        }
        return t;
    }

    private void showLoading(String text) {
        if (hasPrefill) {
            // 已有预填资料时不盖全屏遮罩，只用顶部小转圈提示还在补全资料。
            refreshLayout.setRefreshing(true);
            return;
        }
        stateBox.setVisibility(View.VISIBLE);
        progress.setVisibility(View.VISIBLE);
        tvState.setText(text);
        btnRetry.setVisibility(View.GONE);
    }

    private void showError(String text) {
        if (hasPrefill) {
            refreshLayout.setRefreshing(false);
            LogBus.add("profile: keep prefilled header, load issue: " + text);
            XfwToast.show(this, text);
            return;
        }
        stateBox.setVisibility(View.VISIBLE);
        progress.setVisibility(View.GONE);
        tvState.setText(text);
        btnRetry.setVisibility(View.VISIBLE);
    }

    private void hideState() {
        if (firstDataShown || hasPrefill) stateBox.setVisibility(View.GONE);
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
        String prevName = profile.name == null ? "" : profile.name;
        String prevAvatar = profile.avatar == null ? "" : profile.avatar;
        boolean prevVerified = profile.verified;
        boolean wasFollowing = profile.following;
        Tweet merged = p;
        // Keep optimistic/previous following state if this payload did not provide it.
        if (!p.following && wasFollowing && followBusy) merged.following = true;
        // Never regress a prefilled/previous avatar or name to an empty placeholder.
        if (merged.name == null || merged.name.isEmpty()) merged.name = prevName;
        if (merged.avatar == null || merged.avatar.isEmpty()) merged.avatar = prevAvatar;
        if (!trusted && prevVerified) merged.verified = true;
        profile = merged;
        firstDataShown = true;
        refreshLayout.setRefreshing(false);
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
        if (demoMode) return;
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
        if (demoMode) return;
        if (payload == null) return;
        try {
            JSONObject pj = payload.optJSONObject("profile");
            if (pj != null) {
                Tweet p = Tweet.fromJson(pj);
                boolean trusted = "UserByScreenName".equals(op);
                LogBus.add("profile: gql op=" + op + " profile sn=@" + p.screenName
                        + " isUser=" + p.isUser + " hasTweets=" + (payload.optJSONArray("tweets") != null));
                if (p.isUser && p.screenName != null && !p.screenName.isEmpty()) {
                    if ("Viewer".equals(op)) {
                        prefs.setSelfScreenName(p.screenName);
                    } else if (trusted || (profile == null
                            && ("UserTweets".equals(op) || "UserOriginalsTimeline".equals(op)))) {
                        // Only UserByScreenName is authoritative for relationship/follow state;
                        // other GraphQL payloads can carry a partial author/user object.
                        applyProfile(p, false, trusted);
                    }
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
                    XfwToast.show(this, profile.following ? "已关注 @" + profile.screenName : "已取消关注 @" + profile.screenName);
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
                    allTweets.clear();
                    allTweets.addAll(dedupe(incoming));
                    applyCurrentTab();
                    bottomCursor = payload.optString("bottomCursor", "");
                    firstDataShown = true;
                    hideState();
                    refreshLayout.setRefreshing(false);
                    cancelTimeout();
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
        for (Tweet t : allTweets) seen.add(t.id);
        boolean changed = false;
        for (Tweet t : incoming) {
            if (t != null && t.id != null && seen.add(t.id)) {
                allTweets.add(t);
                changed = true;
            }
        }
        if (changed) applyCurrentTab();
    }

    // ---------------- Header tabs & local filtering ----------------

    private void selectProfileTab(int tab) {
        if (tab == profileTab) return;
        profileTab = tab;
        headerAdapter.notifyItemChanged(0);
        applyCurrentTab();
        if (list != null) list.scrollToPosition(0);
        if (!demoMode && tab == 3 && tweets.isEmpty()) {
            XfwToast.show(this, "当前主页数据里没有喜欢列表，仅展示已加载内容");
        }
    }

    private void applyCurrentTab() {
        List<Tweet> visible;
        if (demoMode) {
            visible = buildDemoTab(profileTab);
        } else {
            visible = new ArrayList<>();
            if (profileTab == 0) {
                visible.addAll(allTweets);
            } else if (profileTab == 1) {
                for (Tweet t : allTweets) {
                    if (t == null) continue;
                    boolean isReply = (t.inReplyToTweetId != null && !t.inReplyToTweetId.isEmpty())
                            || (t.text != null && t.text.trim().startsWith("@"));
                    if (isReply) visible.add(t);
                }
            } else if (profileTab == 2) {
                for (Tweet t : allTweets) {
                    if (hasMedia(t)) visible.add(t);
                }
            } else {
                for (Tweet t : allTweets) if (t != null && t.favorited) visible.add(t);
            }
        }
        tweets.clear();
        tweets.addAll(visible);
        tweetAdapter.setItems(new ArrayList<>(tweets));
        if (!demoMode) autoTranslateVisible();
    }

    private List<Tweet> buildDemoTab(int tab) {
        List<Tweet> out = new ArrayList<>();
        List<Tweet> posts = DemoContent.tweetsBy(demoAll, screenName);
        if (tab == 0) {
            out.addAll(posts);
        } else if (tab == 1) {
            Set<String> seen = new HashSet<>();
            for (Tweet t : demoAll) {
                for (Tweet r : DemoContent.repliesFor(t)) {
                    if (r != null && r.screenName != null && r.screenName.equalsIgnoreCase(screenName)
                            && r.id != null && seen.add(r.id)) out.add(r);
                }
            }
            if (out.isEmpty()) {
                Tweet r = new Tweet();
                r.id = "demo-reply-" + screenName;
                r.conversationId = "demo-001";
                r.inReplyToTweetId = "demo-001";
                r.inReplyToScreenName = "ChenXi_XFW";
                r.screenName = screenName;
                r.name = profile.name == null ? screenName : profile.name;
                r.avatar = profile.avatar;
                r.verified = profile.verified;
                r.text = "回复演示：这是 @" + screenName + " 在演示模式中的本地回复示例，可继续点开查看详情。";
                r.createdAt = "2026-12-25T17:20:00.000Z";
                r.likeCount = 5;
                out.add(r);
            }
        } else if (tab == 2) {
            for (Tweet t : posts) if (hasMedia(t)) out.add(t);
        } else {
            int added = 0;
            for (Tweet t : demoAll) {
                if (t == null || t.isUser) continue;
                if (screenName.equalsIgnoreCase(t.screenName)) continue;
                out.add(t);
                if (++added >= 3) break;
            }
        }
        // 子列表共享 demoAll 里的对象；互动修改会同步回「帖子/媒体/喜欢」标签页。
        return out;
    }

    private static boolean hasMedia(Tweet t) {
        if (t == null) return false;
        if (t.media != null && !t.media.isEmpty()) return true;
        return t.quoted != null && t.quoted.media != null && !t.quoted.media.isEmpty();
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
        main.postDelayed(moreTimeoutRunnable, 25000);
        engine.loadMoreUserTweets(profile.id, bottomCursor, tag, (ok, error, method) -> {
            if (!ok) {
                loadingMore = false;
                pendingAppendTag = "";
                if (moreTimeoutRunnable != null) main.removeCallbacks(moreTimeoutRunnable);
                XfwToast.show(this, "加载更多失败：" + (error == null ? "未知错误" : error));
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
        if (demoMode) return;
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
        if (demoMode) {
            if (t != null && t.translation != null && !t.translation.isEmpty()) {
                t.showTranslation = true;
                tweetAdapter.notifyDataSetChanged();
            } else if (userInit) {
                XfwToast.show(this, "演示模式不联网翻译，示例帖已内置译文");
            }
            return;
        }
        if (t == null || t.text == null || t.text.trim().isEmpty()) {
            if (userInit) XfwToast.show(this, "没有可翻译的文字");
            return;
        }
        if (t.translation != null && !t.translation.isEmpty()) {
            t.showTranslation = true;
            tweetAdapter.notifyDataSetChanged();
            return;
        }
        if (t.translating && !userInit) return;
        if (userInit) XfwToast.show(this, "正在翻译…");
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
                if (userInit) XfwToast.show(this, "翻译失败：" + t.translationError);
            }
            tweetAdapter.notifyDataSetChanged();
        });
    }

    private void toggleFollow() {
        if (demoMode) {
            if (profile == null) return;
            profile.following = !profile.following;
            profile.followingCount = Math.max(0, profile.followingCount + (profile.following ? 1 : -1));
            headerAdapter.notifyItemChanged(0);
            XfwToast.show(this, profile.following ? "演示：已关注 @" + profile.screenName : "演示：已取消关注 @" + profile.screenName);
            return;
        }
        if (profile == null || profile.id == null || profile.id.isEmpty()) {
            XfwToast.show(this, "主页信息尚未加载完成");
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
                XfwToast.show(this, "关注操作失败：" + (error == null ? "未知错误" : error));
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
        if (demoMode) {
            XfwToast.show(this, "演示模式不打开私信");
            return;
        }
        if (profile == null || profile.id == null || profile.id.isEmpty()) {
            XfwToast.show(this, "主页信息尚未加载完成");
            return;
        }
        String url = "https://x.com/messages/compose?recipient_id=" + Uri.encode(profile.id);
        Intent i = new Intent(this, WebBrowserActivity.class);
        i.putExtra("url", url);
        i.putExtra("title", "私信 @" + profile.screenName);
        startActivity(i);
    }

    private void openProfile(Tweet t) {
        String sn = normalizeScreenName(t == null ? "" : t.screenName);
        if (sn.isEmpty()) {
            XfwToast.show(this, "这条内容未保存作者信息");
            return;
        }
        if (sn.equalsIgnoreCase(screenName)) {
            list.smoothScrollToPosition(0);
            return;
        }
        Intent i = new Intent(this, ProfileActivity.class);
        i.putExtra(EXTRA_SCREEN_NAME, sn);
        if (demoMode) i.putExtra("demo_mode", true);
        putSeedExtras(i, t);
        startActivity(i);
    }

    // ---------------- TweetAdapter.Listener ----------------

    @Override
    public void onOpen(Tweet t) {
        if (t == null) return;
        if (t.isUser) {
            openProfile(t);
            return;
        }
        openDetail(t, false);
    }

    private void openDetail(Tweet t, boolean focusReply) {
        Intent i = new Intent(this, TweetDetailActivity.class);
        i.putExtra("tweet_json", t.toJson().toString());
        i.putExtra("focus_reply", focusReply);
        if (demoMode) i.putExtra("demo_mode", true);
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
        if (demoMode) i.putExtra("demo_mode", true);
        startActivity(i);
    }

    @Override
    public void onLink(Tweet t, String url) {
        if (url == null || url.isEmpty()) return;
        if (demoMode) {
            XfwToast.show(this, "演示模式不打开外部链接");
            return;
        }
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
        if (t != null) openProfile(t);
    }

    @Override
    public void onShare(Tweet t) {
        if (t == null) return;
        if (demoMode) {
            XfwToast.show(this, "演示模式不分享外部链接");
            return;
        }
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
        menu.getMenu().add(0, 5, 4, R.string.manual_add_menu);
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 5) {
                if (demoMode) XfwToast.show(this, "演示内容已内置，无需手动缓存");
                else ManualCacheManager.cacheFromMenu(ProfileActivity.this, t);
                return true;
            } else if (item.getItemId() == 4) {
                if (t.translation != null && !t.translation.isEmpty()) {
                    t.showTranslation = !t.showTranslation;
                    tweetAdapter.notifyDataSetChanged();
                } else {
                    onTranslate(t);
                }
                return true;
            } else if (item.getItemId() == 1) {
                if (demoMode) {
                    XfwToast.show(this, "演示模式不打开外部链接");
                    return true;
                }
                Intent ib = new Intent(ProfileActivity.this, WebBrowserActivity.class);
                ib.putExtra("url", t.statusUrl());
                startActivity(ib);
                return true;
            } else if (item.getItemId() == 2) {
                onShare(t);
                return true;
            } else if (item.getItemId() == 3) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (demoMode) {
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("x", t.text == null ? "" : t.text));
                    XfwToast.show(this, "已复制示例帖文案");
                    return true;
                }
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("x", t.statusUrl()));
                XfwToast.show(this, "已复制链接");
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
        if (demoMode) return;
        engine.like(t.id, want, (ok, error, method) -> {
            if (!ok) {
                t.favorited = before;
                t.likeCount = oldCount;
                tweetAdapter.notifyDataSetChanged();
                XfwToast.show(this, "点赞失败：" + (error == null ? "未知错误" : error));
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
        if (demoMode) return;
        engine.retweet(t.id, want, (ok, error, method) -> {
            if (!ok) {
                t.retweeted = before;
                t.retweetCount = oldCount;
                tweetAdapter.notifyDataSetChanged();
                XfwToast.show(this, "转发失败：" + (error == null ? "未知错误" : error));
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
        if (demoMode) return;
        engine.bookmark(t.id, want, (ok, error, method) -> {
            if (!ok) {
                t.bookmarked = before;
                t.bookmarkCount = oldCount;
                tweetAdapter.notifyDataSetChanged();
                XfwToast.show(this, "收藏失败：" + (error == null ? "未知错误" : error));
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
        final TextView name, handle, bio, meta, following, followers, website, followBtn, dmBtn;
        final TextView tabPosts, tabReplies, tabMedia, tabLikes;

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
            followBtn = itemView.findViewById(R.id.btnProfileFollow);
            dmBtn = itemView.findViewById(R.id.btnProfileDm);
            tabPosts = itemView.findViewById(R.id.tabProfilePosts);
            tabReplies = itemView.findViewById(R.id.tabProfileReplies);
            tabMedia = itemView.findViewById(R.id.tabProfileMedia);
            tabLikes = itemView.findViewById(R.id.tabProfileLikes);

            followBtn.setOnClickListener(v -> toggleFollow());
            dmBtn.setOnClickListener(v -> openDm());
            tabPosts.setOnClickListener(v -> selectProfileTab(0));
            tabReplies.setOnClickListener(v -> selectProfileTab(1));
            tabMedia.setOnClickListener(v -> selectProfileTab(2));
            tabLikes.setOnClickListener(v -> selectProfileTab(3));
            website.setOnClickListener(v -> {
                String u = website.getText() == null ? "" : website.getText().toString().trim();
                if (u.isEmpty()) return;
                if (demoMode) {
                    XfwToast.show(ProfileActivity.this, "演示模式不打开外部链接");
                    return;
                }
                if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://" + u;
                Intent i = new Intent(ProfileActivity.this, WebBrowserActivity.class);
                i.putExtra("url", u);
                startActivity(i);
            });
        }

        private void styleProfileTab(TextView tv, boolean selected) {
            if (tv == null) return;
            tv.setBackgroundResource(selected ? R.drawable.bg_pill_blue : R.drawable.bg_pill_input);
            tv.setTextColor(selected ? 0xFFFFFFFF : 0xFF8B98A5);
            tv.setTypeface(null, selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        }

        void bind() {
            if (profile == null) return;
            if (profile.banner == null || profile.banner.isEmpty()) {
                // Banner 还没拉到：用头像做一层低透明度氛围底，避免整块死黑占位。
                banner.setAlpha(0.55f);
                banner.setBackgroundColor(ThemeManager.surfaceHigh(itemView.getContext()));
                if (profile.avatar != null && !profile.avatar.isEmpty()) {
                    ImageLoader.get(itemView.getContext()).load(profile.avatar, banner, false);
                } else {
                    banner.setImageDrawable(null);
                }
            } else {
                banner.setAlpha(1f);
                ImageLoader.get(itemView.getContext()).load(profile.banner, banner, false);
            }
            ImageLoader.get(itemView.getContext()).load(profile.avatar, avatar, true);

            String displayName = !profile.name.isEmpty() ? profile.name : (!profile.screenName.isEmpty() ? profile.screenName : "X 用户");
            name.setText(displayName);
            verified.setVisibility(profile.verified ? View.VISIBLE : View.GONE);
            verified.setColorFilter(ThemeManager.accent(itemView.getContext()));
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

            styleProfileTab(tabPosts, profileTab == 0);
            styleProfileTab(tabReplies, profileTab == 1);
            styleProfileTab(tabMedia, profileTab == 2);
            styleProfileTab(tabLikes, profileTab == 3);

            boolean hasIdentity = profile.id != null && !profile.id.isEmpty();
            if (hasIdentity) {
                following.setText(XFormat.count(profile.followingCount) + " 正在关注");
                followers.setText(XFormat.count(profile.followersCount) + " 关注者");
            } else {
                following.setText("正在加载资料…");
                followers.setText("");
            }

            if (profile.website != null && !profile.website.trim().isEmpty()) {
                website.setVisibility(View.VISIBLE);
                website.setText(profile.website.trim());
            } else {
                website.setVisibility(View.GONE);
            }

            boolean isSelf = !prefs.selfScreenName().isEmpty()
                    && profile.screenName != null
                    && prefs.selfScreenName().equalsIgnoreCase(profile.screenName);
            if ((isSelf && !demoMode) || !hasIdentity) {
                // 预填阶段还没有 user id：先不露出关注/私信按钮，避免看起来像可点但实际不可用。
                followBtn.setVisibility(View.GONE);
                dmBtn.setVisibility(View.GONE);
            } else {
                followBtn.setVisibility(View.VISIBLE);
                dmBtn.setVisibility(View.VISIBLE);
                followBtn.setEnabled(!followBusy);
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
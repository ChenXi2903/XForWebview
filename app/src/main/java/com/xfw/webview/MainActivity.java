package com.xfw.webview;


import com.xfw.webview.ui.LiquidDockView;
import com.xfw.webview.util.ThemeManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceResponse;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.os.Message;
import android.os.SystemClock;
import android.net.http.SslError;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.xfw.webview.data.DemoContent;
import com.xfw.webview.data.FeedStore;
import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;
import com.xfw.webview.data.TweetDedupe;
import com.xfw.webview.net.ClashLauncher;
import com.xfw.webview.net.ConnectivityProbe;
import com.xfw.webview.ui.TweetAdapter;
import com.xfw.webview.util.FloatingBackToTop;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.util.XfwToast;
import com.xfw.webview.util.TranslationService;
import com.xfw.webview.web.EngineBus;
import com.xfw.webview.web.EngineController;
import com.xfw.webview.web.WebPermissionHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MainActivity extends AppCompatActivity implements EngineController.Listener, TweetAdapter.Listener {

    private static final Set<String> X_ORIGINS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "https://x.com", "https://www.x.com", "https://mobile.x.com",
            "https://twitter.com", "https://www.twitter.com", "https://mobile.twitter.com")));

    private static final int TAB_HOME = 0;
    private static final int TAB_SEARCH = 1;
    private static final int TAB_NOTIF = 2;
    private static final int TAB_MSG = 3;
    private static final int TAB_PROFILE = 4;

    private static final int HOME_TAB_FOLLOWING = 0; // 正在关注 -> HomeLatestTimeline
    private static final int HOME_TAB_FORYOU = 1;    // 向你推荐 -> HomeTimeline

    private static final int OVERLAY_NONE = 0;
    private static final int OVERLAY_LOGIN = 1;
    private static final int OVERLAY_WEB_TAB = 2;
    private static final int OVERLAY_WEB_MODE = 3;

    private Prefs prefs;
    private FeedStore store;
    private EngineController engine;
    private final Handler main = new Handler(Looper.getMainLooper());

    // Root / shell
    private FrameLayout root;
    private View nativeShell, topBar, webOverlay, loginBar, floatingSettings, overlayErrorBox;
    private LiquidDockView bottomNav;
    private TextView tvOverlayError;
    private WebView engineWebView, overlayWebView, overlayPopupWebView;
    private View overlayPopupContainer;
    private String overlayPopupLastUrl = "";
    private String lastOverlayMainUrl = "";
    private int overlayBlankRetries = 0;
    private String lastOverlayBlankUrl = "";
    private Runnable overlayBlankWatchdog;
    private WebPermissionHelper webPermissionHelper;
    private android.widget.ProgressBar overlayProgress;
    private TextView tvTopTitle, tvCachedTag, tvFeedStatus, searchStatus;
    private ImageView ivXLogo, btnCompose, btnSettings;
    private TextView btnSearchGo;

    // Home feed
    private SwipeRefreshLayout swipeRefresh;
    private RecyclerView feedList;
    private FloatingBackToTop backToTop;
    private View feedEmptyBox, feedLoadingBar;
    private TweetAdapter feedAdapter;
    private int appliedFeedTextScale = 100;
    private final List<Tweet> feed = new ArrayList<>();
    private LinearLayout homeTabBar;
    private TextView btnHomeFollowing, btnHomeForYou;
    private int homeTimelineTab = HOME_TAB_FORYOU;
    private final List<Tweet> followingFeed = new ArrayList<>();
    private final List<Tweet> forYouFeed = new ArrayList<>();
    private String followingHomeCursor = "";
    private String forYouHomeCursor = "";

    // Search
    private View searchPage;
    private EditText searchInput;
    private RecyclerView searchList;
    private LinearLayout searchTabs;
    private LinearLayout searchChips;
    private TweetAdapter searchAdapter;
    private final List<Tweet> searchResults = new ArrayList<>();
    private static final String[] SEARCH_PRODUCTS = {"Top", "Latest", "People", "Media"};
    private static final String[] SEARCH_TAB_LABELS = {"全部", "最新", "用户", "媒体"};
    private static final String[] HOT_SEARCHES = {"XFW", "晨曦", "视频", "UI 演示", "四宫格"};
    private final List<TextView> searchTabViews = new ArrayList<>();
    private String searchProduct = "Top";
    private boolean searchLoading = false;
    private boolean searchLoadingMore = false;
    private boolean pendingSearchAppend = false;
    private String searchAppendTag = "";
    private String searchBottomCursor = "";
    private String lastSearchQuery = "";
    private long searchSeq = 0;

    // Bottom nav（LiquidDockView，无独立子 View 引用）

    // State
    private int currentTab = TAB_HOME;
    private int lastNativeTab = TAB_HOME;
    private volatile int overlayMode = OVERLAY_NONE;
    private String guardJs = "";
    private boolean started = false;
    private boolean webModeApplied = false;
    private boolean demoModeApplied = false;
    private boolean demoMode = false;
    private String themeSignature = "";
    private final List<Tweet> demoForYou = new ArrayList<>();
    private final List<Tweet> demoFollowing = new ArrayList<>();
    private boolean loggedIn = false;
    private boolean pendingHomeRefresh = false;
    private boolean pendingHomeAppend = false;
    private boolean homeLoadingMore = false;
    private String homeBottomCursor = "";
    private String lastWebTabUrl = "";
    private boolean feedFromCache = false;
    private boolean probeRunning = false;
    private AlertDialog probeDialog;
    private long lastBackPressAt = 0L;
    private Runnable homeTimeoutRunnable;
    private int lastForceRefreshToken;
    private String lastOverlayLoggedUrl = "";
    private boolean feedNeedsRepair = false;
    private long lastBottomRefreshAt = 0L;
    private boolean startupRefreshKick = false;
    // r5.1 home score budget: media post = 5, text-only = 1, limit 420, drop oldest 40.
    private boolean homeFillActive = false;
    private boolean homeTrimmedThisCycle = false;
    private int homeFillPages = 0;
    private boolean scrollHomeToTopOnNextRefresh = false;
    private android.animation.ObjectAnimator feedSkeletonAnim;
    private int homeLoadSeq = 0;
    // 当前等待的原生刷新/追加请求标记（钩子回传 reqTag），用于丢弃页面自发或已过期的 HomeTimeline 响应
    private String homeRefreshReqTag = "";
    private String homeLoadMoreTag = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeManager.apply(this);
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        themeSignature = prefs.themeSignature();
        homeTimelineTab = prefs.homeTimelineTab();
        store = new FeedStore(this);
        OfflineActionQueue.startNetworkWatcher(this);
        lastForceRefreshToken = prefs.forceRefreshToken();
        setContentView(R.layout.activity_main);

        guardJs = readAsset("xfw_overlay_guard.js");
        bindViews();
        setupBottomNav();
        setupFeed();
        setupSearch();
        setupOverlayWebView();

        engine = new EngineController(this, prefs);
        engine.setListener(this);
        engine.attach(engineWebView);
        EngineBus.setEngine(engine);

        // Show cached feed immediately (residual posts from last session). Demo mode never touches real cache.
        FeedStore.FeedCache cache = prefs.isDemoMode() ? new FeedStore.FeedCache() : store.loadFeed(homeTimelineKey());
        if (!cache.tweets.isEmpty()) {
            int rawCacheSize = cache.tweets.size();
            feed.addAll(TweetDedupe.dedupe(cache.tweets));
            boolean clearedBadTranslation = false;
            for (Tweet t : feed) {
                if (t.translation != null && !t.translation.isEmpty()
                        && !TranslationService.hasCjk(t.translation)) {
                    // r5.3 could cache an English result from DeepL; force re-translation to Chinese.
                    t.translation = "";
                    t.translationLang = "";
                    t.translationError = "";
                    t.showTranslation = false;
                    clearedBadTranslation = true;
                }
            }
            boolean trimmedOnLoad = store.trimToBudget(feed);
            feedAdapter.setItems(feed);
            if (trimmedOnLoad || clearedBadTranslation || feed.size() != rawCacheSize) {
                store.saveFeed(feed, homeTimelineKey());
                if (trimmedOnLoad) LogBus.add("cached feed trimmed to budget: size=" + feed.size()
                        + " score=" + store.totalScore(feed));
                if (feed.size() != rawCacheSize) LogBus.add("cached feed sanitized: raw=" + rawCacheSize
                        + " -> " + feed.size());
                if (clearedBadTranslation) LogBus.add("cached non-Chinese translations cleared; will re-translate");
            }
            autoTranslateList(feed);
            stopFeedSkeleton();
            setFeedEmptyChromeVisible(true);
            feedEmptyBox.setVisibility(View.GONE);
            tvCachedTag.setVisibility(View.VISIBLE);
            feedFromCache = true;
            for (Tweet t : feed) {
                if (t.screenName == null || t.screenName.isEmpty() || t.avatar == null || t.avatar.isEmpty()) {
                    feedNeedsRepair = true;
                    break;
                }
            }
            if (feedNeedsRepair) LogBus.add("cached feed missing user info; will repair from next home payload");
        } else {
            showFeedEmptyLoading();
        }
        publishHomePostKeys();

        if (savedInstanceState != null) {
            currentTab = savedInstanceState.getInt("tab", TAB_HOME);
            if (currentTab == TAB_HOME || currentTab == TAB_SEARCH) lastNativeTab = currentTab;
        }

        root.post(() -> {
            started = true;
            startFlow();
            restoreScrollIfNeeded();
        });
    }

    private void bindViews() {
        root = findViewById(R.id.root);
        nativeShell = findViewById(R.id.nativeShell);
        topBar = findViewById(R.id.topBar);
        bottomNav = findViewById(R.id.bottomNav);
        webOverlay = findViewById(R.id.webOverlay);
        loginBar = findViewById(R.id.loginBar);
        floatingSettings = findViewById(R.id.floatingSettings);
        engineWebView = findViewById(R.id.engineWebView);
        overlayWebView = findViewById(R.id.overlayWebView);
        overlayProgress = findViewById(R.id.overlayProgress);
        overlayErrorBox = findViewById(R.id.overlayErrorBox);
        tvOverlayError = findViewById(R.id.tvOverlayError);
        TextView btnOverlayRetry = findViewById(R.id.btnOverlayRetry);
        btnOverlayRetry.setOnClickListener(v -> retryOverlayLoad());
        webPermissionHelper = new WebPermissionHelper(this);
        tvTopTitle = findViewById(R.id.tvTopTitle);
        tvCachedTag = findViewById(R.id.tvCachedTag);
        tvFeedStatus = findViewById(R.id.tvFeedStatus);
        searchStatus = findViewById(R.id.searchStatus);
        ivXLogo = findViewById(R.id.ivXLogo);
        btnCompose = findViewById(R.id.btnCompose);
        btnSettings = findViewById(R.id.btnSettings);
        btnSearchGo = findViewById(R.id.btnSearchGo);
        swipeRefresh = findViewById(R.id.swipeRefresh);
        feedList = findViewById(R.id.feedList);
        homeTabBar = findViewById(R.id.homeTabBar);
        btnHomeFollowing = findViewById(R.id.btnHomeFollowing);
        btnHomeForYou = findViewById(R.id.btnHomeForYou);
        btnHomeFollowing.setOnClickListener(v -> switchHomeTimeline(HOME_TAB_FOLLOWING));
        btnHomeForYou.setOnClickListener(v -> switchHomeTimeline(HOME_TAB_FORYOU));
        feedEmptyBox = findViewById(R.id.feedEmptyBox);
        feedLoadingBar = findViewById(R.id.feedLoadingBar);
        searchPage = findViewById(R.id.searchPage);
        searchInput = findViewById(R.id.searchInput);
        searchList = findViewById(R.id.searchList);
        searchTabs = findViewById(R.id.searchTabs);
        searchChips = findViewById(R.id.searchChips);

        btnSettings.setOnClickListener(v -> openSettings());
        floatingSettings.setOnClickListener(v -> openSettings());
        btnCompose.setOnClickListener(v -> showComposeDialog());
        View backToTopBall = findViewById(R.id.backToTopBall);
        if (backToTopBall != null && root != null) {
            backToTop = new FloatingBackToTop(backToTopBall, root, this::scrollHomeToTop);
        }
        updateHomeTabUi();
    }

    private void scrollHomeToTop() {
        if (feedList == null || feed.isEmpty()) return;
        feedList.stopScroll();
        feedList.smoothScrollToPosition(0);
        prefs.saveFeedScroll(0, 0);
    }

    private void updateBackToTopVisibility() {
        if (backToTop == null || prefs == null) return;
        boolean show = prefs.backToTopEnabled() && overlayMode == OVERLAY_NONE && currentTab == TAB_HOME;
        backToTop.setVisible(show);
    }

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    // ---------------- 主页双时间线 ----------------

    private String homeTimelineKey() {
        return homeTimelineTab == HOME_TAB_FOLLOWING ? "follow" : "foryou";
    }

    private String activeHomeOp() {
        return homeTimelineTab == HOME_TAB_FOLLOWING ? "HomeLatestTimeline" : "HomeTimeline";
    }

    private void updateHomeTabUi() {
        if (homeTabBar == null || btnHomeFollowing == null || btnHomeForYou == null) return;
        boolean following = homeTimelineTab == HOME_TAB_FOLLOWING;
        btnHomeFollowing.setBackgroundResource(following ? R.drawable.bg_pill_blue : R.drawable.bg_pill_input);
        btnHomeFollowing.setTextColor(following ? Color.WHITE : 0xFF71767B);
        btnHomeForYou.setBackgroundResource(following ? R.drawable.bg_pill_input : R.drawable.bg_pill_blue);
        btnHomeForYou.setTextColor(following ? 0xFF71767B : Color.WHITE);
    }

    private void stashActiveHomeFeed() {
        if (homeTimelineTab == HOME_TAB_FOLLOWING) {
            followingFeed.clear();
            followingFeed.addAll(feed);
            followingHomeCursor = homeBottomCursor;
        } else {
            forYouFeed.clear();
            forYouFeed.addAll(feed);
            forYouHomeCursor = homeBottomCursor;
        }
    }

    private void switchHomeTimeline(int tab) {
        if (tab == homeTimelineTab || overlayMode != OVERLAY_NONE || currentTab != TAB_HOME) return;
        if (demoMode) {
            homeTimelineTab = tab;
            prefs.setHomeTimelineTab(tab);
            if (feedAdapter != null) feedAdapter.pauseAutoplay();
            feed.clear();
            feed.addAll(tab == HOME_TAB_FOLLOWING ? demoFollowing : demoForYou);
            feedAdapter.setItems(feed);
            updateHomeTabUi();
            feedList.scrollToPosition(0);
            prefs.saveFeedScroll(0, 0);
            if (feed.isEmpty()) feedEmptyBox.setVisibility(View.VISIBLE); else { stopFeedSkeleton(); feedEmptyBox.setVisibility(View.GONE); }
            tvCachedTag.setVisibility(View.VISIBLE);
            updateBackToTopVisibility();
            updateAutoplayForTab();
            return;
        }
        LogBus.add("timeline switch: " + activeHomeOp() + " -> "
                + (tab == HOME_TAB_FOLLOWING ? "HomeLatestTimeline" : "HomeTimeline")
                + " cachedActive=" + feed.size());
        homeLoadSeq++;
        homeLoadMoreTag = "";
        homeRefreshReqTag = "";
        pendingHomeRefresh = false;
        pendingHomeAppend = false;
        homeLoadingMore = false;
        homeFillActive = false;
        homeTrimmedThisCycle = false;
        swipeRefresh.setRefreshing(false);
        if (feedAdapter != null) feedAdapter.pauseAutoplay();
        scrollHomeToTopOnNextRefresh = false;

        stashActiveHomeFeed();
        homeTimelineTab = tab;
        prefs.setHomeTimelineTab(tab);

        List<Tweet> slot = tab == HOME_TAB_FOLLOWING ? followingFeed : forYouFeed;
        feed.clear();
        feed.addAll(slot);
        homeBottomCursor = tab == HOME_TAB_FOLLOWING ? followingHomeCursor : forYouHomeCursor;
        feedAdapter.setItems(feed);
        publishHomePostKeys();
        feedFromCache = !feed.isEmpty();
        if (feed.isEmpty()) feedEmptyBox.setVisibility(View.VISIBLE); else { stopFeedSkeleton(); feedEmptyBox.setVisibility(View.GONE); }
        tvCachedTag.setVisibility(feedFromCache ? View.VISIBLE : View.GONE);
        updateHomeTabUi();
        feedList.scrollToPosition(0);
        prefs.saveFeedScroll(0, 0);

        pendingHomeRefresh = true;
        if (feed.isEmpty()) showFeedEmptyLoading();
        scheduleHomeTimeout();
        kickStartupRefreshIfNeeded(120);
        updateAutoplayForTab();
        autoTranslateList(feed);
    }

    private void setupBottomNav() {
        bottomNav.setThemeColors(
                ThemeManager.accent(this), ThemeManager.accentSoft(this),
                ThemeManager.surface(this), ThemeManager.border(this));
        bottomNav.setGlassEnabled(prefs.dockGlassEnabled());
        bottomNav.setLabelsVisible(prefs.dockLabelsEnabled());
        bottomNav.setOnTabSelectedListener(this::selectTab);
        bottomNav.setSelectedIndex(currentTab);
    }

    private void setupFeed() {
        feedAdapter = new TweetAdapter(this);
        appliedFeedTextScale = prefs.feedTextScale();
        feedList.setLayoutManager(new LinearLayoutManager(this));
        feedList.setAdapter(feedAdapter);
        feedList.setItemAnimator(null);

        swipeRefresh.setColorSchemeColors(ThemeManager.accent(this));
        swipeRefresh.setProgressBackgroundColorSchemeColor(ThemeManager.surface(this));
        swipeRefresh.setOnRefreshListener(this::manualRefreshHome);

        feedList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (dy < 0) return;
                LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
                if (lm == null) return;
                int last = lm.findLastVisibleItemPosition();
                if (feed.size() > 0 && last >= feed.size() - 3) {
                    maybeLoadMoreHome();
                }
            }

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (newState != RecyclerView.SCROLL_STATE_IDLE) return;
                if (!rv.canScrollVertically(1)) {
                    maybeLoadMoreHome();
                }
                if (currentTab == TAB_HOME) autoTranslateList(feed);
            }
        });
    }

    private void setupSearch() {
        searchAdapter = new TweetAdapter(this);
        searchList.setLayoutManager(new LinearLayoutManager(this));
        searchList.setAdapter(searchAdapter);
        searchList.setItemAnimator(null);

        searchList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (dy < 0) return;
                LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
                if (lm == null) return;
                int last = lm.findLastVisibleItemPosition();
                if (!searchResults.isEmpty() && last >= searchResults.size() - 3) {
                    maybeLoadMoreSearch();
                }
            }

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (newState != RecyclerView.SCROLL_STATE_IDLE) return;
                if (!rv.canScrollVertically(1)) {
                    maybeLoadMoreSearch();
                }
                if (currentTab == TAB_SEARCH) autoTranslateList(searchResults);
            }
        });

        btnSearchGo.setOnClickListener(v -> doSearch());
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                doSearch();
                return true;
            }
            return false;
        });

        buildSearchTabs();
        refreshSearchChips();
    }

    private void refreshSearchChips() {
        if (searchChips == null) return;
        searchChips.removeAllViews();
        float d = getResources().getDisplayMetrics().density;
        List<String> history = prefs.searchHistory();
        for (String q : history) {
            addSearchChip("历史 · " + q, q, 0xFFE7E9EA, d);
        }
        if (!history.isEmpty()) {
            TextView clear = new TextView(this);
            clear.setText("清空历史");
            clear.setTextSize(12f);
            clear.setTextColor(ThemeManager.accent(this));
            clear.setPadding((int) (10 * d), 0, (int) (10 * d), 0);
            clear.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, (int) (32 * d));
            clp.rightMargin = (int) (8 * d);
            clear.setLayoutParams(clp);
            clear.setOnClickListener(v -> {
                prefs.clearSearchHistory();
                refreshSearchChips();
            });
            searchChips.addView(clear);
        }
        for (String q : HOT_SEARCHES) {
            addSearchChip("热搜 #" + q, q, 0xFF8B98A5, d);
        }
    }

    private void addSearchChip(String label, String query, int color, float d) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12f);
        tv.setTextColor(color);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundResource(R.drawable.bg_pill_input);
        tv.setPadding((int) (12 * d), 0, (int) (12 * d), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, (int) (32 * d));
        lp.rightMargin = (int) (8 * d);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> {
            searchInput.setText(query);
            searchInput.setSelection(searchInput.getText().length());
            doSearch();
        });
        searchChips.addView(tv);
    }

    private void buildSearchTabs() {
        if (searchTabs == null) return;
        searchTabs.removeAllViews();
        searchTabViews.clear();
        float d = getResources().getDisplayMetrics().density;
        for (int i = 0; i < SEARCH_PRODUCTS.length; i++) {
            final String product = SEARCH_PRODUCTS[i];
            TextView tv = new TextView(this);
            tv.setText(SEARCH_TAB_LABELS[i]);
            tv.setTextSize(14f);
            tv.setGravity(Gravity.CENTER);
            tv.setMinHeight((int) (34 * d));
            tv.setPadding((int) (15 * d), 0, (int) (15 * d), 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, (int) (34 * d));
            lp.rightMargin = (int) (8 * d);
            tv.setLayoutParams(lp);
            tv.setOnClickListener(v -> switchSearchProduct(product));
            searchTabs.addView(tv);
            searchTabViews.add(tv);
        }
        updateSearchTabs();
    }

    private void updateSearchTabs() {
        for (int i = 0; i < searchTabViews.size(); i++) {
            TextView tv = searchTabViews.get(i);
            boolean selected = SEARCH_PRODUCTS[i].equals(searchProduct);
            tv.setBackgroundResource(selected ? R.drawable.bg_pill_blue : R.drawable.bg_pill_input);
            tv.setTextColor(selected ? 0xFFFFFFFF : 0xFF8B98A5);
            tv.setTypeface(null, selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        }
    }

    private void switchSearchProduct(String product) {
        if (product == null || product.equals(searchProduct)) return;
        searchProduct = product;
        searchSeq++;
        searchLoading = false;
        searchLoadingMore = false;
        pendingSearchAppend = false;
        searchAppendTag = "";
        updateSearchTabs();
        if (!lastSearchQuery.isEmpty()) {
            searchInput.setText(lastSearchQuery);
            doSearch();
        } else {
            searchResults.clear();
            searchAdapter.setItems(searchResults);
            searchList.setVisibility(View.GONE);
            searchStatus.setVisibility(View.VISIBLE);
            searchStatus.setText(emptyHintForSearchProduct());
        }
    }

    private String emptyHintForSearchProduct() {
        if ("People".equals(searchProduct)) return "输入关键词，搜索 X 用户";
        if ("Media".equals(searchProduct)) return "输入关键词，搜索 X 上的图片与视频";
        if ("Latest".equals(searchProduct)) return "输入关键词，按最新时间搜索帖子";
        return getString(R.string.search_empty);
    }

    // ---------------- Overlay WebView (login / web mode / reused web tabs) ----------------

    private void configureOverlayWebSettings(WebView wv, boolean multipleWindows) {
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUserAgentString(prefs.userAgent(this));
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(multipleWindows);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(wv, true);
    }

    private void setupOverlayWebView() {
        configureOverlayWebSettings(overlayWebView, true);

        try {
            overlayWebView.addJavascriptInterface(new OverlayBridge(), "XFWOverlay");
        } catch (Throwable ignored) {}
        if (!guardJs.isEmpty() && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(overlayWebView, guardJs, X_ORIGINS);
            } catch (Throwable ignored) {}
        }

        overlayWebView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                String scheme = u.getScheme() == null ? "" : u.getScheme();
                if ("http".equals(scheme) || "https".equals(scheme)) {
                    LogBus.add("overlay nav: " + u);
                    return false; // 登录/网页流程全部留在覆盖 WebView 内，避免跳去外部浏览器丢失会话
                }
                if (isSafeExternalScheme(scheme)) {
                    LogBus.add("overlay external scheme: " + u);
                    try {
                        Intent i = new Intent(Intent.ACTION_VIEW, u);
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(i);
                    } catch (Throwable ignored) {}
                } else {
                    LogBus.add("overlay blocked scheme: " + u);
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                overlayProgress.setVisibility(View.VISIBLE);
                if (overlayErrorBox != null) overlayErrorBox.setVisibility(View.GONE);
                if (floatingSettings != null) {
                    floatingSettings.setVisibility(View.VISIBLE);
                    setFloatingTopMargin(overlayMode == OVERLAY_LOGIN && loginBar != null
                            && loginBar.getVisibility() == View.VISIBLE ? 72 : 10);
                    floatingSettings.bringToFront();
                }
                lastOverlayMainUrl = url == null ? "" : url;
                if (url != null && !url.equals(lastOverlayBlankUrl)) {
                    lastOverlayBlankUrl = url;
                    overlayBlankRetries = 0;
                }
                LogBus.add("overlay page start: " + url);
                scheduleOverlayBlankCheck(view, url, 6500);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                overlayProgress.setVisibility(View.GONE);
                LogBus.add("overlay page finished: " + url);
                if (!guardJs.isEmpty() && overlayMode == OVERLAY_WEB_TAB && isTrustedXUrl(url)) {
                    view.evaluateJavascript(guardJs, null);
                }
                if (overlayMode == OVERLAY_LOGIN) {
                    maybeLoginSuccess(url);
                }
                if (overlayMode != OVERLAY_NONE) scheduleOverlayBlankCheck(view, url, 4500);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                if (url != null && !url.equals(lastOverlayLoggedUrl)) {
                    lastOverlayLoggedUrl = url;
                    LogBus.add("overlay url: " + url);
                }
                if (overlayMode == OVERLAY_WEB_TAB && prefs.tabGuard() && isGuardTargetUrl(url)) {
                    int target = guardTabForUrl(url);
                    LogBus.add("web tab guard: intercepted navigation to " + url + " -> "
                            + (target == TAB_SEARCH ? "search" : "home"));
                    selectTab(target);
                    return;
                }
                if (overlayMode == OVERLAY_LOGIN) {
                    maybeLoginSuccess(url);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    int code = error == null ? 0 : error.getErrorCode();
                    if (code == -3) return; // ERR_ABORTED: 页面跳转/重载导致的正常取消
                    overlayProgress.setVisibility(View.GONE);
                    String desc = error == null ? "未知错误" : String.valueOf(error.getDescription());
                    LogBus.add("overlay load error " + code + ": " + desc + " @ " + request.getUrl());
                    showOverlayError("网页加载失败：" + desc + "\n请检查网络或代理后重试。");
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                if (request != null && request.isForMainFrame()) {
                    int code = errorResponse == null ? 0 : errorResponse.getStatusCode();
                    LogBus.add("overlay http " + code + " @ " + request.getUrl());
                    if (code >= 500 || (overlayMode == OVERLAY_LOGIN && code >= 400)) {
                        showOverlayError("网页服务返回 HTTP " + code + "，登录页暂时无法打开。\n请检查网络/代理后重试。");
                    }
                }
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                LogBus.add("overlay ssl error: " + (error != null ? error.getUrl() : "?"));
                handler.cancel();
                showOverlayError("网页证书校验失败，请检查网络环境后重试。");
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                LogBus.add("overlay renderer gone didCrash=" + (detail != null && detail.didCrash()));
                if (view == overlayPopupWebView) {
                    closeOverlayPopup();
                    showOverlayError("登录/授权弹窗渲染异常，请点重新加载。");
                    return true;
                }
                if (view == overlayWebView) {
                    main.post(MainActivity.this::recoverOverlayFromRendererCrash);
                    return true;
                }
                return true;
            }
        });

        overlayWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                if (cm != null) {
                    ConsoleMessage.MessageLevel lv = cm.messageLevel();
                    boolean important = lv == ConsoleMessage.MessageLevel.ERROR || lv == ConsoleMessage.MessageLevel.WARNING;
                    if (important || overlayMode == OVERLAY_LOGIN) {
                        String m = String.valueOf(cm.message()).replace('\n', ' ');
                        if (m.length() > 300) m = m.substring(0, 300) + "…";
                        LogBus.add("webview console[" + lv + "]: " + m + " (" + cm.sourceId() + ":" + cm.lineNumber() + ")");
                    }
                }
                return true;
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                if (openOverlayPopup(resultMsg)) return true;
                LogBus.add("overlay popup open failed");
                return false;
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                // 覆盖层里的登录页/X 网页标签请求摄像头或麦克风时，由用户确认后临时授予。
                if (webPermissionHelper != null) webPermissionHelper.handle(request);
                else if (request != null) request.deny();
            }
        });
    }

    private boolean openOverlayPopup(Message resultMsg) {
        if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) return false;
        closeOverlayPopup();
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(Color.BLACK);
        root.addView(shell, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(ThemeManager.surface(this));
        bar.setPadding(dp(12), 0, dp(8), 0);
        TextView title = new TextView(this);
        title.setText("X 登录 / 授权");
        title.setTextColor(0xFFE7E9EA);
        title.setTextSize(15f);
        title.getPaint().setFakeBoldText(true);
        title.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        TextView close = new TextView(this);
        close.setText("关闭");
        close.setTextColor(ThemeManager.accent(this));
        close.setTextSize(14f);
        close.getPaint().setFakeBoldText(true);
        close.setGravity(Gravity.CENTER);
        close.setPadding(dp(12), 0, dp(12), 0);
        close.setOnClickListener(v -> closeOverlayPopup());
        bar.addView(close, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        shell.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));

        final WebView popup = new WebView(this);
        shell.addView(popup, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        configureOverlayWebSettings(popup, true);

        overlayPopupContainer = shell;
        overlayPopupWebView = popup;
        overlayPopupLastUrl = "";

        popup.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                String scheme = u.getScheme() == null ? "" : u.getScheme();
                if ("http".equals(scheme) || "https".equals(scheme)) return false;
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, u);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Throwable ignored) {}
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                overlayPopupLastUrl = url == null ? "" : url;
                LogBus.add("popup page start: " + url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                overlayPopupLastUrl = url == null ? "" : url;
                LogBus.add("popup page finished: " + url);
                if (overlayMode == OVERLAY_LOGIN && EngineController.hasAuthCookie()
                        && !isLoginFlowUrl(url) && isTrustedXUrl(url)) {
                    maybeLoginSuccess(url);
                }
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                overlayPopupLastUrl = url == null ? "" : url;
                if (overlayMode == OVERLAY_LOGIN && EngineController.hasAuthCookie()
                        && !isLoginFlowUrl(url) && isTrustedXUrl(url)) {
                    maybeLoginSuccess(url);
                }
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                if (view == overlayPopupWebView) {
                    LogBus.add("popup renderer gone");
                    closeOverlayPopup();
                    showOverlayError("登录/授权弹窗渲染异常，请点重新加载。");
                    return true;
                }
                return true;
            }
        });

        popup.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onCloseWindow(WebView window) {
                if (window == overlayPopupWebView) {
                    String last = overlayPopupLastUrl;
                    closeOverlayPopup();
                    if (overlayMode == OVERLAY_LOGIN) {
                        if (EngineController.hasAuthCookie() && isTrustedXUrl(last) && !isLoginFlowUrl(last)) {
                            maybeLoginSuccess(last);
                        } else if (EngineController.hasAuthCookie()) {
                            main.postDelayed(() -> {
                                if (overlayMode == OVERLAY_LOGIN && overlayWebView != null) {
                                    maybeLoginSuccess(overlayWebView.getUrl());
                                }
                            }, 500);
                        }
                    }
                }
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                if (cm != null && (cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR
                        || cm.messageLevel() == ConsoleMessage.MessageLevel.WARNING)) {
                    String m = String.valueOf(cm.message()).replace('\n', ' ');
                    if (m.length() > 240) m = m.substring(0, 240) + "…";
                    LogBus.add("popup console[" + cm.messageLevel() + "]: " + m);
                }
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                if (webPermissionHelper != null) webPermissionHelper.handle(request);
                else if (request != null) request.deny();
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message msg) {
                // Nested popups are rare in the X login flow; keep them unavailable to avoid stacking WebViews.
                LogBus.add("popup nested window blocked");
                return false;
            }
        });

        WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
        transport.setWebView(popup);
        resultMsg.sendToTarget();
        LogBus.add("overlay popup opened by page");
        return true;
    }

    private void closeOverlayPopup() {
        View container = overlayPopupContainer;
        WebView popup = overlayPopupWebView;
        overlayPopupContainer = null;
        overlayPopupWebView = null;
        overlayPopupLastUrl = "";
        if (container != null) {
            try {
                ViewGroup parent = (ViewGroup) container.getParent();
                if (parent != null) parent.removeView(container);
            } catch (Throwable ignored) {}
        }
        if (popup != null) {
            try {
                popup.stopLoading();
                popup.loadUrl("about:blank");
                popup.destroy();
            } catch (Throwable ignored) {}
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private static boolean isLoginFlowUrl(String url) {
        if (url == null) return false;
        return url.contains("/i/flow/") || url.contains("/login") || url.contains("/account/access");
    }

    private void showOverlayError(String msg) {
        if (tvOverlayError != null) tvOverlayError.setText(msg);
        if (overlayErrorBox != null) {
            overlayErrorBox.setVisibility(View.VISIBLE);
        }
        if (overlayProgress != null) overlayProgress.setVisibility(View.GONE);
        // 错误层是全屏不透明的，但设置入口必须永远浮在最上面，不能被错误页盖住。
        if (floatingSettings != null) {
            floatingSettings.setVisibility(View.VISIBLE);
            setFloatingTopMargin(10);
            floatingSettings.bringToFront();
        }
    }

    private void retryOverlayLoad() {
        if (overlayErrorBox != null) overlayErrorBox.setVisibility(View.GONE);
        if (floatingSettings != null && overlayMode != OVERLAY_NONE) {
            floatingSettings.setVisibility(View.VISIBLE);
            setFloatingTopMargin(overlayMode == OVERLAY_LOGIN && loginBar != null
                    && loginBar.getVisibility() == View.VISIBLE ? 72 : 10);
            floatingSettings.bringToFront();
        }
        if (overlayProgress != null) overlayProgress.setVisibility(View.VISIBLE);
        overlayBlankRetries = 0;
        lastOverlayBlankUrl = "";
        String target = lastOverlayMainUrl;
        if (target == null || target.isEmpty() || !target.startsWith("http")) {
            if (overlayMode == OVERLAY_LOGIN) target = "https://x.com/i/flow/login";
            else if (currentTab == TAB_NOTIF) target = "https://x.com/notifications";
            else if (currentTab == TAB_MSG) target = "https://x.com/i/chat";
            else target = "https://x.com/home";
        }
        lastOverlayMainUrl = target;
        LogBus.add("overlay retry load: " + target);
        if (overlayWebView != null) overlayWebView.loadUrl(target);
    }

    private void scheduleOverlayBlankCheck(final WebView view, final String url, long delayMs) {
        if (view == null || url == null || !url.startsWith("http")) return;
        if (overlayBlankWatchdog != null) main.removeCallbacks(overlayBlankWatchdog);
        overlayBlankWatchdog = () -> {
            if (overlayMode == OVERLAY_NONE || view != overlayWebView) return;
            if (overlayPopupContainer != null) return; // 用户正在弹窗里完成 Google/授权登录，不判主页面空白
            if (overlayErrorBox != null && overlayErrorBox.getVisibility() == View.VISIBLE) return;
            String js = "(function(){try{var b=document.body;if(!b)return 'no';"
                    + "var t=((b.innerText||b.textContent||'')+'').replace(/\\s+/g,'');"
                    + "var v=b.querySelectorAll('input,button,textarea,img,svg,iframe').length;"
                    + "return 'l='+t.length+';v='+v+';h='+((b.innerHTML||'').length);}catch(e){return 'err';}})()";
            view.evaluateJavascript(js, value -> {
                if (overlayMode == OVERLAY_NONE || view != overlayWebView) return;
                String s = value == null ? "" : value;
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("l=(\\d+);v=(\\d+)").matcher(s);
                if (!m.find()) return;
                int textLen, controls;
                try {
                    textLen = Integer.parseInt(m.group(1));
                    controls = Integer.parseInt(m.group(2));
                } catch (Throwable t) {
                    return;
                }
                if (textLen > 2 || controls > 0) return;
                LogBus.add("overlay blank page detected @ " + url + " textLen=" + textLen
                        + " controls=" + controls + " retries=" + overlayBlankRetries);
                if (overlayMode == OVERLAY_LOGIN && overlayBlankRetries < 2) {
                    overlayBlankRetries++;
                    if (overlayProgress != null) overlayProgress.setVisibility(View.VISIBLE);
                    view.reload();
                } else {
                    showOverlayError(overlayMode == OVERLAY_LOGIN
                            ? "登录页长时间为空白。可能是网络、代理或 WebView 渲染异常，请点下方按钮重新加载。"
                            : "页面长时间没有可显示内容，请点下方按钮重新加载。");
                }
            });
        };
        main.postDelayed(overlayBlankWatchdog, delayMs);
    }

    private void recoverOverlayFromRendererCrash() {
        if (overlayWebView == null) return;
        String target = lastOverlayMainUrl;
        if (target == null || target.isEmpty() || !target.startsWith("http")) {
            target = overlayMode == OVERLAY_LOGIN ? "https://x.com/i/flow/login" : "https://x.com/home";
        }
        ViewGroup parent = null;
        try {
            if (overlayWebView.getParent() instanceof ViewGroup) parent = (ViewGroup) overlayWebView.getParent();
        } catch (Throwable ignored) {}
        WebView old = overlayWebView;
        if (parent != null) {
            try { parent.removeView(old); } catch (Throwable ignored) {}
        }
        try {
            old.stopLoading();
            old.destroy();
        } catch (Throwable ignored) {}
        WebView nw = new WebView(this);
        nw.setId(R.id.overlayWebView);
        overlayWebView = nw;
        if (parent != null) {
            parent.addView(nw, 0, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        setupOverlayWebView();
        if (overlayErrorBox != null) overlayErrorBox.setVisibility(View.GONE);
        if (overlayProgress != null) overlayProgress.setVisibility(View.VISIBLE);
        overlayBlankRetries = 0;
        lastOverlayBlankUrl = "";
        lastOverlayMainUrl = target;
        LogBus.add("overlay renderer recovered -> " + target);
        nw.loadUrl(target);
    }

    // ---------------- Flow ----------------

    private void startFlow() {
        webModeApplied = prefs.isWebMode();
        demoModeApplied = prefs.isDemoMode();
        if (demoModeApplied) {
            enterDemoMode();
            return;
        }
        demoMode = false;
        if (prefs.probeOnStart()) runProbe(false);
        if (webModeApplied) {
            enterWebMode();
        } else {
            if (EngineController.hasAuthCookie()) {
                loggedIn = true;
                startNative();
            } else {
                showLogin();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!started) return;
        String sig = prefs.themeSignature();
        if (!sig.equals(themeSignature)) {
            themeSignature = sig;
            recreate();
            return;
        }
        boolean web = prefs.isWebMode();
        boolean demo = prefs.isDemoMode();
        if (web != webModeApplied || demo != demoModeApplied) {
            // 工作模式（原生 / WebView / 演示）在设置页改变后重建主界面，统一走 startFlow。
            recreate();
            return;
        }
        if (bottomNav != null) {
            boolean dockGlass = prefs.dockGlassEnabled();
            if (bottomNav.isGlassEnabled() != dockGlass) bottomNav.setGlassEnabled(dockGlass);
            boolean dockLabels = prefs.dockLabelsEnabled();
            if (bottomNav.isLabelsVisible() != dockLabels) bottomNav.setLabelsVisible(dockLabels);
            // 从个人主页等独立 Activity 返回时，底栏选中态对齐当前标签（不把“我”误留在选中态）
            bottomNav.setSelectedIndex(currentTab);
        }
        int textScale = prefs.feedTextScale();
        if (appliedFeedTextScale != textScale) {
            appliedFeedTextScale = textScale;
            if (feedAdapter != null) feedAdapter.notifyDataSetChanged();
            if (searchAdapter != null) searchAdapter.notifyDataSetChanged();
        }
        if (!demo && !web && overlayMode == OVERLAY_NONE) {
            // Cookie may have been cleared elsewhere.
            if (EngineController.hasAuthCookie()) {
                loggedIn = true;
            } else {
                showLogin();
            }
        }
        int token = prefs.forceRefreshToken();
        if (token != lastForceRefreshToken) {
            lastForceRefreshToken = token;
            forceRefreshCurrentScreen();
        }
        updateAutoplayForTab();
        if (!demoMode) OfflineActionQueue.flushIfPossible(this, engine, null);
        if (overlayMode != OVERLAY_NONE && webOverlay != null && webOverlay.getVisibility() == View.VISIBLE) {
            setOverlayPlaybackActive(true);
        } else if (isNativeTabActive()) {
            pauseWebPageMedia(engineWebView);
        }
    }

    private boolean isNativeTabActive() {
        return overlayMode == OVERLAY_NONE && (currentTab == TAB_HOME || currentTab == TAB_SEARCH);
    }

    /** Settings -> 强制刷新当前界面: bypass lazy-refresh and re-fetch whatever screen is currently visible. */
    private void forceRefreshCurrentScreen() {
        LogBus.add("force refresh current screen: overlay=" + overlayMode + " tab=" + currentTab);
        if (demoMode) {
            if (currentTab == TAB_SEARCH && !lastSearchQuery.isEmpty()) doSearch();
            else { buildDemoFeeds(); updateNavSelection(TAB_HOME); }
            toast("已重置演示内容");
            return;
        }
        if (overlayMode == OVERLAY_WEB_MODE) {
            lastWebTabUrl = "";
            overlayProgress.setVisibility(View.VISIBLE);
            overlayWebView.loadUrl("https://x.com/home");
            toast("已强制刷新当前界面");
        } else if (overlayMode == OVERLAY_WEB_TAB) {
            String cur = overlayWebView.getUrl();
            String target = (cur != null && !cur.isEmpty() && !cur.startsWith("about:")) ? cur : lastWebTabUrl;
            if (target == null || target.isEmpty()) target = "https://x.com/home";
            lastWebTabUrl = "";
            loadTabUrl(target);
            toast("已强制刷新当前界面");
        } else if (overlayMode == OVERLAY_LOGIN) {
            overlayWebView.reload();
            toast("已强制刷新当前界面");
        } else if (currentTab == TAB_HOME) {
            if (!EngineController.hasAuthCookie()) {
                showLogin();
                return;
            }
            pendingHomeRefresh = true;
            pendingHomeAppend = false;
            homeLoadingMore = false;
            homeFillActive = false;
            homeTrimmedThisCycle = false;
            scrollHomeToTopOnNextRefresh = true;
            homeBottomCursor = "";
            swipeRefresh.setRefreshing(true);
            final int tabAtReq = homeTimelineTab;
            engine.refreshHome(activeHomeOp(), (ok, err, method) -> {
                if (tabAtReq != homeTimelineTab) return;
                if (!ok) {
                    pendingHomeRefresh = false;
                    swipeRefresh.setRefreshing(false);
                    toast(getString(R.string.feed_refresh_failed) + "（" + err + "）");
                }
            });
            scheduleHomeTimeout();
            toast("正在强制刷新当前界面");
        } else if (currentTab == TAB_SEARCH) {
            String q = searchInput.getText().toString().trim();
            if (!q.isEmpty()) {
                doSearch();
            } else {
                searchStatus.setVisibility(View.VISIBLE);
                searchStatus.setText(R.string.search_empty);
                searchList.setVisibility(View.GONE);
            }
            toast("已强制刷新当前界面");
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("tab", currentTab);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (feedAdapter != null) feedAdapter.pauseAutoplay();
        if (searchAdapter != null) searchAdapter.pauseAutoplay();
        pauseWebPageMedia(engineWebView);
        if (overlayMode != OVERLAY_NONE) setOverlayPlaybackActive(false);
        saveScrollPosition();
        try {
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {}
    }

    private void saveScrollPosition() {
        if (feedList == null) return;
        LinearLayoutManager lm = (LinearLayoutManager) feedList.getLayoutManager();
        if (lm == null) return;
        int pos = lm.findFirstVisibleItemPosition();
        View v = lm.findViewByPosition(pos);
        int off = v == null ? 0 : v.getTop() - feedList.getPaddingTop();
        prefs.saveFeedScroll(Math.max(0, pos), off);
    }

    private void restoreScrollIfNeeded() {
        int pos = prefs.feedScrollPos();
        if (pos > 0 && pos < feed.size()) {
            LinearLayoutManager lm = (LinearLayoutManager) feedList.getLayoutManager();
            if (lm != null) lm.scrollToPositionWithOffset(pos, prefs.feedScrollOff());
        }
    }

    // ---------------- Login ----------------

    private static final String PAUSE_PAGE_MEDIA_JS =
            "(function(){try{var m=document.querySelectorAll('video,audio');for(var i=0;i<m.length;i++){try{m[i].pause();m[i].muted=true;}catch(e){}}}catch(e){}try{if(window.speechSynthesis)window.speechSynthesis.cancel();}catch(e){}})()";

    private void pauseWebPageMedia(android.webkit.WebView wv) {
        if (wv == null) return;
        try { wv.evaluateJavascript(PAUSE_PAGE_MEDIA_JS, null); } catch (Throwable ignored) {}
    }

    /** WebView audio keeps playing when GONE unless explicitly paused; hidden overlay tabs must be silenced too. */
    private void setOverlayPlaybackActive(boolean active) {
        if (overlayWebView == null) return;
        try {
            if (active) {
                overlayWebView.onResume();
            } else {
                pauseWebPageMedia(overlayWebView);
                // Do NOT call overlayWebView.pauseTimers()/resumeTimers() here: those are
                // process-wide across every WebView, so hiding the overlay would freeze the
                // background engine WebView's JS timers (hook ready + X's own GraphQL traffic).
                overlayWebView.onPause();
            }
        } catch (Throwable ignored) {}
    }

    private void showLogin() {
        if (feedAdapter != null) feedAdapter.pauseAutoplay();
        if (searchAdapter != null) searchAdapter.pauseAutoplay();
        closeOverlayPopup();
        if (overlayErrorBox != null) overlayErrorBox.setVisibility(View.GONE);
        overlayMode = OVERLAY_LOGIN;
        loggedIn = false;
        nativeShell.setVisibility(View.GONE);
        webOverlay.setVisibility(View.VISIBLE);
        webOverlay.setPadding(0, 0, 0, 0);
        webOverlay.setBackgroundColor(Color.BLACK);
        loginBar.setVisibility(View.VISIBLE);
        floatingSettings.setVisibility(View.VISIBLE);
        setFloatingTopMargin(72);
        floatingSettings.bringToFront();
        overlayProgress.setVisibility(View.VISIBLE);
        overlayWebView.setVisibility(View.VISIBLE);
        setOverlayPlaybackActive(true);
        lastWebTabUrl = "";
        overlayBlankRetries = 0;
        lastOverlayBlankUrl = "";
        String loginUrl = "https://x.com/i/flow/login";
        lastOverlayMainUrl = loginUrl;
        overlayWebView.loadUrl(loginUrl);
        updateBackToTopVisibility();
        LogBus.add("show login overlay");
    }

    private void maybeLoginSuccess(String url) {
        if (!EngineController.hasAuthCookie()) return;
        if (url != null && (url.contains("/i/flow/") || url.contains("/login") || url.contains("/account/access"))) return;
        try {
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {}
        closeOverlayPopup();
        if (overlayErrorBox != null) overlayErrorBox.setVisibility(View.GONE);
        if (overlayBlankWatchdog != null) main.removeCallbacks(overlayBlankWatchdog);
        LogBus.add("login success at " + url);
        loginBar.setVisibility(View.GONE);
        floatingSettings.setVisibility(View.GONE);
        overlayMode = OVERLAY_NONE;
        setOverlayPlaybackActive(false);
        webOverlay.setVisibility(View.GONE);
        nativeShell.setVisibility(View.VISIBLE);
        loggedIn = true;
        startNative();
    }

    // ---------------- Native mode ----------------

    private void startNative() {
        loggedIn = EngineController.hasAuthCookie();
        if (!loggedIn) {
            showLogin();
            return;
        }
        overlayMode = OVERLAY_NONE;
        setOverlayPlaybackActive(false);
        webOverlay.setVisibility(View.GONE);
        nativeShell.setVisibility(View.VISIBLE);
        floatingSettings.setVisibility(View.GONE);
        selectTab(currentTab, false);

        if (feed.isEmpty()) {
            pendingHomeRefresh = true;
            homeRefreshReqTag = "";
            homeLoadMoreTag = "";
            showFeedEmptyLoading();
            scheduleHomeTimeout();
            kickStartupRefreshIfNeeded(2600);
        } else {
            // Cached feed is shown immediately, but do not freeze it: request fresh timeline in background.
            pendingHomeRefresh = true;
            homeRefreshReqTag = "";
            homeLoadMoreTag = "";
            LogBus.add("startup: refreshing cached feed in background");
            scheduleHomeTimeout();
            kickStartupRefreshIfNeeded(2600);
        }
        engine.loadHome();
        engine.requestScriptsNow();
    }

    private void kickStartupRefreshIfNeeded(long delayMs) {
        if (startupRefreshKick) return;
        startupRefreshKick = true;
        main.postDelayed(() -> {
            startupRefreshKick = false;
            if (!pendingHomeRefresh || overlayMode != OVERLAY_NONE || currentTab != TAB_HOME || !loggedIn) return;
            if (engine == null) return;
            if (!engine.isHookReady()) {
                // Engine may still be booting the X page; retry shortly instead of giving up.
                kickStartupRefreshIfNeeded(1000);
                return;
            }
            final int tabAtReq = homeTimelineTab;
            final String opAtReq = activeHomeOp();
            LogBus.add("startup: engine hook ready, sending explicit refreshHome op=" + opAtReq);
            homeRefreshReqTag = engine.refreshHome(opAtReq, (ok, err, method) -> {
                if (tabAtReq != homeTimelineTab) return;
                if (!ok) {
                    LogBus.add("startup refreshHome failed: " + err);
                    homeRefreshReqTag = "";
                    boolean transientErr = err != null && (err.contains("缺少接口编号")
                            || err.contains("缺少鉴权请求头") || err.contains("Failed to fetch")
                            || err.contains("未响应") || err.contains("超时"));
                    if (transientErr && pendingHomeRefresh) {
                        // Page may still be capturing its first GraphQL headers; retry soon.
                        // Keep the original 18s timeout running instead of resetting it each retry.
                        kickStartupRefreshIfNeeded(1800);
                        return;
                    }
                    pendingHomeRefresh = false;
                    swipeRefresh.setRefreshing(false);
                }
            });
            scheduleHomeTimeout();
        }, delayMs);
    }

    // ---------------- Demo mode (免登录本地示例) ----------------

    private void enterDemoMode() {
        demoMode = true;
        demoModeApplied = true;
        webModeApplied = false;
        overlayMode = OVERLAY_NONE;
        loggedIn = false;
        if (feedAdapter != null) feedAdapter.pauseAutoplay();
        if (searchAdapter != null) searchAdapter.pauseAutoplay();
        closeOverlayPopup();
        setOverlayPlaybackActive(false);
        if (overlayErrorBox != null) overlayErrorBox.setVisibility(View.GONE);
        if (webOverlay != null) webOverlay.setVisibility(View.GONE);
        loginBar.setVisibility(View.GONE);
        floatingSettings.setVisibility(View.GONE);
        nativeShell.setVisibility(View.VISIBLE);
        pendingHomeRefresh = false;
        pendingHomeAppend = false;
        homeLoadingMore = false;
        homeFillActive = false;
        if (homeTimeoutRunnable != null) main.removeCallbacks(homeTimeoutRunnable);
        swipeRefresh.setRefreshing(false);
        feedFromCache = false;
        feedNeedsRepair = false;
        buildDemoFeeds();
        searchResults.clear();
        searchAdapter.setItems(searchResults);
        searchList.setVisibility(View.GONE);
        searchStatus.setVisibility(View.VISIBLE);
        searchStatus.setText("演示模式：输入关键词，本地搜索示例帖子和用户");
        if (searchInput != null) searchInput.setText("");
        lastSearchQuery = "";
        tvCachedTag.setText("演示模式 · 本地示例");
        selectTab(TAB_HOME, false);
        updateBackToTopVisibility();
        updateAutoplayForTab();
        LogBus.add("enter demo mode: local posts=" + (demoForYou.size() + demoFollowing.size()));
    }

    private void buildDemoFeeds() {
        demoForYou.clear();
        demoFollowing.clear();
        List<Tweet> all = DemoContent.allTweets();
        demoForYou.addAll(all);
        demoFollowing.addAll(DemoContent.followingFrom(all));
        feed.clear();
        feed.addAll(homeTimelineTab == HOME_TAB_FOLLOWING ? demoFollowing : demoForYou);
        homeBottomCursor = "";
        if (feedAdapter != null) feedAdapter.setItems(feed);
        if (feed.isEmpty()) feedEmptyBox.setVisibility(View.VISIBLE); else { stopFeedSkeleton(); feedEmptyBox.setVisibility(View.GONE); }
        feedFromCache = false;
        tvCachedTag.setVisibility(View.VISIBLE);
    }

    private void showFeedEmptyLoading() {
        feedEmptyBox.setVisibility(View.VISIBLE);
        feedLoadingBar.setVisibility(View.VISIBLE);
        tvFeedStatus.setText(R.string.feed_loading);
        tvCachedTag.setVisibility(View.GONE);
        stopFeedSkeleton();
        View skel = findViewById(R.id.feedSkeleton);
        if (skel != null) {
            skel.setAlpha(1f);
            skel.setVisibility(View.VISIBLE);
            feedSkeletonAnim = android.animation.ObjectAnimator.ofFloat(skel, "alpha", 0.45f, 0.95f);
            feedSkeletonAnim.setDuration(850);
            feedSkeletonAnim.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            feedSkeletonAnim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            feedSkeletonAnim.start();
        }
        setFeedEmptyChromeVisible(false);
    }

    private void showFeedEmptyIdle() {
        feedEmptyBox.setVisibility(View.VISIBLE);
        feedLoadingBar.setVisibility(View.GONE);
        tvFeedStatus.setText("下拉即可刷新主页");
        stopFeedSkeleton();
        setFeedEmptyChromeVisible(true);
    }

    private void stopFeedSkeleton() {
        if (feedSkeletonAnim != null) {
            feedSkeletonAnim.cancel();
            feedSkeletonAnim = null;
        }
        View skel = findViewById(R.id.feedSkeleton);
        if (skel != null) {
            skel.animate().cancel();
            skel.clearAnimation();
            skel.setAlpha(1f);
            skel.setVisibility(View.GONE);
        }
    }

    private void setFeedEmptyChromeVisible(boolean visible) {
        int vis = visible ? View.VISIBLE : View.GONE;
        View logo = findViewById(R.id.ivFeedEmptyLogo);
        View title = findViewById(R.id.tvFeedEmptyTitle);
        View desc = findViewById(R.id.tvFeedEmptyDesc);
        if (logo != null) logo.setVisibility(vis);
        if (title != null) title.setVisibility(vis);
        if (desc != null) desc.setVisibility(vis);
    }

    private void scheduleHomeTimeout() {
        if (homeTimeoutRunnable != null) main.removeCallbacks(homeTimeoutRunnable);
        homeTimeoutRunnable = () -> {
            if (!pendingHomeRefresh) return;
            if (feed.isEmpty()) {
                // 首屏还在加载：停止转圈，但继续等待首次数据到达
                swipeRefresh.setRefreshing(false);
                showFeedEmptyIdle();
                LogBus.add("home initial load still waiting");
            } else {
                pendingHomeRefresh = false;
                homeRefreshReqTag = "";
                swipeRefresh.setRefreshing(false);
                LogBus.add("home refresh timeout");
            }
        };
        main.postDelayed(homeTimeoutRunnable, 18000);
    }

    private void manualRefreshHome() {
        if (overlayMode == OVERLAY_WEB_MODE) {
            swipeRefresh.setRefreshing(false);
            return;
        }
        if (demoMode) {
            swipeRefresh.setRefreshing(false);
            buildDemoFeeds();
            feedList.scrollToPosition(0);
            toast("已重置演示内容");
            return;
        }
        if (!EngineController.hasAuthCookie()) {
            swipeRefresh.setRefreshing(false);
            showLogin();
            return;
        }
        if (pendingHomeRefresh) {
            swipeRefresh.setRefreshing(true);
            scheduleHomeTimeout();
            return;
        }
        requestHomeRefresh("pull-to-refresh", true);
    }

    private void requestHomeRefresh(String reason, boolean showSpinner) {
        if (engine == null) {
            if (showSpinner) swipeRefresh.setRefreshing(false);
            return;
        }
        if (overlayMode != OVERLAY_NONE || currentTab != TAB_HOME) {
            if (showSpinner) swipeRefresh.setRefreshing(false);
            return;
        }
        pendingHomeRefresh = true;
        pendingHomeAppend = false;
        homeLoadingMore = false;
        homeLoadSeq++; // 使在途 loadMore 的回调/超时失效，避免旧追加覆盖刷新
        homeLoadMoreTag = "";
        homeRefreshReqTag = "";
        homeFillActive = false;
        homeTrimmedThisCycle = false;
        if (showSpinner) scrollHomeToTopOnNextRefresh = true;
        final int tabAtReq = homeTimelineTab;
        final String opAtReq = activeHomeOp();
        LogBus.add("home refresh request: " + reason + " op=" + opAtReq);
        if (showSpinner) swipeRefresh.setRefreshing(true);
        homeRefreshReqTag = engine.refreshHome(opAtReq, (ok, err, method) -> {
            if (tabAtReq != homeTimelineTab) return;
            if (!ok) {
                LogBus.add("home refresh action failed (" + reason + "): " + err);
                if (err != null && (err.contains("缺少接口编号") || err.contains("缺少鉴权请求头")
                        || err.contains("Failed to fetch") || err.contains("未响应") || err.contains("超时"))) {
                    LogBus.add("home refresh: reloading engine page as fallback");
                    homeRefreshReqTag = "";
                    engine.reloadHome();
                    scheduleHomeTimeout();
                    return; // keep waiting; reloaded page's own HomeTimeline payload will be accepted
                }
                pendingHomeRefresh = false;
                homeRefreshReqTag = "";
                swipeRefresh.setRefreshing(false);
                if (feed.isEmpty()) showFeedEmptyIdle();
                toast(getString(R.string.feed_refresh_failed) + "（" + err + "）");
            }
        });
        scheduleHomeTimeout();
    }

    private void maybeLoadMoreHome() {
        if (demoMode) return;
        if (homeLoadingMore || pendingHomeAppend || pendingHomeRefresh) return;
        if (overlayMode != OVERLAY_NONE || currentTab != TAB_HOME) return;
        if (!loggedIn || feed.isEmpty()) return;
        if (homeBottomCursor.isEmpty()) {
            if (homeFillActive) {
                homeFillActive = false;
                LogBus.add("home fill stopped: no bottom cursor");
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastBottomRefreshAt > 6000) {
                lastBottomRefreshAt = now;
                LogBus.add("home bottom reached without cursor; refreshing newest");
                requestHomeRefresh("bottom-no-cursor", false);
            }
            return;
        }
        requestHomeLoadMore(false);
    }

    private void requestHomeLoadMore(final boolean forFill) {
        if (homeLoadingMore || pendingHomeAppend) return;
        homeLoadingMore = true;
        pendingHomeAppend = true;
        if (forFill) {
            LogBus.add("home fill loadMore page=" + homeFillPages
                    + " score=" + store.totalScore(feed) + " size=" + feed.size());
        } else {
            LogBus.add("home loadMore request");
        }
        final int loadSeq = ++homeLoadSeq;
        final int tabAtReq = homeTimelineTab;
        final String opAtReq = activeHomeOp();
        homeLoadMoreTag = engine.loadMoreHome(homeBottomCursor, opAtReq, (ok, err, method) -> {
            if (tabAtReq != homeTimelineTab || loadSeq != homeLoadSeq) return;
            if (!ok) {
                if (loadSeq != homeLoadSeq) return;
                homeLoadingMore = false;
                pendingHomeAppend = false;
                homeLoadMoreTag = "";
                LogBus.add("home loadMore action failed" + (forFill ? " (fill)" : "") + ": " + err);
                if (forFill) {
                    homeFillActive = false;
                    return;
                }
                if (err != null && err.contains("没有更多内容")) {
                    long now = System.currentTimeMillis();
                    if (now - lastBottomRefreshAt > 6000) {
                        lastBottomRefreshAt = now;
                        toast("已到最早内容，刷新最新帖子");
                        requestHomeRefresh("bottom-end-refresh", false);
                    }
                } else {
                    toast("加载更多失败：" + (err == null ? "未知错误" : err));
                }
            }
        });
        main.postDelayed(() -> {
            if (loadSeq == homeLoadSeq && homeLoadingMore) {
                homeLoadingMore = false;
                pendingHomeAppend = false;
                homeLoadMoreTag = "";
                if (forFill) homeFillActive = false;
                LogBus.add("home loadMore timeout" + (forFill ? " (fill)" : ""));
            }
        }, 15000);
    }

    /** 按预算补满主页：自动向更早翻页，直到分数 >= 420 触发一次裁剪或没有更多内容。 */
    private void continueHomeFillIfNeeded() {
        if (!homeFillActive) return;
        if (homeTrimmedThisCycle) {
            homeFillActive = false;
            LogBus.add("home fill stop after trim: size=" + feed.size()
                    + " score=" + store.totalScore(feed));
            return;
        }
        if (feed.isEmpty()) {
            homeFillActive = false;
            return;
        }
        int score = store.totalScore(feed);
        if (score >= prefs.homeScoreLimit()) {
            homeFillActive = false;
            LogBus.add("home fill already at limit: score=" + score);
            return;
        }
        if (homeBottomCursor.isEmpty()) {
            homeFillActive = false;
            LogBus.add("home fill reached end (no cursor): size=" + feed.size() + " score=" + score);
            return;
        }
        if (homeFillPages >= 40) {
            homeFillActive = false;
            LogBus.add("home fill page cap reached: size=" + feed.size() + " score=" + score);
            return;
        }
        if (homeLoadingMore || pendingHomeAppend || pendingHomeRefresh) return;
        if (overlayMode != OVERLAY_NONE || currentTab != TAB_HOME || !loggedIn) {
            homeFillActive = false;
            return;
        }
        homeFillPages++;
        requestHomeLoadMore(true);
    }

    /** 分数达到设置上限时删最旧的 40 条（列表尾部最旧），并刷新列表/缓存。 */
    private boolean enforceHomeBudget() {
        boolean trimmed = store.trimToBudget(feed);
        if (trimmed) {
            feedAdapter.setItems(feed);
            LogBus.add("home budget trim oldest 40 -> size=" + feed.size()
                    + " score=" + store.totalScore(feed));
        }
        return trimmed;
    }

    private static boolean hasUserInfo(Tweet t) {
        return t != null && t.screenName != null && !t.screenName.isEmpty()
                && t.avatar != null && !t.avatar.isEmpty();
    }

    private void triggerRefreshAfterPost() {
        main.postDelayed(() -> {
            if (loggedIn && overlayMode == OVERLAY_NONE) {
                pendingHomeRefresh = true;
                pendingHomeAppend = false;
                homeLoadingMore = false;
                homeLoadSeq++;
                homeLoadMoreTag = "";
                homeRefreshReqTag = "";
                homeFillActive = false;
                homeTrimmedThisCycle = false;
                final int tabAtReq = homeTimelineTab;
                homeRefreshReqTag = engine.refreshHome(activeHomeOp(), (ok, err, method) -> {
                    if (tabAtReq != homeTimelineTab) return;
                    if (!ok) {
                        pendingHomeRefresh = false;
                        homeRefreshReqTag = "";
                        swipeRefresh.setRefreshing(false);
                    }
                });
                scheduleHomeTimeout();
            }
        }, 1500);
    }

    private void enterWebMode() {
        if (feedAdapter != null) feedAdapter.pauseAutoplay();
        if (searchAdapter != null) searchAdapter.pauseAutoplay();
        overlayMode = OVERLAY_WEB_MODE;
        nativeShell.setVisibility(View.GONE);
        loginBar.setVisibility(View.GONE);
        webOverlay.setVisibility(View.VISIBLE);
        webOverlay.setPadding(0, 0, 0, 0);
        webOverlay.setBackgroundColor(Color.BLACK);
        floatingSettings.setVisibility(View.VISIBLE);
        setFloatingTopMargin(10);
        floatingSettings.bringToFront();
        overlayProgress.setVisibility(View.VISIBLE);
        overlayWebView.setVisibility(View.VISIBLE);
        setOverlayPlaybackActive(true);
        lastWebTabUrl = "";
        overlayWebView.loadUrl("https://x.com/home");
        updateBackToTopVisibility();
        LogBus.add("enter full webview mode");
    }

    private void exitWebModeToNative() {
        if (!EngineController.hasAuthCookie()) {
            showLogin();
            return;
        }
        loggedIn = true;
        overlayMode = OVERLAY_NONE;
        setOverlayPlaybackActive(false);
        webOverlay.setVisibility(View.GONE);
        floatingSettings.setVisibility(View.GONE);
        nativeShell.setVisibility(View.VISIBLE);
        startNative();
    }

    private void setFloatingTopMargin(int dp) {
        ViewGroup.LayoutParams lp = floatingSettings.getLayoutParams();
        if (lp instanceof FrameLayout.LayoutParams) {
            ((FrameLayout.LayoutParams) lp).topMargin = dp(dp);
            floatingSettings.setLayoutParams(lp);
        }
    }

    // ---------------- Tabs ----------------

    private void selectTab(int tab) {
        selectTab(tab, false);
    }

    private void selectTab(int tab, boolean force) {
        if (tab == TAB_PROFILE && overlayMode != OVERLAY_WEB_MODE) {
            openMyProfile();
            return;
        }
        if (tab >= TAB_NOTIF && overlayMode != OVERLAY_WEB_MODE) {
            if (demoMode) {
                toast("演示模式仅提供主页、搜索和个人主页示例");
                updateNavSelection(currentTab);
                return;
            }
            // Web-reuse tabs need auth; if not logged in let the overlay web handle login itself.
            showWebTab(tab);
            return;
        }
        currentTab = tab;
        if (tab == TAB_HOME || tab == TAB_SEARCH) lastNativeTab = tab;
        overlayMode = OVERLAY_NONE;
        setOverlayPlaybackActive(false);
        webOverlay.setVisibility(View.GONE);
        webOverlay.setPadding(0, 0, 0, 0);
        nativeShell.setVisibility(View.VISIBLE);
        floatingSettings.setVisibility(View.GONE);

        if (tab == TAB_HOME) {
            tvTopTitle.setText(R.string.tab_home);
            homeTabBar.setVisibility(View.VISIBLE);
            updateHomeTabUi();
            swipeRefresh.setVisibility(View.VISIBLE);
            searchPage.setVisibility(View.GONE);
            tvCachedTag.setVisibility((demoMode || (feedFromCache && !feed.isEmpty())) ? View.VISIBLE : View.GONE);
            if (feed.isEmpty() && !pendingHomeRefresh) showFeedEmptyIdle();
            else if (!feed.isEmpty()) { stopFeedSkeleton(); feedEmptyBox.setVisibility(View.GONE); }
        } else if (tab == TAB_SEARCH) {
            tvTopTitle.setText(R.string.tab_search);
            homeTabBar.setVisibility(View.GONE);
            swipeRefresh.setVisibility(View.GONE);
            searchPage.setVisibility(View.VISIBLE);
            tvCachedTag.setVisibility(View.GONE);
        }
        updateNavSelection(tab);
        updateAutoplayForTab();
        if (tab == TAB_HOME) main.postDelayed(() -> autoTranslateList(feed), 500);
        else if (tab == TAB_SEARCH) main.postDelayed(() -> autoTranslateList(searchResults), 500);
    }

    /** 仅当前可见的原生标签页允许列表自动播放，切到网页/其他页立即暂停释放。 */
    private void updateAutoplayForTab() {
        updateBackToTopVisibility();
        if (feedAdapter == null || searchAdapter == null) return;
        if (overlayMode != OVERLAY_NONE || currentTab == TAB_NOTIF || currentTab == TAB_MSG || currentTab == TAB_PROFILE) {
            feedAdapter.pauseAutoplay();
            searchAdapter.pauseAutoplay();
            return;
        }
        if (currentTab == TAB_HOME) {
            searchAdapter.pauseAutoplay();
            feedAdapter.resumeAutoplay();
        } else if (currentTab == TAB_SEARCH) {
            feedAdapter.pauseAutoplay();
            searchAdapter.resumeAutoplay();
        } else {
            feedAdapter.pauseAutoplay();
            searchAdapter.pauseAutoplay();
        }
    }

    private void openMyProfile() {
        if (feedAdapter != null) feedAdapter.pauseAutoplay();
        if (searchAdapter != null) searchAdapter.pauseAutoplay();
        if (demoMode) {
            openProfileByScreenName("ChenXi_XFW", null);
            return;
        }
        if (!EngineController.hasAuthCookie()) {
            showLogin();
            return;
        }
        String saved = prefs.selfScreenName();
        if (saved != null && !saved.isEmpty()) {
            openProfileByScreenName(saved);
            return;
        }
        if (engine != null && engine.isHookReady()) {
            engine.getProfileUrl(u -> {
                String sn = screenNameFromProfileUrl(u);
                if (!sn.isEmpty()) {
                    prefs.setSelfScreenName(sn);
                    openProfileByScreenName(sn);
                } else {
                    showWebTab(TAB_PROFILE);
                }
            });
            return;
        }
        showWebTab(TAB_PROFILE);
    }

    private void openProfileByScreenName(String raw) {
        openProfileByScreenName(raw, null);
    }

    private void openProfileByScreenName(String raw, Tweet seed) {
        String sn = raw == null ? "" : raw.trim();
        if (sn.startsWith("@")) sn = sn.substring(1);
        if (sn.isEmpty()) {
            XfwToast.show(this, "无法获取用户名");
            return;
        }
        Intent i = new Intent(this, ProfileActivity.class);
        i.putExtra(ProfileActivity.EXTRA_SCREEN_NAME, sn);
        if (demoMode) i.putExtra("demo_mode", true);
        ProfileActivity.putSeedExtras(i, seed);
        startActivity(i);
    }

    private static String screenNameFromProfileUrl(String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            Uri u = Uri.parse(url);
            String host = u.getHost() == null ? "" : u.getHost();
            if (!host.endsWith("x.com") && !host.endsWith("twitter.com")) return "";
            List<String> seg = u.getPathSegments();
            if (seg == null || seg.isEmpty()) return "";
            String first = seg.get(0);
            if (first.startsWith("@")) first = first.substring(1);
            if (first.isEmpty() || "home".equalsIgnoreCase(first) || "i".equalsIgnoreCase(first)
                    || "settings".equalsIgnoreCase(first) || "explore".equalsIgnoreCase(first)
                    || "search".equalsIgnoreCase(first) || "notifications".equalsIgnoreCase(first)) return "";
            return first;
        } catch (Throwable t) {
            return "";
        }
    }

    private void showWebTab(int tab) {
        if (feedAdapter != null) feedAdapter.pauseAutoplay();
        if (searchAdapter != null) searchAdapter.pauseAutoplay();
        String url = "";
        String title = "";
        if (tab == TAB_NOTIF) {
            url = "https://x.com/notifications";
            title = getString(R.string.tab_notifications);
        } else if (tab == TAB_MSG) {
            url = "https://x.com/i/chat";
            title = getString(R.string.tab_messages);
        } else if (tab == TAB_PROFILE) {
            title = getString(R.string.tab_profile);
            if (!EngineController.hasAuthCookie()) {
                showLogin();
                return;
            }
            overlayMode = OVERLAY_WEB_TAB;
            currentTab = tab;
            updateNavSelection(tab);
            tvTopTitle.setText(title);
            showWebTabOverlay("", title, true);
            engine.getProfileUrl(u -> {
                if (currentTab != TAB_PROFILE || overlayMode != OVERLAY_WEB_TAB) return;
                String target = (u != null && u.startsWith("https://x.com/")) ? u : "https://x.com/settings/account";
                loadTabUrl(target);
            });
            return;
        }
        if (url.isEmpty()) return;
        overlayMode = OVERLAY_WEB_TAB;
        currentTab = tab;
        updateNavSelection(tab);
        tvTopTitle.setText(title);
        showWebTabOverlay(url, title, false);
    }

    private void showWebTabOverlay(String url, String title, boolean deferLoad) {
        if (feedAdapter != null) feedAdapter.pauseAutoplay();
        if (searchAdapter != null) searchAdapter.pauseAutoplay();
        webOverlay.setVisibility(View.VISIBLE);
        webOverlay.setBackgroundColor(Color.TRANSPARENT);
        loginBar.setVisibility(View.GONE);
        floatingSettings.setVisibility(View.GONE);
        applyTabInsets();
        root.post(this::applyTabInsets);
        updateBackToTopVisibility();
        overlayWebView.setVisibility(View.VISIBLE);
        setOverlayPlaybackActive(true);
        if (!deferLoad && url != null && !url.isEmpty()) loadTabUrl(url);
    }

    private void applyTabInsets() {
        if (topBar == null || bottomNav == null || root == null) return;
        int top = topBar.getBottom();
        int bottom = root.getHeight() - bottomNav.getTop();
        webOverlay.setPadding(0, Math.max(0, top), 0, Math.max(0, bottom));
    }

    private void loadTabUrl(String url) {
        String cur = overlayWebView.getUrl();
        if (url != null && !url.isEmpty() && url.equals(cur)) {
            return; // already on this page; keep the page state
        }
        lastWebTabUrl = url;
        overlayProgress.setVisibility(View.VISIBLE);
        overlayWebView.loadUrl(url);
    }

    private void updateNavSelection(int selected) {
        if (bottomNav != null) bottomNav.setSelectedIndex(selected);
    }

    private static boolean isSafeExternalScheme(String scheme) {
        if (scheme == null) return false;
        String s = scheme.toLowerCase();
        return "mailto".equals(s) || "tel".equals(s) || "sms".equals(s);
    }

    private static boolean isTrustedXHost(String host) {
        if (host == null) return false;
        host = host.toLowerCase();
        return host.equals("x.com") || host.endsWith(".x.com")
                || host.equals("twitter.com") || host.endsWith(".twitter.com");
    }

    private static boolean isTrustedXUrl(String url) {
        if (url == null) return false;
        try {
            Uri u = Uri.parse(url);
            return "https".equalsIgnoreCase(u.getScheme()) && isTrustedXHost(u.getHost());
        } catch (Throwable t) {
            return false;
        }
    }

    private static int guardTabForUrl(String url) {
        try {
            Uri u = Uri.parse(url);
            String path = u.getPath();
            if (path != null && (path.startsWith("/explore") || path.startsWith("/search"))) {
                return TAB_SEARCH;
            }
        } catch (Throwable ignored) {}
        return TAB_HOME;
    }

    private static boolean isGuardTargetUrl(String url) {
        if (url == null) return false;
        try {
            Uri u = Uri.parse(url);
            String host = u.getHost();
            if (host == null) return false;
            if (!isTrustedXHost(host)) {
                return false;
            }
            String path = u.getPath();
            if (path == null) return false;
            return path.equals("/home") || path.startsWith("/explore") || path.startsWith("/search");
        } catch (Throwable t) {
            return false;
        }
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int r;
            while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            LogBus.add("read asset failed: " + name + " " + t);
            return "";
        }
    }

    private class OverlayBridge {
        @JavascriptInterface
        public boolean onTabClick(String kind, String href) {
            String cur = null;
            try { cur = overlayWebView != null ? overlayWebView.getUrl() : null; } catch (Throwable ignored) {}
            if (!isTrustedXUrl(cur)) {
                LogBus.add("web tab guard: rejected call from untrusted page " + cur);
                return false;
            }
            if (!"home".equals(kind) && !"search".equals(kind) && !"explore".equals(kind)) return false;
            if (prefs.tabGuard() && overlayMode == OVERLAY_WEB_TAB) {
                final boolean toSearch = "search".equals(kind) || "explore".equals(kind)
                        || (href != null && (href.contains("/search") || href.contains("/explore")));
                LogBus.add("web tab guard: intercepted " + kind + " (" + href + ") -> "
                        + (toSearch ? "search" : "home"));
                main.post(() -> {
                    if (overlayMode == OVERLAY_WEB_TAB) selectTab(toSearch ? TAB_SEARCH : TAB_HOME);
                });
                return true;
            }
            return false;
        }
    }

    @Override
    public void onBackPressed() {
        if (overlayMode == OVERLAY_WEB_TAB) {
            // 从通知/消息/个人页返回时，回到进入网页标签前的原生标签（主页或搜索）
            lastBackPressAt = 0L;
            selectTab(lastNativeTab == TAB_SEARCH ? TAB_SEARCH : TAB_HOME);
            return;
        }
        if (overlayMode == OVERLAY_WEB_MODE) {
            lastBackPressAt = 0L;
            finish();
            return;
        }
        if (overlayMode == OVERLAY_NONE && currentTab != TAB_HOME) {
            lastBackPressAt = 0L;
            selectTab(TAB_HOME);
            return;
        }
        // 主界面二级返回：第一次提示，2 秒内再按一次才真正退出。
        long now = SystemClock.uptimeMillis();
        if (now - lastBackPressAt <= 2000L) {
            lastBackPressAt = 0L;
            super.onBackPressed();
        } else {
            lastBackPressAt = now;
            toast(R.string.double_back_exit);
        }
    }

    // ---------------- Search ----------------

    private void doSearch() {
        final String q = searchInput.getText().toString().trim();
        if (q.isEmpty()) return;
        prefs.addSearchHistory(q);
        refreshSearchChips();
        if (demoMode) {
            doSearchDemo(q);
            return;
        }
        final long seq = ++searchSeq;
        searchLoading = true;
        searchLoadingMore = false;
        pendingSearchAppend = false;
        searchAppendTag = "";
        searchBottomCursor = "";
        lastSearchQuery = q;
        searchResults.clear();
        searchAdapter.setItems(searchResults);
        searchList.setVisibility(View.GONE);
        searchStatus.setVisibility(View.VISIBLE);
        searchStatus.setText("Top".equals(searchProduct) ? getString(R.string.search_loading)
                : "正在搜索" + SEARCH_TAB_LABELS[Math.max(0, Arrays.asList(SEARCH_PRODUCTS).indexOf(searchProduct))] + "…");
        engine.search(q, searchProduct, (ok, err, method) -> {
            if (!ok && searchLoading && seq == searchSeq) {
                searchLoading = false;
                searchStatus.setVisibility(View.VISIBLE);
                if (err != null && err.contains("缺少接口编号")) {
                    searchStatus.setText(R.string.search_need_engine);
                } else {
                    searchStatus.setText(getString(R.string.search_failed, err));
                }
            }
        });
        main.postDelayed(() -> {
            if (searchLoading && seq == searchSeq && searchResults.isEmpty()) {
                searchLoading = false;
                searchStatus.setVisibility(View.VISIBLE);
                searchStatus.setText(getString(R.string.search_failed, "请求超时"));
            }
        }, 22000);
    }

    private void doSearchDemo(String q) {
        lastSearchQuery = q;
        searchLoading = false;
        searchLoadingMore = false;
        searchResults.clear();
        String needle = q.toLowerCase(Locale.ROOT);
        List<Tweet> pool = new ArrayList<>();
        pool.addAll(demoForYou);
        for (Tweet t : demoFollowing) {
            boolean exists = false;
            for (Tweet p : pool) if (p.id != null && p.id.equals(t.id)) { exists = true; break; }
            if (!exists) pool.add(t);
        }
        if ("People".equals(searchProduct)) {
            List<String> seen = new ArrayList<>();
            for (Tweet t : pool) {
                if (t.screenName == null || t.name == null) continue;
                if (t.screenName.toLowerCase(Locale.ROOT).contains(needle)
                        || t.name.toLowerCase(Locale.ROOT).contains(needle)) {
                    if (!seen.contains(t.screenName.toLowerCase(Locale.ROOT))) {
                        seen.add(t.screenName.toLowerCase(Locale.ROOT));
                        searchResults.add(DemoContent.profileFor(t.screenName));
                    }
                }
            }
            for (String extra : new String[]{"ChenXi_XFW", "xfw_lab", "coast_line", "xiaxia_design"}) {
                if (extra.toLowerCase(Locale.ROOT).contains(needle) && !seen.contains(extra.toLowerCase(Locale.ROOT))) {
                    seen.add(extra.toLowerCase(Locale.ROOT));
                    searchResults.add(DemoContent.profileFor(extra));
                }
            }
        } else {
            for (Tweet t : pool) {
                if (t == null || t.isUser) continue;
                boolean textMatch = (t.text != null && t.text.toLowerCase(Locale.ROOT).contains(needle))
                        || (t.name != null && t.name.toLowerCase(Locale.ROOT).contains(needle))
                        || (t.screenName != null && t.screenName.toLowerCase(Locale.ROOT).contains(needle))
                        || (t.translation != null && t.translation.toLowerCase(Locale.ROOT).contains(needle));
                if (!textMatch) continue;
                if ("Media".equals(searchProduct) && (t.media == null || t.media.isEmpty())
                        && (t.quoted == null || t.quoted.media == null || t.quoted.media.isEmpty())) continue;
                searchResults.add(t);
            }
        }
        searchAdapter.setItems(searchResults);
        if (searchResults.isEmpty()) {
            searchList.setVisibility(View.GONE);
            searchStatus.setVisibility(View.VISIBLE);
            searchStatus.setText("演示模式：没有找到相关本地示例");
        } else {
            searchStatus.setVisibility(View.VISIBLE);
            searchStatus.setText("演示模式 · 本地搜索到 " + searchResults.size() + " 条结果");
            searchList.setVisibility(View.VISIBLE);
        }
    }

    /** 搜索列表不限条数：滚动到底持续向 SearchTimeline 请求下一页。 */
    private void maybeLoadMoreSearch() {
        if (demoMode) return;
        if (searchLoading || searchLoadingMore || pendingSearchAppend) return;
        if (currentTab != TAB_SEARCH || overlayMode != OVERLAY_NONE || !loggedIn) return;
        if (searchResults.isEmpty() || searchBottomCursor.isEmpty()) return;
        String cur = searchInput.getText().toString().trim();
        if (!cur.isEmpty() && !cur.equals(lastSearchQuery)) return;
        final long seq = searchSeq;
        searchLoadingMore = true;
        pendingSearchAppend = true;
        searchAppendTag = "";
        LogBus.add("search loadMore request: " + lastSearchQuery
                + " total=" + searchResults.size());
        searchAppendTag = engine.loadMoreSearch((ok, err, method) -> {
            if (!ok && pendingSearchAppend && seq == searchSeq) {
                searchLoadingMore = false;
                pendingSearchAppend = false;
                searchAppendTag = "";
                LogBus.add("search loadMore failed: " + err);
                if (err != null && err.contains("没有更多内容")) {
                    searchBottomCursor = "";
                }
            }
        });
        main.postDelayed(() -> {
            if (seq == searchSeq && (searchLoadingMore || pendingSearchAppend)) {
                searchLoadingMore = false;
                pendingSearchAppend = false;
                searchAppendTag = "";
                LogBus.add("search loadMore timeout");
            }
        }, 25000);
    }

    // ---------------- Engine callbacks ----------------

    @Override
    public void onEngineReady(String url, boolean hasAuth) {
        if (demoMode) return;
        OfflineActionQueue.flushIfPossible(this, engine, null);
        if (overlayMode == OVERLAY_LOGIN) {
            maybeLoginSuccess(url);
        }
        if (overlayMode == OVERLAY_NONE && currentTab == TAB_HOME && loggedIn && pendingHomeRefresh) {
            // Give the page's own HomeTimeline request a moment; if it does not satisfy the
            // pending refresh, issue an explicit refreshHome through the ready hook.
            kickStartupRefreshIfNeeded(900);
        }
    }

    @Override
    public void onGraphQLData(String op, JSONObject payload) {
        if (demoMode) return;
        if ("HomeTimeline".equals(op) || "HomeLatestTimeline".equals(op)) {
            // 离线下载构建器可能正在单独抓页；先广播原始 payload，再走原生主页既有逻辑（两条链路互不写入对方存储）。
            EngineBus.dispatchHome(payload);
            String payloadOp = payload.optString("homeOp", op);
            int payloadTab = "HomeLatestTimeline".equals(payloadOp) ? HOME_TAB_FOLLOWING : HOME_TAB_FORYOU;
            if (payloadTab != homeTimelineTab) {
                LogBus.add("home payload ignored (other timeline=" + payloadOp
                        + ", active=" + activeHomeOp() + ")");
                return;
            }
            handleHomePayload(payload);
        } else if ("TweetDetail".equals(op)) {
            EngineBus.dispatchDetail(payload);
        } else if ("SearchTimeline".equals(op)) {
            handleSearchPayload(payload);
        } else if ("Viewer".equals(op)) {
            JSONObject pj = payload.optJSONObject("profile");
            if (pj != null) {
                String sn = pj.optString("screenName", "");
                if (!sn.isEmpty()) prefs.setSelfScreenName(sn);
            }
        }
    }

    private void handleHomePayload(JSONObject payload) {
        boolean append = payload.optBoolean("append", false);
        String reqTag = payload.optString("reqTag", "");
        // 只有当前原生 refreshHome 的标记响应，或者启动/修复阶段尚未发显式请求时的页面自发时间线才可接受。
        // 否则页面自身在途的旧 HomeTimeline 响应会在下拉刷新期间抢先落地，表现为“刷新出之前刷过的帖子”。
        boolean refreshTagMatch = !homeRefreshReqTag.isEmpty() && homeRefreshReqTag.equals(reqTag);
        boolean passiveRefreshAllowed = homeRefreshReqTag.isEmpty() && (pendingHomeRefresh || feedNeedsRepair);
        boolean acceptRefresh = !append && (refreshTagMatch || passiveRefreshAllowed);
        boolean appendTagMatch = homeLoadMoreTag.isEmpty() || homeLoadMoreTag.equals(reqTag);
        boolean acceptAppend = append && (pendingHomeAppend || homeLoadingMore) && appendTagMatch;
        if (!acceptRefresh && !acceptAppend) {
            // 惰性刷新/过期追加：避免网页端刷新或已取消的 loadMore 覆盖当前列表
            LogBus.add("home payload ignored (" + (append ? "stale append" : "stale/lazy refresh")
                    + " reqTag=" + reqTag + " expected=" + homeRefreshReqTag + ")");
            return;
        }
        List<Tweet> incoming = parseTweets(payload);
        String bc = payload.optString("bottomCursor", "");
        if (!append && incoming.isEmpty() && !feed.isEmpty()) {
            // Keep existing posts if a refresh payload is empty/invalid instead of blanking the feed.
            LogBus.add("home refresh payload empty; keeping existing " + feed.size() + " posts");
            if (!bc.isEmpty()) homeBottomCursor = bc;
            pendingHomeRefresh = false;
            pendingHomeAppend = false;
            homeLoadingMore = false;
            homeRefreshReqTag = "";
            homeLoadMoreTag = "";
            swipeRefresh.setRefreshing(false);
            return;
        }
        String prevHomeCursor = homeBottomCursor;
        if (!bc.isEmpty()) homeBottomCursor = bc;
        if (append) homeLoadSeq++;
        boolean emptyAppend = false;
        boolean fillCursorAdvanced = false;
        boolean fillAppend = append && homeFillActive;
        int scoreBefore = store.totalScore(feed);
        if (append) {
            Set<String> existing = new HashSet<>();
            for (Tweet t : feed) TweetDedupe.mark(existing, t);
            List<Tweet> add = new ArrayList<>();
            for (Tweet t : incoming) {
                if (TweetDedupe.isDuplicate(existing, t)) continue;
                add.add(t);
            }
            feed.addAll(add);
            if (!add.isEmpty()) feedAdapter.appendItems(add);
            else {
                emptyAppend = true;
                fillCursorAdvanced = !bc.isEmpty() && !bc.equals(prevHomeCursor);
            }
            LogBus.add("home loadMore added: " + add.size() + " (incoming=" + incoming.size()
                    + ", cursorAdvanced=" + fillCursorAdvanced + ")");
        } else {
            // 刷新不再清空旧帖：新帖置顶合并进缓存列表，再由分数预算统一裁剪/补页。
            List<Tweet> fresh = dedupe(incoming);
            Set<String> seen = new HashSet<>();
            for (Tweet t : fresh) TweetDedupe.mark(seen, t);
            int keptOld = 0, droppedBroken = 0;
            for (Tweet old : feed) {
                if (old == null || old.id == null || old.id.isEmpty()) continue;
                if (TweetDedupe.isLegacyRetweetWrapper(old)) continue;
                if (TweetDedupe.isDuplicate(seen, old)) continue;
                if (!hasUserInfo(old)) { droppedBroken++; continue; }
                fresh.add(old);
                keptOld++;
            }
            feed.clear();
            feed.addAll(fresh);
            feedAdapter.setItems(feed);
            if (scrollHomeToTopOnNextRefresh) feedList.scrollToPosition(0);
            scrollHomeToTopOnNextRefresh = false;
            homeFillActive = true;
            homeTrimmedThisCycle = false;
            homeFillPages = 0;
            LogBus.add("home refresh merged: fresh=" + incoming.size() + " keptOld=" + keptOld
                    + " droppedBroken=" + droppedBroken + " size=" + feed.size()
                    + " scoreBefore=" + scoreBefore);
        }
        boolean trimmed = enforceHomeBudget();
        if (trimmed) homeTrimmedThisCycle = true;
        pendingHomeRefresh = false;
        pendingHomeAppend = false;
        homeLoadingMore = false;
        homeRefreshReqTag = "";
        homeLoadMoreTag = "";
        swipeRefresh.setRefreshing(false);
        feedFromCache = false;
        feedNeedsRepair = false;
        tvCachedTag.setVisibility(View.GONE);
        if (feed.isEmpty()) showFeedEmptyIdle(); else { stopFeedSkeleton(); feedEmptyBox.setVisibility(View.GONE); }
        store.saveFeed(feed, homeTimelineKey());
        publishHomePostKeys();
        autoTranslateList(incoming);
        int named = 0, avatars = 0;
        for (Tweet t : incoming) {
            if (t.screenName != null && !t.screenName.isEmpty()) named++;
            if (t.avatar != null && !t.avatar.isEmpty()) avatars++;
        }
        LogBus.add("home accepted: " + incoming.size() + " tweets (append=" + append
                + ", size=" + feed.size() + ", score=" + store.totalScore(feed)
                + ", named=" + named + ", avatars=" + avatars + ")");
        if (!append) {
            continueHomeFillIfNeeded();
        } else if (fillAppend) {
            // 刷新后的下一页可能和缓存旧帖重叠：只要 cursor 前进了就继续补页，
            // 只有空页且 cursor 没变/为空才算真正到底。
            if (emptyAppend && !fillCursorAdvanced) {
                homeFillActive = false;
                LogBus.add("home fill reached end (empty page without cursor progress): size=" + feed.size()
                        + " score=" + store.totalScore(feed));
            }
            continueHomeFillIfNeeded();
        } else if (emptyAppend) {
            long now = System.currentTimeMillis();
            if (now - lastBottomRefreshAt > 6000) {
                lastBottomRefreshAt = now;
                LogBus.add("home loadMore returned no new posts; refreshing newest");
                main.postDelayed(() -> {
                    if (loggedIn && overlayMode == OVERLAY_NONE && currentTab == TAB_HOME
                            && !pendingHomeRefresh && !feed.isEmpty()) {
                        requestHomeRefresh("bottom-empty-refresh", false);
                    }
                }, 400);
            }
        }
    }

    private void handleSearchPayload(JSONObject payload) {
        boolean append = payload.optBoolean("append", false);
        String reqTag = payload.optString("reqTag", "");
        if (append) {
            if (!pendingSearchAppend && !searchLoadingMore) return;
            if (!searchAppendTag.isEmpty() && !reqTag.isEmpty() && !searchAppendTag.equals(reqTag)) {
                LogBus.add("search append ignored (stale tag=" + reqTag + ", expected=" + searchAppendTag + ")");
                return;
            }
        } else if (!searchLoading) {
            return;
        }
        String rq = payload.optString("rawQuery", "");
        if (!rq.isEmpty() && !rq.equals(lastSearchQuery)) {
            LogBus.add("search payload ignored (stale query=" + rq + ", current=" + lastSearchQuery + ")");
            return;
        }
        String rp = payload.optString("product", "");
        if (!rp.isEmpty() && !rp.equalsIgnoreCase(searchProduct)) {
            LogBus.add("search payload ignored (stale product=" + rp + ", current=" + searchProduct + ")");
            return;
        }
        List<Tweet> parsed = "People".equals(searchProduct) ? parseUsers(payload) : parseTweets(payload);
        if (parsed.isEmpty() && "People".equals(searchProduct)) parsed = parseTweets(payload);
        List<Tweet> incoming = dedupe(parsed);
        String bc = payload.optString("bottomCursor", "");
        String prevCursor = searchBottomCursor;
        if (append) {
            // 追加页以 payload 为准；没有新 cursor 说明已经到底。
            searchBottomCursor = bc;
        } else if (!bc.isEmpty()) {
            searchBottomCursor = bc;
        }
        if (append) {
            Set<String> existing = new HashSet<>();
            for (Tweet t : searchResults) existing.add(t.id);
            List<Tweet> add = new ArrayList<>();
            for (Tweet t : incoming) if (!existing.contains(t.id)) add.add(t);
            if (!add.isEmpty()) {
                searchResults.addAll(add);
                searchAdapter.appendItems(add);
            }
            searchLoadingMore = false;
            pendingSearchAppend = false;
            searchAppendTag = "";
            if (add.isEmpty() && (bc.isEmpty() || bc.equals(prevCursor))) {
                searchBottomCursor = "";
            }
            autoTranslateList(incoming);
            LogBus.add("search loadMore added: " + add.size() + " total=" + searchResults.size()
                    + " hasMore=" + !searchBottomCursor.isEmpty());
            return;
        }
        searchResults.clear();
        searchResults.addAll(incoming);
        searchAdapter.setItems(searchResults);
        autoTranslateList(searchResults);
        searchLoading = false;
        searchLoadingMore = false;
        pendingSearchAppend = false;
        if (searchResults.isEmpty()) {
            searchStatus.setVisibility(View.VISIBLE);
            searchStatus.setText("People".equals(searchProduct) ? "没有找到相关用户" : "没有找到相关帖子");
            searchList.setVisibility(View.GONE);
        } else {
            searchStatus.setVisibility(View.GONE);
            searchList.setVisibility(View.VISIBLE);
        }
        LogBus.add("search results: " + incoming.size() + " hasMore=" + !searchBottomCursor.isEmpty());
    }

    @Override
    public void onEngineAction(String txId, boolean ok, String method, String error) {
        // Per-call callbacks handle user feedback; nothing global needed.
    }

    @Override
    public void onQueriesChanged(Map<String, String> ops) {
        LogBus.add("queries updated: " + ops.size());
    }

    private List<Tweet> parseTweets(JSONObject payload) {
        List<Tweet> out = new ArrayList<>();
        JSONArray arr = payload.optJSONArray("tweets");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) out.add(Tweet.fromJson(o));
            }
        }
        return out;
    }

    private List<Tweet> parseUsers(JSONObject payload) {
        List<Tweet> out = new ArrayList<>();
        JSONArray arr = payload.optJSONArray("users");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) out.add(Tweet.fromJson(o));
            }
        }
        return out;
    }

    private List<Tweet> dedupe(List<Tweet> in) {
        return TweetDedupe.dedupe(in);
    }

    /** Publishes the current home feed keys so offline cache selection never picks the same posts. */
    private void publishHomePostKeys() {
        Set<String> keys = new HashSet<>();
        for (Tweet t : feed) TweetDedupe.mark(keys, t);
        EngineBus.setHomePostKeys(keys);
    }

    // ---------------- TweetAdapter.Listener ----------------

    @Override
    public void onOpen(Tweet t) {
        if (t != null && t.isUser) {
            String sn = t.screenName == null ? "" : t.screenName.trim();
            if (!sn.isEmpty()) openProfileByScreenName(sn, t);
            return;
        }
        openDetail(t, false);
    }

    @Override
    public void onProfile(Tweet t) {
        if (t == null) return;
        String sn = t.screenName == null ? "" : t.screenName.trim();
        if (!sn.isEmpty()) openProfileByScreenName(sn, t);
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
        startActivity(i);
    }

    @Override
    public void onLink(Tweet t, String url) {
        if (url == null || url.isEmpty()) return;
        if (demoMode) {
            toast("演示模式不打开外部链接");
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

    private void autoTranslateList(List<Tweet> list) {
        if (demoMode) return;
        if (list == null || !prefs.autoTranslate()) return;
        TranslationService ts = TranslationService.get(this);
        if (ts.isAutoPausedGlobally()) return;
        // Only auto-translate what the user can actually see (plus a small prefetch window);
        // otherwise a 100-item cached feed floods the single auto worker and delays detail/search.
        int start = 0, end = Math.min(list.size(), 8);
        RecyclerView rv = list == feed ? feedList : (list == searchResults ? searchList : null);
        if (rv != null && rv.getLayoutManager() instanceof LinearLayoutManager) {
            LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
            int first = lm.findFirstVisibleItemPosition();
            int last = lm.findLastVisibleItemPosition();
            if (first >= 0 && last >= first) {
                start = Math.max(0, first - 1);
                end = Math.min(list.size(), last + 6);
            }
        }
        int queued = 0;
        for (int i = start; i < end; i++) {
            if (queued >= 3) break;
            Tweet t = list.get(i);
            if (!t.isUser && TranslationService.isForeign(t)
                    && (t.translation == null || t.translation.isEmpty())
                    && !t.translating
                    && !ts.isAutoBackoff(t.id)) {
                translateTweet(t, false);
                queued++;
            }
        }
    }

    private void translateTweet(final Tweet t, final boolean userInit) {
        if (demoMode) {
            if (t != null && t.translation != null && !t.translation.isEmpty()) {
                t.showTranslation = true;
                notifyTweetChanged(t);
            } else {
                toast("演示模式不联网翻译，示例帖已内置译文");
            }
            return;
        }
        if (t == null || t.text == null || t.text.trim().isEmpty()) {
            if (userInit) toast("没有可翻译的文字");
            return;
        }
        if (t.translation != null && !t.translation.isEmpty()) {
            t.showTranslation = true;
            notifyTweetChanged(t);
            return;
        }
        if (t.translating && !userInit) return;
        if (userInit) toast(t.translating ? "正在切换快速翻译…" : "正在翻译…");
        t.translating = true;
        t.translationError = "";
        notifyTweetChanged(t);
        TranslationService.get(this).request(t, userInit, (ok, translated, srcLang, err) -> {
            t.translating = false;
            if (ok) {
                t.translation = translated;
                t.translationLang = srcLang == null ? "" : srcLang;
                t.showTranslation = true;
                t.translationError = "";
            } else {
                t.translationError = err == null ? "未知错误" : err;
                if (userInit) toast("翻译失败：" + t.translationError);
            }
            notifyTweetChanged(t);
            store.saveFeed(feed, homeTimelineKey());
            if (!userInit) {
                main.postDelayed(() -> {
                    if (!prefs.autoTranslate()) return;
                    if (currentTab == TAB_SEARCH) autoTranslateList(searchResults);
                    else autoTranslateList(feed);
                }, 350);
            }
        });
    }

    @Override
    public void onShare(Tweet t) {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, t.statusUrl());
        startActivity(Intent.createChooser(i, getString(R.string.share)));
    }

    @Override
    public void onMore(Tweet t, View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, R.string.open_in_browser);
        menu.getMenu().add(0, 2, 1, R.string.share);
        menu.getMenu().add(0, 3, 2, "复制帖子链接");
        menu.getMenu().add(0, 4, 3, (t.translation != null && !t.translation.isEmpty() && t.showTranslation) ? "隐藏翻译" : "翻译帖子");
        menu.getMenu().add(0, 5, 4, R.string.manual_add_menu);
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 5) {
                if (demoMode) toast("演示内容已内置，无需手动缓存");
                else ManualCacheManager.cacheFromMenu(MainActivity.this, t);
                return true;
            } else if (item.getItemId() == 4) {
                if (t.translation != null && !t.translation.isEmpty()) {
                    t.showTranslation = !t.showTranslation;
                    notifyTweetChanged(t);
                    if (!demoMode) store.saveFeed(feed, homeTimelineKey());
                } else {
                    onTranslate(t);
                }
                return true;
            } else if (item.getItemId() == 1) {
                if (demoMode) { toast("演示模式不打开外部链接"); return true; }
                Intent ib = new Intent(MainActivity.this, WebBrowserActivity.class);
                ib.putExtra("url", t.statusUrl());
                startActivity(ib);
                return true;
            } else if (item.getItemId() == 2) {
                if (demoMode) { toast("演示模式不分享外部链接"); return true; }
                onShare(t);
                return true;
            } else if (item.getItemId() == 3) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (demoMode) {
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("x", t.text == null ? "" : t.text));
                    toast("已复制示例帖文案");
                    return true;
                }
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("x", t.statusUrl()));
                toast("已复制链接");
                return true;
            }
            return false;
        });
        menu.show();
    }

    @Override
    public void onLike(Tweet t) {
        toggleAction(t, "like", !t.favorited);
    }

    @Override
    public void onRetweet(Tweet t) {
        toggleAction(t, "retweet", !t.retweeted);
    }

    @Override
    public void onBookmark(Tweet t) {
        toggleAction(t, "bookmark", !t.bookmarked);
    }

    private void toggleAction(final Tweet t, final String kind, final boolean want) {
        applyLocalAction(t, kind, want);
        notifyTweetChanged(t);
        if (demoMode) return; // 本地示例互动：只改内存，不写真实缓存、不调用 X 接口
        store.saveFeed(feed, homeTimelineKey());
        if (!loggedIn) {
            applyLocalAction(t, kind, !want);
            notifyTweetChanged(t);
            store.saveFeed(feed, homeTimelineKey());
            toast(R.string.action_need_api);
            return;
        }
        EngineController.TxCallback cb = (ok, err, method) -> {
            if (!ok) {
                // revert optimistic update
                applyLocalAction(t, kind, !want);
                notifyTweetChanged(t);
                store.saveFeed(feed, homeTimelineKey());
                toast(getString(R.string.action_failed,
                        (err != null && err.contains("缺少接口编号")) ? getString(R.string.action_need_api) : err));
            }
        };
        if ("like".equals(kind)) engine.like(t.id, want, cb);
        else if ("retweet".equals(kind)) engine.retweet(t.id, want, cb);
        else if ("bookmark".equals(kind)) engine.bookmark(t.id, want, cb);
    }

    private void applyLocalAction(Tweet t, String kind, boolean want) {
        if ("like".equals(kind)) {
            if (t.favorited != want) {
                t.favorited = want;
                t.likeCount = Math.max(0, t.likeCount + (want ? 1 : -1));
            }
        } else if ("retweet".equals(kind)) {
            if (t.retweeted != want) {
                t.retweeted = want;
                t.retweetCount = Math.max(0, t.retweetCount + (want ? 1 : -1));
            }
        } else if ("bookmark".equals(kind)) {
            if (t.bookmarked != want) {
                t.bookmarked = want;
                t.bookmarkCount = Math.max(0, t.bookmarkCount + (want ? 1 : -1));
            }
        }
    }

    private void notifyTweetChanged(Tweet t) {
        int p = feedAdapter.indexOfId(t.id);
        if (p >= 0) feedAdapter.notifyItemChanged(p);
        int sp = searchAdapter.indexOfId(t.id);
        if (sp >= 0) searchAdapter.notifyItemChanged(sp);
    }

    // ---------------- Compose ----------------

    private void showComposeDialog() {
        if (demoMode) {
            toast("演示模式为只读示例，不支持发帖");
            return;
        }
        if (!EngineController.hasAuthCookie()) {
            showLogin();
            return;
        }
        final EditText et = new EditText(this);
        et.setHint(R.string.compose_hint);
        et.setTextColor(0xFFE7E9EA);
        et.setHintTextColor(0xFF71767B);
        et.setBackgroundResource(R.drawable.bg_pill_input);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setMinLines(4);
        et.setPadding(dp(14), dp(10), dp(14), dp(10));
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(18), dp(8), dp(18), 0);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150));
        wrap.addView(et, lp);

        new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle(R.string.compose_title)
                .setView(wrap)
                .setPositiveButton(R.string.compose_send, (d, w) -> {
                    String txt = et.getText().toString().trim();
                    if (txt.isEmpty()) {
                        toast(R.string.compose_empty);
                        return;
                    }
                    engine.compose(txt, (ok, err, method) -> {
                        if (ok) {
                            toast(R.string.compose_done);
                            triggerRefreshAfterPost();
                        } else {
                            toast("发布失败：" + err);
                        }
                    });
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // ---------------- Connectivity probe & Clash ----------------

    private void runProbe(boolean manual) {
        if (probeRunning) return;
        probeRunning = true;
        if (manual) toast(R.string.probe_testing);
        new Thread(() -> {
            final boolean ok = ConnectivityProbe.probe(getApplicationContext());
            main.post(() -> {
                probeRunning = false;
                onProbeResult(ok, manual);
            });
        }, "xfw-probe").start();
    }

    private void onProbeResult(boolean ok, boolean manual) {
        LogBus.add("probe: " + (ok ? "X reachable" : "X unreachable") + (manual ? " (manual)" : ""));
        if (manual) toast(ok ? R.string.probe_ok : R.string.probe_fail);
        if (ok) return;
        if (isFinishing() || isDestroyed()) return;

        if (prefs.autoClash()) {
            boolean launched = ClashLauncher.launch(this, prefs.clashPkg());
            toast(launched ? R.string.clash_auto_triggered : R.string.clash_not_found);
        }

        if (probeDialog != null && probeDialog.isShowing()) probeDialog.dismiss();
        probeDialog = new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle(R.string.probe_failed_title)
                .setMessage(R.string.probe_failed_msg)
                .setPositiveButton(R.string.probe_retry, (d, w) -> runProbe(true))
                .setNeutralButton(openProxyLabelRes(), (d, w) -> launchClashManually())
                .setNegativeButton(R.string.probe_ignore, null)
                .show();
    }

    private boolean isDefaultClashSelected() {
        String pkg = prefs.clashPkg();
        pkg = pkg == null ? "" : pkg.trim();
        return pkg.isEmpty() || Prefs.DEFAULT_CLASH_PKG.equals(pkg);
    }

    private int openProxyLabelRes() {
        return isDefaultClashSelected() ? R.string.probe_open_clash : R.string.probe_open_vpn;
    }

    private int openingProxyToastRes() {
        return isDefaultClashSelected() ? R.string.clash_opening : R.string.vpn_opening;
    }

    private void launchClashManually() {
        boolean ok = ClashLauncher.launch(this, prefs.clashPkg());
        toast(ok ? openingProxyToastRes() : R.string.clash_not_found);
    }

    private void toast(String s) {
        XfwToast.show(this, s);
    }

    private void toast(int res) {
        XfwToast.show(this, res);
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (webPermissionHelper != null) {
            webPermissionHelper.onRequestPermissionsResult(requestCode, permissions, grantResults);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (feedSkeletonAnim != null) { feedSkeletonAnim.cancel(); feedSkeletonAnim = null; }
        if (backToTop != null) backToTop.release();
        if (overlayBlankWatchdog != null) main.removeCallbacks(overlayBlankWatchdog);
        closeOverlayPopup();
        if (webPermissionHelper != null) webPermissionHelper.cancel();
        if (probeDialog != null && probeDialog.isShowing()) probeDialog.dismiss();
        if (EngineBus.getEngine() == engine) EngineBus.setEngine(null);
    }
}
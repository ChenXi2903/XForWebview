package com.xfw.webview;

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
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceResponse;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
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

import com.xfw.webview.data.FeedStore;
import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;
import com.xfw.webview.net.ClashLauncher;
import com.xfw.webview.net.ConnectivityProbe;
import com.xfw.webview.ui.TweetAdapter;
import com.xfw.webview.util.LogBus;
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
    private View nativeShell, topBar, bottomNav, webOverlay, loginBar, floatingSettings;
    private WebView engineWebView, overlayWebView;
    private WebPermissionHelper webPermissionHelper;
    private android.widget.ProgressBar overlayProgress;
    private TextView tvTopTitle, tvCachedTag, tvFeedStatus, searchStatus;
    private ImageView ivXLogo, btnCompose, btnSettings;
    private TextView btnSearchGo;

    // Home feed
    private SwipeRefreshLayout swipeRefresh;
    private RecyclerView feedList;
    private View feedEmptyBox, feedLoadingBar;
    private TweetAdapter feedAdapter;
    private final List<Tweet> feed = new ArrayList<>();

    // Search
    private View searchPage;
    private EditText searchInput;
    private RecyclerView searchList;
    private LinearLayout searchTabs;
    private TweetAdapter searchAdapter;
    private final List<Tweet> searchResults = new ArrayList<>();
    private static final String[] SEARCH_PRODUCTS = {"Top", "Latest", "People", "Media"};
    private static final String[] SEARCH_TAB_LABELS = {"全部", "最新", "用户", "媒体"};
    private final List<TextView> searchTabViews = new ArrayList<>();
    private String searchProduct = "Top";
    private boolean searchLoading = false;
    private boolean searchLoadingMore = false;
    private boolean pendingSearchAppend = false;
    private String searchBottomCursor = "";
    private String lastSearchQuery = "";
    private long searchSeq = 0;

    // Bottom nav
    private final ImageView[] navIcons = new ImageView[5];
    private final View[] navDots = new View[5];

    // State
    private int currentTab = TAB_HOME;
    private int lastNativeTab = TAB_HOME;
    private volatile int overlayMode = OVERLAY_NONE;
    private String guardJs = "";
    private boolean started = false;
    private boolean webModeApplied = false;
    private boolean loggedIn = false;
    private boolean pendingHomeRefresh = false;
    private boolean pendingHomeAppend = false;
    private boolean homeLoadingMore = false;
    private String homeBottomCursor = "";
    private String lastWebTabUrl = "";
    private boolean feedFromCache = false;
    private boolean probeRunning = false;
    private AlertDialog probeDialog;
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
    private int homeLoadSeq = 0;
    // 当前等待的原生刷新/追加请求标记（钩子回传 reqTag），用于丢弃页面自发或已过期的 HomeTimeline 响应
    private String homeRefreshReqTag = "";
    private String homeLoadMoreTag = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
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

        // Show cached feed immediately (residual posts from last session).
        FeedStore.FeedCache cache = store.loadFeed();
        if (!cache.tweets.isEmpty()) {
            feed.addAll(cache.tweets);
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
            if (trimmedOnLoad || clearedBadTranslation) {
                store.saveFeed(feed);
                if (trimmedOnLoad) LogBus.add("cached feed trimmed to budget: size=" + feed.size()
                        + " score=" + store.totalScore(feed));
                if (clearedBadTranslation) LogBus.add("cached non-Chinese translations cleared; will re-translate");
            }
            autoTranslateList(feed);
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
        feedEmptyBox = findViewById(R.id.feedEmptyBox);
        feedLoadingBar = findViewById(R.id.feedLoadingBar);
        searchPage = findViewById(R.id.searchPage);
        searchInput = findViewById(R.id.searchInput);
        searchList = findViewById(R.id.searchList);
        searchTabs = findViewById(R.id.searchTabs);

        btnSettings.setOnClickListener(v -> openSettings());
        floatingSettings.setOnClickListener(v -> openSettings());
        btnCompose.setOnClickListener(v -> showComposeDialog());
    }

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    private void setupBottomNav() {
        navIcons[0] = findViewById(R.id.iconNavHome);
        navIcons[1] = findViewById(R.id.iconNavSearch);
        navIcons[2] = findViewById(R.id.iconNavNotifications);
        navIcons[3] = findViewById(R.id.iconNavMessages);
        navIcons[4] = findViewById(R.id.iconNavProfile);
        navDots[0] = findViewById(R.id.dotNavHome);
        navDots[1] = findViewById(R.id.dotNavSearch);
        navDots[2] = findViewById(R.id.dotNavNotifications);
        navDots[3] = findViewById(R.id.dotNavMessages);
        navDots[4] = findViewById(R.id.dotNavProfile);

        findViewById(R.id.navHome).setOnClickListener(v -> selectTab(TAB_HOME));
        findViewById(R.id.navSearch).setOnClickListener(v -> selectTab(TAB_SEARCH));
        findViewById(R.id.navNotifications).setOnClickListener(v -> selectTab(TAB_NOTIF));
        findViewById(R.id.navMessages).setOnClickListener(v -> selectTab(TAB_MSG));
        findViewById(R.id.navProfile).setOnClickListener(v -> selectTab(TAB_PROFILE));
    }

    private void setupFeed() {
        feedAdapter = new TweetAdapter(this);
        feedList.setLayoutManager(new LinearLayoutManager(this));
        feedList.setAdapter(feedAdapter);
        feedList.setItemAnimator(null);

        swipeRefresh.setColorSchemeColors(0xFF1D9BF0);
        swipeRefresh.setProgressBackgroundColorSchemeColor(0xFF16181C);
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

    private void setupOverlayWebView() {
        WebSettings s = overlayWebView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUserAgentString(prefs.userAgent(this));
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(false);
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
        cm.setAcceptThirdPartyCookies(overlayWebView, true);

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
                LogBus.add("overlay external scheme: " + u);
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, u);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Throwable ignored) {}
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                overlayProgress.setVisibility(View.VISIBLE);
                LogBus.add("overlay page start: " + url);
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
                    overlayProgress.setVisibility(View.GONE);
                    LogBus.add("overlay load error: " + error.getDescription() + " @ " + request.getUrl());
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                if (request != null && request.isForMainFrame()) {
                    LogBus.add("overlay http " + errorResponse.getStatusCode() + " @ " + request.getUrl());
                }
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                LogBus.add("overlay ssl error: " + (error != null ? error.getUrl() : "?"));
                handler.cancel();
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
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, android.os.Message resultMsg) {
                LogBus.add("overlay requested new window (popup); multiple windows disabled");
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

    // ---------------- Flow ----------------

    private void startFlow() {
        if (prefs.probeOnStart()) runProbe(false);
        webModeApplied = prefs.isWebMode();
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
        boolean web = prefs.isWebMode();
        if (web != webModeApplied) {
            webModeApplied = web;
            if (web) {
                enterWebMode();
            } else {
                exitWebModeToNative();
            }
        } else if (!web && overlayMode == OVERLAY_NONE) {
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
        OfflineActionQueue.flushIfPossible(this, engine, null);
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
            engine.refreshHome((ok, err, method) -> {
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
        overlayMode = OVERLAY_LOGIN;
        loggedIn = false;
        nativeShell.setVisibility(View.GONE);
        webOverlay.setVisibility(View.VISIBLE);
        webOverlay.setPadding(0, 0, 0, 0);
        webOverlay.setBackgroundColor(Color.BLACK);
        loginBar.setVisibility(View.VISIBLE);
        floatingSettings.setVisibility(View.VISIBLE);
        setFloatingTopMargin(72);
        overlayProgress.setVisibility(View.VISIBLE);
        overlayWebView.setVisibility(View.VISIBLE);
        setOverlayPlaybackActive(true);
        lastWebTabUrl = "";
        String loginUrl = "https://x.com/i/flow/login";
        overlayWebView.loadUrl(loginUrl);
        LogBus.add("show login overlay");
    }

    private void maybeLoginSuccess(String url) {
        if (!EngineController.hasAuthCookie()) return;
        if (url != null && (url.contains("/i/flow/") || url.contains("/login") || url.contains("/account/access"))) return;
        try {
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {}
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
            LogBus.add("startup: engine hook ready, sending explicit refreshHome");
            homeRefreshReqTag = engine.refreshHome((ok, err, method) -> {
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

    private void showFeedEmptyLoading() {
        feedEmptyBox.setVisibility(View.VISIBLE);
        feedLoadingBar.setVisibility(View.VISIBLE);
        tvFeedStatus.setText(R.string.feed_loading);
        tvCachedTag.setVisibility(View.GONE);
    }

    private void showFeedEmptyIdle() {
        feedEmptyBox.setVisibility(View.VISIBLE);
        feedLoadingBar.setVisibility(View.GONE);
        tvFeedStatus.setText("下拉即可刷新主页");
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
        LogBus.add("home refresh request: " + reason);
        if (showSpinner) swipeRefresh.setRefreshing(true);
        homeRefreshReqTag = engine.refreshHome((ok, err, method) -> {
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
        homeLoadMoreTag = engine.loadMoreHome((ok, err, method) -> {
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
                homeRefreshReqTag = engine.refreshHome((ok, err, method) -> {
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
        overlayProgress.setVisibility(View.VISIBLE);
        overlayWebView.setVisibility(View.VISIBLE);
        setOverlayPlaybackActive(true);
        lastWebTabUrl = "";
        overlayWebView.loadUrl("https://x.com/home");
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
        if (tab >= TAB_NOTIF && overlayMode != OVERLAY_WEB_MODE) {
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
            swipeRefresh.setVisibility(View.VISIBLE);
            searchPage.setVisibility(View.GONE);
            tvCachedTag.setVisibility(feedFromCache && !feed.isEmpty() ? View.VISIBLE : View.GONE);
            if (feed.isEmpty() && !pendingHomeRefresh) showFeedEmptyIdle();
            else if (!feed.isEmpty()) feedEmptyBox.setVisibility(View.GONE);
        } else if (tab == TAB_SEARCH) {
            tvTopTitle.setText(R.string.tab_search);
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
        int sel = 0xFFFFFFFF;
        int dim = 0xFF71767B;
        for (int i = 0; i < 5; i++) {
            navIcons[i].setColorFilter(i == selected ? sel : dim);
            navDots[i].setVisibility(i == selected ? View.VISIBLE : View.INVISIBLE);
        }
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
            selectTab(lastNativeTab == TAB_SEARCH ? TAB_SEARCH : TAB_HOME);
            return;
        }
        if (overlayMode == OVERLAY_WEB_MODE) {
            finish();
            return;
        }
        if (overlayMode == OVERLAY_NONE && currentTab != TAB_HOME) {
            selectTab(TAB_HOME);
            return;
        }
        super.onBackPressed();
    }

    // ---------------- Search ----------------

    private void doSearch() {
        final String q = searchInput.getText().toString().trim();
        if (q.isEmpty()) return;
        final long seq = ++searchSeq;
        searchLoading = true;
        searchLoadingMore = false;
        pendingSearchAppend = false;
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
            if (searchLoading && seq == searchSeq) {
                searchLoading = false;
                if (searchResults.isEmpty()) {
                    searchStatus.setVisibility(View.VISIBLE);
                    searchStatus.setText(R.string.search_need_engine);
                }
            }
        }, 15000);
    }

    /** 搜索列表不限条数：滚动到底持续向 SearchTimeline 请求下一页。 */
    private void maybeLoadMoreSearch() {
        if (searchLoading || searchLoadingMore || pendingSearchAppend) return;
        if (currentTab != TAB_SEARCH || overlayMode != OVERLAY_NONE || !loggedIn) return;
        if (searchResults.isEmpty() || searchBottomCursor.isEmpty()) return;
        String cur = searchInput.getText().toString().trim();
        if (!cur.isEmpty() && !cur.equals(lastSearchQuery)) return;
        final long seq = searchSeq;
        searchLoadingMore = true;
        pendingSearchAppend = true;
        LogBus.add("search loadMore request: " + lastSearchQuery
                + " total=" + searchResults.size());
        engine.loadMoreSearch((ok, err, method) -> {
            if (!ok && pendingSearchAppend && seq == searchSeq) {
                searchLoadingMore = false;
                pendingSearchAppend = false;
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
                LogBus.add("search loadMore timeout");
            }
        }, 15000);
    }

    // ---------------- Engine callbacks ----------------

    @Override
    public void onEngineReady(String url, boolean hasAuth) {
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
        if ("HomeTimeline".equals(op) || "HomeLatestTimeline".equals(op)) {
            // 离线下载构建器可能正在单独抓页；先广播原始 payload，再走原生主页既有逻辑（两条链路互不写入对方存储）。
            EngineBus.dispatchHome(payload);
            handleHomePayload(payload);
        } else if ("TweetDetail".equals(op)) {
            EngineBus.dispatchDetail(payload);
        } else if ("SearchTimeline".equals(op)) {
            handleSearchPayload(payload);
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
            for (Tweet t : feed) existing.add(t.id);
            List<Tweet> add = new ArrayList<>();
            for (Tweet t : incoming) if (!existing.contains(t.id)) add.add(t);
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
            for (Tweet t : fresh) if (t.id != null) seen.add(t.id);
            int keptOld = 0, droppedBroken = 0;
            for (Tweet old : feed) {
                if (old == null || old.id == null || old.id.isEmpty() || !seen.add(old.id)) continue;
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
        if (feed.isEmpty()) showFeedEmptyIdle(); else feedEmptyBox.setVisibility(View.GONE);
        store.saveFeed(feed);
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
        if (append) {
            if (!pendingSearchAppend && !searchLoadingMore) return;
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
        List<Tweet> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Tweet t : in) {
            if (t.id != null && seen.add(t.id)) out.add(t);
        }
        return out;
    }

    // ---------------- TweetAdapter.Listener ----------------

    @Override
    public void onOpen(Tweet t) {
        if (t != null && t.isUser) {
            String sn = t.screenName == null ? "" : t.screenName.trim();
            if (!sn.isEmpty()) {
                Intent i = new Intent(this, WebBrowserActivity.class);
                i.putExtra("url", "https://x.com/" + sn);
                startActivity(i);
            }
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

    private void autoTranslateList(List<Tweet> list) {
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
            store.saveFeed(feed);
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
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 4) {
                if (t.translation != null && !t.translation.isEmpty()) {
                    t.showTranslation = !t.showTranslation;
                    notifyTweetChanged(t);
                    store.saveFeed(feed);
                } else {
                    onTranslate(t);
                }
                return true;
            } else if (item.getItemId() == 1) {
                Intent ib = new Intent(MainActivity.this, WebBrowserActivity.class);
                ib.putExtra("url", t.statusUrl());
                startActivity(ib);
                return true;
            } else if (item.getItemId() == 2) {
                onShare(t);
                return true;
            } else if (item.getItemId() == 3) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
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
        store.saveFeed(feed);
        if (!loggedIn) {
            applyLocalAction(t, kind, !want);
            notifyTweetChanged(t);
            store.saveFeed(feed);
            toast(R.string.action_need_api);
            return;
        }
        EngineController.TxCallback cb = (ok, err, method) -> {
            if (!ok) {
                // revert optimistic update
                applyLocalAction(t, kind, !want);
                notifyTweetChanged(t);
                store.saveFeed(feed);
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
                .setNeutralButton(R.string.probe_open_clash, (d, w) -> launchClashManually())
                .setNegativeButton(R.string.probe_ignore, null)
                .show();
    }

    private void launchClashManually() {
        boolean ok = ClashLauncher.launch(this, prefs.clashPkg());
        toast(ok ? R.string.clash_opening : R.string.clash_not_found);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void toast(int res) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show();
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
        if (webPermissionHelper != null) webPermissionHelper.cancel();
        if (probeDialog != null && probeDialog.isShowing()) probeDialog.dismiss();
        if (EngineBus.getEngine() == engine) EngineBus.setEngine(null);
    }
}
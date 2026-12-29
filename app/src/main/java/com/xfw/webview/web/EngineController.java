package com.xfw.webview.web;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.ScriptHandler;
import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.xfw.webview.data.Prefs;
import com.xfw.webview.util.LogBus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Owns the hidden background WebView that loads the real X mobile web app.
 * Page traffic is observed by the injected hook and forwarded to native code,
 * while native UI can invoke GraphQL operations through window.XFW.
 */
public class EngineController {
    public interface Listener {
        void onEngineReady(String url, boolean hasAuth);
        void onGraphQLData(String op, JSONObject payload);
        void onEngineAction(String txId, boolean ok, String method, String error);
        void onQueriesChanged(Map<String, String> ops);
    }

    public interface TxCallback {
        void onResult(boolean ok, String error, String method);
    }

    private static final String HOME_URL = "https://x.com/home";
    private static final Set<String> TRUSTED_ORIGINS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "https://x.com", "https://www.x.com", "https://mobile.x.com",
            "https://twitter.com", "https://www.twitter.com", "https://mobile.twitter.com")));
    private static final int MAX_SCAN_FILES = 55;
    private static final long MAX_SCAN_BYTES = 32L * 1024 * 1024;

    private final Context ctx;
    private final Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Listener listener;
    private WebView web;
    private String hookJs = "";
    private ScriptHandler scriptHandler;
    private boolean loaded = false;
    private volatile boolean hookReady = false;
    private boolean scanStarted = false;
    private boolean scanDone = false;

    private final Map<String, String> queries = new HashMap<>();
    private final Map<String, TxCallback> txCallbacks = new HashMap<>();
    private final AtomicInteger txSeq = new AtomicInteger(0);
    private final Object scanLock = new Object();

    private static final Pattern P_QID_FIRST = Pattern.compile(
            "queryId[\"']?\\s*:\\s*[\"']([A-Za-z0-9_\\-]{8,})[\"']\\s*,\\s*[\"']?operationName[\"']?\\s*:\\s*[\"']([A-Za-z0-9_]+)[\"']");
    private static final Pattern P_OP_FIRST = Pattern.compile(
            "operationName[\"']?\\s*:\\s*[\"']([A-Za-z0-9_]+)[\"']\\s*,\\s*[\"']?queryId[\"']?\\s*:\\s*[\"']([A-Za-z0-9_\\-]{8,})[\"']");

    public EngineController(Context c, Prefs p) {
        this.ctx = c.getApplicationContext();
        this.prefs = p;
        queries.putAll(prefs.getQueries());
        hookJs = loadHook();
    }

    public void setListener(Listener l) { this.listener = l; }

    private String loadHook() {
        try (InputStream in = ctx.getAssets().open("xfw_hook.js")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            LogBus.add("load hook failed: " + t);
            return "";
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    public void attach(WebView wv) {
        this.web = wv;
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setUserAgentString(prefs.userAgent(ctx));
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(false);
        s.setLoadWithOverviewMode(false);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(wv, true);

        // Sensitive bridge: prefer WebMessageListener, which only exposes the proxy to trusted
        // origins and lets native code reject sub-frame messages. Legacy interface is fallback only.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            try {
                WebViewCompat.addWebMessageListener(wv, "XFWMessages", TRUSTED_ORIGINS,
                        new WebViewCompat.WebMessageListener() {
                            @Override
                            public void onPostMessage(WebView view, WebMessageCompat message, Uri sourceOrigin,
                                                      boolean isMainFrame, JavaScriptReplyProxy replyProxy) {
                                if (!isMainFrame) return;
                                if (!isTrustedOrigin(sourceOrigin)) {
                                    LogBus.add("engine bridge: rejected message from " + sourceOrigin + " main=" + isMainFrame);
                                    return;
                                }
                                if (message == null) return;
                                String data = message.getData();
                                if (data != null) handleHookMessage(data);
                            }
                        });
                LogBus.add("engine: web message bridge installed (trusted origins, main frame only)");
            } catch (Throwable t) {
                LogBus.add("engine: web message bridge failed, falling back: " + t);
                wv.addJavascriptInterface(new Bridge(), "XFWAndroid");
            }
        } else {
            wv.addJavascriptInterface(new Bridge(), "XFWAndroid");
            LogBus.add("engine: legacy js bridge installed");
        }

        // Install at document start when supported so that the very first timeline requests are captured.
        if (!hookJs.isEmpty() && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                scriptHandler = WebViewCompat.addDocumentStartJavaScript(wv, hookScriptWithInit(), TRUSTED_ORIGINS);
                LogBus.add("engine: document-start hook installed (trusted origins only)");
            } catch (Throwable t) {
                LogBus.add("engine: document-start hook failed: " + t);
            }
        }

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                String host = u.getHost();
                if (isAllowedEngineHost(host)) {
                    return false;
                }
                // Headless engine: block navigation instead of launching external apps/pages.
                LogBus.add("engine blocked external nav: " + u);
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                LogBus.add("engine page start: " + url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                LogBus.add("engine page finished: " + url);
                injectHook(view);
                pushQueriesToJs();
                view.evaluateJavascript("window.XFW && window.XFW.reportScripts && window.XFW.reportScripts()", null);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    LogBus.add("engine load error: " + error.getDescription() + " @ " + request.getUrl());
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, android.webkit.WebResourceResponse errorResponse) {
                if (request != null && request.isForMainFrame()) {
                    LogBus.add("engine http " + errorResponse.getStatusCode() + " @ " + request.getUrl());
                }
            }
        });

        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                if (cm != null) {
                    ConsoleMessage.MessageLevel lv = cm.messageLevel();
                    if (lv == ConsoleMessage.MessageLevel.ERROR || lv == ConsoleMessage.MessageLevel.WARNING) {
                        String m = String.valueOf(cm.message()).replace('\n', ' ');
                        if (m.length() > 300) m = m.substring(0, 300) + "…";
                        LogBus.add("engine console[" + lv + "]: " + m + " (" + cm.sourceId() + ":" + cm.lineNumber() + ")");
                    }
                }
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                // 后台引擎完全无界面，绝不允许网页静默申请摄像头/麦克风。
                LogBus.add("engine permission denied (headless): " + (request == null ? "null" : request.getOrigin()));
                if (request != null) {
                    try { request.deny(); } catch (Throwable ignored) {}
                }
            }
        });
    }

    private void injectHook(WebView view) {
        if (view == null || hookJs.isEmpty()) return;
        view.evaluateJavascript(hookScriptWithInit(), null);
    }

    /** Builds the synchronous bootstrap data consumed by the document-start hook. */
    private String hookScriptWithInit() {
        JSONObject q = new JSONObject();
        try {
            synchronized (scanLock) {
                for (Map.Entry<String, String> e : queries.entrySet()) q.put(e.getKey(), e.getValue());
            }
        } catch (Throwable ignored) {}
        String init = "(function(){var o=window.__XFW_INIT__||(window.__XFW_INIT__={});o.queries="
                + q.toString() + ";o.auth=" + hasAuthCookie() + ";})();";
        return init + "\n" + hookJs;
    }

    /** Pushes the persisted query-id registry into the page's hook immediately (also covers pre-scan startup taps). */
    private void pushQueriesToJs() {
        if (web == null) return;
        try {
            web.evaluateJavascript("window.XFW && window.XFW.setAuth && window.XFW.setAuth(" + hasAuthCookie() + ")", null);
            JSONObject obj = new JSONObject();
            synchronized (scanLock) {
                for (Map.Entry<String, String> e : queries.entrySet()) obj.put(e.getKey(), e.getValue());
            }
            if (obj.length() == 0) return;
            String js = "window.XFW && window.XFW.setQueries && window.XFW.setQueries(" + JSONObject.quote(obj.toString()) + ")";
            web.evaluateJavascript(js, null);
        } catch (Throwable ignored) {}
    }

    private static boolean isTrustedHost(String host) {
        if (host == null) return false;
        host = host.toLowerCase();
        return host.equals("x.com") || host.endsWith(".x.com")
                || host.equals("twitter.com") || host.endsWith(".twitter.com");
    }

    private static boolean isAllowedEngineHost(String host) {
        if (isTrustedHost(host)) return true;
        if (host == null) return false;
        host = host.toLowerCase();
        return host.equals("twimg.com") || host.endsWith(".twimg.com");
    }

    private static boolean isTrustedOrigin(Uri origin) {
        if (origin == null) return false;
        String scheme = origin.getScheme();
        if (!"https".equalsIgnoreCase(scheme)) return false;
        return isTrustedHost(origin.getHost());
    }

    private static String argAt(JSONArray a, int i) {
        if (a == null) return "";
        Object v = a.opt(i);
        return (v == null || v == JSONObject.NULL) ? "" : String.valueOf(v);
    }

    private void handleHookMessage(String data) {
        if (data == null || data.isEmpty() || data.length() > 4_000_000) return;
        try {
            JSONObject o = new JSONObject(data);
            String name = o.optString("name", "");
            JSONArray a = o.optJSONArray("args");
            String s0 = argAt(a, 0), s1 = argAt(a, 1), s2 = argAt(a, 2);
            Bridge b = new Bridge();
            switch (name) {
                case "log":
                    b.log(s0);
                    break;
                case "onGraphQLMeta":
                    b.onGraphQLMeta(s0, s1, s2);
                    break;
                case "onGraphQLData":
                    if (s0.length() <= 128) b.onGraphQLData(s0, s1);
                    break;
                case "onGraphQLError":
                    b.onGraphQLError(s0, s1);
                    break;
                case "onAction":
                    b.onAction(s0);
                    break;
                case "onReady":
                    b.onReady(s0, s1);
                    break;
                case "onScripts":
                    b.onScripts(s0);
                    break;
                default:
                    break;
            }
        } catch (Throwable t) {
            LogBus.add("hook message error: " + t);
        }
    }

    public boolean isLoaded() { return loaded; }
    public boolean isHookReady() { return hookReady; }

    public void loadHome() {
        if (web == null) return;
        if (loaded) {
            logState("reuse");
            return;
        }
        loaded = true;
        hookReady = false;
        web.loadUrl(HOME_URL);
    }

    public void reloadHome() {
        if (web == null) return;
        loaded = true;
        hookReady = false;
        scanStarted = false;
        scanDone = false;
        web.loadUrl(HOME_URL);
    }

    /** Loads another trusted X page in a dedicated engine (used by the native profile screen). */
    public void loadUrl(String url) {
        if (web == null || url == null || url.isEmpty()) return;
        try {
            Uri u = Uri.parse(url);
            if (!isAllowedEngineHost(u.getHost())) return;
            loaded = true;
            hookReady = false;
            scanStarted = false;
            scanDone = false;
            web.loadUrl(url);
        } catch (Throwable t) {
            LogBus.add("engine loadUrl failed: " + t);
        }
    }

    public void reloadCurrent() {
        if (web == null) return;
        loaded = true;
        hookReady = false;
        web.reload();
    }

    public void destroy() {
        main.post(() -> {
            if (web != null) {
                try {
                    web.stopLoading();
                    web.loadUrl("about:blank");
                    web.destroy();
                } catch (Throwable ignored) {}
                web = null;
            }
            loaded = false;
            hookReady = false;
            synchronized (txCallbacks) { txCallbacks.clear(); }
        });
    }

    public String getUrl() {
        return web != null ? web.getUrl() : null;
    }

    // ---------------- Native -> JS API ----------------

    private String call(String method, JSONObject args, TxCallback cb) {
        String tx = "t" + txSeq.incrementAndGet();
        try {
            JSONObject a = args != null ? args : new JSONObject();
            a.put("txId", tx);
            if (cb != null) {
                synchronized (txCallbacks) { txCallbacks.put(tx, cb); }
            }
            final String js = "(function(){try{if(window.XFW&&typeof window.XFW.nativeCall==='function'){"
                    + "window.XFW.nativeCall(" + JSONObject.quote(method) + "," + JSONObject.quote(a.toString()) + ");"
                    + "return true;}}catch(e){}return false;})()";
            final boolean[] finished = {false};
            final long deadline = android.os.SystemClock.uptimeMillis() + 20000L;
            final Runnable[] dispatch = new Runnable[1];
            dispatch[0] = () -> {
                if (finished[0]) return;
                if (cb != null) {
                    synchronized (txCallbacks) {
                        if (!txCallbacks.containsKey(tx)) { finished[0] = true; return; }
                    }
                }
                if (android.os.SystemClock.uptimeMillis() >= deadline) {
                    finished[0] = true;
                    return;
                }
                if (web == null) {
                    finished[0] = true;
                    TxCallback pending;
                    synchronized (txCallbacks) { pending = txCallbacks.remove(tx); }
                    if (pending != null) pending.onResult(false, "后台引擎已关闭", method);
                    return;
                }
                if (!hookReady) {
                    // Page/hook still booting: keep the call pending until ready instead of sending
                    // it into a window without window.XFW and losing it until the 20s timeout.
                    main.postDelayed(dispatch[0], 200);
                    return;
                }
                finished[0] = true;
                main.post(() -> {
                    if (web != null) web.evaluateJavascript(js, null);
                });
            };
            main.post(dispatch[0]);
            if (cb != null) {
                main.postDelayed(() -> {
                    finished[0] = true;
                    TxCallback pending;
                    synchronized (txCallbacks) { pending = txCallbacks.remove(tx); }
                    if (pending != null) pending.onResult(false, "操作超时，后台引擎未响应", method);
                }, 20000);
            }
        } catch (Throwable t) {
            if (cb != null) cb.onResult(false, String.valueOf(t), method);
            return tx;
        }
        return tx;
    }

    public String refreshHome(TxCallback cb) {
        return refreshHome(null, cb);
    }

    /** op: "HomeTimeline"（向你推荐）或 "HomeLatestTimeline"（正在关注）；null 表示沿用页面自动探测。 */
    public String refreshHome(String op, TxCallback cb) {
        try {
            JSONObject a = new JSONObject();
            if (op != null && !op.isEmpty()) a.put("op", op);
            return call("refreshHome", a, cb);
        } catch (Exception e) {
            if (cb != null) cb.onResult(false, String.valueOf(e), "refreshHome");
            return "";
        }
    }

    public String loadMoreHome(TxCallback cb) {
        return loadMoreHome(null, null, cb);
    }

    public String loadMoreHome(String cursor, TxCallback cb) {
        return loadMoreHome(cursor, null, cb);
    }

    public String loadMoreHome(String cursor, String op, TxCallback cb) {
        try {
            JSONObject a = new JSONObject();
            if (cursor != null && !cursor.isEmpty()) a.put("cursor", cursor);
            if (op != null && !op.isEmpty()) a.put("op", op);
            return call("loadMoreHome", a, cb);
        } catch (Exception e) {
            if (cb != null) cb.onResult(false, String.valueOf(e), "loadMoreHome");
            return "";
        }
    }

    public void fetchDetail(String id, String cursor, TxCallback cb) {
        try {
            JSONObject a = new JSONObject();
            a.put("id", id);
            if (cursor != null && !cursor.isEmpty()) a.put("cursor", cursor);
            call("detail", a, cb);
        } catch (Exception e) {
            if (cb != null) cb.onResult(false, String.valueOf(e), "detail");
        }
    }

    public void search(String q, String product, TxCallback cb) {
        try {
            JSONObject a = new JSONObject();
            a.put("q", q);
            a.put("product", product == null ? "Top" : product);
            call("search", a, cb);
        } catch (Exception e) {
            if (cb != null) cb.onResult(false, String.valueOf(e), "search");
        }
    }

    public String loadMoreSearch(TxCallback cb) {
        try {
            JSONObject a = new JSONObject();
            a.put("op", "SearchTimeline");
            return call("loadMore", a, cb);
        } catch (Exception e) {
            if (cb != null) cb.onResult(false, String.valueOf(e), "loadMoreSearch");
            return "";
        }
    }

    public void like(String id, boolean want, TxCallback cb) {
        callWithId("like", id, want, cb);
    }

    public void retweet(String id, boolean want, TxCallback cb) {
        callWithId("retweet", id, want, cb);
    }

    public void bookmark(String id, boolean want, TxCallback cb) {
        callWithId("bookmark", id, want, cb);
    }

    private void callWithId(String method, String id, boolean want, TxCallback cb) {
        try {
            JSONObject a = new JSONObject();
            a.put("id", id);
            a.put("want", want);
            call(method, a, cb);
        } catch (Exception e) {
            if (cb != null) cb.onResult(false, String.valueOf(e), method);
        }
    }

    public void reply(String id, String text, TxCallback cb) {
        try {
            JSONObject a = new JSONObject();
            a.put("id", id);
            a.put("text", text);
            call("reply", a, cb);
        } catch (Exception e) {
            if (cb != null) cb.onResult(false, String.valueOf(e), "reply");
        }
    }

    public void loadMoreUserTweets(String userId, String cursor, String tag, TxCallback cb) {
        try {
            JSONObject a = new JSONObject();
            a.put("userId", userId == null ? "" : userId);
            if (cursor != null && !cursor.isEmpty()) a.put("cursor", cursor);
            if (tag != null && !tag.isEmpty()) a.put("tag", tag);
            call("userTweets", a, cb);
        } catch (Exception e) {
            if (cb != null) cb.onResult(false, String.valueOf(e), "userTweets");
        }
    }

    public void fetchUserByScreenName(String screenName, TxCallback cb) {
        try {
            JSONObject a = new JSONObject();
            a.put("screenName", screenName == null ? "" : screenName);
            call("profile", a, cb);
        } catch (Exception e) {
            if (cb != null) cb.onResult(false, String.valueOf(e), "profile");
        }
    }

    public void follow(String userId, boolean want, TxCallback cb) {
        try {
            JSONObject a = new JSONObject();
            a.put("userId", userId == null ? "" : userId);
            a.put("want", want);
            call("follow", a, cb);
        } catch (Exception e) {
            if (cb != null) cb.onResult(false, String.valueOf(e), "follow");
        }
    }

    public void compose(String text, TxCallback cb) {
        try {
            JSONObject a = new JSONObject();
            a.put("text", text);
            call("compose", a, cb);
        } catch (Exception e) {
            if (cb != null) cb.onResult(false, String.valueOf(e), "compose");
        }
    }

    public boolean hasQuery(String op) {
        synchronized (scanLock) {
            String q = queries.get(op);
            return q != null && !q.isEmpty();
        }
    }

    public void getProfileUrl(final java.util.function.Consumer<String> cb) {
        main.post(() -> {
            if (web == null) { cb.accept(""); return; }
            web.evaluateJavascript("(window.XFW && window.XFW.getProfileUrl) ? window.XFW.getProfileUrl() : ''", value -> {
                String url = "";
                if (value != null && value.length() >= 2 && value.startsWith("\"")) {
                    try { url = new JSONArray("[" + value + "]").optString(0, ""); } catch (Exception ignored) {
                        url = value.replace("\"", "");
                    }
                }
                cb.accept(url);
            });
        });
    }

    public void logState(String tag) {
        main.post(() -> {
            if (web == null) return;
            web.evaluateJavascript("window.XFW && window.XFW.getState ? window.XFW.getState() : ''", value -> {
                LogBus.add("state(" + tag + "): " + value);
            });
        });
    }

    public void requestScriptsNow() {
        main.post(() -> {
            if (web != null) web.evaluateJavascript("window.XFW && window.XFW.reportScripts && window.XFW.reportScripts()", null);
        });
    }

    public void stopLoading() {
        if (web != null) web.stopLoading();
    }

    // ---------------- Bridge ----------------

    private class Bridge {
        @JavascriptInterface
        public void log(String s) {
            if (s != null) LogBus.add(s);
        }

        /** Lets the document-start hook obtain cached query ids synchronously before any page script runs. */
        @JavascriptInterface
        public String getQueriesJson() {
            try {
                JSONObject obj = new JSONObject();
                synchronized (scanLock) {
                    for (Map.Entry<String, String> e : queries.entrySet()) obj.put(e.getKey(), e.getValue());
                }
                return obj.toString();
            } catch (Throwable t) {
                return "{}";
            }
        }

        @JavascriptInterface
        public boolean hasAuth() {
            return hasAuthCookie();
        }

        @JavascriptInterface
        public void onGraphQLMeta(String op, String qid, String metaJson) {
            if (op == null || qid == null || qid.isEmpty()) return;
            boolean changed = false;
            synchronized (scanLock) {
                if (!qid.equals(queries.get(op))) {
                    queries.put(op, qid);
                    changed = true;
                }
            }
            if (changed) {
                final Map<String, String> snapshot;
                synchronized (scanLock) { snapshot = new HashMap<>(queries); }
                prefs.putQueries(snapshot);
                main.post(() -> { if (listener != null) listener.onQueriesChanged(snapshot); });
            }
        }

        @JavascriptInterface
        public void onGraphQLData(String op, String payloadJson) {
            if (op == null || payloadJson == null) return;
            main.post(() -> {
                try {
                    JSONObject payload = new JSONObject(payloadJson);
                    if (listener != null) listener.onGraphQLData(op, payload);
                } catch (Throwable t) {
                    LogBus.add("payload parse error: " + t);
                }
            });
        }

        @JavascriptInterface
        public void onGraphQLError(String op, String err) {
            LogBus.add("graphql error [" + op + "]: " + err);
        }

        @JavascriptInterface
        public void onAction(String json) {
            if (json == null) return;
            main.post(() -> {
                boolean ok = false;
                String txId = "", error = "", method = "";
                try {
                    JSONObject o = new JSONObject(json);
                    ok = o.optBoolean("ok", false);
                    txId = o.optString("txId", "");
                    error = o.optString("error", "");
                    method = o.optString("method", "");
                } catch (Throwable ignored) {}
                final String fTx = txId, fErr = error, fMethod = method;
                final boolean fOk = ok;
                if (!fOk && !fErr.isEmpty()) {
                    LogBus.add("action failed [" + fMethod + "]: " + fErr);
                } else if (fOk) {
                    LogBus.add("action ok [" + fMethod + "]");
                }
                TxCallback cb;
                synchronized (txCallbacks) { cb = txCallbacks.remove(fTx); }
                if (cb != null) cb.onResult(fOk, fErr, fMethod);
                if (listener != null) listener.onEngineAction(fTx, fOk, fMethod, fErr);
            });
        }

        @JavascriptInterface
        public void onReady(String url, String auth) {
            hookReady = true;
            final boolean authed = "1".equals(auth);
            LogBus.add("engine ready: " + url + " auth=" + authed);
            main.post(() -> {
                pushQueriesToJs();
                if (listener != null) listener.onEngineReady(url, authed);
            });
        }

        @JavascriptInterface
        public void onScripts(String json) {
            if (json == null) return;
            main.post(() -> handleScripts(json));
        }
    }

    // ---------------- JS bundle scanning for query ids ----------------

    private void handleScripts(String json) {
        if (scanStarted || scanDone) return;
        try {
            JSONArray arr = new JSONArray(json);
            final Set<String> urls = new HashSet<>();
            for (int i = 0; i < arr.length(); i++) {
                String u = arr.optString(i, "");
                if (u.startsWith("http") && u.contains(".js")) urls.add(u);
            }
            if (urls.isEmpty()) return;
            scanStarted = true;
            Thread t = new Thread(() -> scanScripts(urls), "xfw-scan");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {}
    }

    private void scanScripts(Set<String> urls) {
        LogBus.add("scan: start, " + urls.size() + " scripts");
        final long maxBytes = MAX_SCAN_BYTES;
        final Map<String, String> local = Collections.synchronizedMap(new HashMap<>());
        final List<String> list = new ArrayList<>(urls);
        final AtomicInteger files = new AtomicInteger(0);
        final AtomicLong totalBytes = new AtomicLong(0);
        final AtomicInteger found = new AtomicInteger(0);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        final CountDownLatch latch = new CountDownLatch(list.size());
        for (final String u : list) {
            pool.execute(() -> {
                try {
                    if (files.get() >= MAX_SCAN_FILES || totalBytes.get() >= maxBytes) return;
                    if (!u.endsWith(".js") && !u.contains(".js?")) return;
                    String text = fetchText(u, 8 * 1024 * 1024);
                    if (text == null || text.isEmpty()) return;
                    files.incrementAndGet();
                    totalBytes.addAndGet(text.length());
                    String unescaped = text.indexOf("\\\"queryId") >= 0 || text.indexOf("\\\"operationName") >= 0
                            ? text.replace("\\\"", "\"") : text;
                    int n = 0;
                    synchronized (local) {
                        n += harvest(P_QID_FIRST, unescaped, local, true);
                        n += harvest(P_OP_FIRST, unescaped, local, false);
                    }
                    if (n > 0) found.addAndGet(n);
                } catch (Throwable ignored) {
                } finally {
                    latch.countDown();
                }
            });
        }
        try { latch.await(45, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        pool.shutdownNow();
        LogBus.add("scan: done files=" + files.get() + " matches=" + found.get());
        if (!local.isEmpty()) {
            synchronized (scanLock) {
                queries.putAll(local);
            }
            prefs.putQueries(new HashMap<>(queries));
            main.post(this::pushQueriesToJs);
            final Map<String, String> snapshot = new HashMap<>(queries);
            main.post(() -> { if (listener != null) listener.onQueriesChanged(snapshot); });
        }
        scanDone = true;
        logState("scan-done");
        StringBuilder sb = new StringBuilder();
        synchronized (scanLock) {
            String[] interesting = {"HomeTimeline", "HomeLatestTimeline", "TweetDetail", "SearchTimeline", "FavoriteTweet", "UnfavoriteTweet", "CreateRetweet", "DeleteRetweet", "CreateTweet", "CreateBookmark", "DeleteBookmark"};
            for (String k : interesting) {
                if (queries.containsKey(k)) sb.append(k).append(", ");
            }
        }
        LogBus.add("scan: key ops -> " + sb);
    }

    private int harvest(Pattern p, String text, Map<String, String> out, boolean qidFirst) {
        int n = 0;
        try {
            Matcher m = p.matcher(text);
            int guard = 0;
            while (m.find() && guard < 5000) {
                guard++;
                String qid = qidFirst ? m.group(1) : m.group(2);
                String op = qidFirst ? m.group(2) : m.group(1);
                if (qid != null && op != null && !op.isEmpty()) {
                    out.put(op, qid);
                    n++;
                }
            }
        } catch (Throwable ignored) {}
        return n;
    }

    private String fetchText(String u, int maxBytes) {
        HttpURLConnection c = null;
        try {
            URL url = new URL(u);
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", prefs.userAgent(ctx));
            c.setRequestProperty("Accept", "*/*");
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int r;
                while ((r = in.read(buf)) > 0) {
                    bos.write(buf, 0, r);
                    if (bos.size() >= maxBytes) break;
                }
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ---------------- Cookie helpers ----------------

    public static String getXCookie() {
        try {
            String c = CookieManager.getInstance().getCookie("https://x.com");
            return TextUtils.isEmpty(c) ? "" : c;
        } catch (Throwable t) {
            return "";
        }
    }

    public static boolean hasAuthCookie() {
        String c = getXCookie();
        return c.contains("auth_token=") && !c.contains("auth_token=;");
    }
}
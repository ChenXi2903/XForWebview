package com.xfw.webview;


import com.xfw.webview.util.XfwToast;
import com.xfw.webview.util.ThemeManager;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.xfw.webview.data.Prefs;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.web.WebPermissionHelper;

/** In-app browser used for links found inside posts (never kicks out to the system browser by default). */
public class WebBrowserActivity extends AppCompatActivity {

    private Prefs prefs;
    private WebView webView;
    private ProgressBar progress;
    private TextView tvTitle, tvUrl;
    private ImageView btnClose, btnRefresh;
    private TextView btnExternal;
    private String startUrl = "";
    private WebPermissionHelper permissionHelper;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeManager.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_web_browser);
        prefs = new Prefs(this);
        permissionHelper = new WebPermissionHelper(this);

        webView = findViewById(R.id.browserWebView);
        progress = findViewById(R.id.browserProgress);
        tvTitle = findViewById(R.id.tvBrowserTitle);
        tvUrl = findViewById(R.id.tvBrowserUrl);
        btnClose = findViewById(R.id.btnBrowserClose);
        btnRefresh = findViewById(R.id.btnBrowserRefresh);
        btnExternal = findViewById(R.id.btnBrowserExternal);

        startUrl = getIntent().getStringExtra("url");
        String givenTitle = getIntent().getStringExtra("title");
        if (startUrl == null || startUrl.isEmpty()) {
            XfwToast.show(this, "无效的链接");
            finish();
            return;
        }

        btnClose.setOnClickListener(v -> finish());
        btnRefresh.setOnClickListener(v -> webView.reload());
        btnExternal.setOnClickListener(v -> {
            String cur = webView.getUrl();
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(cur != null && !cur.isEmpty() ? cur : startUrl)));
            } catch (Throwable ignored) {}
        });

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUserAgentString(prefs.userAgent(this));
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                String scheme = u.getScheme() == null ? "" : u.getScheme();
                if ("http".equals(scheme) || "https".equals(scheme)) {
                    LogBus.add("in-app browser nav: " + u);
                    return false;
                }
                if ("mailto".equalsIgnoreCase(scheme) || "tel".equalsIgnoreCase(scheme)
                        || "sms".equalsIgnoreCase(scheme)) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, u));
                    } catch (Throwable ignored) {}
                } else {
                    LogBus.add("in-app browser blocked scheme: " + u);
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                progress.setVisibility(View.VISIBLE);
                tvUrl.setText(url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                progress.setVisibility(View.GONE);
                tvUrl.setText(url);
                String t = view.getTitle();
                if (!TextUtils.isEmpty(t)) tvTitle.setText(t);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    progress.setVisibility(View.GONE);
                    LogBus.add("in-app browser load error: " + error.getDescription() + " @ " + request.getUrl());
                    XfwToast.show(WebBrowserActivity.this, "加载失败：" + error.getDescription());
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                if (request != null && request.isForMainFrame()) {
                    LogBus.add("in-app browser http " + errorResponse.getStatusCode() + " @ " + request.getUrl());
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progress.setProgress(newProgress);
                if (newProgress >= 100) progress.setVisibility(View.GONE);
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                if (!TextUtils.isEmpty(title)) tvTitle.setText(title);
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                if (cm != null && (cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR || cm.messageLevel() == ConsoleMessage.MessageLevel.WARNING)) {
                    String m = String.valueOf(cm.message()).replace('\n', ' ');
                    if (m.length() > 200) m = m.substring(0, 200) + "…";
                    LogBus.add("browser console[" + cm.messageLevel() + "]: " + m);
                }
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                if (permissionHelper != null) permissionHelper.handle(request);
                else if (request != null) request.deny();
            }
        });

        if (!TextUtils.isEmpty(givenTitle)) tvTitle.setText(givenTitle);
        String host = Uri.parse(startUrl).getHost();
        tvUrl.setText(host != null ? host : startUrl);
        LogBus.add("open in-app browser: " + startUrl);
        webView.loadUrl(startUrl);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (permissionHelper != null) {
            permissionHelper.onRequestPermissionsResult(requestCode, permissions, grantResults);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (permissionHelper != null) permissionHelper.cancel();
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}

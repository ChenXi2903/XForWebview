package com.xfw.webview;

import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.widget.ArrayAdapter;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.FileProvider;
import androidx.core.content.pm.PackageInfoCompat;

import com.xfw.webview.data.FeedStore;
import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.OfflineStore;
import com.xfw.webview.data.PostScoring;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.Tweet;
import com.xfw.webview.data.TweetDedupe;
import com.xfw.webview.net.ClashLauncher;
import com.xfw.webview.net.ConnectivityProbe;
import com.xfw.webview.ui.ImageLoader;
import com.xfw.webview.ui.NumberSettingView;
import com.xfw.webview.util.LogBus;
import com.xfw.webview.util.LogSpec;
import com.xfw.webview.util.OfflineVideoStore;
import com.xfw.webview.util.ThemeManager;
import com.xfw.webview.util.XfwToast;
import com.xfw.webview.web.EngineController;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 设置二级板块页。五个板块共用这一 Activity：
 * 外观与主题 / 内容与播放 / 网络与数据 / 离线缓存 / 关于。
 * 原来藏在弹窗里的数值参数全部平铺为滑杆 + 自定义输入框，并实时保存。
 */
public class SettingsSectionActivity extends AppCompatActivity {

    public static final String EXTRA_SECTION = "section";
    public static final int SECTION_APPEARANCE = 0;
    public static final int SECTION_CONTENT = 1;
    public static final int SECTION_NETWORK = 2;
    public static final int SECTION_OFFLINE = 3;
    public static final int SECTION_ABOUT = 4;
    public static final String AUTHOR_NAME = "晨曦_ChenXi";
    public static final String PROJECT_URL = "https://github.com/ChenXi2903/XForWebview";
    public static final String ISSUES_URL = "https://github.com/ChenXi2903/XForWebview/issues";

    private static final int TXT = 0xFFE7E9EA;
    private static final int DIM = 0xFF71767B;
    private static final int LINK_BLUE = 0xFF1D9BF0;

    private float density;
    private int section;
    private Prefs prefs;
    private FeedStore store;
    private LinearLayout body;
    private final Handler main = new Handler(Looper.getMainLooper());

    // 外观
    private int currentAccent, currentBg;
    private TextView btnAccentBlue, btnAccentIce, btnAccentViolet, btnAccentOrange, btnAccentGreen;
    private TextView btnBgBlack, btnBgGrey, tvThemeSummary;
    private NumberSettingView numFeedTextScale;

    // 内容与播放
    private int currentWorkMode;
    private TextView btnModeNative, btnModeWeb, btnModeDemo, tvModeDesc;
    private NumberSettingView numHomeScoreMedia, numHomeScoreText;
    private NumberSettingView numActiveKeep;

    // 网络与数据
    private EditText etClashPkg, etUa;
    private TextView tvProbeResult;

    // 离线缓存
    private SwitchCompat swOfflineAll, swOfflineAutoWifi;
    private NumberSettingView numOfflineCommentLimit, numOfflineAutoLead;
    private TextView tvOfflineSummary;

    // 关于
    private TextView tvUpdateStatus, tvUpdateDetail, btnCheckUpdate, btnUpdate;
    private String versionName = "";
    private long versionCode = 0;

    public static void openSection(Context ctx, int section) {
        Intent i = new Intent(ctx, SettingsSectionActivity.class);
        i.putExtra(EXTRA_SECTION, section);
        ctx.startActivity(i);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeManager.apply(this);
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        store = new FeedStore(this);
        density = getResources().getDisplayMetrics().density;
        section = getIntent() == null ? SECTION_APPEARANCE
                : getIntent().getIntExtra(EXTRA_SECTION, SECTION_APPEARANCE);
        if (section < SECTION_APPEARANCE || section > SECTION_ABOUT) section = SECTION_APPEARANCE;
        loadVersionInfo();

        setContentView(R.layout.activity_settings_section);
        body = findViewById(R.id.sectionBody);
        findViewById(R.id.btnSectionBack).setOnClickListener(v -> finish());
        TextView title = findViewById(R.id.tvSectionTitle);
        switch (section) {
            case SECTION_APPEARANCE:
                title.setText("外观与主题");
                setupAppearance();
                break;
            case SECTION_CONTENT:
                title.setText("内容与播放");
                setupContent();
                break;
            case SECTION_NETWORK:
                title.setText("网络与数据");
                setupNetwork();
                break;
            case SECTION_OFFLINE:
                title.setText("离线缓存");
                setupOffline();
                break;
            case SECTION_ABOUT:
            default:
                title.setText("关于");
                setupAbout();
                break;
        }
    }

    private void loadVersionInfo() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            versionName = pi.versionName == null ? "" : pi.versionName;
            versionCode = PackageInfoCompat.getLongVersionCode(pi);
        } catch (Throwable ignored) {
            versionName = "";
            versionCode = 0;
        }
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    // ---------------- 通用视图构建 ----------------

    private void addGroupTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(ThemeManager.accent(this));
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(16);
        lp.bottomMargin = dp(1);
        body.addView(tv, lp);
    }

    private LinearLayout addCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_card);
        card.setPadding(dp(14), dp(12), dp(14), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        body.addView(card, lp);
        return card;
    }

    private void addIntroNote(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(DIM);
        tv.setTextSize(12f);
        tv.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        body.addView(tv, lp);
    }

    private TextView addText(LinearLayout parent, CharSequence text, float sp, int color, int topMarginDp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(sp);
        tv.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topMarginDp);
        parent.addView(tv, lp);
        return tv;
    }

    private TextView addSmallHeading(LinearLayout parent, String text, int topMarginDp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(TXT);
        tv.setTextSize(14f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topMarginDp);
        lp.bottomMargin = dp(2);
        parent.addView(tv, lp);
        return tv;
    }

    private void addDivider(LinearLayout parent) {
        View v = new View(this);
        v.setBackgroundColor(ThemeManager.border(this));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(2);
        parent.addView(v, lp);
    }

    private void addButtonRow(LinearLayout parent, int topMarginDp, TextView... buttons) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(topMarginDp);
        for (int i = 0; i < buttons.length; i++) {
            TextView b = buttons[i];
            if (b == null) continue;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(8);
            row.addView(b, lp);
        }
        parent.addView(row, rlp);
    }

    private TextView makeButton(String text, boolean primary, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(13.5f);
        b.setMinHeight(dp(42));
        b.setPadding(dp(10), dp(8), dp(10), dp(8));
        b.setBackgroundResource(primary ? R.drawable.bg_pill_blue : R.drawable.bg_pill_input);
        b.setTextColor(primary ? 0xFFFFFFFF : TXT);
        b.setClickable(true);
        b.setFocusable(true);
        b.setOnClickListener(l);
        return b;
    }

    private SwitchCompat addSwitchRow(LinearLayout parent, String title, String desc,
                                      boolean checked, CompoundButton.OnCheckedChangeListener l) {
        SwitchCompat sw = new SwitchCompat(this);
        sw.setText(title);
        sw.setTextColor(TXT);
        sw.setTextSize(15f);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(2);
        parent.addView(sw, lp);
        if (desc != null && !desc.isEmpty()) {
            addText(parent, desc, 12f, DIM, 1);
        }
        return sw;
    }

    private NumberSettingView addNumberRow(LinearLayout card, boolean divider,
                                           String title, String desc, String unit,
                                           int min, int max, int value,
                                           NumberSettingView.OnValueChangedListener l) {
        if (divider) addDivider(card);
        NumberSettingView row = new NumberSettingView(this);
        card.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        row.bind(title, desc, unit, min, max, value, l);
        return row;
    }

    private TextView makeChoice(String text) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setGravity(Gravity.CENTER);
        v.setTextSize(13.5f);
        v.setTextColor(TXT);
        v.setBackgroundResource(R.drawable.bg_pill_input);
        v.setMinHeight(dp(40));
        v.setPadding(dp(4), 0, dp(4), 0);
        v.setClickable(true);
        v.setFocusable(true);
        return v;
    }

    private void addChoiceRow(LinearLayout parent, TextView... items) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(8);
        for (int i = 0; i < items.length; i++) {
            View child = items[i] == null ? new View(this) : items[i];
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(8);
            row.addView(child, lp);
        }
        parent.addView(row, rlp);
    }

    private void styleChoice(TextView v, boolean selected) {
        if (v == null) return;
        v.setBackgroundResource(selected ? R.drawable.bg_pill_blue : R.drawable.bg_pill_input);
        v.setTextColor(selected ? 0xFFFFFFFF : TXT);
        v.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
    }

    // ---------------- 外观与主题 ----------------

    private void setupAppearance() {
        addIntroNote("所有改动即时保存。强调色和底色点选后立即生效，其余选项回到主页或下次进入时生效。");
        currentAccent = prefs.themeAccent();
        currentBg = prefs.themeBg();

        addGroupTitle("主题配色");
        LinearLayout themeCard = addCard();
        addSmallHeading(themeCard, "强调色", 2);
        btnAccentBlue = makeChoice("X 蓝");
        btnAccentIce = makeChoice("冰蓝");
        btnAccentViolet = makeChoice("紫雾");
        addChoiceRow(themeCard, btnAccentBlue, btnAccentIce, btnAccentViolet);
        btnAccentOrange = makeChoice("暖橙");
        btnAccentGreen = makeChoice("清新浅绿");
        addChoiceRow(themeCard, btnAccentOrange, btnAccentGreen, null);
        btnAccentBlue.setOnClickListener(v -> onSelectAccent(Prefs.ACCENT_X_BLUE));
        btnAccentIce.setOnClickListener(v -> onSelectAccent(Prefs.ACCENT_ICE));
        btnAccentViolet.setOnClickListener(v -> onSelectAccent(Prefs.ACCENT_VIOLET));
        btnAccentOrange.setOnClickListener(v -> onSelectAccent(Prefs.ACCENT_ORANGE));
        btnAccentGreen.setOnClickListener(v -> onSelectAccent(Prefs.ACCENT_GREEN));

        addSmallHeading(themeCard, "底色", 12);
        btnBgBlack = makeChoice("AMOLED 纯黑");
        btnBgGrey = makeChoice("深灰");
        addChoiceRow(themeCard, btnBgBlack, btnBgGrey, null);
        btnBgBlack.setOnClickListener(v -> onSelectBg(Prefs.BG_AMOLED));
        btnBgGrey.setOnClickListener(v -> onSelectBg(Prefs.BG_DEEP_GREY));
        tvThemeSummary = addText(themeCard, "", 12f, DIM, 10);

        addDivider(themeCard);
        addSwitchRow(themeCard, "Dock 液态玻璃",
                "开启后底部导航使用液态玻璃高光、主题色焦散与按压变玻璃飞行动画；关闭后改为轻量静态底栏，更省性能。",
                prefs.dockGlassEnabled(), (b, checked) -> {
                    prefs.setDockGlassEnabled(checked);
                    XfwToast.show(this, checked ? "Dock 液态玻璃已开启" : "Dock 液态玻璃已关闭（轻量底栏）");
                });
        addDivider(themeCard);
        addSwitchRow(themeCard, "Dock 文字标签",
                "显示首页、搜索、通知、消息、我的五个文字标签；关闭后只保留图标并垂直居中，液态玻璃动画保持不变。",
                prefs.dockLabelsEnabled(), (b, checked) -> {
                    prefs.setDockLabelsEnabled(checked);
                    XfwToast.show(this, checked ? "Dock 文字标签已显示" : "Dock 文字标签已隐藏（仅保留图标）");
                });
        addDivider(themeCard);
        addSwitchRow(themeCard, getString(R.string.settings_back_to_top),
                getString(R.string.settings_back_to_top_desc),
                prefs.backToTopEnabled(), (b, checked) -> {
                    prefs.setBackToTopEnabled(checked);
                    XfwToast.show(this, checked ? "回到顶部悬浮球已开启" : "回到顶部悬浮球已关闭");
                });
        updateThemeUi();

        addGroupTitle("信息流文字");
        LinearLayout textCard = addCard();
        numFeedTextScale = new NumberSettingView(this);
        textCard.addView(numFeedTextScale, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        numFeedTextScale.bind("帖子文字大小",
                "按百分比缩放信息流正文、译文与引用帖；返回主页后立即重新排版，100% 为原始字号。",
                "%", 85, 125, prefs.feedTextScale(), v -> prefs.setFeedTextScale(v));
    }

    private void onSelectAccent(int accent) {
        if (accent == currentAccent) return;
        currentAccent = accent;
        prefs.setThemeAccent(accent);
        XfwToast.show(this, "强调色已切换为 " + ThemeManager.accentName(this));
        recreate();
    }

    private void onSelectBg(int bg) {
        if (bg == currentBg) return;
        currentBg = bg;
        prefs.setThemeBg(bg);
        XfwToast.show(this, "底色已切换为 " + ThemeManager.bgName(this));
        recreate();
    }

    private void updateThemeUi() {
        styleChoice(btnAccentBlue, currentAccent == Prefs.ACCENT_X_BLUE);
        styleChoice(btnAccentIce, currentAccent == Prefs.ACCENT_ICE);
        styleChoice(btnAccentViolet, currentAccent == Prefs.ACCENT_VIOLET);
        styleChoice(btnAccentOrange, currentAccent == Prefs.ACCENT_ORANGE);
        styleChoice(btnAccentGreen, currentAccent == Prefs.ACCENT_GREEN);
        styleChoice(btnBgBlack, currentBg == Prefs.BG_AMOLED);
        styleChoice(btnBgGrey, currentBg == Prefs.BG_DEEP_GREY);
        if (tvThemeSummary != null) {
            tvThemeSummary.setText("当前：" + ThemeManager.accentName(this) + " · "
                    + ThemeManager.bgName(this) + "。点选后立即生效，不需要重启应用。");
        }
    }

    // ---------------- 内容与播放 ----------------

    private void setupContent() {
        addIntroNote("所有改动即时保存，无需点保存按钮。下方数值既可以直接拖滑杆，也可以在右侧输入框填写自定义值。");
        currentWorkMode = prefs.workMode();

        addGroupTitle("工作模式");
        LinearLayout modeCard = addCard();
        btnModeNative = makeChoice("原生");
        btnModeWeb = makeChoice("WebView");
        btnModeDemo = makeChoice("演示");
        addChoiceRow(modeCard, btnModeNative, btnModeWeb, btnModeDemo);
        btnModeNative.setOnClickListener(v -> onSelectWorkMode(Prefs.WORK_MODE_NATIVE));
        btnModeWeb.setOnClickListener(v -> onSelectWorkMode(Prefs.WORK_MODE_WEB));
        btnModeDemo.setOnClickListener(v -> onSelectWorkMode(Prefs.WORK_MODE_DEMO));
        tvModeDesc = addText(modeCard, "", 12f, DIM, 10);
        updateModeUi();

        addDivider(modeCard);
        addSwitchRow(modeCard, getString(R.string.settings_auto_translate),
                getString(R.string.settings_auto_translate_desc),
                prefs.autoTranslate(), (b, checked) -> prefs.setAutoTranslate(checked));
        addDivider(modeCard);
        addSwitchRow(modeCard, "信息流自动播放",
                "开启后视频在停留时间与可见比例达标时自动静音播放，GIF 自动循环；关闭后全部改为手动点开。",
                prefs.autoplayEnabled(), (b, checked) -> {
                    prefs.setAutoplayEnabled(checked);
                    XfwToast.show(this, checked ? "信息流自动播放已开启" : "信息流自动播放已关闭");
                });

        addGroupTitle("主页缓存预算");
        LinearLayout cacheCard = addCard();
        addText(cacheCard, "主页缓存按帖子分数估算容量，达到上限后移除最旧内容；文本 1 分 / 图片 2 分 / 视频 5 分 / 图片+视频混合 6 分。",
                12f, DIM, 0);
        addNumberRow(cacheCard, false, "主页缓存分数上限", "主页推荐流保留帖子的总预算，满额后按最旧优先清理。",
                "分", Prefs.MIN_HOME_SCORE_LIMIT, Prefs.MAX_HOME_SCORE_LIMIT,
                prefs.homeScoreLimit(), v -> prefs.setHomeScoreLimit(v));
        addNumberRow(cacheCard, true, "媒体帖分值", "含图片、视频或混合媒体的帖子记分；需不低于纯文本帖分值。",
                "分", Prefs.MIN_HOME_SCORE_MEDIA, Prefs.MAX_HOME_SCORE_MEDIA,
                prefs.homeScoreMedia(), v -> {
                    prefs.setHomeScoreMedia(v);
                    if (numHomeScoreMedia != null) numHomeScoreMedia.setValueFromOutside(prefs.homeScoreMedia());
                    if (numHomeScoreText != null) numHomeScoreText.setValueFromOutside(prefs.homeScoreText());
                });
        numHomeScoreMedia = (NumberSettingView) cacheCard.getChildAt(cacheCard.getChildCount() - 1);
        addNumberRow(cacheCard, true, "纯文本帖分值", "只有文字的帖子记分；需不高于媒体帖分值，超过时会自动抬高媒体帖分值。",
                "分", Prefs.MIN_HOME_SCORE_TEXT, Prefs.MAX_HOME_SCORE_TEXT,
                prefs.homeScoreText(), v -> {
                    prefs.setHomeScoreText(v);
                    if (v > prefs.homeScoreMedia()) prefs.setHomeScoreMedia(v);
                    if (numHomeScoreMedia != null) numHomeScoreMedia.setValueFromOutside(prefs.homeScoreMedia());
                    if (numHomeScoreText != null) numHomeScoreText.setValueFromOutside(prefs.homeScoreText());
                });
        numHomeScoreText = (NumberSettingView) cacheCard.getChildAt(cacheCard.getChildCount() - 1);

        addGroupTitle("自动播放");
        LinearLayout autoCard = addCard();
        addText(autoCard, "以下阈值与超时在信息流绑定卡片或下次刷新后生效；当前保持比例必须小于开始播放比例。",
                12f, DIM, 0);
        int vStart = prefs.videoStartPercent();
        int keep = prefs.activeKeepPercent();
        if (keep >= vStart) {
            keep = Math.max(Prefs.MIN_ACTIVE_KEEP_PCT, vStart - 1);
            prefs.setActiveKeepPercent(keep);
        }
        addNumberRow(autoCard, false, "视频自动播放前停留", "视频在屏幕内稳定停留这么久后自动静音播放。",
                "秒", Prefs.MIN_VIDEO_DWELL_SEC, Prefs.MAX_VIDEO_DWELL_SEC,
                prefs.videoDwellSeconds(), v -> prefs.setVideoDwellSeconds(v));
        addNumberRow(autoCard, true, "视频开始自动播放的可见比例", "帖子卡片进入屏幕的比例达到该值才会自动播放。",
                "%", Prefs.MIN_VIDEO_START_PCT, Prefs.MAX_VIDEO_START_PCT,
                prefs.videoStartPercent(), v -> {
                    prefs.setVideoStartPercent(v);
                    clampActiveKeep();
                });
        addNumberRow(autoCard, true, "当前视频保持播放的最低可见比例", "低于该比例时停止当前视频；需小于开始播放比例。",
                "%", Prefs.MIN_ACTIVE_KEEP_PCT, Prefs.MAX_ACTIVE_KEEP_PCT,
                prefs.activeKeepPercent(), v -> {
                    prefs.setActiveKeepPercent(v);
                    int vs = prefs.videoStartPercent();
                    int cur = prefs.activeKeepPercent();
                    if (cur >= vs) {
                        cur = Math.max(Prefs.MIN_ACTIVE_KEEP_PCT, vs - 1);
                        prefs.setActiveKeepPercent(cur);
                    }
                    if (numActiveKeep != null) numActiveKeep.setValueFromOutside(cur);
                });
        numActiveKeep = (NumberSettingView) autoCard.getChildAt(autoCard.getChildCount() - 1);
        addNumberRow(autoCard, true, "GIF 自动播放的可见比例", "达到该可见比例后 GIF 自动循环播放。",
                "%", Prefs.MIN_GIF_START_PCT, Prefs.MAX_GIF_START_PCT,
                prefs.gifStartPercent(), v -> prefs.setGifStartPercent(v));
        addNumberRow(autoCard, true, "视频首帧超时", "等待视频首帧超过该时间视为本次加载失败。",
                "秒", Prefs.MIN_VIDEO_TIMEOUT_SEC, Prefs.MAX_VIDEO_TIMEOUT_SEC,
                prefs.videoTimeoutSeconds(), v -> prefs.setVideoTimeoutSeconds(v));
        addNumberRow(autoCard, true, "视频首帧最多重试", "0 表示首帧失败后不再重试。",
                "次", Prefs.MIN_VIDEO_RETRIES, Prefs.MAX_VIDEO_RETRIES,
                prefs.videoMaxRetries(), v -> prefs.setVideoMaxRetries(v));
        addNumberRow(autoCard, true, "GIF 首帧超时", "等待 GIF 首帧超过该时间视为本次加载失败。",
                "秒", Prefs.MIN_GIF_TIMEOUT_SEC, Prefs.MAX_GIF_TIMEOUT_SEC,
                prefs.gifTimeoutSeconds(), v -> prefs.setGifTimeoutSeconds(v));
        addNumberRow(autoCard, true, "GIF 首帧最多重试", "0 表示首帧失败后不再重试。",
                "次", Prefs.MIN_GIF_RETRIES, Prefs.MAX_GIF_RETRIES,
                prefs.gifMaxRetries(), v -> prefs.setGifMaxRetries(v));

        addGroupTitle("翻译");
        LinearLayout transCard = addCard();
        addNumberRow(transCard, false, "单次翻译超时", "单次翻译请求的等待上限，超时后按重试次数重试。",
                "秒", Prefs.MIN_TRANSLATE_TIMEOUT_SEC, Prefs.MAX_TRANSLATE_TIMEOUT_SEC,
                prefs.translateTimeoutSeconds(), v -> prefs.setTranslateTimeoutSeconds(v));
        addNumberRow(transCard, true, "翻译异常/超时最多重试", "0 表示失败后不再重试。",
                "次", Prefs.MIN_TRANSLATE_RETRIES, Prefs.MAX_TRANSLATE_RETRIES,
                prefs.translateMaxRetries(), v -> prefs.setTranslateMaxRetries(v));
    }

    private void clampActiveKeep() {
        int vs = prefs.videoStartPercent();
        int cur = prefs.activeKeepPercent();
        if (cur >= vs) {
            cur = Math.max(Prefs.MIN_ACTIVE_KEEP_PCT, Math.min(Prefs.MAX_ACTIVE_KEEP_PCT, vs - 1));
            prefs.setActiveKeepPercent(cur);
        }
        if (numActiveKeep != null) numActiveKeep.setValueFromOutside(cur);
    }

    private void onSelectWorkMode(int mode) {
        if (mode == currentWorkMode) return;
        currentWorkMode = mode;
        prefs.setWorkMode(mode);
        updateModeUi();
        String msg;
        if (mode == Prefs.WORK_MODE_WEB) msg = "已选择 WebView 模式，返回主页后生效";
        else if (mode == Prefs.WORK_MODE_DEMO) msg = "已选择演示模式，返回主页后生效（免登录）";
        else msg = "已选择原生模式，返回主页后生效";
        XfwToast.show(this, msg);
    }

    private void updateModeUi() {
        if (btnModeNative == null) return;
        styleChoice(btnModeNative, currentWorkMode == Prefs.WORK_MODE_NATIVE);
        styleChoice(btnModeWeb, currentWorkMode == Prefs.WORK_MODE_WEB);
        styleChoice(btnModeDemo, currentWorkMode == Prefs.WORK_MODE_DEMO);
        if (tvModeDesc != null) {
            if (currentWorkMode == Prefs.WORK_MODE_WEB) {
                tvModeDesc.setText("完整 WebView 兜底：直接显示 X 移动网页，不经过原生渲染，基础功能最稳。");
            } else if (currentWorkMode == Prefs.WORK_MODE_DEMO) {
                tvModeDesc.setText("演示模式：不需要登录，直接用内置示例帖子、图片和视频展示界面与交互效果，不读写真实账号与缓存。");
            } else {
                tvModeDesc.setText("原生渲染（推荐）：后台加载 X 数据，上层用原生卡片展示帖子，退出帖子不重载。");
            }
        }
    }

    // ---------------- 网络与数据 ----------------

    private void setupNetwork() {
        addIntroNote("网络相关改动即时保存；代理包名和 User-Agent 会在离开本页时自动写入。");

        addGroupTitle("连通性与代理");
        LinearLayout netCard = addCard();
        addSwitchRow(netCard, getString(R.string.settings_probe_on_start),
                "打开应用时先探测 x.com 是否可达；探测失败不会阻塞设置页进入。",
                prefs.probeOnStart(), (b, checked) -> prefs.setProbeOnStart(checked));
        addDivider(netCard);
        addSwitchRow(netCard, getString(R.string.settings_auto_clash),
                getString(R.string.settings_auto_clash_desc),
                prefs.autoClash(), (b, checked) -> prefs.setAutoClash(checked));
        addDivider(netCard);
        addSmallHeading(netCard, getString(R.string.settings_clash_pkg), 4);

        etClashPkg = new EditText(this);
        etClashPkg.setSingleLine(true);
        etClashPkg.setInputType(InputType.TYPE_CLASS_TEXT);
        etClashPkg.setHint(R.string.settings_clash_pkg_hint);
        etClashPkg.setText(prefs.clashPkg());
        etClashPkg.setTextColor(TXT);
        etClashPkg.setHintTextColor(DIM);
        etClashPkg.setTextSize(13f);
        etClashPkg.setBackgroundResource(R.drawable.bg_pill_input);
        etClashPkg.setPadding(dp(14), 0, dp(14), 0);
        etClashPkg.setMinHeight(dp(42));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(4);
        netCard.addView(etClashPkg, clp);
        addText(netCard, getString(R.string.settings_clash_candidates), 11.5f, DIM, 6);

        TextView btnPickApp = makeButton(getString(R.string.settings_pick_app), false, v -> showAppPicker());
        TextView btnOpenClash = makeButton(getString(R.string.settings_open_clash), false, v -> {
            String pkg = etClashPkg.getText().toString().trim();
            prefs.setClashPkg(pkg);
            boolean ok = ClashLauncher.launch(this, pkg);
            boolean isDefaultClash = pkg.isEmpty() || Prefs.DEFAULT_CLASH_PKG.equals(pkg);
            int openingRes = isDefaultClash ? R.string.clash_opening : R.string.vpn_opening;
            XfwToast.show(this, ok ? openingRes : R.string.clash_not_found);
        });
        addButtonRow(netCard, 8, btnPickApp, btnOpenClash);
        TextView btnProbe = makeButton(getString(R.string.settings_probe_now), false, v -> probeNow());
        addButtonRow(netCard, 8, btnProbe);
        tvProbeResult = addText(netCard, "尚未检测", 12f, DIM, 8);

        addDivider(netCard);
        addSwitchRow(netCard, getString(R.string.settings_tab_guard),
                getString(R.string.settings_tab_guard_desc),
                prefs.tabGuard(), (b, checked) -> prefs.setTabGuard(checked));

        addGroupTitle("User-Agent");
        LinearLayout uaCard = addCard();
        addSmallHeading(uaCard, getString(R.string.settings_ua), 2);
        etUa = new EditText(this);
        etUa.setSingleLine(false);
        etUa.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        etUa.setHint(R.string.settings_ua_hint);
        etUa.setText(prefs.customUa());
        etUa.setTextColor(TXT);
        etUa.setHintTextColor(DIM);
        etUa.setTextSize(12f);
        etUa.setGravity(Gravity.TOP | Gravity.START);
        etUa.setBackgroundResource(R.drawable.bg_pill_input);
        etUa.setPadding(dp(14), dp(8), dp(14), dp(8));
        etUa.setMinHeight(dp(44));
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ulp.topMargin = dp(4);
        uaCard.addView(etUa, ulp);
        addText(uaCard, "默认使用移动 Chrome / Edge 风格 UA，避免被识别为 WebView。修改后需重启应用生效。",
                11.5f, DIM, 6);
        TextView btnResetUa = makeButton("恢复默认 UA", false, v -> {
            etUa.setText("");
            prefs.setCustomUa("");
            XfwToast.show(this, "已恢复默认 User-Agent（重启应用后生效）");
        });
        addButtonRow(uaCard, 8, btnResetUa);

        addGroupTitle("数据与缓存");
        LinearLayout dataCard = addCard();
        addText(dataCard, "清理类操作不可恢复；退出登录会同时清除 Cookie、网页存储、普通缓存、离线缓存与日志。",
                12f, DIM, 0);
        TextView btnForce = makeButton(getString(R.string.settings_force_refresh), true, v -> forceRefresh());
        TextView btnClearCache = makeButton(getString(R.string.settings_clear_cache), false, v ->
                confirm(R.string.settings_clear_cache, () -> {
                    store.clearAll();
                    File imgDir = new File(getCacheDir(), "imgcache");
                    deleteRecursively(imgDir);
                    XfwToast.show(this, R.string.cleared);
                }));
        addButtonRow(dataCard, 10, btnForce, btnClearCache);
        TextView btnClearSearch = makeButton("清除搜索历史", false, v -> {
            prefs.clearSearchHistory();
            XfwToast.show(this, "搜索历史已清除");
        });
        TextView btnClearAll = makeButton(getString(R.string.settings_clear_all), false, v ->
                confirm(R.string.settings_clear_all, this::clearEverything));
        addButtonRow(dataCard, 8, btnClearSearch, btnClearAll);

        addGroupTitle("诊断日志");
        LinearLayout diagCard = addCard();
        addText(diagCard, "日志按模块记录引擎、缓存、翻译、更新等事件；可导出为 txt 文件分享给维护者排查。",
                12f, DIM, 0);
        TextView btnLog = makeButton(getString(R.string.settings_show_log), false, v -> showLogDialog());
        TextView btnExport = makeButton(getString(R.string.settings_export_log), false, v -> exportLog());
        addButtonRow(diagCard, 10, btnLog, btnExport);
    }

    private void saveNetworkFields() {
        if (etClashPkg != null) prefs.setClashPkg(etClashPkg.getText().toString());
        if (etUa != null) prefs.setCustomUa(etUa.getText().toString());
    }

    private void forceRefresh() {
        saveNetworkFields();
        prefs.requestForceRefresh();
        XfwToast.show(this, "已请求强制刷新当前界面");
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
    }

    private void probeNow() {
        if (etClashPkg != null) prefs.setClashPkg(etClashPkg.getText().toString());
        if (tvProbeResult != null) tvProbeResult.setText(R.string.probe_testing);
        new Thread(() -> {
            final boolean ok = ConnectivityProbe.probe(getApplicationContext());
            main.post(() -> {
                if (isFinishing() || isDestroyed() || tvProbeResult == null) return;
                tvProbeResult.setText(ok ? "X 连通性正常（x.com 可访问）" : "X 无法连通（请检查网络或代理）");
            });
        }, "xfw-settings-probe").start();
    }

    /** Lists all launchable installed apps so the user can pick any proxy/network tool. */
    private void showAppPicker() {
        final List<String> allLabels = new ArrayList<>();
        final List<String> allPkgs = new ArrayList<>();
        try {
            Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
            mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = getPackageManager().queryIntentActivities(mainIntent, 0);
            Set<String> seen = new HashSet<>();
            List<String[]> rows = new ArrayList<>();
            for (ResolveInfo ri : ris) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || !seen.add(pkg)) continue;
                CharSequence lb = ri.loadLabel(getPackageManager());
                String label = lb == null ? pkg : lb.toString();
                rows.add(new String[]{label, pkg});
            }
            Collections.sort(rows, new Comparator<String[]>() {
                @Override
                public int compare(String[] a, String[] b) {
                    return a[0].compareToIgnoreCase(b[0]);
                }
            });
            for (String[] r : rows) {
                allLabels.add(r[0]);
                allPkgs.add(r[1]);
            }
        } catch (Throwable t) {
            LogBus.add("app picker list failed: " + t);
        }

        int pad = dp(16);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        final EditText search = new EditText(this);
        search.setHint("搜索应用名或包名");
        search.setSingleLine(true);
        search.setTextColor(TXT);
        search.setHintTextColor(DIM);
        search.setBackgroundResource(R.drawable.bg_pill_input);
        search.setPadding(dp(14), dp(8), dp(14), dp(8));
        box.addView(search, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final ListView list = new ListView(this);
        final List<String> shownLabels = new ArrayList<>();
        final List<String> shownPkgs = new ArrayList<>();
        final ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, shownLabels) {
            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                String label = shownLabels.get(position);
                String pkg = shownPkgs.get(position);
                tv.setText(label + "\n" + pkg);
                tv.setTextColor(TXT);
                tv.setTextSize(14f);
                tv.setPadding(dp(6), dp(8), dp(6), dp(8));
                return tv;
            }
        };

        final Runnable refilter = new Runnable() {
            @Override
            public void run() {
                String q = search.getText() == null ? "" : search.getText().toString().trim().toLowerCase(Locale.ROOT);
                shownLabels.clear();
                shownPkgs.clear();
                for (int i = 0; i < allLabels.size(); i++) {
                    String lb = allLabels.get(i);
                    String pkg = allPkgs.get(i);
                    if (q.isEmpty() || lb.toLowerCase(Locale.ROOT).contains(q) || pkg.toLowerCase(Locale.ROOT).contains(q)) {
                        shownLabels.add(lb);
                        shownPkgs.add(pkg);
                    }
                }
                adapter.notifyDataSetChanged();
            }
        };
        refilter.run();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refilter.run(); }
        });
        list.setAdapter(adapter);
        box.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(360)));

        final AlertDialog dialog = new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle("选择要拉起的应用")
                .setView(box)
                .setNegativeButton(R.string.cancel, null)
                .show();
        if (allLabels.isEmpty()) {
            XfwToast.show(this, "没有读取到应用列表，请直接填写包名");
        }
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= shownPkgs.size()) return;
            String pkg = shownPkgs.get(position);
            etClashPkg.setText(pkg);
            prefs.setClashPkg(pkg);
            XfwToast.show(this, "已选择：" + shownLabels.get(position) + "（" + pkg + "）");
            dialog.dismiss();
        });
    }

    private interface Action { void run(); }

    private void confirm(int titleRes, Action action) {
        new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle(titleRes)
                .setMessage("确定要执行此操作吗？")
                .setPositiveButton(R.string.confirm, (d, w) -> action.run())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void clearEverything() {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(null);
            cm.flush();
        } catch (Throwable ignored) {}
        try {
            WebStorage.getInstance().deleteAllData();
        } catch (Throwable ignored) {}
        store.clearAll();
        new OfflineStore(this).clear();
        OfflineStore.manual(this).clear();
        OfflineVideoStore.clear(this);
        OfflineActionQueue.clear(this);
        ImageLoader.get(this).clearOfflineCache();
        prefs.clearTransient();
        LogBus.clear();
        XfwToast.show(this, R.string.cleared_all);
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(i);
        finish();
    }

    private void showLogDialog() {
        List<String> lines = LogBus.snapshot();
        String text;
        if (lines.isEmpty()) {
            text = getString(R.string.log_empty);
        } else {
            StringBuilder sb = new StringBuilder();
            sb.append("---- 快速定位 ----\n").append(LogBus.diagnosisSummary());
            sb.append("---- 日志 ----\n");
            for (String l : lines) sb.append(l).append('\n');
            text = sb.toString();
        }
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(11f);
        tv.setTextColor(TXT);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(0, 1.15f);
        int pad = dp(16);
        tv.setPadding(pad, pad / 2, pad, pad / 2);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle("引擎日志")
                .setView(sv)
                .setPositiveButton("关闭", null)
                .show();
    }

    private String buildLogReport() {
        StringBuilder cfg = new StringBuilder();
        cfg.append("版本: ").append(versionName).append(" (").append(versionCode).append(")\n");
        cfg.append("WebView 默认 UA: ").append(Prefs.defaultUa(this)).append("\n");
        cfg.append("自定义 UA: ").append(prefs.customUa().isEmpty() ? "(未设置)" : prefs.customUa()).append("\n");
        cfg.append("设置: work_mode=").append(prefs.workMode())
                .append(", theme=").append(prefs.themeSignature())
                .append(", dock_glass=").append(prefs.dockGlassEnabled())
                .append(", dock_labels=").append(prefs.dockLabelsEnabled())
                .append(", feed_text_scale=").append(prefs.feedTextScale())
                .append(", autoplay=").append(prefs.autoplayEnabled())
                .append(", probe_on_start=").append(prefs.probeOnStart())
                .append(", auto_clash=").append(prefs.autoClash())
                .append(", clash_pkg=").append(prefs.clashPkg()).append("\n");
        cfg.append("离线缓存: enabled=").append(prefs.offlineCacheEnabled())
                .append(", media_limit=").append(prefs.offlineMediaLimit())
                .append(", text_limit=").append(prefs.offlineTextLimit())
                .append(", score_limit=").append(prefs.offlineScoreLimit())
                .append(", score_rule=text1/image2/video5/mixed6")
                .append(", home_score_limit=").append(prefs.homeScoreLimit())
                .append(", home_score_media=").append(prefs.homeScoreMedia())
                .append(", home_score_text=").append(prefs.homeScoreText())
                .append(", keep_comments=").append(prefs.offlineKeepComments())
                .append(", all_comments=").append(prefs.offlineAllComments())
                .append(", comment_limit=").append(prefs.offlineCommentLimit())
                .append(", max_age_days=").append(prefs.offlineMaxAgeDays())
                .append(", auto_wifi=").append(prefs.offlineAutoWifi())
                .append(", auto_lead_hours=").append(prefs.offlineAutoLeadHours())
                .append(", include_author=").append(prefs.offlineIncludeAuthor())
                .append(", offline_interactions=").append(prefs.offlineInteractions()).append("\n");
        cfg.append("离线缓存帖子: ").append(new OfflineStore(this).load().tweets.size())
                .append(", 待同步操作: ").append(OfflineActionQueue.pendingCount(this)).append("\n");
        cfg.append("登录状态(auth_token): ").append(EngineController.hasAuthCookie()).append("\n");
        cfg.append("已缓存接口编号数量: ").append(prefs.getQueries().size()).append("\n");
        return LogBus.buildReport(this, cfg.toString());
    }

    private void exportLog() {
        String text = buildLogReport();
        File dir = new File(getExternalFilesDir(null), "logs");
        if (!dir.exists()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        String name = "xfw-log-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.getDefault()).format(new Date()) + ".txt";
        File f = new File(dir, name);
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(text);
        } catch (Throwable t) {
            XfwToast.show(this, "导出失败：" + t, Toast.LENGTH_LONG);
            return;
        }
        LogBus.i(LogSpec.Module.SETTINGS, "LOG_EXPORTED", "file=" + f.getName() + " size=" + f.length());
        XfwToast.show(this, "日志已保存：\n" + f.getAbsolutePath(), Toast.LENGTH_LONG);
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.putExtra(Intent.EXTRA_SUBJECT, "XFW 诊断日志");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "分享或导出 XFW 日志"));
        } catch (Throwable ignored) {
            // 保存成功即可，分享面板不可用时不强求
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteRecursively(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    // ---------------- 离线缓存 ----------------

    private void setupOffline() {
        addIntroNote("离线缓存为测试功能，默认关闭，使用独立存储，不混入主界面普通缓存。以下参数即时保存，改动在下次开始缓存或自动更新时生效。");

        addGroupTitle("离线缓存");
        LinearLayout offCard = addCard();
        addSwitchRow(offCard, getString(R.string.offline_enable),
                "开启后可手动缓存，也允许下面的 WiFi 自动更新任务工作；关闭后已缓存内容仍可查看与删除。",
                prefs.offlineCacheEnabled(), (b, checked) -> {
                    prefs.setOfflineCacheEnabled(checked);
                    OfflineAutoCacheScheduler.sync(this);
                    updateOfflineSummary();
                    updateOfflineDependentUi();
                });
        TextView btnOpen = makeButton("打开离线缓存管理", false, v ->
                startActivity(new Intent(this, OfflineCacheActivity.class)));
        addButtonRow(offCard, 10, btnOpen);
        tvOfflineSummary = addText(offCard, "", 12f, DIM, 10);

        addGroupTitle("缓存范围与预算");
        LinearLayout rangeCard = addCard();
        addNumberRow(rangeCard, false, "非文本帖条数上限",
                "图片、视频或混合媒体帖最多缓存多少条；0 表示不按条数限制。",
                "条", Prefs.MIN_OFFLINE_MEDIA_LIMIT, Prefs.MAX_OFFLINE_MEDIA_LIMIT,
                prefs.offlineMediaLimit(), v -> {
                    prefs.setOfflineMediaLimit(v);
                    updateOfflineSummary();
                });
        addNumberRow(rangeCard, true, "纯文本帖条数上限",
                "纯文本帖最多缓存多少条；0 表示不按条数限制。",
                "条", Prefs.MIN_OFFLINE_TEXT_LIMIT, Prefs.MAX_OFFLINE_TEXT_LIMIT,
                prefs.offlineTextLimit(), v -> {
                    prefs.setOfflineTextLimit(v);
                    updateOfflineSummary();
                });
        addNumberRow(rangeCard, true, "离线缓存分数预算",
                "文本 1 分 / 图片 2 分 / 视频 5 分 / 图片+视频混合 6 分；达到预算后停止继续抓取。",
                "分", Prefs.MIN_OFFLINE_SCORE_LIMIT, Prefs.MAX_OFFLINE_SCORE_LIMIT,
                prefs.offlineScoreLimit(), v -> {
                    prefs.setOfflineScoreLimit(v);
                    updateOfflineSummary();
                });
        addNumberRow(rangeCard, true, "缓存有效期",
                "超过有效期的默认缓存会被清理；右侧手动缓存空间不受影响。",
                "天", Prefs.MIN_OFFLINE_MAX_AGE_DAYS, Prefs.MAX_OFFLINE_MAX_AGE_DAYS,
                prefs.offlineMaxAgeDays(), v -> {
                    prefs.setOfflineMaxAgeDays(v);
                    OfflineAutoCacheScheduler.sync(this);
                    updateOfflineSummary();
                });

        addGroupTitle("评论与内容");
        LinearLayout commentCard = addCard();
        addSwitchRow(commentCard, "保留帖子评论",
                "关闭后只缓存帖子本体与媒体，不抓取评论。",
                prefs.offlineKeepComments(), (b, checked) -> {
                    prefs.setOfflineKeepComments(checked);
                    updateOfflineDependentUi();
                    updateOfflineSummary();
                });
        addDivider(commentCard);
        numOfflineCommentLimit = addNumberRow(commentCard, false, "每帖评论条数上限",
                "仅在保留评论且未开启“尽量抓取全部评论”时生效。",
                "条", Prefs.MIN_OFFLINE_COMMENT_LIMIT, Prefs.MAX_OFFLINE_COMMENT_LIMIT,
                prefs.offlineCommentLimit(), v -> {
                    prefs.setOfflineCommentLimit(v);
                    updateOfflineSummary();
                });
        addDivider(commentCard);
        swOfflineAll = addSwitchRow(commentCard, "尽量抓取全部评论",
                "开启后忽略上面的条数上限，单帖最多硬上限 "
                        + Prefs.OFFLINE_ALL_COMMENTS_HARD_MAX + " 条；更耗时。",
                prefs.offlineAllComments(), (b, checked) -> {
                    prefs.setOfflineAllComments(checked);
                    updateOfflineDependentUi();
                    updateOfflineSummary();
                });
        addDivider(commentCard);
        addSwitchRow(commentCard, "保留作者信息",
                "关闭后缓存内容会移除作者信息（用于节省空间或隐藏来源）。",
                prefs.offlineIncludeAuthor(), (b, checked) -> {
                    prefs.setOfflineIncludeAuthor(checked);
                    updateOfflineSummary();
                });
        addDivider(commentCard);
        addSwitchRow(commentCard, "离线可点赞/收藏/回复",
                "开启后可离线操作并排队，联网后自动同步（待同步最多 "
                        + Prefs.OFFLINE_ACTION_QUEUE_MAX + " 条）。",
                prefs.offlineInteractions(), (b, checked) -> {
                    prefs.setOfflineInteractions(checked);
                    updateOfflineSummary();
                });

        addGroupTitle("WiFi 自动更新");
        LinearLayout wifiCard = addCard();
        swOfflineAutoWifi = addSwitchRow(wifiCard, "仅 WiFi 下自动更新缓存",
                "仅在未计费 WiFi 下触发：缓存为空、已过期，或进入有效期前提前量时自动刷新。",
                prefs.offlineAutoWifi(), (b, checked) -> {
                    prefs.setOfflineAutoWifi(checked);
                    OfflineAutoCacheScheduler.sync(this);
                    updateOfflineDependentUi();
                    updateOfflineSummary();
                });
        addDivider(wifiCard);
        numOfflineAutoLead = addNumberRow(wifiCard, false, "有效期前提前刷新",
                "距缓存过期还有多少小时开始允许自动刷新。",
                "小时", Prefs.MIN_OFFLINE_AUTO_LEAD_HOURS, Prefs.MAX_OFFLINE_AUTO_LEAD_HOURS,
                prefs.offlineAutoLeadHours(), v -> {
                    prefs.setOfflineAutoLeadHours(v);
                    OfflineAutoCacheScheduler.sync(this);
                    updateOfflineSummary();
                });
        addText(wifiCard, "手动缓存空间不受有效期与自动更新影响，只支持手动删除与批量删除。",
                12f, DIM, 8);

        updateOfflineDependentUi();
        updateOfflineSummary();
    }

    private void updateOfflineDependentUi() {
        boolean keepComments = prefs.offlineKeepComments();
        if (swOfflineAll != null) {
            swOfflineAll.setEnabled(keepComments);
            swOfflineAll.setAlpha(keepComments ? 1f : 0.45f);
        }
        if (numOfflineCommentLimit != null) {
            numOfflineCommentLimit.setControlsEnabled(keepComments && !prefs.offlineAllComments());
        }
        if (numOfflineAutoLead != null) {
            numOfflineAutoLead.setControlsEnabled(prefs.offlineAutoWifi());
        }
    }

    private void updateOfflineSummary() {
        if (tvOfflineSummary == null || prefs == null) return;
        OfflineStore.Data data = new OfflineStore(this).load();
        int pending = OfflineActionQueue.pendingCount(this);
        int[] counts = new int[4];
        int total = 0;
        List<Tweet> cleanOffline = TweetDedupe.dedupe(data.tweets);
        for (Tweet t : cleanOffline) {
            int ty = PostScoring.typeOf(t);
            counts[ty]++;
            total += PostScoring.scoreOf(t);
        }
        String commentMode = !prefs.offlineKeepComments() ? "不保留"
                : (prefs.offlineAllComments() ? "全部（单帖上限 " + Prefs.OFFLINE_ALL_COMMENTS_HARD_MAX + "）"
                : "最多 " + prefs.offlineCommentLimit() + " 条");
        int manualCount = OfflineStore.manual(this).load().tweets.size();
        tvOfflineSummary.setText("当前：" + (prefs.offlineCacheEnabled() ? "已开启" : "未开启（默认关闭）")
                + "；缓存预算 " + prefs.offlineScoreLimit() + " 分（条数上限：非文本 "
                + prefs.offlineMediaLimit() + " / 纯文本 " + prefs.offlineTextLimit() + "，0 为不限）"
                + "；有效期 " + prefs.offlineMaxAgeDays() + " 天"
                + "；评论 " + commentMode
                + "；作者信息 " + (prefs.offlineIncludeAuthor() ? "保留" : "不保留")
                + "；离线点赞/回复 " + (prefs.offlineInteractions() ? "开启" : "关闭")
                + "\n已缓存 " + cleanOffline.size() + " 条（文本 " + counts[0] + " / 图片 " + counts[1]
                + " / 视频 " + counts[2] + " / 混合 " + counts[3] + "，共 " + total + " 分）· 待同步 "
                + pending + " 条"
                + "\n手动缓存 " + manualCount + " 条（独立空间，不受有效期影响，仅手动删除）");
    }

    // ---------------- 关于 ----------------

    private void setupAbout() {
        LinearLayout hero = addCard();
        hero.setPadding(dp(16), dp(20), dp(16), dp(16));
        hero.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView tvName = new TextView(this);
        tvName.setText(AUTHOR_NAME);
        tvName.setTextColor(TXT);
        tvName.setTextSize(24f);
        tvName.setTypeface(Typeface.DEFAULT_BOLD);
        tvName.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hero.addView(tvName, nlp);

        TextView tvLink = new TextView(this);
        tvLink.setText(PROJECT_URL);
        tvLink.setTextColor(LINK_BLUE);
        tvLink.setTextSize(13f);
        tvLink.setGravity(Gravity.CENTER);
        tvLink.setPaintFlags(tvLink.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        tvLink.setPadding(dp(8), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(6);
        hero.addView(tvLink, llp);
        bindSelectableProjectLink(tvLink);

        TextView hint = addText(hero, "点击打开项目主页 · 长按可选择并复制链接", 11f, DIM, 4);
        hint.setGravity(Gravity.CENTER);

        addDivider(hero);
        addInfoRow(hero, "版本号", "v" + versionName + "（versionCode " + versionCode + "）");
        addDivider(hero);
        addInfoRow(hero, "应用", "XFW · X for Webview");
        addText(hero, "原生界面 + 后台网页引擎的 X 客户端替代方案；项目地址与更新清单托管在 GitHub。",
                11.5f, DIM, 8);

        addGroupTitle("检查更新");
        LinearLayout updateCard = addCard();
        tvUpdateStatus = addText(updateCard, "尚未检查更新", 14f, TXT, 2);
        tvUpdateDetail = addText(updateCard, "", 12f, DIM, 4);
        tvUpdateDetail.setVisibility(View.GONE);
        btnCheckUpdate = makeButton("检查更新", true, v -> checkUpdate());
        btnUpdate = makeButton("更新", false, v -> startUpdateDownload());
        addButtonRow(updateCard, 10, btnCheckUpdate, btnUpdate);
        addText(updateCard, "更新清单来自 GitHub 上的 update.json；下载完成后会进入系统安装流程。",
                11.5f, DIM, 8);

        addGroupTitle("反馈与帮助");
        LinearLayout helpCard = addCard();
        addText(helpCard, "如果某些功能因 X 接口调整而不可用，或者遇到界面与交互问题，可以在 GitHub Issues 反馈。",
                12f, DIM, 0);
        TextView btnIssues = makeButton("打开 GitHub Issues", false, v -> openUrl(ISSUES_URL));
        addButtonRow(helpCard, 10, btnIssues);

        refreshUpdateUi();
    }

    private void addInfoRow(LinearLayout card, String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(5), 0, dp(5));
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(DIM);
        l.setTextSize(13f);
        row.addView(l, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextColor(TXT);
        v.setTextSize(13.5f);
        v.setGravity(Gravity.END);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        vlp.leftMargin = dp(12);
        row.addView(v, vlp);
        card.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    /** 项目链接：单击用系统 Intent 打开；长按保持 TextView 原生选词复制，不误触发跳转。 */
    @SuppressLint("ClickableViewAccessibility")
    private void bindSelectableProjectLink(TextView link) {
        link.setTextIsSelectable(true);
        link.setClickable(true);
        link.setLongClickable(true);
        link.setHighlightColor(0x553D8BFD);
        link.setOnClickListener(v -> openUrl(PROJECT_URL));
        final int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        final long longPressMs = ViewConfiguration.getLongPressTimeout();
        link.setOnTouchListener(new View.OnTouchListener() {
            private float downX, downY;
            private long downAt;
            private boolean moved, suppressClick;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downX = e.getX();
                    downY = e.getY();
                    downAt = SystemClock.uptimeMillis();
                    moved = false;
                    // 已有选区时，这次点击用于取消选区/调整选词，不打开链接
                    suppressClick = ((TextView) v).hasSelection();
                    return false;
                }
                if (action == MotionEvent.ACTION_MOVE) {
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    if (dx * dx + dy * dy > touchSlop * touchSlop) moved = true;
                    return false;
                }
                if (action == MotionEvent.ACTION_UP) {
                    long held = SystemClock.uptimeMillis() - downAt;
                    if (!suppressClick && !moved && held < longPressMs) {
                        v.performClick();
                        return true;
                    }
                    return false;
                }
                return false;
            }
        });
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            XfwToast.show(this, "没有可打开该链接的浏览器");
        } catch (Throwable t) {
            XfwToast.show(this, "打开链接失败：" + t.getMessage());
        }
    }

    // ---------------- 更新检查 ----------------

    private final Runnable updateDownloadTicker = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed() || section != SECTION_ABOUT) return;
            refreshUpdateUi();
            if (UpdateManager.isDownloading()) main.postDelayed(this, 500);
        }
    };

    private void refreshUpdateUi() {
        if (tvUpdateStatus == null) return;
        if (UpdateManager.isDownloading()) {
            String v = UpdateManager.getLastDownloadVersion();
            int pct = UpdateManager.getLastDownloadPct();
            tvUpdateStatus.setText("正在下载更新" + (v.isEmpty() ? "" : " v" + v) + " · " + pct + "%");
            tvUpdateDetail.setVisibility(View.GONE);
            btnCheckUpdate.setEnabled(false);
            btnUpdate.setEnabled(false);
            btnUpdate.setAlpha(0.4f);
            btnUpdate.setText("下载中…");
            return;
        }
        btnCheckUpdate.setEnabled(true);
        UpdateManager.Info info = UpdateManager.getLastInfo();
        boolean has = UpdateManager.isLastHasUpdate();
        File apk = UpdateManager.apkFile(this);
        boolean downloaded = apk.exists() && apk.length() > 0;
        if (has && info != null) {
            tvUpdateStatus.setText("发现新版本：" + info.versionName);
            if (info.notes != null && !info.notes.trim().isEmpty()) {
                tvUpdateDetail.setVisibility(View.VISIBLE);
                tvUpdateDetail.setText(info.notes.trim());
            } else {
                tvUpdateDetail.setVisibility(View.GONE);
            }
            btnUpdate.setText("更新");
            btnUpdate.setEnabled(true);
            btnUpdate.setAlpha(1f);
        } else if (downloaded) {
            String dv = UpdateManager.downloadedVersion(this);
            tvUpdateStatus.setText("安装包已下载" + (dv.isEmpty() ? "" : "（v" + dv + "）") + "，点击更新可安装");
            tvUpdateDetail.setVisibility(View.GONE);
            btnUpdate.setText("安装更新");
            btnUpdate.setEnabled(true);
            btnUpdate.setAlpha(1f);
        } else {
            if (info != null) {
                tvUpdateStatus.setText("当前已是最新版本");
            } else {
                tvUpdateStatus.setText("尚未检查更新");
            }
            tvUpdateDetail.setVisibility(View.GONE);
            btnUpdate.setText("更新");
            btnUpdate.setEnabled(false);
            btnUpdate.setAlpha(0.4f);
        }
    }

    private void checkUpdate() {
        if (UpdateManager.isDownloading()) {
            XfwToast.show(this, "正在下载更新，请稍候");
            return;
        }
        tvUpdateStatus.setText("正在检查更新…");
        btnCheckUpdate.setEnabled(false);
        btnUpdate.setEnabled(false);
        btnUpdate.setAlpha(0.4f);
        UpdateManager.check(this, (info, hasUpdate, error) -> {
            if (isFinishing() || isDestroyed()) return;
            btnCheckUpdate.setEnabled(true);
            if (error != null) {
                XfwToast.show(this, "检查更新失败：" + error);
                refreshUpdateUi();
                tvUpdateStatus.setText("检查更新失败，请检查网络后重试");
                btnUpdate.setEnabled(false);
                btnUpdate.setAlpha(0.4f);
                return;
            }
            if (hasUpdate) {
                XfwToast.show(this, getString(R.string.update_available_prefix) + info.versionName);
            } else {
                XfwToast.show(this, R.string.update_latest_toast);
            }
            refreshUpdateUi();
        });
    }

    private void startUpdateDownload() {
        if (UpdateManager.isDownloading()) {
            XfwToast.show(this, "正在下载更新，请稍候");
            return;
        }
        UpdateManager.Info info = UpdateManager.getLastInfo();
        boolean has = UpdateManager.isLastHasUpdate();
        File apk = UpdateManager.apkFile(this);
        String downloadedVersion = UpdateManager.downloadedVersion(this);
        if (apk.exists() && apk.length() > 0
                && (!has || (info != null && info.versionName.equals(downloadedVersion)))) {
            Intent i = new Intent(this, UpdateInstallActivity.class);
            i.putExtra(UpdateInstallActivity.EXTRA_APK_PATH, apk.getAbsolutePath());
            i.putExtra(UpdateInstallActivity.EXTRA_VERSION, downloadedVersion);
            startActivity(i);
            return;
        }
        if (!has || info == null || info.downloadUrl == null || info.downloadUrl.trim().isEmpty()) {
            checkUpdate();
            return;
        }
        UpdateManager.setDownloading(true, info.versionName, 0);
        UpdateDownloadService.start(this, info.downloadUrl, info.versionName, info.sha256);
        XfwToast.show(this, "开始下载更新 v" + info.versionName);
        main.post(updateDownloadTicker);
    }

    // ---------------- 生命周期 ----------------

    @Override
    protected void onResume() {
        super.onResume();
        if (section == SECTION_OFFLINE) {
            updateOfflineDependentUi();
            updateOfflineSummary();
        } else if (section == SECTION_ABOUT) {
            refreshUpdateUi();
            if (UpdateManager.isDownloading()) main.postDelayed(updateDownloadTicker, 500);
        }
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(updateDownloadTicker);
        super.onPause();
        if (section == SECTION_NETWORK) saveNetworkFields();
    }
}
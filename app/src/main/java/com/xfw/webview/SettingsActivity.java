package com.xfw.webview;

import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.pm.PackageInfoCompat;

import com.xfw.webview.data.OfflineStore;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.data.TweetDedupe;
import com.xfw.webview.util.ThemeManager;

/**
 * 设置首页：只分几大板块，每个板块进入 {@link SettingsSectionActivity} 的独立二级页。
 * 所有控件仍然完全本地、随时可打开，不依赖 X 是否连通或登录。
 */
public class SettingsActivity extends AppCompatActivity {

    private Prefs prefs;
    private String themeSig = "";
    private String versionName = "";
    private long versionCode = 0;

    private TextView tvAppearanceSummary, tvContentSummary, tvNetworkSummary, tvOfflineSummary, tvAboutSummary;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeManager.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        prefs = new Prefs(this);
        themeSig = prefs.themeSignature();
        loadVersionInfo();

        tvAppearanceSummary = findViewById(R.id.tvAppearanceSummary);
        tvContentSummary = findViewById(R.id.tvContentSummary);
        tvNetworkSummary = findViewById(R.id.tvNetworkSummary);
        tvOfflineSummary = findViewById(R.id.tvOfflineSummary);
        tvAboutSummary = findViewById(R.id.tvAboutSummary);

        findViewById(R.id.btnSettingsBack).setOnClickListener(v -> finish());
        bindCard(R.id.cardAppearance, SettingsSectionActivity.SECTION_APPEARANCE);
        bindCard(R.id.cardContent, SettingsSectionActivity.SECTION_CONTENT);
        bindCard(R.id.cardNetwork, SettingsSectionActivity.SECTION_NETWORK);
        bindCard(R.id.cardOffline, SettingsSectionActivity.SECTION_OFFLINE);
        bindCard(R.id.cardAbout, SettingsSectionActivity.SECTION_ABOUT);
    }

    private void bindCard(int viewId, int section) {
        View card = findViewById(viewId);
        if (card != null) {
            card.setOnClickListener(v -> SettingsSectionActivity.openSection(this, section));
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

    private static String onOff(boolean v) {
        return v ? "开" : "关";
    }

    private String modeName(int mode) {
        if (mode == Prefs.WORK_MODE_WEB) return "完整 WebView";
        if (mode == Prefs.WORK_MODE_DEMO) return "演示模式";
        return "原生渲染";
    }

    private void updateSummaries() {
        if (tvAppearanceSummary != null) {
            tvAppearanceSummary.setText(ThemeManager.accentName(this) + " · " + ThemeManager.bgName(this)
                    + " · 字号 " + prefs.feedTextScale() + "%"
                    + " · Dock 玻璃 " + onOff(prefs.dockGlassEnabled())
                    + " / 标签 " + onOff(prefs.dockLabelsEnabled())
                    + " · 回顶球 " + onOff(prefs.backToTopEnabled()));
        }
        if (tvContentSummary != null) {
            tvContentSummary.setText(modeName(prefs.workMode())
                    + " · 自动翻译 " + onOff(prefs.autoTranslate())
                    + " · 自动播放 " + onOff(prefs.autoplayEnabled())
                    + " · 主页缓存 " + prefs.homeScoreLimit() + " 分");
        }
        if (tvNetworkSummary != null) {
            tvNetworkSummary.setText("启动探测 " + onOff(prefs.probeOnStart())
                    + " · 自动拉起代理 " + onOff(prefs.autoClash())
                    + " · 网页守卫 " + onOff(prefs.tabGuard())
                    + " · " + (prefs.customUa().isEmpty() ? "默认 UA" : "自定义 UA"));
        }
        if (tvOfflineSummary != null) {
            int cached = 0;
            try {
                cached = TweetDedupe.dedupe(new OfflineStore(this).load().tweets).size();
            } catch (Throwable ignored) {}
            tvOfflineSummary.setText((prefs.offlineCacheEnabled() ? "已开启" : "未开启")
                    + " · 预算 " + prefs.offlineScoreLimit() + " 分"
                    + " · 有效期 " + prefs.offlineMaxAgeDays() + " 天"
                    + " · 已缓存 " + cached + " 条"
                    + " · WiFi 自动更新 " + onOff(prefs.offlineAutoWifi()));
        }
        if (tvAboutSummary != null) {
            tvAboutSummary.setText(SettingsSectionActivity.AUTHOR_NAME + " · 版本 v" + versionName
                    + (versionCode > 0 ? "（" + versionCode + "）" : "")
                    + " · 项目地址与更新检查");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 在二级页切换过强调色/底色时，回到首页也即时换主题。
        if (prefs != null && !themeSig.equals(prefs.themeSignature())) {
            recreate();
            return;
        }
        updateSummaries();
    }
}
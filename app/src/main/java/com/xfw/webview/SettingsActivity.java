package com.xfw.webview;

import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.DigitsKeyListener;
import android.widget.ArrayAdapter;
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

import com.xfw.webview.data.FeedStore;
import com.xfw.webview.data.OfflineActionQueue;
import com.xfw.webview.data.OfflineStore;
import com.xfw.webview.data.Prefs;
import com.xfw.webview.net.ClashLauncher;
import com.xfw.webview.net.ConnectivityProbe;
import com.xfw.webview.ui.ImageLoader;
import com.xfw.webview.util.LogBus;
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

/** XFW's own settings screen. It is fully local and always reachable regardless of X's state. */
public class SettingsActivity extends AppCompatActivity {

    private Prefs prefs;
    private FeedStore store;
    private final Handler main = new Handler(Looper.getMainLooper());

    private SwitchCompat swModeWeb, swProbeOnStart, swAutoClash, swTabGuard, swAutoTranslate, swOfflineCache;
    private EditText etClashPkg, etUa;
    private TextView tvProbeResult, tvAdvancedSummary, tvOfflineSummary;
    private TextView tvUpdateStatus, tvUpdateDetail, btnCheckUpdate, btnUpdate;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        prefs = new Prefs(this);
        store = new FeedStore(this);

        swModeWeb = findViewById(R.id.swModeWeb);
        swProbeOnStart = findViewById(R.id.swProbeOnStart);
        swAutoClash = findViewById(R.id.swAutoClash);
        swTabGuard = findViewById(R.id.swTabGuard);
        swAutoTranslate = findViewById(R.id.swAutoTranslate);
        swOfflineCache = findViewById(R.id.swOfflineCache);
        etClashPkg = findViewById(R.id.etClashPkg);
        etUa = findViewById(R.id.etUa);
        tvProbeResult = findViewById(R.id.tvProbeResult);
        tvAdvancedSummary = findViewById(R.id.tvAdvancedSummary);
        tvOfflineSummary = findViewById(R.id.tvOfflineSummary);
        tvUpdateStatus = findViewById(R.id.tvUpdateStatus);
        tvUpdateDetail = findViewById(R.id.tvUpdateDetail);
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate);
        btnUpdate = findViewById(R.id.btnUpdate);

        // Load current values
        swModeWeb.setChecked(prefs.isWebMode());
        swProbeOnStart.setChecked(prefs.probeOnStart());
        swAutoClash.setChecked(prefs.autoClash());
        swTabGuard.setChecked(prefs.tabGuard());
        swAutoTranslate.setChecked(prefs.autoTranslate());
        swOfflineCache.setChecked(prefs.offlineCacheEnabled());
        etClashPkg.setText(prefs.clashPkg());
        etUa.setText(prefs.customUa());

        swModeWeb.setOnCheckedChangeListener((b, checked) -> prefs.setWebMode(checked));
        swProbeOnStart.setOnCheckedChangeListener((b, checked) -> prefs.setProbeOnStart(checked));
        swAutoClash.setOnCheckedChangeListener((b, checked) -> prefs.setAutoClash(checked));
        swTabGuard.setOnCheckedChangeListener((b, checked) -> prefs.setTabGuard(checked));
        swAutoTranslate.setOnCheckedChangeListener((b, checked) -> prefs.setAutoTranslate(checked));
        swOfflineCache.setOnCheckedChangeListener((b, checked) -> {
            prefs.setOfflineCacheEnabled(checked);
            updateOfflineSummary();
        });
        findViewById(R.id.btnOpenOfflineCache).setOnClickListener(v ->
                startActivity(new Intent(this, OfflineCacheActivity.class)));

        findViewById(R.id.btnSettingsBack).setOnClickListener(v -> finish());

        btnCheckUpdate.setOnClickListener(v -> checkUpdate());
        btnUpdate.setOnClickListener(v -> startUpdateDownload());

        findViewById(R.id.btnProbeNow).setOnClickListener(v -> probeNow());
        findViewById(R.id.btnPickApp).setOnClickListener(v -> showAppPicker());
        findViewById(R.id.btnOpenClash).setOnClickListener(v -> {
            String pkg = etClashPkg.getText().toString().trim();
            prefs.setClashPkg(pkg);
            boolean ok = ClashLauncher.launch(this, pkg);
            boolean isDefaultClash = pkg.isEmpty() || Prefs.DEFAULT_CLASH_PKG.equals(pkg);
            int openingRes = isDefaultClash ? R.string.clash_opening : R.string.vpn_opening;
            Toast.makeText(this, ok ? openingRes : R.string.clash_not_found, Toast.LENGTH_SHORT).show();
        });

        findViewById(R.id.btnClearCache).setOnClickListener(v -> confirm(R.string.settings_clear_cache, () -> {
            // 只清理主界面普通缓存；离线下载内容在独立界面里单独清空。
            store.clearAll();
            File imgDir = new File(getCacheDir(), "imgcache");
            deleteRecursively(imgDir);
            Toast.makeText(this, R.string.cleared, Toast.LENGTH_SHORT).show();
        }));

        findViewById(R.id.btnClearAll).setOnClickListener(v -> confirm(R.string.settings_clear_all, this::clearEverything));

        findViewById(R.id.btnShowLog).setOnClickListener(v -> showLogDialog());

        findViewById(R.id.btnForceRefresh).setOnClickListener(v -> {
            prefs.setClashPkg(etClashPkg.getText().toString());
            prefs.setCustomUa(etUa.getText().toString());
            prefs.requestForceRefresh();
            Toast.makeText(this, "已请求强制刷新当前界面", Toast.LENGTH_SHORT).show();
            finish();
        });

        findViewById(R.id.btnExportLog).setOnClickListener(v -> exportLog());
        findViewById(R.id.btnAdvancedSettings).setOnClickListener(v -> showAdvancedDialog());
        updateAdvancedSummary();
        updateOfflineSummary();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateAdvancedSummary();
        if (swOfflineCache != null && prefs != null) {
            swOfflineCache.setChecked(prefs.offlineCacheEnabled());
        }
        updateOfflineSummary();
        refreshUpdateUi();
        if (UpdateManager.isDownloading()) main.postDelayed(updateDownloadTicker, 500);
    }

    private final Runnable updateDownloadTicker = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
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
            Toast.makeText(this, "正在下载更新，请稍候", Toast.LENGTH_SHORT).show();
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
                Toast.makeText(this, "检查更新失败：" + error, Toast.LENGTH_SHORT).show();
                refreshUpdateUi();
                tvUpdateStatus.setText("检查更新失败，请检查网络后重试");
                btnUpdate.setEnabled(false);
                btnUpdate.setAlpha(0.4f);
                return;
            }
            if (hasUpdate) {
                Toast.makeText(this, getString(R.string.update_available_prefix) + info.versionName,
                        Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, R.string.update_latest_toast, Toast.LENGTH_SHORT).show();
            }
            refreshUpdateUi();
        });
    }

    private void startUpdateDownload() {
        if (UpdateManager.isDownloading()) {
            Toast.makeText(this, "正在下载更新，请稍候", Toast.LENGTH_SHORT).show();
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
        Toast.makeText(this, "开始下载更新 v" + info.versionName, Toast.LENGTH_SHORT).show();
        main.post(updateDownloadTicker);
    }

    private void updateOfflineSummary() {
        if (tvOfflineSummary == null || prefs == null) return;
        OfflineStore.Data data = new OfflineStore(this).load();
        int pending = OfflineActionQueue.pendingCount(this);
        String commentMode = !prefs.offlineKeepComments() ? "不保留"
                : (prefs.offlineAllComments() ? "全部（单帖上限 300）" : "最多 " + prefs.offlineCommentLimit() + " 条");
        tvOfflineSummary.setText("当前：" + (prefs.offlineCacheEnabled() ? "已开启" : "未开启（默认关闭）")
                + "；媒体帖 " + prefs.offlineMediaLimit() + " / 文本帖 " + prefs.offlineTextLimit()
                + "；有效期 " + prefs.offlineMaxAgeDays() + " 天"
                + "；评论 " + commentMode
                + "；作者信息 " + (prefs.offlineIncludeAuthor() ? "保留" : "不保留")
                + "；离线点赞/回复 " + (prefs.offlineInteractions() ? "开启" : "关闭")
                + "\n已缓存 " + data.tweets.size() + " 条帖子 · 待同步 " + pending + " 条");
    }

    private void updateAdvancedSummary() {
        if (tvAdvancedSummary == null || prefs == null) return;
        tvAdvancedSummary.setText("当前：缓存上限 " + prefs.homeScoreLimit() + " 分（媒体帖 "
                + prefs.homeScoreMedia() + " 分 / 文本帖 " + prefs.homeScoreText()
                + " 分）；视频停留 " + prefs.videoDwellSeconds() + " 秒；翻译 "
                + prefs.translateTimeoutSeconds() + " 秒 × 重试 " + prefs.translateMaxRetries() + " 次");
    }

    private static class NumField {
        final String key, label, unit;
        final int min, max, value;
        EditText input;
        NumField(String key, String label, String unit, int min, int max, int value) {
            this.key = key; this.label = label; this.unit = unit;
            this.min = min; this.max = max; this.value = value;
        }
    }

    private void showAdvancedDialog() {
        final List<NumField> fields = new ArrayList<>();
        fields.add(new NumField("score_limit", "主页缓存分数上限", "分",
                Prefs.MIN_HOME_SCORE_LIMIT, Prefs.MAX_HOME_SCORE_LIMIT, prefs.homeScoreLimit()));
        fields.add(new NumField("score_media", "媒体帖分数（含图片/视频/GIF）", "分",
                Prefs.MIN_HOME_SCORE_MEDIA, Prefs.MAX_HOME_SCORE_MEDIA, prefs.homeScoreMedia()));
        fields.add(new NumField("score_text", "纯文本帖分数", "分",
                Prefs.MIN_HOME_SCORE_TEXT, Prefs.MAX_HOME_SCORE_TEXT, prefs.homeScoreText()));
        fields.add(new NumField("dwell", "视频自动播放前停留", "秒",
                Prefs.MIN_VIDEO_DWELL_SEC, Prefs.MAX_VIDEO_DWELL_SEC, prefs.videoDwellSeconds()));
        fields.add(new NumField("video_start", "视频开始自动播放的可见比例", "%",
                Prefs.MIN_VIDEO_START_PCT, Prefs.MAX_VIDEO_START_PCT, prefs.videoStartPercent()));
        fields.add(new NumField("active_keep", "当前视频保持播放的最低可见比例", "%",
                Prefs.MIN_ACTIVE_KEEP_PCT, Prefs.MAX_ACTIVE_KEEP_PCT, prefs.activeKeepPercent()));
        fields.add(new NumField("gif_start", "GIF 自动播放的可见比例", "%",
                Prefs.MIN_GIF_START_PCT, Prefs.MAX_GIF_START_PCT, prefs.gifStartPercent()));
        fields.add(new NumField("video_timeout", "视频首帧超时", "秒",
                Prefs.MIN_VIDEO_TIMEOUT_SEC, Prefs.MAX_VIDEO_TIMEOUT_SEC, prefs.videoTimeoutSeconds()));
        fields.add(new NumField("video_retries", "视频首帧最多重试", "次",
                Prefs.MIN_VIDEO_RETRIES, Prefs.MAX_VIDEO_RETRIES, prefs.videoMaxRetries()));
        fields.add(new NumField("gif_timeout", "GIF 首帧超时", "秒",
                Prefs.MIN_GIF_TIMEOUT_SEC, Prefs.MAX_GIF_TIMEOUT_SEC, prefs.gifTimeoutSeconds()));
        fields.add(new NumField("gif_retries", "GIF 首帧最多重试", "次",
                Prefs.MIN_GIF_RETRIES, Prefs.MAX_GIF_RETRIES, prefs.gifMaxRetries()));
        fields.add(new NumField("translate_timeout", "单次翻译超时", "秒",
                Prefs.MIN_TRANSLATE_TIMEOUT_SEC, Prefs.MAX_TRANSLATE_TIMEOUT_SEC, prefs.translateTimeoutSeconds()));
        fields.add(new NumField("translate_retries", "翻译异常/超时最多重试", "次",
                Prefs.MIN_TRANSLATE_RETRIES, Prefs.MAX_TRANSLATE_RETRIES, prefs.translateMaxRetries()));

        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (18 * d);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        TextView tip = new TextView(this);
        tip.setText("仅接受限定范围内的整数；超出范围时不会保存。部分参数下次刷新/绑定卡片后生效。");
        tip.setTextColor(0xFF71767B);
        tip.setTextSize(12f);
        tip.setLineSpacing(0, 1.15f);
        box.addView(tip, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        String lastGroup = "";
        for (int i = 0; i < fields.size(); i++) {
            final NumField f = fields.get(i);
            String group = i < 3 ? "主页缓存预算" : (i < 11 ? "自动播放" : "翻译");
            if (!group.equals(lastGroup)) {
                lastGroup = group;
                TextView gh = new TextView(this);
                gh.setText(group);
                gh.setTextColor(0xFF1D9BF0);
                gh.setTextSize(13f);
                gh.setTypeface(Typeface.DEFAULT_BOLD);
                LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                glp.topMargin = (int) (14 * d);
                glp.bottomMargin = (int) (4 * d);
                box.addView(gh, glp);
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = (int) (8 * d);
            row.setLayoutParams(rlp);

            TextView label = new TextView(this);
            label.setText(f.label + "\n范围 " + f.min + "–" + f.max + " " + f.unit);
            label.setTextColor(0xFFE7E9EA);
            label.setTextSize(13f);
            label.setLineSpacing(0, 1.1f);
            row.addView(label, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            EditText et = new EditText(this);
            et.setSingleLine(true);
            et.setInputType(InputType.TYPE_CLASS_NUMBER);
            et.setFilters(new InputFilter[]{
                    new InputFilter.LengthFilter(6),
                    DigitsKeyListener.getInstance("0123456789")
            });
            et.setText(String.valueOf(f.value));
            et.setTextColor(0xFFE7E9EA);
            et.setTextSize(14f);
            et.setGravity(android.view.Gravity.CENTER);
            et.setBackgroundResource(R.drawable.bg_pill_input);
            et.setPadding((int) (8 * d), 0, (int) (8 * d), 0);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams((int) (88 * d), (int) (40 * d));
            elp.leftMargin = (int) (10 * d);
            row.addView(et, elp);
            f.input = et;
            box.addView(row);
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle("高级参数")
                .setView(sv)
                .setPositiveButton("保存", null)
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnShowListener(dv -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    if (saveAdvancedFields(fields)) {
                        updateAdvancedSummary();
                        Toast.makeText(this, "高级参数已保存", Toast.LENGTH_SHORT).show();
                        dialog.dismiss();
                    }
                }));
        dialog.show();
    }

    private boolean saveAdvancedFields(List<NumField> fields) {
        final int[] vals = new int[fields.size()];
        for (int i = 0; i < fields.size(); i++) {
            NumField f = fields.get(i);
            String raw = f.input == null || f.input.getText() == null
                    ? "" : f.input.getText().toString().trim();
            if (!raw.matches("[0-9]{1,6}")) {
                Toast.makeText(this, f.label + " 只能填写正整数", Toast.LENGTH_SHORT).show();
                if (f.input != null) { f.input.requestFocus(); f.input.selectAll(); }
                return false;
            }
            int v;
            try { v = Integer.parseInt(raw); } catch (Throwable t) { v = -1; }
            if (v < f.min || v > f.max) {
                Toast.makeText(this, f.label + " 需在 " + f.min + "–" + f.max + " 之间", Toast.LENGTH_SHORT).show();
                if (f.input != null) { f.input.requestFocus(); f.input.selectAll(); }
                return false;
            }
            vals[i] = v;
        }
        // 关联约束
        if (vals[1] < vals[2]) {
            Toast.makeText(this, "媒体帖分数不能小于纯文本帖分数", Toast.LENGTH_SHORT).show();
            return false;
        }
        if (vals[5] >= vals[4]) {
            Toast.makeText(this, "当前视频保持比例必须小于视频开始播放比例", Toast.LENGTH_SHORT).show();
            return false;
        }
        prefs.setHomeScoreText(vals[2]);
        prefs.setHomeScoreMedia(vals[1]);
        prefs.setHomeScoreLimit(vals[0]);
        prefs.setVideoDwellSeconds(vals[3]);
        prefs.setVideoStartPercent(vals[4]);
        prefs.setActiveKeepPercent(vals[5]);
        prefs.setGifStartPercent(vals[6]);
        prefs.setVideoTimeoutSeconds(vals[7]);
        prefs.setVideoMaxRetries(vals[8]);
        prefs.setGifTimeoutSeconds(vals[9]);
        prefs.setGifMaxRetries(vals[10]);
        prefs.setTranslateTimeoutSeconds(vals[11]);
        prefs.setTranslateMaxRetries(vals[12]);
        return true;
    }


    /** Lists all launchable installed apps so the user can pick any proxy/network tool. */
    private void showAppPicker() {
        final List<String> allLabels = new ArrayList<>();
        final List<String> allPkgs = new ArrayList<>();
        try {
            Intent main = new Intent(Intent.ACTION_MAIN, null);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = getPackageManager().queryIntentActivities(main, 0);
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

        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (16 * d);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        final EditText search = new EditText(this);
        search.setHint("搜索应用名或包名");
        search.setSingleLine(true);
        search.setTextColor(0xFFE7E9EA);
        search.setHintTextColor(0xFF71767B);
        search.setBackgroundResource(R.drawable.bg_pill_input);
        search.setPadding((int) (14 * d), (int) (8 * d), (int) (14 * d), (int) (8 * d));
        box.addView(search, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final ListView list = new ListView(this);
        final List<String> shownLabels = new ArrayList<>();
        final List<String> shownPkgs = new ArrayList<>();
        final ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, shownLabels) {
            @Override
            public android.view.View getView(int position, android.view.View convertView, android.view.ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                String label = shownLabels.get(position);
                String pkg = shownPkgs.get(position);
                tv.setText(label + "\n" + pkg);
                tv.setTextColor(0xFFE7E9EA);
                tv.setTextSize(14f);
                tv.setPadding((int) (6 * d), (int) (8 * d), (int) (6 * d), (int) (8 * d));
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
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (360 * d)));

        final AlertDialog dialog = new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle("选择要拉起的应用")
                .setView(box)
                .setNegativeButton(R.string.cancel, null)
                .show();
        if (allLabels.isEmpty()) {
            Toast.makeText(this, "没有读取到应用列表，请直接填写包名", Toast.LENGTH_SHORT).show();
        }
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= shownPkgs.size()) return;
            String pkg = shownPkgs.get(position);
            etClashPkg.setText(pkg);
            prefs.setClashPkg(pkg);
            Toast.makeText(this, "已选择：" + shownLabels.get(position) + "（" + pkg + "）", Toast.LENGTH_SHORT).show();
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

    private void probeNow() {
        tvProbeResult.setText(R.string.probe_testing);
        new Thread(() -> {
            final boolean ok = ConnectivityProbe.probe(getApplicationContext());
            main.post(() -> tvProbeResult.setText(ok ? "X 连通性正常（x.com 可访问）" : "X 无法连通（请检查网络或代理）"));
        }, "xfw-settings-probe").start();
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
        OfflineActionQueue.clear(this);
        ImageLoader.get(this).clearOfflineCache();
        prefs.clearTransient();
        LogBus.clear();
        Toast.makeText(this, R.string.cleared_all, Toast.LENGTH_SHORT).show();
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
            for (String l : lines) sb.append(l).append('\n');
            text = sb.toString();
        }
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(11f);
        tv.setTextColor(0xFFE7E9EA);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(0, 1.15f);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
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
        StringBuilder sb = new StringBuilder();
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {}
        sb.append("XFW 诊断日志\n");
        sb.append("导出时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new Date())).append("\n");
        sb.append("设备: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n");
        sb.append("系统: Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("应用版本: ").append(version).append("\n");
        sb.append("WebView 默认 UA: ").append(Prefs.defaultUa(this)).append("\n");
        sb.append("自定义 UA: ").append(prefs.customUa().isEmpty() ? "(未设置)" : prefs.customUa()).append("\n");
        sb.append("设置: web_mode=").append(prefs.isWebMode())
                .append(", probe_on_start=").append(prefs.probeOnStart())
                .append(", auto_clash=").append(prefs.autoClash())
                .append(", clash_pkg=").append(prefs.clashPkg()).append("\n");
        sb.append("离线缓存: enabled=").append(prefs.offlineCacheEnabled())
                .append(", media_limit=").append(prefs.offlineMediaLimit())
                .append(", text_limit=").append(prefs.offlineTextLimit())
                .append(", keep_comments=").append(prefs.offlineKeepComments())
                .append(", all_comments=").append(prefs.offlineAllComments())
                .append(", comment_limit=").append(prefs.offlineCommentLimit())
                .append(", max_age_days=").append(prefs.offlineMaxAgeDays())
                .append(", include_author=").append(prefs.offlineIncludeAuthor())
                .append(", offline_interactions=").append(prefs.offlineInteractions()).append("\n");
        sb.append("离线缓存帖子: ").append(new OfflineStore(this).load().tweets.size())
                .append(", 待同步操作: ").append(OfflineActionQueue.pendingCount(this)).append("\n");
        sb.append("登录状态(auth_token): ").append(EngineController.hasAuthCookie()).append("\n");
        sb.append("已缓存接口编号数量: ").append(prefs.getQueries().size()).append("\n");
        List<String> lines = LogBus.snapshot();
        sb.append("---- 日志 (").append(lines.size()).append(" 行) ----\n");
        for (String l : lines) sb.append(l).append('\n');
        return sb.toString();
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
            Toast.makeText(this, "导出失败：" + t, Toast.LENGTH_LONG).show();
            return;
        }
        LogBus.add("log exported: " + f.getAbsolutePath());
        Toast.makeText(this, "日志已保存：\n" + f.getAbsolutePath(), Toast.LENGTH_LONG).show();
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

    @Override
    protected void onPause() {
        main.removeCallbacks(updateDownloadTicker);
        super.onPause();
        // Persist text fields when leaving settings.
        prefs.setClashPkg(etClashPkg.getText().toString());
        prefs.setCustomUa(etUa.getText().toString());
    }
}
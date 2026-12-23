package com.xfw.webview;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import java.io.File;

/**
 * Install prompt / system package-installer launcher for a downloaded update.
 * Modes:
 *  - default: show "是否安装" dialog; positive button launches the system installer.
 *  - EXTRA_AUTO_INSTALL: immediately launch system installer (non-focus completion notification action).
 *  - EXTRA_DIALOG_ONLY: always show dialog, never auto install (focus notification action).
 */
public class UpdateInstallActivity extends AppCompatActivity {

    public static final String EXTRA_APK_PATH = "apk_path";
    public static final String EXTRA_VERSION = "version";
    public static final String EXTRA_AUTO_INSTALL = "auto_install";
    public static final String EXTRA_DIALOG_ONLY = "dialog_only";

    private String apkPath;
    private String version;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) return;
        Intent it = getIntent();
        apkPath = it.getStringExtra(EXTRA_APK_PATH);
        version = it.getStringExtra(EXTRA_VERSION);
        if (TextUtils.isEmpty(apkPath)) {
            File fallback = UpdateManager.apkFile(this);
            if (fallback.exists() && fallback.length() > 0) apkPath = fallback.getAbsolutePath();
        }
        if (TextUtils.isEmpty(apkPath) || !new File(apkPath).exists()) {
            Toast.makeText(this, "安装包不存在，请重新下载更新", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        boolean autoInstall = it.getBooleanExtra(EXTRA_AUTO_INSTALL, false)
                && !it.getBooleanExtra(EXTRA_DIALOG_ONLY, false);
        if (autoInstall) {
            launchSystemInstaller();
            finish();
            return;
        }
        new AlertDialog.Builder(this, R.style.XfwDialog)
                .setTitle("更新已下载完成")
                .setMessage((TextUtils.isEmpty(version) ? "新版本" : ("新版本 v" + version))
                        + " 已下载完成，是否立即安装？")
                .setPositiveButton("安装", (d, w) -> {
                    launchSystemInstaller();
                    finish();
                })
                .setNegativeButton("取消", (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    private void launchSystemInstaller() {
        try {
            File apk = new File(apkPath);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && !getPackageManager().canRequestPackageInstalls()) {
                Toast.makeText(this, "请允许 XFW 安装未知应用后重试", Toast.LENGTH_LONG).show();
                Intent allow = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()));
                allow.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(allow);
                return;
            }
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "无法启动系统安装器：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
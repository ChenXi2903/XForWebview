package com.xfw.webview.web;

import com.xfw.webview.util.XfwToast;
import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;
import android.webkit.PermissionRequest;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.xfw.webview.R;
import com.xfw.webview.util.LogBus;

import java.util.ArrayList;
import java.util.List;

/**
 * Bridges WebView getUserMedia (camera / microphone) requests to Android runtime permissions.
 *
 * Security model:
 *  - Only HTTPS origins may ask.
 *  - Every request shows an in-app consent dialog naming the exact host, even if Android already
 *    granted CAMERA / RECORD_AUDIO earlier, so a page can never silently open the camera.
 *  - After consent, Android runtime permissions are requested if still missing.
 *  - The headless engine WebView does NOT use this helper and always denies camera/mic requests.
 */
public class WebPermissionHelper {
    public static final int REQ_WEB_MEDIA = 8801;

    private final Activity activity;
    private PermissionRequest pendingRequest;
    private String[] pendingWebResources;
    private String[] pendingAndroidPerms;
    private String pendingHost = "";
    private String pendingWhat = "";
    private AlertDialog consentDialog;

    public WebPermissionHelper(Activity activity) {
        this.activity = activity;
    }

    public void handle(PermissionRequest request) {
        if (request == null) return;
        Uri origin = request.getOrigin();
        String scheme = origin == null ? "" : origin.getScheme();
        String host = origin == null || origin.getHost() == null ? "未知网页" : origin.getHost();
        if (!"https".equalsIgnoreCase(scheme)) {
            LogBus.add("web permission denied: non-https origin " + origin);
            request.deny();
            return;
        }
        String[] resources = request.getResources();
        if (resources == null || resources.length == 0) {
            request.deny();
            return;
        }
        boolean wantVideo = false, wantAudio = false;
        for (String r : resources) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) wantVideo = true;
            else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) wantAudio = true;
        }
        if (!wantVideo && !wantAudio) {
            LogBus.add("web permission denied: unsupported resources from " + host);
            request.deny();
            return;
        }
        if (pendingRequest != null) {
            LogBus.add("web permission denied: another request pending (" + host + ")");
            request.deny();
            return;
        }
        if (activity.isFinishing() || activity.isDestroyed()) {
            request.deny();
            return;
        }

        List<String> androidPerms = new ArrayList<>();
        if (wantVideo) androidPerms.add(Manifest.permission.CAMERA);
        if (wantAudio) androidPerms.add(Manifest.permission.RECORD_AUDIO);

        pendingRequest = request;
        pendingWebResources = resources;
        pendingAndroidPerms = androidPerms.toArray(new String[0]);
        pendingHost = host;
        pendingWhat = wantVideo && wantAudio ? "摄像头和麦克风" : (wantVideo ? "摄像头" : "麦克风");
        LogBus.add("web permission request from " + host + ": " + pendingWhat);

        consentDialog = new AlertDialog.Builder(activity, R.style.XfwDialog)
                .setTitle("网页请求媒体权限")
                .setMessage("网页 " + host + " 请求使用" + pendingWhat + "。\n\n"
                        + "仅在你点「允许」后才会授予本次请求；后台引擎不会授予媒体权限。")
                .setPositiveButton("允许", (d, w) -> {
                    consentDialog = null;
                    afterUserConsent();
                })
                .setNegativeButton("拒绝", (d, w) -> {
                    consentDialog = null;
                    denyPending("user rejected in-app consent");
                })
                .setOnCancelListener(d -> {
                    consentDialog = null;
                    denyPending("user cancelled in-app consent");
                })
                .show();
    }

    private void afterUserConsent() {
        PermissionRequest req = pendingRequest;
        if (req == null || pendingWebResources == null || pendingAndroidPerms == null) return;
        final List<String> missing = new ArrayList<>();
        for (String p : pendingAndroidPerms) {
            if (ContextCompat.checkSelfPermission(activity, p) != PackageManager.PERMISSION_GRANTED) {
                missing.add(p);
            }
        }
        if (missing.isEmpty()) {
            LogBus.add("web permission granted from " + pendingHost);
            req.grant(pendingWebResources);
            clearPending();
            return;
        }
        ActivityCompat.requestPermissions(activity, missing.toArray(new String[0]), REQ_WEB_MEDIA);
    }

    /** @return true when the request code belongs to this helper. */
    public boolean onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode != REQ_WEB_MEDIA) return false;
        PermissionRequest req = pendingRequest;
        String[] webResources = pendingWebResources;
        String[] androidPerms = pendingAndroidPerms;
        String host = pendingHost;
        if (req == null || webResources == null || androidPerms == null) {
            clearPending();
            return true;
        }

        boolean allGranted = true;
        boolean permanentlyDenied = false;
        for (String p : androidPerms) {
            boolean granted = ContextCompat.checkSelfPermission(activity, p) == PackageManager.PERMISSION_GRANTED;
            if (!granted) {
                allGranted = false;
                if (!ActivityCompat.shouldShowRequestPermissionRationale(activity, p)) {
                    permanentlyDenied = true;
                }
            }
        }
        if (allGranted) {
            LogBus.add("web permission granted from " + host);
            req.grant(webResources);
            clearPending();
        } else {
            LogBus.add("web permission denied by user from " + host);
            req.deny();
            clearPending();
            XfwToast.show(activity, "已拒绝网页的媒体权限请求");
            if (permanentlyDenied && !activity.isFinishing()) {
                new AlertDialog.Builder(activity, R.style.XfwDialog)
                        .setTitle("网页媒体权限未开启")
                        .setMessage("网页 " + host + " 需要摄像头或麦克风权限。系统权限已被永久拒绝，请前往应用设置手动开启。")
                        .setPositiveButton("前往设置", (d, w) -> {
                            try {
                                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:" + activity.getPackageName()));
                                activity.startActivity(i);
                            } catch (Throwable ignored) {}
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        }
        return true;
    }

    private void denyPending(String reason) {
        PermissionRequest req = pendingRequest;
        String host = pendingHost;
        clearPending();
        if (req != null) {
            try { req.deny(); } catch (Throwable ignored) {}
        }
        LogBus.add("web permission denied (" + reason + ") from " + host);
    }

    private void clearPending() {
        pendingRequest = null;
        pendingWebResources = null;
        pendingAndroidPerms = null;
        pendingHost = "";
        pendingWhat = "";
    }

    /** Denies any in-flight request when the activity is destroyed. */
    public void cancel() {
        if (consentDialog != null) {
            try { consentDialog.dismiss(); } catch (Throwable ignored) {}
            consentDialog = null;
        }
        denyPending("activity destroyed");
    }
}
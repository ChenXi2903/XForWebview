package com.xfw.webview.net;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

/** Launches a Clash client when X is unreachable. Only starts the app; never edits proxy settings. */
public class ClashLauncher {
    public static final String[] DEFAULT_PACKAGES = {
            "com.github.kr328.clash",
            "io.github.metacubex.clash.meta",
            "com.github.metacubex.clash.meta",
            "com.github.kr328.clash.core"
    };

    public static String findClash(Context ctx, String userPkg) {
        PackageManager pm = ctx.getPackageManager();
        if (userPkg != null && !userPkg.trim().isEmpty()) {
            String p = userPkg.trim();
            if (canLaunch(pm, p)) return p;
        }
        for (String p : DEFAULT_PACKAGES) {
            if (canLaunch(pm, p)) return p;
        }
        return null;
    }

    private static boolean canLaunch(PackageManager pm, String pkg) {
        try {
            if (pm.getLaunchIntentForPackage(pkg) != null) return true;
        } catch (Throwable ignored) {}
        try {
            pm.getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean launch(Context ctx, String userPkg) {
        String pkg = findClash(ctx, userPkg);
        if (pkg == null) return false;
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent intent = pm.getLaunchIntentForPackage(pkg);
            if (intent == null) {
                intent = pm.getLeanbackLaunchIntentForPackage(pkg);
            }
            if (intent == null) return false;
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
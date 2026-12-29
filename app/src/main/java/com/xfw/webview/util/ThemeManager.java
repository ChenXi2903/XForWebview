package com.xfw.webview.util;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;

import com.xfw.webview.R;
import com.xfw.webview.data.Prefs;

/** Runtime theme tokens: 5 accent packs x 2 background packs, shared by all screens. */
public final class ThemeManager {
    private ThemeManager() {}

    public static void apply(Activity activity) {
        if (activity == null) return;
        activity.setTheme(themeRes(activity));
    }

    public static int themeRes(Context c) {
        Prefs p = new Prefs(c);
        int accent = p.themeAccent();
        boolean grey = p.themeBg() == Prefs.BG_DEEP_GREY;
        if (accent == Prefs.ACCENT_ICE) return grey ? R.style.Theme_XFW_Ice_Grey : R.style.Theme_XFW_Ice;
        if (accent == Prefs.ACCENT_VIOLET) return grey ? R.style.Theme_XFW_Violet_Grey : R.style.Theme_XFW_Violet;
        if (accent == Prefs.ACCENT_ORANGE) return grey ? R.style.Theme_XFW_Orange_Grey : R.style.Theme_XFW_Orange;
        if (accent == Prefs.ACCENT_GREEN) return grey ? R.style.Theme_XFW_Green_Grey : R.style.Theme_XFW_Green;
        return grey ? R.style.Theme_XFW_Blue_Grey : R.style.Theme_XFW_Blue;
    }

    public static int accent(Context c) {
        int a = new Prefs(c).themeAccent();
        if (a == Prefs.ACCENT_ICE) return 0xFF5CC8FF;
        if (a == Prefs.ACCENT_VIOLET) return 0xFFA78BFA;
        if (a == Prefs.ACCENT_ORANGE) return 0xFFFFA45E;
        if (a == Prefs.ACCENT_GREEN) return 0xFF6FE3A1;
        return 0xFF1D9BF0;
    }

    public static int accentSoft(Context c) {
        int a = new Prefs(c).themeAccent();
        if (a == Prefs.ACCENT_ICE) return 0xFF15384C;
        if (a == Prefs.ACCENT_VIOLET) return 0xFF2C2547;
        if (a == Prefs.ACCENT_ORANGE) return 0xFF3A2417;
        if (a == Prefs.ACCENT_GREEN) return 0xFF173829;
        return 0xFF163A55;
    }

    public static int bg(Context c) {
        return new Prefs(c).themeBg() == Prefs.BG_DEEP_GREY ? 0xFF0B0F14 : 0xFF000000;
    }

    public static int surface(Context c) {
        return new Prefs(c).themeBg() == Prefs.BG_DEEP_GREY ? 0xFF151A21 : 0xFF16181C;
    }

    public static int surfaceHigh(Context c) {
        return new Prefs(c).themeBg() == Prefs.BG_DEEP_GREY ? 0xFF1E252E : 0xFF1E2024;
    }

    public static int border(Context c) {
        return new Prefs(c).themeBg() == Prefs.BG_DEEP_GREY ? 0xFF2A323D : 0xFF2F3336;
    }

    public static String accentName(Context c) {
        int a = new Prefs(c).themeAccent();
        if (a == Prefs.ACCENT_ICE) return "冰蓝";
        if (a == Prefs.ACCENT_VIOLET) return "紫雾";
        if (a == Prefs.ACCENT_ORANGE) return "暖橙";
        if (a == Prefs.ACCENT_GREEN) return "清新浅绿";
        return "X 蓝";
    }

    public static String bgName(Context c) {
        return new Prefs(c).themeBg() == Prefs.BG_DEEP_GREY ? "深灰" : "AMOLED 纯黑";
    }

    public static int textDim = 0xFF71767B;
    public static int text = 0xFFE7E9EA;
    public static int white = Color.WHITE;
}

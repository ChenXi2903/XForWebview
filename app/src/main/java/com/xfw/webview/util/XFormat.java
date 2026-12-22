package com.xfw.webview.util;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Time / count formatting helpers for the X-like UI. */
public class XFormat {
    private static final SimpleDateFormat API_FMT;
    private static final SimpleDateFormat ISO_FMT;
    private static final SimpleDateFormat ISO_FMT2;
    private static final SimpleDateFormat MD_FMT;
    private static final SimpleDateFormat FULL_FMT;

    static {
        API_FMT = new SimpleDateFormat("EEE MMM dd HH:mm:ss Z yyyy", Locale.US);
        API_FMT.setTimeZone(TimeZone.getTimeZone("UTC"));
        ISO_FMT = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        ISO_FMT.setTimeZone(TimeZone.getTimeZone("UTC"));
        ISO_FMT2 = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        ISO_FMT2.setTimeZone(TimeZone.getTimeZone("UTC"));
        MD_FMT = new SimpleDateFormat("M月d日", Locale.CHINA);
        FULL_FMT = new SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.CHINA);
    }

    public static Date parseApiTime(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            return API_FMT.parse(s);
        } catch (ParseException ignored) {}
        try {
            return ISO_FMT.parse(s);
        } catch (ParseException ignored) {}
        try {
            return ISO_FMT2.parse(s);
        } catch (ParseException ignored) {
            return null;
        }
    }

    public static String shortTime(String apiTime) {
        Date d = parseApiTime(apiTime);
        if (d == null) return "";
        long diff = System.currentTimeMillis() - d.getTime();
        if (diff < 0) diff = 0;
        long min = diff / 60000;
        if (min < 1) return "刚刚";
        if (min < 60) return min + "分钟";
        long hour = min / 60;
        if (hour < 24) return hour + "小时";
        long day = hour / 24;
        if (day < 7) return day + "天";
        if (day < 365) return MD_FMT.format(d);
        SimpleDateFormat y = new SimpleDateFormat("yyyy年M月d日", Locale.CHINA);
        return y.format(d);
    }

    public static String fullTime(String apiTime) {
        Date d = parseApiTime(apiTime);
        if (d == null) return "";
        return FULL_FMT.format(d);
    }

    public static String count(int n) {
        if (n <= 0) return "";
        if (n < 1000) return String.valueOf(n);
        if (n < 10000) {
            String s = String.format(Locale.US, "%.1f", n / 1000.0);
            return s.replace(".0", "") + "千";
        }
        String s = String.format(Locale.US, "%.1f", n / 10000.0);
        s = s.replace(".0", "");
        return s + "万";
    }

    public static String plainCount(int n) {
        if (n <= 0) return "";
        return String.format(Locale.US, "%,d", n);
    }
}
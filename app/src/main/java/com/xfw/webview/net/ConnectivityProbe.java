package com.xfw.webview.net;

import com.xfw.webview.data.Prefs;

import android.content.Context;

import java.net.HttpURLConnection;
import java.net.URL;

/** Probes X server reachability without loading the full web app. */
public class ConnectivityProbe {
    private static final String[] TARGETS = {
            "https://x.com/home",
            "https://abs.twimg.com/favicon.ico"
    };

    public static boolean probe(Context ctx) {
        String ua = Prefs.defaultUa(ctx);
        for (String target : TARGETS) {
            HttpURLConnection c = null;
            try {
                URL url = new URL(target);
                c = (HttpURLConnection) url.openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(5000);
                c.setRequestMethod("GET");
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent", ua);
                int code = c.getResponseCode();
                if (code > 0) return true;
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.disconnect();
            }
        }
        return false;
    }
}
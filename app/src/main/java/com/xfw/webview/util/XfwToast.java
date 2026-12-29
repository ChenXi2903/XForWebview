package com.xfw.webview.util;

import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Typeface;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.xfw.webview.R;

/** 统一的圆角胶囊提示：位于底部导航上方，不遮挡 Dock，并随主题换色。 */
public final class XfwToast {
    private XfwToast() {}

    public static void show(Context ctx, int res) {
        if (ctx == null) return;
        show(ctx, ctx.getString(res), Toast.LENGTH_SHORT);
    }

    public static void show(Context ctx, CharSequence text) {
        show(ctx, text, Toast.LENGTH_SHORT);
    }

    public static void show(Context ctx, CharSequence text, int duration) {
        if (ctx == null || text == null || text.length() == 0) return;
        try {
            Context themed = new ContextThemeWrapper(ctx, ThemeManager.themeRes(ctx));
            float d = themed.getResources().getDisplayMetrics().density;
            LinearLayout box = new LinearLayout(themed);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setBackgroundResource(R.drawable.bg_toast_pill);
            int hp = (int) (16 * d), vp = (int) (10 * d);
            box.setPadding(hp, vp, hp, vp);
            box.setElevation(8 * d);

            View dot = new View(themed);
            dot.setBackgroundResource(R.drawable.bg_circle_blue);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams((int) (7 * d), (int) (7 * d));
            dlp.rightMargin = (int) (8 * d);
            box.addView(dot, dlp);

            TextView tv = new TextView(themed);
            tv.setText(text);
            tv.setTextColor(0xFFE7E9EA);
            tv.setTextSize(13f);
            tv.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            tv.setMaxLines(3);
            box.addView(tv);

            Toast toast = new Toast(themed.getApplicationContext());
            toast.setView(box);
            toast.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, (int) (92 * d));
            toast.setDuration(duration);
            toast.show();
        } catch (Throwable t) {
            try { Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) {}
        }
    }
}

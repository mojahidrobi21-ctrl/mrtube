package com.mojahid.mrtube;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** YouTube-style dark theme + small view builders. */
final class Ui {
    private Ui() {}

    static final int BG = Color.parseColor("#0f0f0f");
    static final int CHIP = Color.parseColor("#272727");
    static final int CARD = Color.parseColor("#1c1c1c");
    static final int TEXT = Color.WHITE;
    static final int MUTED = Color.parseColor("#aaaaaa");
    static final int VIOLET = Color.parseColor("#7c3aed");
    static final int CYAN = Color.parseColor("#06b6d4");
    static final int LIME = Color.parseColor("#a3e635");
    static final int GREEN = Color.parseColor("#22c55e");
    static final int RED = Color.parseColor("#f87171");

    static final int[] AVATAR_COLORS = {
            Color.parseColor("#7c3aed"), Color.parseColor("#0891b2"),
            Color.parseColor("#db2777"), Color.parseColor("#ea580c"),
            Color.parseColor("#16a34a"), Color.parseColor("#2563eb")};

    static int dp(Context ctx, int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density);
    }

    static TextView tv(Context ctx, String text, float sp, int color, boolean bold) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    static Button btn(Context ctx, String text, int bgColor, int textColor) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextColor(textColor);
        b.setTextSize(14);
        b.setAllCaps(false);
        if (bgColor != Color.TRANSPARENT) b.setBackground(rounded(ctx, bgColor, 99));
        b.setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        return b;
    }

    static GradientDrawable rounded(Context ctx, int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    static GradientDrawable gradient(Context ctx, int[] colors, int radiusDp) {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, colors);
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    static LinearLayout column(Context ctx) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    /** 3725 -> "1:02:05", 245 -> "4:05". */
    static String humanDuration(double sec) {
        long s = Math.round(sec);
        long h = s / 3600, m = (s % 3600) / 60, r = s % 60;
        if (h > 0) return h + ":" + String.format("%02d:%02d", m, r);
        return m + ":" + String.format("%02d", r);
    }
}

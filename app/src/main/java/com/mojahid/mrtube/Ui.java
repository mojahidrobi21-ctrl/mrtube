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

    static int BG = Color.parseColor("#0f0f0f");
    static int CHIP = Color.parseColor("#272727");
    static int CARD = Color.parseColor("#1c1c1c");
    static int SEARCH_BG = Color.parseColor("#1f1f1f");
    static int TEXT = Color.WHITE;
    static int MUTED = Color.parseColor("#aaaaaa");
    static final int VIOLET = Color.parseColor("#7c3aed");
    static final int CYAN = Color.parseColor("#06b6d4");
    static final int LIME = Color.parseColor("#a3e635");
    static final int GREEN = Color.parseColor("#22c55e");
    static final int RED = Color.parseColor("#f87171");

    static final int[] AVATAR_COLORS = {
            Color.parseColor("#7c3aed"), Color.parseColor("#0891b2"),
            Color.parseColor("#db2777"), Color.parseColor("#ea580c"),
            Color.parseColor("#16a34a"), Color.parseColor("#2563eb")};

    /** 🌙 Night eye-comfort: extra dark + soft text (আমি tab toggle). */
    static void applyNight(boolean on) {
        BG = Color.parseColor(on ? "#000000" : "#0f0f0f");
        // Night colours must stay clearly visible on pure black —
        // #161616 chips/search vanished in Mojahid's screenshot.
        CHIP = Color.parseColor(on ? "#262626" : "#272727");
        CARD = Color.parseColor(on ? "#1a1a1a" : "#1c1c1c");
        SEARCH_BG = Color.parseColor(on ? "#222222" : "#1f1f1f");
        TEXT = Color.parseColor(on ? "#e8e2d5" : "#ffffff");
        MUTED = Color.parseColor(on ? "#9a958a" : "#aaaaaa");
    }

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
        if (bgColor != Color.TRANSPARENT) {
            // Premium press feedback: ripple over rounded pill.
            android.graphics.drawable.RippleDrawable ripple =
                    new android.graphics.drawable.RippleDrawable(
                            android.content.res.ColorStateList.valueOf(
                                    Color.argb(70, 255, 255, 255)),
                            rounded(ctx, bgColor, 99), null);
            b.setBackground(ripple);
            b.setElevation(dp(ctx, 3));
        }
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

    static final int BRAND = Color.parseColor("#ff0033");
    static final int BRAND2 = Color.parseColor("#ff4d6d");

    static GradientDrawable brandGradient(Context ctx, int radiusDp) {
        return gradient(ctx, new int[]{BRAND, Color.parseColor("#c4002e"),
                BRAND2}, radiusDp);
    }

    static GradientDrawable roundedStroke(Context ctx, int color,
                                          int radiusDp, int strokeColor) {
        GradientDrawable d = rounded(ctx, color, radiusDp);
        d.setStroke(Math.max(1, dp(ctx, 1)), strokeColor);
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

    /**
     * Round channel logo: real logo image on top, initial letter
     * underneath as fallback only while loading / if fetch fails.
     */
    static android.widget.FrameLayout avatar(Context ctx, String channel,
                                             String avatarUrl, int sizeDp) {
        android.widget.FrameLayout wrap = new android.widget.FrameLayout(ctx);
        TextView initial = tv(ctx, YtFormat.channelInitial(channel), 17,
                TEXT, true);
        initial.setGravity(android.view.Gravity.CENTER);
        initial.setBackground(rounded(ctx,
                AVATAR_COLORS[YtFormat.channelColorIndex(channel)], 99));
        wrap.addView(initial, new android.widget.FrameLayout.LayoutParams(
                dp(ctx, sizeDp), dp(ctx, sizeDp)));
        android.widget.ImageView img = new android.widget.ImageView(ctx);
        img.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        wrap.addView(img, new android.widget.FrameLayout.LayoutParams(
                dp(ctx, sizeDp), dp(ctx, sizeDp)));
        Img.loadCircle(ctx, avatarUrl, img);
        return wrap;
    }

    /** 3725 -> "1:02:05", 245 -> "4:05". */
    static String humanDuration(double sec) {
        long s = Math.round(sec);
        long h = s / 3600, m = (s % 3600) / 60, r = s % 60;
        if (h > 0) return h + ":" + String.format("%02d:%02d", m, r);
        return m + ":" + String.format("%02d", r);
    }
}

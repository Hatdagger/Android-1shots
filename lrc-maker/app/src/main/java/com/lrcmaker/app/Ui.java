package com.lrcmaker.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** Colours and small view helpers. Yellow always means "sung now" or "do this next", like a karaoke screen. */
public class Ui {
    public static final int BG = 0xFF17111D, CARD = 0xFF241A2E, LINE = 0xFF3A2D47, TEXT = 0xFFF4EEF8, DIM = 0xFFAA9BB8,
            SUNG = 0xFFFFD23F, INK = 0xFF2A1F00, WARN = 0xFFFF8F7A, GOOD = 0xFF8FE3B0;
    public static final int MATCH = -1, WRAP = -2;

    public static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    public static Drawable round(Context c, int fill, int stroke, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, r));
        if (stroke != 0) g.setStroke(dp(c, 1), stroke);
        return g;
    }

    public static Drawable press(Drawable d) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), d, d == null ? new android.graphics.drawable.ColorDrawable(0xFFFFFFFF) : null);
    }

    public static TextView text(Context c, String s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    public static TextView bold(TextView t) { t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); return t; }

    public static TextView one(TextView t) { t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END); return t; }

    public static Button button(Context c, String s, boolean primary) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        bold(b);
        b.setTextColor(primary ? INK : TEXT);
        b.setBackground(press(round(c, primary ? SUNG : 0, primary ? 0 : LINE, 12)));
        b.setMinHeight(dp(c, 48));
        b.setMinimumHeight(dp(c, 48));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        b.setPadding(dp(c, 14), 0, dp(c, 14), 0);
        return b;
    }

    /** A plain text button for the top bar. */
    public static TextView link(Context c, String s, View.OnClickListener l) {
        TextView t = bold(text(c, s, 15, TEXT));
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(c, 48));
        t.setMinWidth(dp(c, 48));
        t.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        t.setBackground(press(null));
        t.setOnClickListener(l);
        return t;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) { return new LinearLayout.LayoutParams(w, h, weight); }

    public static LinearLayout.LayoutParams gap(Context c, LinearLayout.LayoutParams p, int l, int t, int r, int b) {
        p.setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        return p;
    }

    public static ProgressBar bar(Context c) {
        ProgressBar p = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        p.setMax(100);
        p.setProgressTintList(ColorStateList.valueOf(SUNG));
        p.setIndeterminateTintList(ColorStateList.valueOf(SUNG));
        p.setProgressBackgroundTintList(ColorStateList.valueOf(DIM));
        return p;
    }

    public static void frame(Activity a) {
        a.getWindow().setStatusBarColor(BG);
        a.getWindow().setNavigationBarColor(BG);
        a.getWindow().getDecorView().setBackgroundColor(BG);
    }

    /** m:ss */
    public static String clock(long ms) { return String.format(java.util.Locale.US, "%d:%02d", ms / 60000, ms / 1000 % 60); }

    /** m:ss.t */
    public static String fine(long ms) { return String.format(java.util.Locale.US, "%d:%02d.%d", ms / 60000, ms / 1000 % 60, ms % 1000 / 100); }
}

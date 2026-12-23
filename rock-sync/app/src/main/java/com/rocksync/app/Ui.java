package com.rocksync.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** Colours, fonts and small view helpers for the dark neon look. */
public class Ui {
    public static final int BG = 0xFF0B0F14, CARD = 0xFF141A22, LINE = 0xFF1F2833, LINE2 = 0xFF2A3644, NAV = 0xFF0E131A,
            TEXT = 0xFFE8EEF5, DIM = 0xFF8FA0B3, SOFT = 0xFFC3CEDA,
            ACCENT = 0xFF3DDCFF, ACCENT_DARK = 0xFF062029, ACCENT_BG = 0xFF0D1F26, ACCENT_LINE = 0xFF1B4A5A,
            ORANGE = 0xFFFF9F43, ORANGE_BG = 0xFF22170D, ORANGE_LINE = 0xFF5A3A1A,
            GOOD = 0xFF5BE49B, GOOD_BG = 0xFF10261C, PURPLE = 0xFFB79CFF,
            BAD = 0xFFFF8A8A, BAD_BG = 0xFF1A1316, BAD_LINE = 0xFF3A2228;

    private static Typeface display, displayBold;

    public static void init(Context c) {
        if (display != null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                display = new Typeface.Builder(c.getAssets(), "SpaceGrotesk.ttf").setFontVariationSettings("'wght' 600").build();
                displayBold = new Typeface.Builder(c.getAssets(), "SpaceGrotesk.ttf").setFontVariationSettings("'wght' 700").build();
            } else {
                display = Typeface.createFromAsset(c.getAssets(), "SpaceGrotesk.ttf");
                displayBold = Typeface.create(display, Typeface.BOLD);
            }
        } catch (Exception e) {
            display = Typeface.create("sans-serif-medium", Typeface.NORMAL);
            displayBold = Typeface.DEFAULT_BOLD;
        }
    }

    public static Typeface display() { return display; }
    public static Typeface displayBold() { return displayBold; }
    public static Typeface medium() { return Typeface.create("sans-serif-medium", Typeface.NORMAL); }

    public static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    public static GradientDrawable round(int fill, int stroke, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        if (stroke != 0) g.setStroke(dp(c, 1), stroke);
        return g;
    }

    public static Drawable pressable(Drawable bg, Context c) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), bg, null);
    }

    public static TextView text(Context c, String s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    public static TextView title(Context c, String s, float sp) {
        TextView t = text(c, s, sp, TEXT);
        t.setTypeface(displayBold);
        t.setLetterSpacing(-0.01f);
        return t;
    }

    /** Big filled button (cyan) or outlined button. */
    public static Button button(Context c, String s, boolean primary) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTypeface(medium());
        b.setTextColor(primary ? ACCENT_DARK : TEXT);
        b.setBackground(pressable(primary ? round(ACCENT, 0, 16, c) : round(0x00000000, LINE2, 16, c), c));
        b.setMinHeight(dp(c, 50));
        b.setStateListAnimator(null);
        b.setPadding(dp(c, 18), 0, dp(c, 18), 0);
        return b;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) { return new LinearLayout.LayoutParams(w, h, weight); }

    public static String size(long b) {
        if (b < 0) return "?";
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.0f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", b / 1048576.0);
        return String.format(Locale.US, "%.1f GB", b / 1073741824.0);
    }

    public static String duration(long secs) {
        if (secs < 60) return "about " + Math.max(1, secs) + " s left";
        if (secs < 3600) return "about " + (secs + 30) / 60 + " min left";
        return String.format(Locale.US, "about %d h %d min left", secs / 3600, (secs % 3600) / 60);
    }

    // ------------------------------------------------------------ icons drawn in code (stroke style)

    public static final int IC_YOUTUBE = 0, IC_QUEUE = 1, IC_SYNC = 2, IC_PLAYER = 3, IC_GEAR = 4, IC_MUSIC = 5,
            IC_VIDEO = 6, IC_FOLDER = 7, IC_PLUS = 8, IC_BACK = 9, IC_LINK = 10, IC_SEARCH = 11, IC_TRASH = 12,
            IC_CLOSE = 13, IC_PHONE = 14, IC_CHEVRON = 15, IC_RETRY = 16, IC_MORE = 17, IC_UP = 18, IC_ROCKBOX = 19;

    /** A 24x24 line icon in the given colour. */
    public static class Icon extends Drawable {
        private final int kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int sizePx;

        public Icon(Context c, int kind, int color, float sizeDp) {
            this.kind = kind;
            sizePx = dp(c, sizeDp);
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        public void setColor(int color) { p.setColor(color); invalidateSelf(); }

        @Override public int getIntrinsicWidth() { return sizePx; }
        @Override public int getIntrinsicHeight() { return sizePx; }

        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            float s = Math.min(b.width(), b.height()) / 24f;
            c.save();
            c.translate(b.left + (b.width() - 24 * s) / 2, b.top + (b.height() - 24 * s) / 2);
            c.scale(s, s);
            p.setStrokeWidth(2f);
            p.setStyle(Paint.Style.STROKE);
            Path path = new Path();
            switch (kind) {
                case IC_YOUTUBE:
                    c.drawRoundRect(new RectF(2, 5, 22, 19), 4, 4, p);
                    path.moveTo(10, 9); path.lineTo(15, 12); path.lineTo(10, 15); path.close();
                    p.setStyle(Paint.Style.FILL_AND_STROKE); c.drawPath(path, p); break;
                case IC_QUEUE:
                    c.drawLine(4, 6, 20, 6, p); c.drawLine(4, 12, 20, 12, p); c.drawLine(4, 18, 14, 18, p); break;
                case IC_SYNC:
                    c.drawCircle(12, 12, 9, p); c.drawCircle(12, 12, 4, p); c.drawLine(12, 12, 18, 6, p); break;
                case IC_PLAYER:
                case IC_PHONE:
                    c.drawRoundRect(new RectF(6, 2, 18, 22), 2, 2, p);
                    if (kind == IC_PLAYER) c.drawCircle(12, 15, 3, p); else c.drawLine(11, 18, 13, 18, p); break;
                case IC_GEAR:
                    c.drawCircle(12, 12, 3, p);
                    for (int a = 0; a < 360; a += 45) {
                        double r = Math.toRadians(a);
                        c.drawLine(12 + (float) Math.cos(r) * 6.5f, 12 + (float) Math.sin(r) * 6.5f,
                                12 + (float) Math.cos(r) * 9.5f, 12 + (float) Math.sin(r) * 9.5f, p);
                    }
                    c.drawCircle(12, 12, 6.5f, p); break;
                case IC_MUSIC:
                    path.moveTo(9, 18); path.lineTo(9, 5); path.lineTo(21, 3); path.lineTo(21, 16);
                    c.drawPath(path, p); c.drawCircle(6, 18, 3, p); c.drawCircle(18, 16, 3, p); break;
                case IC_VIDEO:
                    c.drawRoundRect(new RectF(2, 5, 17, 19), 3, 3, p);
                    path.moveTo(17, 10); path.lineTo(22, 7); path.lineTo(22, 17); path.lineTo(17, 14); path.close();
                    c.drawPath(path, p); break;
                case IC_FOLDER:
                    path.moveTo(3, 7); path.quadTo(3, 5, 5, 5); path.lineTo(9, 5); path.lineTo(11, 7); path.lineTo(19, 7);
                    path.quadTo(21, 7, 21, 9); path.lineTo(21, 17); path.quadTo(21, 19, 19, 19); path.lineTo(5, 19);
                    path.quadTo(3, 19, 3, 17); path.close(); c.drawPath(path, p); break;
                case IC_PLUS:
                    p.setStrokeWidth(2.4f); c.drawLine(12, 5, 12, 19, p); c.drawLine(5, 12, 19, 12, p); break;
                case IC_BACK:
                    path.moveTo(15, 6); path.lineTo(9, 12); path.lineTo(15, 18); c.drawPath(path, p); break;
                case IC_CHEVRON:
                    path.moveTo(9, 6); path.lineTo(15, 12); path.lineTo(9, 18); c.drawPath(path, p); break;
                case IC_UP:
                    path.moveTo(6, 15); path.lineTo(12, 9); path.lineTo(18, 15); c.drawPath(path, p); break;
                case IC_LINK:
                    c.save(); c.rotate(-45, 12, 12);
                    c.drawRoundRect(new RectF(2.5f, 9, 12.5f, 15), 3, 3, p);
                    c.drawRoundRect(new RectF(11.5f, 9, 21.5f, 15), 3, 3, p);
                    c.restore(); break;
                case IC_SEARCH:
                    c.drawCircle(11, 11, 7, p); c.drawLine(16, 16, 20, 20, p); break;
                case IC_TRASH:
                    c.drawLine(4, 7, 20, 7, p);
                    path.moveTo(9, 7); path.lineTo(9, 4); path.lineTo(15, 4); path.lineTo(15, 7);
                    path.moveTo(6, 7); path.lineTo(7, 20); path.lineTo(17, 20); path.lineTo(18, 7);
                    c.drawPath(path, p); break;
                case IC_ROCKBOX:
                    path.moveTo(12, 2.5f); path.lineTo(20.5f, 7.2f); path.lineTo(20.5f, 16.8f); path.lineTo(12, 21.5f);
                    path.lineTo(3.5f, 16.8f); path.lineTo(3.5f, 7.2f); path.close();
                    path.moveTo(3.5f, 7.2f); path.lineTo(12, 12); path.lineTo(20.5f, 7.2f);
                    path.moveTo(12, 12); path.lineTo(12, 21.5f); c.drawPath(path, p); break;
                case IC_CLOSE:
                    c.drawLine(6, 6, 18, 18, p); c.drawLine(18, 6, 6, 18, p); break;
                case IC_RETRY:
                    c.drawArc(new RectF(4, 4, 20, 20), -60, 290, false, p);
                    path.moveTo(16, 3); path.lineTo(20, 5.5f); path.lineTo(17, 9); c.drawPath(path, p); break;
                case IC_MORE:
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(12, 5, 2, p); c.drawCircle(12, 12, 2, p); c.drawCircle(12, 19, 2, p); break;
            }
            c.restore();
        }

        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** Glowing progress bar with a moving shine. */
    public static class GlowBar extends View {
        private float target, shown;
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), bar = new Paint(Paint.ANTI_ALIAS_FLAG),
                shine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float d;
        private int from = 0xFF1E8FFF, to = ACCENT;
        private boolean indeterminate;

        public GlowBar(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            track.setColor(BG);
        }

        public void setColors(int a, int b) { from = a; to = b; invalidate(); }

        public void setProgress(float pct) {
            indeterminate = pct < 0;
            target = Math.max(0, Math.min(100, pct));
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), pad = 5 * d, bh = h - 2 * pad, r = bh / 2;
            RectF tr = new RectF(0, pad, w, pad + bh);
            c.drawRoundRect(tr, r, r, track);
            track.setStyle(Paint.Style.STROKE);
            track.setColor(LINE);
            track.setStrokeWidth(d);
            c.drawRoundRect(tr, r, r, track);
            track.setStyle(Paint.Style.FILL);
            track.setColor(BG);
            long now = System.currentTimeMillis();
            float fw;
            float left = 0;
            if (indeterminate) {
                fw = w * 0.3f;
                left = (now % 1600) / 1600f * (w + fw) - fw;
            } else {
                shown += (target - shown) * 0.15f;
                if (Math.abs(target - shown) < 0.05f) shown = target;
                fw = Math.max(bh, w * shown / 100f);
                if (shown <= 0.01f) fw = 0;
            }
            if (fw > 0) {
                RectF fr = new RectF(Math.max(0, left), pad, Math.min(w, left + fw), pad + bh);
                bar.setShader(new LinearGradient(fr.left, 0, Math.max(fr.left + 1, fr.right), 0, from, to, Shader.TileMode.CLAMP));
                bar.setShadowLayer(7 * d, 0, 0, DriveView.withAlpha(to, 0xA0));
                c.drawRoundRect(fr, r, r, bar);
                // moving shine inside the filled part
                float sw = Math.max(fr.width() * 0.35f, 24 * d);
                float sx = fr.left - sw + ((now % 1800) / 1800f) * (fr.width() + sw);
                shine.setShader(new LinearGradient(sx, 0, sx + sw, 0, new int[]{0x00FFFFFF, 0x70FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
                c.save();
                c.clipRect(fr);
                c.drawRoundRect(fr, r, r, shine);
                c.restore();
            }
            if (isShown()) postInvalidateOnAnimation();
        }
    }
}

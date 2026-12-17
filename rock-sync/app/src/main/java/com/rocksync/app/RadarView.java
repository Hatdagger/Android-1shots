package com.rocksync.app;

import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.provider.Settings;
import android.view.View;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

/** The animated radar: a rotating sweep, pings rippling out from the player in the middle, and blips. */
public class RadarView extends View {
    public static final int SEARCHING = 0, FOUND = 1, SYNCING = 2, DONE = 3;

    private static class Blip { float angle, dist; long born; int color; float size; }

    private int mode = SEARCHING;
    private int color = Ui.ACCENT;
    private float angle;
    private long lastFrame, lastPing, lastRandomBlip;
    private final List<Long> pings = new ArrayList<>();
    private final List<Blip> blips = new ArrayList<>();
    private final Random rnd = new Random();
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), sweep = new Paint(Paint.ANTI_ALIAS_FLAG),
            fill = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG), icon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix m = new Matrix();
    private SweepGradient sweepShader;
    private int shaderColor, shaderSize;
    private boolean animate = true;
    private final float dp;

    public RadarView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        setLayerType(LAYER_TYPE_SOFTWARE, null);  // for the soft glow
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(dp);
        icon.setStyle(Paint.Style.STROKE);
        icon.setStrokeWidth(2 * dp);
        icon.setStrokeCap(Paint.Cap.ROUND);
        try {
            float scale = Settings.Global.getFloat(c.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
            animate = scale > 0f;  // "Remove animations" is on: draw it still
        } catch (Exception ignored) { }
        setContentDescription("Radar looking for your player");
    }

    public void setMode(int mode) {
        if (this.mode == mode) return;
        this.mode = mode;
        color = mode == FOUND || mode == DONE ? Ui.GOOD : Ui.ACCENT;
        if (mode == SEARCHING) setContentDescription("Radar looking for your player");
        else if (mode == FOUND) setContentDescription("Player found");
        else if (mode == SYNCING) setContentDescription("Syncing");
        else setContentDescription("Sync finished");
        invalidate();
    }

    /** A blip for a file that just landed on the player. */
    public void ping(boolean video) {
        Blip b = new Blip();
        b.angle = (float) Math.toRadians(angle - 90 - rnd.nextInt(30));
        b.dist = 0.35f + rnd.nextFloat() * 0.55f;
        b.born = System.currentTimeMillis();
        b.color = video ? Ui.ACCENT : Ui.ORANGE;
        b.size = 5f;
        blips.add(b);
        pings.add(System.currentTimeMillis());
    }

    @Override protected void onMeasure(int w, int h) {
        int size = Math.min(MeasureSpec.getSize(w), MeasureSpec.getSize(h));
        if (MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED) size = MeasureSpec.getSize(w);
        setMeasuredDimension(size, size);
    }

    @Override protected void onDraw(Canvas c) {
        long now = System.currentTimeMillis();
        float dt = lastFrame == 0 ? 0 : Math.min(0.05f, (now - lastFrame) / 1000f);
        lastFrame = now;
        float period = mode == SYNCING ? 1.4f : mode == SEARCHING ? 2.6f : 4.5f;
        if (animate && mode != DONE) angle = (angle + 360f * dt / period) % 360f;

        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy) - 2 * dp;

        // Dish
        fill.setShader(new RadialGradient(cx, cy, r, new int[]{mix(color, 0xFF0B0F14, 0.82f), 0xFF0B1A21, 0xFF0B0F14},
                new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, fill);
        fill.setShader(null);

        // Rings and cross
        ring.setColor(mix(color, 0xFF0B0F14, 0.75f));
        for (int i = 1; i <= 4; i++) c.drawCircle(cx, cy, r * i / 4f, ring);
        c.drawLine(cx - r, cy, cx + r, cy, ring);
        c.drawLine(cx, cy - r, cx, cy + r, ring);
        // Tick marks
        for (int a = 0; a < 360; a += 10) {
            double rad = Math.toRadians(a);
            float in = a % 30 == 0 ? r - 8 * dp : r - 4 * dp;
            c.drawLine(cx + (float) Math.cos(rad) * in, cy + (float) Math.sin(rad) * in,
                    cx + (float) Math.cos(rad) * r, cy + (float) Math.sin(rad) * r, ring);
        }

        // Sweep
        if (mode != DONE) {
            int size = (int) r;
            if (sweepShader == null || shaderColor != color || shaderSize != size) {
                sweepShader = new SweepGradient(0, 0, new int[]{Color.TRANSPARENT, Color.TRANSPARENT, withAlpha(color, 0x70), withAlpha(color, 0xE0)},
                        new float[]{0f, 0.72f, 0.985f, 1f});
                shaderColor = color;
                shaderSize = size;
            }
            m.reset();
            m.postRotate(angle - 90);
            m.postTranslate(cx, cy);
            sweepShader.setLocalMatrix(m);
            sweep.setShader(sweepShader);
            c.drawCircle(cx, cy, r, sweep);
            // Leading edge line
            double la = Math.toRadians(angle - 90);
            glow.setShader(null);
            glow.setStyle(Paint.Style.STROKE);
            glow.setStrokeWidth(2 * dp);
            glow.setColor(color);
            glow.setMaskFilter(new BlurMaskFilter(3 * dp, BlurMaskFilter.Blur.SOLID));
            c.drawLine(cx, cy, cx + (float) Math.cos(la) * r, cy + (float) Math.sin(la) * r, glow);
            glow.setMaskFilter(null);
        }

        // Pings: rings rippling out from the middle
        long pingEvery = mode == SYNCING ? 900 : mode == SEARCHING ? 1300 : 2400;
        if (animate && mode != DONE && now - lastPing > pingEvery) { pings.add(now); lastPing = now; }
        long life = mode == SYNCING ? 1600 : 2400;
        glow.setStyle(Paint.Style.STROKE);
        Iterator<Long> it = pings.iterator();
        while (it.hasNext()) {
            float t = (now - it.next()) / (float) life;
            if (t >= 1f) { it.remove(); continue; }
            float ease = 1f - (1f - t) * (1f - t);
            glow.setStrokeWidth((2.5f - 1.5f * t) * dp);
            glow.setColor(withAlpha(color, (int) (230 * (1f - t))));
            c.drawCircle(cx, cy, r * (0.17f + 0.83f * ease), glow);
        }

        // Random contacts while searching, so the radar feels alive
        if (animate && mode == SEARCHING && now - lastRandomBlip > 1700) {
            lastRandomBlip = now;
            Blip b = new Blip();
            b.angle = (float) Math.toRadians(angle - 95);
            b.dist = 0.3f + rnd.nextFloat() * 0.6f;
            b.born = now;
            b.color = rnd.nextInt(3) == 0 ? Ui.ORANGE : Ui.ACCENT;
            b.size = 3.5f;
            blips.add(b);
        }
        Iterator<Blip> bi = blips.iterator();
        while (bi.hasNext()) {
            Blip b = bi.next();
            float t = (now - b.born) / 2600f;
            if (t >= 1f) { bi.remove(); continue; }
            float bx = cx + (float) Math.cos(b.angle) * r * b.dist, by = cy + (float) Math.sin(b.angle) * r * b.dist;
            fill.setColor(withAlpha(b.color, (int) (255 * (1f - t))));
            fill.setMaskFilter(new BlurMaskFilter(6 * dp, BlurMaskFilter.Blur.SOLID));
            c.drawCircle(bx, by, b.size * dp * (1f + 0.3f * (1f - t)), fill);
            fill.setMaskFilter(null);
        }

        // The player in the middle
        float pr = r * 0.2f;
        float pulse = animate && mode != DONE ? (float) (0.5 + 0.5 * Math.sin(now / 350.0)) : 1f;
        fill.setColor(withAlpha(color, (int) (60 + 60 * pulse)));
        fill.setMaskFilter(new BlurMaskFilter(14 * dp, BlurMaskFilter.Blur.NORMAL));
        c.drawCircle(cx, cy, pr + 4 * dp, fill);
        fill.setMaskFilter(null);
        fill.setColor(0xFF0B0F14);
        c.drawCircle(cx, cy, pr, fill);
        icon.setColor(color);
        c.drawCircle(cx, cy, pr, icon);
        // little music player: body, screen, click wheel
        float w = pr * 0.62f, h = pr * 1.0f;
        RectF body = new RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
        c.drawRoundRect(body, 3 * dp, 3 * dp, icon);
        if (mode == DONE) {
            icon.setStrokeWidth(3 * dp);
            c.drawLine(cx - w * 0.28f, cy, cx - w * 0.05f, cy + h * 0.2f, icon);
            c.drawLine(cx - w * 0.05f, cy + h * 0.2f, cx + w * 0.32f, cy - h * 0.22f, icon);
            icon.setStrokeWidth(2 * dp);
        } else {
            fill.setColor(color);
            c.drawRoundRect(new RectF(body.left + w * 0.16f, body.top + h * 0.1f, body.right - w * 0.16f, body.top + h * 0.38f), 1.5f * dp, 1.5f * dp, fill);
            c.drawCircle(cx, body.top + h * 0.68f, w * 0.22f, icon);
        }

        if (animate && getVisibility() == VISIBLE && isAttachedToWindow()) postInvalidateOnAnimation();
    }

    @Override protected void onVisibilityChanged(View v, int visibility) {
        super.onVisibilityChanged(v, visibility);
        lastFrame = 0;
        if (visibility == VISIBLE) invalidate();
    }

    static int withAlpha(int c, int a) { return (Math.max(0, Math.min(255, a)) << 24) | (c & 0xFFFFFF); }

    static int mix(int a, int b, float t) {
        int r = (int) (Color.red(a) * (1 - t) + Color.red(b) * t), g = (int) (Color.green(a) * (1 - t) + Color.green(b) * t),
                bl = (int) (Color.blue(a) * (1 - t) + Color.blue(b) * t);
        return Color.rgb(r, g, bl);
    }
}

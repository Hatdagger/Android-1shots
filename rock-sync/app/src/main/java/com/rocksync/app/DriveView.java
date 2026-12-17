package com.rocksync.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.provider.Settings;
import android.view.View;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Cartoon, cel-shaded coastal drive: a 90s hatchback held in the middle of the frame while its wheels spin and the
 * palm trees, ocean, guardrail and road roll past. It cruises while looking for the player, speeds up (with speed
 * lines) while syncing, and rolls to a stop when the sync is done. Each file sent pops a note over the car.
 */
public class DriveView extends View {
    public static final int SEARCHING = 0, FOUND = 1, SYNCING = 2, DONE = 3;

    // Scene is drawn in a 360 x 210 box, scaled to fit the view
    private static final float W = 360, H = 210, ROAD_TOP = 150, GROUND = 194;

    private static final int INK = 0xFF15171F,
            SKY1 = 0xFF6EC8FF, SKY2 = 0xFF9ADBFF, SKY3 = 0xFFC8EEFF,
            SUN = 0xFFFFD84A, SUN_SH = 0xFFFFB43A, CLOUD = 0xFFFFFFFF, CLOUD_SH = 0xFFD6ECF7,
            HILL = 0xFF5FB98A, HILL_SH = 0xFF3F9670,
            SEA = 0xFF1FA9C9, SEA_SH = 0xFF1786A8, FOAM = 0xFFE9FBFF,
            SAND = 0xFFF6D88F, SAND_SH = 0xFFE3BC6A,
            TRUNK = 0xFFB07A45, TRUNK_SH = 0xFF8A5A2F, LEAF = 0xFF3FC36B, LEAF_SH = 0xFF26984D,
            RAIL = 0xFFE4E8EE, RAIL_SH = 0xFFA9B1BD,
            ROAD = 0xFF4A4F5C, ROAD_SH = 0xFF3A3E49, LINE = 0xFFFFE08A,
            BODY = 0xFFF7F8FA, BODY_SH = 0xFFC4CBD6, GLASS = 0xFF2E4D6E, GLASS_HI = 0xFF8FC4E8,
            TIRE = 0xFF20232B, RIM = 0xFFD3D8E0, RIM_SH = 0xFF9AA2AF, TAIL = 0xFFE8433F, HEAD = 0xFFFFF1A8,
            STRIPE = 0xFF3DDCFF;

    private int mode = SEARCHING;
    private float speed = 70, targetSpeed = 70;   // scene units per second
    private float dist;                             // how far we've driven
    private long lastFrame;
    private boolean animate = true;
    private final float dp;

    private static class Pop { long born; boolean video; float x; }
    private final List<Pop> pops = new ArrayList<>();

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF r = new RectF();

    public DriveView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        fill.setStyle(Paint.Style.FILL);
        ink.setStyle(Paint.Style.STROKE);
        ink.setColor(INK);
        ink.setStrokeJoin(Paint.Join.ROUND);
        ink.setStrokeCap(Paint.Cap.ROUND);
        try {
            animate = Settings.Global.getFloat(c.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f;
        } catch (Exception ignored) { }
        setContentDescription("Car cruising along the coast while it looks for your player");
    }

    public void setMode(int m) {
        if (mode == m) return;
        mode = m;
        targetSpeed = m == SYNCING ? 230 : m == SEARCHING ? 70 : m == FOUND ? 110 : 0;
        setContentDescription(m == SYNCING ? "Car speeding along the coast while syncing"
                : m == DONE ? "Car parked: sync finished" : m == FOUND ? "Player found" : "Looking for your player");
        invalidate();
    }

    /** A file just landed on the player: pop a note over the car. */
    public void ping(boolean video) {
        Pop p = new Pop();
        p.born = System.currentTimeMillis();
        p.video = video;
        p.x = 160 + (float) Math.random() * 40;
        pops.add(p);
    }

    @Override protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws);
        int h = Math.round(w * H / W);
        if (MeasureSpec.getMode(hs) != MeasureSpec.UNSPECIFIED && MeasureSpec.getSize(hs) < h) {
            h = MeasureSpec.getSize(hs);
            w = Math.round(h * W / H);
        }
        setMeasuredDimension(w, h);
    }

    @Override protected void onDraw(Canvas c) {
        long now = System.currentTimeMillis();
        float dt = lastFrame == 0 ? 0 : Math.min(0.05f, (now - lastFrame) / 1000f);
        lastFrame = now;
        if (!animate) { speed = 0; }
        else {
            speed += (targetSpeed - speed) * Math.min(1f, dt * (targetSpeed < speed ? 1.6f : 1.2f));
            if (targetSpeed == 0 && speed < 1) speed = 0;
        }
        dist += speed * dt;

        float s = Math.min(getWidth() / W, getHeight() / H);
        c.save();
        c.translate((getWidth() - W * s) / 2, (getHeight() - H * s) / 2);
        c.scale(s, s);
        path.reset();
        path.addRoundRect(new RectF(0, 0, W, H), 22, 22, Path.Direction.CW);
        c.clipPath(path);
        ink.setStrokeWidth(2.4f);

        drawSky(c, now);
        drawHills(c);
        drawSea(c, now);
        drawPalms(c, 0.55f, 0.82f, ROAD_TOP - 2);   // palms by the water
        drawRail(c);
        drawRoad(c);
        if (speed > 150) drawSpeedLines(c, now);
        drawCar(c, now);
        drawPops(c, now);
        drawPalms(c, 1.6f, 1.15f, H + 12);          // a few big ones whizzing by up front

        c.restore();
        // outer frame
        ink.setStrokeWidth(2 * dp);
        r.set(dp, dp, getWidth() - dp, getHeight() - dp);
        c.drawRoundRect(r, 22 * s, 22 * s, ink);

        if (animate && isShown()) postInvalidateOnAnimation();
    }

    // ---------------------------------------------------------------- scenery

    private void drawSky(Canvas c, long now) {
        // flat cel-shaded bands
        band(c, 0, 60, SKY1);
        band(c, 60, 100, SKY2);
        band(c, 100, 130, SKY3);
        // sun with a shadow crescent
        fill.setColor(SUN);
        c.drawCircle(292, 44, 22, fill);
        fill.setColor(SUN_SH);
        path.reset();
        path.addCircle(292, 44, 22, Path.Direction.CW);
        c.save();
        c.clipPath(path);
        c.drawCircle(300, 52, 22, fill);
        fill.setColor(SUN);
        c.drawCircle(288, 40, 21, fill);
        c.restore();
        c.drawCircle(292, 44, 22, ink);
        // clouds drift slowly
        cloud(c, wrap(70 - dist * 0.04f, 420) - 30, 30, 1f);
        cloud(c, wrap(250 - dist * 0.03f, 420) - 30, 62, 0.75f);
        cloud(c, wrap(400 - dist * 0.05f, 420) - 30, 22, 0.6f);
    }

    private void band(Canvas c, float y0, float y1, int col) {
        fill.setColor(col);
        c.drawRect(0, y0, W, y1, fill);
    }

    private void cloud(Canvas c, float x, float y, float k) {
        path.reset();
        path.addCircle(x, y, 12 * k, Path.Direction.CW);
        path.addCircle(x + 14 * k, y - 6 * k, 14 * k, Path.Direction.CW);
        path.addCircle(x + 30 * k, y, 11 * k, Path.Direction.CW);
        path.addRoundRect(new RectF(x - 6 * k, y, x + 38 * k, y + 10 * k), 5 * k, 5 * k, Path.Direction.CW);
        path.setFillType(Path.FillType.WINDING);
        Path outline = new Path();
        outline.op(path, outline, Path.Op.UNION);
        fill.setColor(CLOUD);
        c.drawPath(outline, fill);
        c.save();
        c.clipPath(outline);
        fill.setColor(CLOUD_SH);
        c.drawRect(x - 10 * k, y + 3 * k, x + 45 * k, y + 14 * k, fill);
        c.restore();
        ink.setStrokeWidth(2f);
        c.drawPath(outline, ink);
        ink.setStrokeWidth(2.4f);
    }

    private void drawHills(Canvas c) {
        float off = dist * 0.12f;
        for (int pass = 0; pass < 2; pass++) {
            float baseX = -wrapF(off, 240);
            for (int i = 0; i < 4; i++) {
                float x = baseX + i * 240;
                path.reset();
                path.moveTo(x - 20, 132);
                path.quadTo(x + 40, 92, x + 110, 104);
                path.quadTo(x + 170, 84, x + 260, 132);
                path.close();
                if (pass == 0) {
                    fill.setColor(HILL);
                    c.drawPath(path, fill);
                    c.save();
                    c.clipPath(path);
                    fill.setColor(HILL_SH);
                    c.drawRect(x - 20, 116, x + 260, 132, fill);
                    c.restore();
                } else c.drawPath(path, ink);
            }
        }
    }

    private void drawSea(Canvas c, long now) {
        band(c, 126, 146, SEA);
        band(c, 140, 146, SEA_SH);
        ink.setStrokeWidth(2f);
        c.drawLine(0, 126, W, 126, ink);
        // sparkles
        fill.setColor(FOAM);
        float off = dist * 0.22f;
        for (int i = 0; i < 9; i++) {
            float x = wrap(i * 47 - off, 420) - 30;
            float y = 130 + (i % 3) * 4;
            float tw = 8 + (i % 2) * 6;
            r.set(x, y, x + tw, y + 2);
            c.drawRoundRect(r, 1, 1, fill);
        }
        // sand strip
        band(c, 146, ROAD_TOP, SAND);
        c.drawLine(0, 146, W, 146, ink);
        ink.setStrokeWidth(2.4f);
    }

    /** Palms spaced along the road; factor = parallax speed, k = size. */
    private void drawPalms(Canvas c, float factor, float k, float baseY) {
        float spacing = k > 1 ? 330 : 118;
        float off = dist * factor;
        int first = (int) Math.floor(off / spacing);
        for (int i = first - 1; i <= first + (int) (W / spacing) + 2; i++) {
            float x = i * spacing - off + (hash(i) % 40);
            float h = (k > 1 ? 150 : 62 + hash(i * 7) % 24) * (k > 1 ? 1 : 1);
            if (x < -80 || x > W + 80) continue;
            palm(c, x, baseY, h, k, hash(i * 3) % 2 == 0 ? 1 : -1);
        }
    }

    private void palm(Canvas c, float x, float y, float h, float k, int lean) {
        float tw = 5.5f * k, topX = x + lean * 14 * k, topY = y - h;
        // trunk: curved, with cel shade on one side and ring marks
        path.reset();
        path.moveTo(x - tw, y);
        path.quadTo(x - tw + lean * 2, y - h * 0.55f, topX - tw * 0.55f, topY);
        path.lineTo(topX + tw * 0.55f, topY);
        path.quadTo(x + tw + lean * 2, y - h * 0.55f, x + tw, y);
        path.close();
        fill.setColor(TRUNK);
        c.drawPath(path, fill);
        c.save();
        c.clipPath(path);
        fill.setColor(TRUNK_SH);
        c.drawRect(x + lean * tw * 0.2f, topY, x + lean * tw * 3, y, fill);
        ink.setStrokeWidth(1.4f * k);
        for (float t = 0.12f; t < 0.95f; t += 0.14f) {
            float yy = y - h * t, cx = x + lean * 14 * k * t * t;
            c.drawLine(cx - tw, yy, cx + tw, yy - 2 * k, ink);
        }
        c.restore();
        ink.setStrokeWidth(2.2f * k);
        c.drawPath(path, ink);

        // fronds: leaf shapes drooping out from the top
        float[][] fr = {{-1f, -0.15f}, {-0.8f, 0.55f}, {-0.3f, 0.9f}, {0.35f, 0.85f}, {0.85f, 0.5f}, {1f, -0.1f}};
        for (float[] f : fr) {
            float len = 30 * k, ex = topX + f[0] * len, ey = topY + f[1] * len * 0.55f + 6 * k;
            float mx = topX + f[0] * len * 0.5f, my = topY - 10 * k + f[1] * 6 * k;
            path.reset();
            path.moveTo(topX, topY);
            path.quadTo(mx, my - 7 * k, ex, ey);
            path.quadTo(mx, my + 5 * k, topX, topY);
            path.close();
            fill.setColor(f[1] > 0.6f ? LEAF_SH : LEAF);
            c.drawPath(path, fill);
            c.drawPath(path, ink);
        }
        // coconuts
        fill.setColor(TRUNK_SH);
        ink.setStrokeWidth(1.6f * k);
        c.drawCircle(topX - 3 * k, topY + 3 * k, 3 * k, fill);
        c.drawCircle(topX - 3 * k, topY + 3 * k, 3 * k, ink);
        c.drawCircle(topX + 3 * k, topY + 4 * k, 3 * k, fill);
        c.drawCircle(topX + 3 * k, topY + 4 * k, 3 * k, ink);
        ink.setStrokeWidth(2.4f);
    }

    private void drawRail(Canvas c) {
        float off = dist;
        // posts
        for (int i = 0; i < 14; i++) {
            float x = wrap(i * 30 - off, 420) - 30;
            r.set(x, 140, x + 5, ROAD_TOP + 2);
            fill.setColor(RAIL_SH);
            c.drawRect(r, fill);
            ink.setStrokeWidth(1.6f);
            c.drawRect(r, ink);
        }
        // rail beam
        r.set(-5, 139, W + 5, 145);
        fill.setColor(RAIL);
        c.drawRect(r, fill);
        fill.setColor(RAIL_SH);
        c.drawRect(-5, 143, W + 5, 145, fill);
        ink.setStrokeWidth(2f);
        c.drawRect(r, ink);
        ink.setStrokeWidth(2.4f);
    }

    private void drawRoad(Canvas c) {
        band(c, ROAD_TOP, H, ROAD);
        band(c, ROAD_TOP, ROAD_TOP + 6, ROAD_SH);
        c.drawLine(0, ROAD_TOP, W, ROAD_TOP, ink);
        // dashed centre line rolling past
        fill.setColor(LINE);
        ink.setStrokeWidth(1.6f);
        for (int i = 0; i < 9; i++) {
            float x = wrap(i * 50 - dist * 1.25f, 450) - 45;
            r.set(x, ROAD_TOP + 11, x + 26, ROAD_TOP + 15);
            c.drawRoundRect(r, 2, 2, fill);
            c.drawRoundRect(r, 2, 2, ink);
        }
        ink.setStrokeWidth(2.4f);
    }

    private void drawSpeedLines(Canvas c, long now) {
        float a = Math.min(1f, (speed - 150) / 60f);
        ink.setStrokeWidth(2f);
        ink.setAlpha((int) (200 * a));
        for (int i = 0; i < 6; i++) {
            float y = 60 + i * 17 + (i % 2) * 5;
            float x = wrap(i * 83 - dist * 2.2f, 460) - 60;
            c.drawLine(x, y, x + 34 + (i % 3) * 12, y, ink);
        }
        ink.setAlpha(255);
    }

    // ---------------------------------------------------------------- the car (90s three-door hatchback, side view, facing right)

    private void drawCar(Canvas c, long now) {
        float bob = speed > 1 ? (float) Math.sin(now / 90.0) * 0.6f * Math.min(1f, speed / 120f) : 0;
        c.save();
        c.translate(0, bob - 6);

        // ground shadow
        fill.setColor(0x55000000);
        r.set(96, GROUND - 2, 268, GROUND + 6);
        c.drawOval(r, fill);

        // body
        Path body = new Path();
        body.moveTo(102, 186);
        body.lineTo(101, 170);
        body.quadTo(102, 158, 110, 150);       // hatch
        body.lineTo(122, 136);
        body.quadTo(126, 133, 134, 133);       // roof starts
        body.lineTo(186, 133);
        body.quadTo(192, 133, 196, 137);
        body.lineTo(216, 153);                  // windshield
        body.quadTo(246, 156, 258, 163);        // hood
        body.quadTo(264, 167, 264, 176);        // nose
        body.lineTo(263, 186);
        body.quadTo(262, 190, 256, 190);
        body.lineTo(108, 190);
        body.quadTo(102, 190, 102, 186);
        body.close();
        fill.setColor(BODY);
        c.drawPath(body, fill);
        // cel shade: lower third of the body is darker
        c.save();
        c.clipPath(body);
        fill.setColor(BODY_SH);
        c.drawRect(90, 176, 270, 192, fill);
        // thin accent stripe along the side
        fill.setColor(STRIPE);
        c.drawRect(100, 168, 266, 171, fill);
        c.restore();

        // windows (one piece, split by the pillar)
        Path glass = new Path();
        glass.moveTo(112, 152);
        glass.lineTo(124, 139);
        glass.quadTo(127, 137, 133, 137);
        glass.lineTo(185, 137);
        glass.quadTo(189, 137, 192, 140);
        glass.lineTo(208, 153);
        glass.close();
        fill.setColor(GLASS);
        c.drawPath(glass, fill);
        c.save();
        c.clipPath(glass);
        fill.setColor(GLASS_HI);
        path.reset();
        path.moveTo(150, 137); path.lineTo(160, 137); path.lineTo(146, 153); path.lineTo(136, 153); path.close();
        c.drawPath(path, fill);
        path.reset();
        path.moveTo(186, 137); path.lineTo(191, 139); path.lineTo(180, 153); path.lineTo(174, 153); path.close();
        c.drawPath(path, fill);
        c.restore();
        ink.setStrokeWidth(2f);
        c.drawPath(glass, ink);
        c.drawLine(166, 137, 166, 153, ink);       // B-pillar
        ink.setStrokeWidth(4f);
        c.drawLine(166, 138, 166, 152, ink);

        // door, handle, mirror
        ink.setStrokeWidth(1.6f);
        path.reset();
        path.moveTo(166, 153); path.lineTo(166, 186);
        path.moveTo(208, 154); path.quadTo(212, 172, 210, 186);
        c.drawPath(path, ink);
        fill.setColor(INK);
        r.set(171, 158, 180, 160.5f);
        c.drawRoundRect(r, 1, 1, fill);
        path.reset();
        path.moveTo(205, 150); path.lineTo(213, 147); path.lineTo(215, 153); path.lineTo(207, 154); path.close();
        fill.setColor(BODY);
        c.drawPath(path, fill);
        ink.setStrokeWidth(1.8f);
        c.drawPath(path, ink);

        // lights
        path.reset();
        path.moveTo(254, 164); path.quadTo(262, 166, 263, 172); path.lineTo(254, 172); path.close();
        fill.setColor(HEAD);
        c.drawPath(path, fill);
        c.drawPath(path, ink);
        r.set(101, 156, 107, 168);
        fill.setColor(TAIL);
        c.drawRoundRect(r, 1.5f, 1.5f, fill);
        c.drawRoundRect(r, 1.5f, 1.5f, ink);
        // bumpers
        fill.setColor(0xFF2B2F3A);
        r.set(100, 180, 112, 189);
        c.drawRoundRect(r, 3, 3, fill);
        r.set(250, 180, 265, 189);
        c.drawRoundRect(r, 3, 3, fill);
        // little spoiler on the hatch
        path.reset();
        path.moveTo(116, 136); path.lineTo(130, 132); path.lineTo(131, 135); path.lineTo(118, 140); path.close();
        fill.setColor(BODY);
        c.drawPath(path, fill);
        c.drawPath(path, ink);

        // wheel arches (dark) then outline the body
        fill.setColor(INK);
        c.drawCircle(134, 190, 17, fill);
        c.drawCircle(232, 190, 17, fill);
        ink.setStrokeWidth(2.6f);
        c.drawPath(body, ink);

        // wheels
        float rot = (float) Math.toDegrees(dist / 14f);
        wheel(c, 134, 190, rot);
        wheel(c, 232, 190, rot);

        // exhaust puffs while moving
        if (speed > 5) {
            for (int i = 0; i < 3; i++) {
                float t = ((now / 1000f * (0.9f + speed / 200f)) + i / 3f) % 1f;
                float px = 98 - t * 40, py = 186 - t * 8, pr = 2 + t * 5;
                fill.setColor(0xFFF2F4F8);
                fill.setAlpha((int) (230 * (1 - t)));
                c.drawCircle(px, py, pr, fill);
                ink.setAlpha((int) (200 * (1 - t)));
                ink.setStrokeWidth(1.4f);
                c.drawCircle(px, py, pr, ink);
                ink.setAlpha(255);
                fill.setAlpha(255);
            }
        }
        ink.setStrokeWidth(2.4f);
        c.restore();
    }

    private void wheel(Canvas c, float x, float y, float rot) {
        fill.setColor(TIRE);
        c.drawCircle(x, y, 13, fill);
        ink.setStrokeWidth(2.4f);
        c.drawCircle(x, y, 13, ink);
        fill.setColor(RIM);
        c.drawCircle(x, y, 8, fill);
        // shaded lower half of the rim
        c.save();
        c.clipRect(x - 9, y + 1, x + 9, y + 9);
        fill.setColor(RIM_SH);
        c.drawCircle(x, y, 8, fill);
        c.restore();
        // five spokes, spinning
        c.save();
        c.rotate(rot, x, y);
        ink.setStrokeWidth(1.8f);
        for (int i = 0; i < 5; i++) {
            c.drawLine(x, y, x, y - 7.5f, ink);
            c.rotate(72, x, y);
        }
        c.restore();
        ink.setStrokeWidth(1.8f);
        c.drawCircle(x, y, 8, ink);
        fill.setColor(INK);
        c.drawCircle(x, y, 2, fill);
        // motion blur arcs on the tyre when fast
        if (speed > 120) {
            ink.setStrokeWidth(1.4f);
            ink.setColor(0xFF6A7080);
            r.set(x - 10.5f, y - 10.5f, x + 10.5f, y + 10.5f);
            float a0 = (float) -Math.toDegrees(dist / 14f) % 360;
            c.drawArc(r, a0, 70, false, ink);
            c.drawArc(r, a0 + 180, 70, false, ink);
            ink.setColor(INK);
        }
    }

    // ---------------------------------------------------------------- note pops for each file sent

    private void drawPops(Canvas c, long now) {
        Iterator<Pop> it = pops.iterator();
        while (it.hasNext()) {
            Pop p = it.next();
            float t = (now - p.born) / 1400f;
            if (t >= 1f) { it.remove(); continue; }
            float y = 124 - t * 70, x = p.x + (float) Math.sin(t * 9) * 5;
            float sc = t < 0.15f ? t / 0.15f * 1.2f : 1.2f - Math.min(0.2f, (t - 0.15f));
            int a = (int) (255 * (t > 0.7f ? (1 - t) / 0.3f : 1));
            c.save();
            c.translate(x, y);
            c.scale(sc, sc);
            // badge
            fill.setColor(p.video ? STRIPE : 0xFFFF9F43);
            fill.setAlpha(a);
            ink.setAlpha(a);
            ink.setStrokeWidth(2f);
            c.drawCircle(0, 0, 11, fill);
            c.drawCircle(0, 0, 11, ink);
            fill.setColor(INK);
            fill.setAlpha(a);
            if (p.video) {
                path.reset();
                path.moveTo(-3, -5); path.lineTo(5, 0); path.lineTo(-3, 5); path.close();
                c.drawPath(path, fill);
            } else {
                c.drawCircle(-2.5f, 4, 3, fill);
                ink.setStrokeWidth(2f);
                c.drawLine(0.3f, 4, 0.3f, -6, ink);
                c.drawLine(0.3f, -6, 5, -4, ink);
            }
            fill.setAlpha(255);
            ink.setAlpha(255);
            c.restore();
        }
    }

    // ---------------------------------------------------------------- helpers

    private static float wrap(float v, float span) {
        float m = v % span;
        return m < 0 ? m + span : m;
    }

    private static float wrapF(float v, float span) { return wrap(v, span); }

    private static int hash(int i) {
        int h = i * 0x45d9f3b;
        h = (h ^ (h >>> 16)) * 0x45d9f3b;
        return Math.abs(h ^ (h >>> 16));
    }

    @Override protected void onVisibilityChanged(View v, int visibility) {
        super.onVisibilityChanged(v, visibility);
        lastFrame = 0;
        if (visibility == VISIBLE) invalidate();
    }

    static int withAlpha(int c, int a) { return (Math.max(0, Math.min(255, a)) << 24) | (c & 0xFFFFFF); }
}

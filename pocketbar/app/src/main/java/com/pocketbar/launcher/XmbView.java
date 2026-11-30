package com.pocketbar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * The cross media bar: categories run left to right, the selected category's items run
 * top to bottom, and a slow wave drifts behind everything. Entering a folder or a menu
 * pushes a new list onto that category's stack; B pops it.
 */
public class XmbView extends View {

    // ---- model -------------------------------------------------------------------------

    public static class Item {
        public String title;
        public Supplier<String> sub;          // second line, read every frame (toggle states etc.)
        public Bitmap icon;                   // app icon, album art, photo thumb, or null
        public int glyph = -1;                // category glyph to draw when there is no icon
        public Runnable onA;                  // A / tap
        public Runnable onOptions;            // triangle / long press; null = no menu
        public Item(String title) { this.title = title; }
        public Item sub(String s) { this.sub = () -> s; return this; }
        public Item sub(Supplier<String> s) { this.sub = s; return this; }
        public Item a(Runnable r) { this.onA = r; return this; }
        public Runnable onX;                  // X, where an item has a use for it (e.g. close a running app)
        public Item x(Runnable r) { this.onX = r; return this; }
        public Item opts(Runnable r) { this.onOptions = r; return this; }
        public Item icon(Bitmap b) { this.icon = b; return this; }
        public Item glyph(int g) { this.glyph = g; return this; }
    }

    /** One vertical list. `rebuild` lets a list refresh itself (Games after adding, Wi-Fi scans...). */
    public static class Level {
        public String title;
        public List<Item> items;
        public int sel;
        public Supplier<List<Item>> rebuild;
        public Level(String title, List<Item> items) { this.title = title; this.items = items; }
    }

    public static class Category {
        public String name;
        public int glyph;
        public final ArrayList<Level> stack = new ArrayList<>();
        public Category(String name, int glyph, Level root) { this.name = name; this.glyph = glyph; stack.add(root); }
        public Level top() { return stack.get(stack.size() - 1); }
    }

    public static final int G_SETTINGS = 0, G_PHOTOS = 1, G_MUSIC = 2, G_VIDEOS = 3, G_GAMES = 4,
            G_INTERNET = 5, G_FOLDER = 6, G_FILE = 7, G_APP = 8, G_ADD = 9, G_TOGGLE = 10;

    public final ArrayList<Category> cats = new ArrayList<>();
    public int cat;

    // options menu (triangle)
    private List<String> menuLabels;
    private List<Runnable> menuActions;
    private int menuSel;
    private float menuAnim;                // 0 = hidden, 1 = fully slid in
    private List<String> shownLabels;      // kept while the panel slides out

    // status
    public String nowPlaying;      // shown under the clock when music is on
    public int battery = -1;
    public boolean charging;
    public Bitmap wallpaper;
    public int themeColor = 0xFF1C3D8C;
    public boolean waveOn = true;

    // animation
    private float catAnim, itemAnim; // eased positions
    private long t0 = System.currentTimeMillis();

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float dp;
    private final SimpleDateFormat clockFmt = new SimpleDateFormat("M/d  h:mm a", Locale.getDefault());

    public XmbView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        text.setColor(Color.WHITE);
        text.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        setFocusable(true);
    }

    // ---- navigation ----------------------------------------------------------------------

    public Category current() { return cats.get(cat); }
    public Level level() { return current().top(); }

    public Item selected() {
        Level l = level();
        if (l.items.isEmpty()) return null;
        l.sel = Math.max(0, Math.min(l.sel, l.items.size() - 1));
        return l.items.get(l.sel);
    }

    public boolean menuOpen() { return menuLabels != null; }

    public void left() {
        if (menuOpen()) { closeMenu(); return; }
        if (current().stack.size() > 1) { back(); return; }
        if (cat > 0) { cat--; Sounds.tick(); }
        invalidate();
    }

    public void right() {
        if (menuOpen()) return;
        if (current().stack.size() > 1) return;
        if (cat < cats.size() - 1) { cat++; Sounds.tick(); }
        invalidate();
    }

    public void up() { move(-1); }
    public void down() { move(1); }

    public void move(int d) {
        if (menuOpen()) {
            menuSel = Math.max(0, Math.min(menuLabels.size() - 1, menuSel + d));
        } else {
            Level l = level();
            int n = Math.max(0, Math.min(l.items.size() - 1, l.sel + d));
            if (n != l.sel) Sounds.tick();
            l.sel = n;
        }
        invalidate();
    }

    public void a() {
        if (menuOpen()) {
            Runnable r = menuActions.get(menuSel);
            closeMenu();
            if (r != null) r.run();
            return;
        }
        Item it = selected();
        if (it != null && it.onA != null) { Sounds.ok(); it.onA.run(); }
        invalidate();
    }

    public void x() {
        if (menuOpen()) return;
        Item it = selected();
        if (it != null && it.onX != null) { Sounds.back(); it.onX.run(); }
        invalidate();
    }

    /** Returns false when there was nothing to go back from (top of a category). */
    public boolean back() {
        if (menuOpen()) { closeMenu(); return true; }
        Category c = current();
        if (c.stack.size() > 1) { c.stack.remove(c.stack.size() - 1); Sounds.back(); invalidate(); return true; }
        return false;
    }

    public void options() {
        if (menuOpen()) { closeMenu(); return; }
        Item it = selected();
        if (it == null) return;
        if (it.onOptions != null) it.onOptions.run();
        else if (it.onA != null) { // every item gets a menu, even if it's just Open
            List<String> l = new ArrayList<>(); List<Runnable> a = new ArrayList<>();
            l.add("Open"); a.add(it.onA); l.add("Close"); a.add(null);
            openMenu(l, a);
        }
    }

    public void push(Level l) { current().stack.add(l); invalidate(); }

    /** Re-run the current list's rebuild (if any), keeping the selection where possible. */
    public void refresh() {
        for (Category c : cats) for (Level l : c.stack) if (l.rebuild != null) l.items = l.rebuild.get();
        invalidate();
    }

    public void openMenu(List<String> labels, List<Runnable> actions) {
        menuLabels = labels; menuActions = actions; menuSel = 0; shownLabels = labels;
        Sounds.ok(); invalidate();
    }

    public void closeMenu() { menuLabels = null; menuActions = null; invalidate(); }

    // ---- touch ---------------------------------------------------------------------------

    private float downX, downY; private long downT; private boolean moved;
    private final Runnable longPress = () -> { moved = true; options(); };

    @Override public boolean onTouchEvent(MotionEvent e) {
        float step = getHeight() * 0.11f;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY(); downT = System.currentTimeMillis(); moved = false;
                postDelayed(longPress, 600);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dy = e.getY() - downY;
                if (Math.abs(e.getX() - downX) > 24 * dp || Math.abs(dy) > 24 * dp) removeCallbacks(longPress);
                if (Math.abs(dy) > step && Math.abs(dy) > Math.abs(e.getX() - downX)) {
                    move(dy < 0 ? 1 : -1); downY = e.getY(); moved = true;
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                removeCallbacks(longPress);
                if (moved) return true;
                float dx = e.getX() - downX;
                if (Math.abs(dx) > 60 * dp) { if (dx < 0) right(); else left(); return true; }
                if (menuOpen()) {
                    float my = menuTop;
                    int i = (int) ((e.getY() - my) / (getHeight() * 0.075f));
                    if (e.getX() > menuLeft && i >= 0 && i < menuLabels.size()) { menuSel = i; a(); }
                    else closeMenu();
                    return true;
                }
                // tap on a category icon
                if (Math.abs(e.getY() - catY()) < getHeight() * 0.08f && current().stack.size() == 1) {
                    int i = cat + Math.round((e.getX() - catX()) / catGap());
                    if (i >= 0 && i < cats.size() && i != cat) { cat = i; Sounds.tick(); invalidate(); return true; }
                }
                // tap on an item
                Level l = level();
                for (int i = 0; i < l.items.size(); i++) {
                    float y = itemY(i, l.sel);
                    if (Math.abs(e.getY() - y) < step * 0.45f && e.getX() > catX() - catGap() * 0.5f) {
                        if (i == l.sel) a(); else { l.sel = i; Sounds.tick(); invalidate(); }
                        return true;
                    }
                }
                return true;
            }
        }
        return super.onTouchEvent(e);
    }

    // ---- layout helpers ---------------------------------------------------------------------

    private float catX() { return getWidth() * 0.2f; }
    private float catGap() { return getHeight() * 0.22f; }
    private float catY() { return getHeight() * 0.27f; }
    private float itemY(int i, int sel) {
        float step = getHeight() * 0.11f;
        float selY = getHeight() * 0.48f;
        if (i >= sel) return selY + (i - sel) * step + (i > sel ? step * 0.35f : 0);
        return catY() - getHeight() * 0.1f - (sel - i - 1) * step * 0.8f;
    }

    // ---- drawing -----------------------------------------------------------------------------

    private float menuTop, menuLeft;

    /** A full-screen page drawn by the bar itself, so the waves can sit between its two layers (Now Playing). */
    public interface Layer { void under(Canvas c, int w, int h); void over(Canvas c, int w, int h); }
    public Layer fullscreen;

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        float t = (System.currentTimeMillis() - t0) / 1000f;

        drawBackground(c, w, h, t);
        if (fullscreen != null) {
            fullscreen.over(c, w, h);
            drawStatus(c, w, h);
            postInvalidateOnAnimation();
            return;
        }

        Category cur = current();
        boolean nested = cur.stack.size() > 1;

        // ease positions toward their targets
        catAnim += (cat - catAnim) * 0.25f;
        Level lv = level();
        itemAnim += (lv.sel - itemAnim) * 0.4f;
        boolean animating = Math.abs(cat - catAnim) > 0.002f || Math.abs(lv.sel - itemAnim) > 0.002f;
        if (!animating) { catAnim = cat; itemAnim = lv.sel; }

        // categories
        float cy = catY();
        for (int i = 0; i < cats.size(); i++) {
            float x = catX() + (i - catAnim) * catGap();
            if (x < -catGap() || x > w + catGap()) continue;
            boolean on = i == cat;
            float size = h * (on ? 0.085f : 0.06f);
            int alpha = nested ? (on ? 120 : 40) : (on ? 255 : 150);
            drawGlyph(c, cats.get(i).glyph, x, cy, size, alpha);
            if (on && !nested) {
                text.setTextSize(h * 0.032f); text.setAlpha(255);
                text.setTextAlign(Paint.Align.CENTER);
                c.drawText(cats.get(i).name, x, cy + size * 0.9f + h * 0.03f, text);
                text.setTextAlign(Paint.Align.LEFT);
            }
        }

        // breadcrumb for nested lists
        if (nested) {
            text.setTextSize(h * 0.034f); text.setAlpha(230);
            c.drawText(ellipsize(cur.name + "  ›  " + lv.title, w * 0.6f), w * 0.04f, h * 0.08f, text);
        }

        // items
        float step = h * 0.11f;
        float ix = catX();
        if (lv.items.isEmpty()) {
            text.setTextSize(h * 0.034f); text.setAlpha(170);
            c.drawText("(empty)", ix + h * 0.08f, h * 0.48f, text);
        }
        for (int i = 0; i < lv.items.size(); i++) {
            float y = itemYf(i, itemAnim, step);
            if (y < -step || y > h + step) continue;
            Item it = lv.items.get(i);
            boolean on = i == lv.sel && !menuOpen();
            float s = h * (on ? 0.075f : 0.055f);
            int alpha = i < lv.sel ? 110 : (on ? 255 : 170);
            if (it.icon != null) {
                RectF r = new RectF(ix - s, y - s, ix + s, y + s);
                p.setAlpha(alpha);
                c.drawBitmap(it.icon, null, fit(it.icon, r), p);
                p.setAlpha(255);
            } else {
                drawGlyph(c, it.glyph >= 0 ? it.glyph : cur.glyph, ix, y, s * 0.85f, alpha);
            }
            float tx = ix + s + h * 0.03f;
            text.setTextSize(h * (on ? 0.042f : 0.034f)); text.setAlpha(alpha);
            if (on) text.setShadowLayer(10 * dp, 0, 0, 0xCCFFFFFF); else text.clearShadowLayer();
            String sub = it.sub != null ? it.sub.get() : null;
            float maxW = w - tx - w * 0.03f;
            c.drawText(ellipsize(it.title, maxW), tx, y + (sub == null || !on ? h * 0.014f : -h * 0.004f), text);
            text.clearShadowLayer();
            if (sub != null && on) {
                text.setTextSize(h * 0.027f); text.setAlpha(200);
                c.drawText(ellipsize(sub, maxW), tx, y + h * 0.038f, text);
            }
        }

        drawStatus(c, w, h);
        float target = menuOpen() ? 1f : 0f;
        menuAnim += (target - menuAnim) * 0.35f;
        if (Math.abs(target - menuAnim) < 0.01f) menuAnim = target; else animating = true;
        if (menuAnim > 0 && shownLabels != null) drawMenu(c, w, h);

        // keep the wave moving; slower when idle to spare the battery
        if (animating) postInvalidateOnAnimation();
        else if (waveOn) postInvalidateDelayed(33);
    }

    private float itemYf(int i, float selF, float step) {
        float selY = getHeight() * 0.48f;
        float above = catY() - getHeight() * 0.1f;   // first slot above the bar
        float d = i - selF;
        if (d >= 0) return selY + d * step + Math.min(d, 1f) * step * 0.35f;
        if (d > -1) return selY + (above - selY) * -d;  // glide smoothly between the two slots
        return above + (d + 1) * step * 0.8f;
    }

    private String ellipsize(String s, float maxW) {
        if (s == null) return "";
        return TextUtils.ellipsize(s, new android.text.TextPaint(text), maxW, TextUtils.TruncateAt.END).toString();
    }

    private RectF fit(Bitmap b, RectF box) {
        float bw = b.getWidth(), bh = b.getHeight();
        float sc = Math.min(box.width() / bw, box.height() / bh);
        float rw = bw * sc, rh = bh * sc;
        return new RectF(box.centerX() - rw / 2, box.centerY() - rh / 2, box.centerX() + rw / 2, box.centerY() + rh / 2);
    }

    private final Matrix wpMatrix = new Matrix();

    private void drawBackground(Canvas c, int w, int h, float t) {
        if (wallpaper != null) {
            float sc = Math.max(w / (float) wallpaper.getWidth(), h / (float) wallpaper.getHeight());
            wpMatrix.reset();
            wpMatrix.postScale(sc, sc);
            wpMatrix.postTranslate((w - wallpaper.getWidth() * sc) / 2, (h - wallpaper.getHeight() * sc) / 2);
            c.drawBitmap(wallpaper, wpMatrix, p);
            c.drawColor(0x55000000);
        } else {
            int top = themeColor, bottom = darken(themeColor, 0.35f);
            p.setShader(new LinearGradient(0, 0, 0, h, top, bottom, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
        }
        if (fullscreen != null) fullscreen.under(c, w, h);
        if (!waveOn) return;
        // three soft ribbons, drawn as filled bands with thin bright edges
        for (int k = 0; k < 3; k++) {
            float base = h * (0.62f + k * 0.04f);
            float amp = h * (0.05f + k * 0.015f);
            float speed = 0.25f + k * 0.12f;
            path.reset();
            for (int x = 0; x <= w; x += 8) {
                float y = base + (float) (Math.sin(x / (w * 0.18) + t * speed + k * 1.7) * amp
                        + Math.sin(x / (w * 0.07) - t * speed * 0.6) * amp * 0.25);
                if (x == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.6f * dp);
            p.setColor(Color.argb(110 - k * 25, 255, 255, 255));
            c.drawPath(path, p);
            path.lineTo(w, h); path.lineTo(0, h); path.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(18, 255, 255, 255));
            c.drawPath(path, p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    private static int darken(int col, float f) {
        return Color.rgb((int) (Color.red(col) * f), (int) (Color.green(col) * f), (int) (Color.blue(col) * f));
    }

    private void drawStatus(Canvas c, int w, int h) {
        text.setTextSize(h * 0.032f); text.setAlpha(240);
        text.setTextAlign(Paint.Align.RIGHT);
        float right = w - w * 0.025f, y = h * 0.065f;

        // battery: outline, fill and percentage
        float bh = h * 0.03f, bw = bh * 2f;
        float bx = right - bw - h * 0.008f;
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f * dp); p.setColor(Color.WHITE);
        RectF body = new RectF(bx, y - bh, bx + bw, y);
        c.drawRoundRect(body, 3 * dp, 3 * dp, p);
        p.setStyle(Paint.Style.FILL);
        c.drawRect(bx + bw, y - bh * 0.7f, bx + bw + h * 0.008f, y - bh * 0.3f, p);
        if (battery >= 0) {
            p.setColor(battery <= 15 && !charging ? 0xFFFF5A4E : (charging ? 0xFF7CF08A : Color.WHITE));
            float in = 2.5f * dp;
            c.drawRect(bx + in, y - bh + in, bx + in + (bw - in * 2) * battery / 100f, y - in, p);
        }
        p.setColor(Color.WHITE);
        String pct = battery >= 0 ? battery + "%" + (charging ? " ⚡" : "") : "";
        c.drawText(pct, bx - h * 0.015f, y - bh * 0.1f, text);
        float pctW = text.measureText(pct);

        String clock = clockFmt.format(new Date());
        c.drawText(clock, bx - h * 0.04f - pctW, y - bh * 0.1f, text);

        if (nowPlaying != null) {
            text.setTextSize(h * 0.026f); text.setAlpha(200);
            c.drawText(ellipsize("♪ " + nowPlaying, w * 0.4f), right, y + h * 0.045f, text);
        }
        text.setTextAlign(Paint.Align.LEFT);
        text.setAlpha(255);
    }

    private void drawMenu(Canvas c, int w, int h) {
        float mw = w * 0.34f;
        float e = 1 - (1 - menuAnim) * (1 - menuAnim);          // ease out
        menuLeft = w - mw * e;
        List<String> labels = shownLabels;
        // dim what's behind, then the panel in the current theme color
        p.setColor(Color.argb((int) (90 * e), 0, 0, 0));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new LinearGradient(menuLeft, 0, w, 0, (themeColor & 0x00FFFFFF) | 0xF0000000,
                (darken(themeColor, 0.45f) & 0x00FFFFFF) | 0xF0000000, Shader.TileMode.CLAMP));
        c.drawRect(menuLeft, 0, w, h, p);
        p.setShader(null);
        p.setColor(0x66FFFFFF);
        c.drawRect(menuLeft, 0, menuLeft + 2 * dp, h, p);
        float rowH = h * 0.08f;
        menuTop = h * 0.5f - rowH * labels.size() / 2f;
        for (int i = 0; i < labels.size(); i++) {
            float y = menuTop + i * rowH;
            boolean on = i == menuSel && menuOpen();
            if (on) {
                p.setColor(0x38FFFFFF);
                c.drawRect(menuLeft + 2 * dp, y, w, y + rowH, p);
                p.setColor(Color.WHITE);
                c.drawRect(menuLeft + 2 * dp, y, menuLeft + 6 * dp, y + rowH, p);
                text.setShadowLayer(8 * dp, 0, 0, 0xAAFFFFFF);
            }
            text.setTextSize(h * 0.036f); text.setAlpha(on ? 255 : 185);
            c.drawText(ellipsize(labels.get(i), mw - h * 0.09f), menuLeft + h * 0.06f, y + rowH * 0.64f, text);
            text.clearShadowLayer();
        }
        text.setTextSize(h * 0.025f); text.setAlpha(150);
        c.drawText("A select   B / △ close", menuLeft + h * 0.06f, h - h * 0.04f, text);
        text.setAlpha(255);
    }

    /** Simple original line icons for each category. */
    private void drawGlyph(Canvas c, int g, float x, float y, float s, int alpha) {
        p.setColor(Color.WHITE); p.setAlpha(alpha);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(2f * dp, s * 0.09f));
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
        float r = s * 0.5f;
        switch (g) {
            case G_SETTINGS: {
                c.drawCircle(x, y, r * 0.42f, p);
                for (int k = 0; k < 8; k++) {
                    double a = k * Math.PI / 4;
                    c.drawLine(x + (float) Math.cos(a) * r * 0.62f, y + (float) Math.sin(a) * r * 0.62f,
                            x + (float) Math.cos(a) * r * 0.92f, y + (float) Math.sin(a) * r * 0.92f, p);
                }
                break;
            }
            case G_PHOTOS: {
                c.drawRoundRect(new RectF(x - r, y - r * 0.75f, x + r, y + r * 0.75f), r * 0.12f, r * 0.12f, p);
                path.reset(); path.moveTo(x - r * 0.75f, y + r * 0.5f); path.lineTo(x - r * 0.2f, y - r * 0.15f);
                path.lineTo(x + r * 0.15f, y + r * 0.25f); path.lineTo(x + r * 0.4f, y); path.lineTo(x + r * 0.75f, y + r * 0.5f);
                c.drawPath(path, p);
                c.drawCircle(x + r * 0.45f, y - r * 0.38f, r * 0.12f, p);
                break;
            }
            case G_MUSIC: {
                c.drawLine(x - r * 0.3f, y + r * 0.55f, x - r * 0.3f, y - r * 0.75f, p);
                c.drawLine(x + r * 0.55f, y + r * 0.35f, x + r * 0.55f, y - r * 0.95f, p);
                c.drawLine(x - r * 0.3f, y - r * 0.75f, x + r * 0.55f, y - r * 0.95f, p);
                p.setStyle(Paint.Style.FILL);
                c.drawOval(new RectF(x - r * 0.75f, y + r * 0.35f, x - r * 0.25f, y + r * 0.75f), p);
                c.drawOval(new RectF(x + r * 0.1f, y + r * 0.15f, x + r * 0.6f, y + r * 0.55f), p);
                break;
            }
            case G_VIDEOS: {
                c.drawRoundRect(new RectF(x - r, y - r * 0.7f, x + r, y + r * 0.7f), r * 0.12f, r * 0.12f, p);
                path.reset(); path.moveTo(x - r * 0.25f, y - r * 0.35f); path.lineTo(x + r * 0.4f, y);
                path.lineTo(x - r * 0.25f, y + r * 0.35f); path.close();
                p.setStyle(Paint.Style.FILL); c.drawPath(path, p);
                break;
            }
            case G_GAMES: {
                c.drawRoundRect(new RectF(x - r, y - r * 0.5f, x + r, y + r * 0.5f), r * 0.5f, r * 0.5f, p);
                c.drawLine(x - r * 0.6f, y, x - r * 0.25f, y, p);
                c.drawLine(x - r * 0.425f, y - r * 0.18f, x - r * 0.425f, y + r * 0.18f, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(x + r * 0.35f, y - r * 0.1f, r * 0.08f, p);
                c.drawCircle(x + r * 0.55f, y + r * 0.1f, r * 0.08f, p);
                break;
            }
            case G_INTERNET: {
                c.drawCircle(x, y, r * 0.85f, p);
                c.drawOval(new RectF(x - r * 0.38f, y - r * 0.85f, x + r * 0.38f, y + r * 0.85f), p);
                c.drawLine(x - r * 0.85f, y, x + r * 0.85f, y, p);
                break;
            }
            case G_FOLDER: {
                path.reset(); path.moveTo(x - r, y - r * 0.55f); path.lineTo(x - r * 0.35f, y - r * 0.55f);
                path.lineTo(x - r * 0.2f, y - r * 0.35f); path.lineTo(x + r, y - r * 0.35f);
                path.lineTo(x + r, y + r * 0.6f); path.lineTo(x - r, y + r * 0.6f); path.close();
                c.drawPath(path, p);
                break;
            }
            case G_ADD: {
                c.drawCircle(x, y, r * 0.8f, p);
                c.drawLine(x - r * 0.4f, y, x + r * 0.4f, y, p);
                c.drawLine(x, y - r * 0.4f, x, y + r * 0.4f, p);
                break;
            }
            case G_TOGGLE: {
                c.drawRoundRect(new RectF(x - r * 0.9f, y - r * 0.4f, x + r * 0.9f, y + r * 0.4f), r * 0.4f, r * 0.4f, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(x + r * 0.45f, y, r * 0.25f, p);
                break;
            }
            default: { // file / app
                c.drawRoundRect(new RectF(x - r * 0.65f, y - r * 0.85f, x + r * 0.65f, y + r * 0.85f), r * 0.1f, r * 0.1f, p);
                c.drawLine(x - r * 0.35f, y - r * 0.3f, x + r * 0.35f, y - r * 0.3f, p);
                c.drawLine(x - r * 0.35f, y + r * 0.05f, x + r * 0.35f, y + r * 0.05f, p);
                c.drawLine(x - r * 0.35f, y + r * 0.4f, x + r * 0.1f, y + r * 0.4f, p);
            }
        }
        p.setStyle(Paint.Style.FILL); p.setAlpha(255);
    }
}

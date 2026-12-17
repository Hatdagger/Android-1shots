package com.pocketbar.launcher;

import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.pocketbar.launcher.XmbView.Item;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * PocketBar's portrait home screen, laid out like a normal Android home screen.
 * The clock, the music controls, app shortcuts, folders and Android widgets are all pieces on one fine grid:
 *   · long-press a piece and drag it anywhere;
 *   · let go without dragging and it stays picked, with handles on its edges and corners to resize it;
 *   · drop an app on a folder to put it inside;
 *   · long-press empty space to add things.
 * Each piece's place and size is remembered in the "homePos" setting (in grid cells).
 */
final class HomeGrid extends ViewGroup {
    private static final int CLOCK = 0, MUSIC = 1, APP = 2, WIDGET = 3;
    private static final int MIN = 2;   // smallest size of a piece, in cells

    /** One piece on the home screen. x, y, w, h are in grid cells. */
    private static final class El {
        String key; int type; View view;
        int x = -1, y, w, h;
        Item item;      // APP: the shortcut or folder
        int widgetId;   // WIDGET
        boolean placed() { return x >= 0; }
    }

    private final MainActivity act;
    private final XmbView xmb;
    private final Widgets widgets;
    private final SharedPreferences prefs;
    private final float dp;
    private final int slop;
    private final List<El> els = new ArrayList<>();
    private final Map<String, int[]> pos = new HashMap<>();
    private boolean firstRun;
    private int cols, rows; private float cell;
    private boolean show;

    HomeGrid(MainActivity act, XmbView xmb, Widgets widgets, FrameLayout root) {
        super(act);
        this.act = act; this.xmb = xmb; this.widgets = widgets;
        prefs = act.getSharedPreferences("pocketbar", Context.MODE_PRIVATE);
        dp = act.getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(act).getScaledTouchSlop();
        setFocusable(false);
        // keep D-pad / controller focus on PocketBar itself; the home screen pieces are touch-only
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setClipChildren(false);
        setVisibility(INVISIBLE);
        root.addView(this, new FrameLayout.LayoutParams(-1, -1));
        firstRun = !prefs.contains("homePos");
        loadPos();
    }

    // ---- showing ---------------------------------------------------------------------------------

    /** Called by XmbView: show the home screen only in portrait with no tab, menu or full-screen page open. */
    void place(boolean show, int top, int bottomGap) {
        this.show = show;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) getLayoutParams();
        if (lp.topMargin != top || lp.bottomMargin != bottomGap) {
            lp.topMargin = top; lp.bottomMargin = bottomGap;
            setLayoutParams(lp);
        }
        int v = show ? VISIBLE : INVISIBLE;
        if (getVisibility() != v) {
            if (!show) { cancelGesture(); select(null); }
            setVisibility(v);
        }
    }

    /** Back button: put a picked piece down. */
    boolean back() {
        if (!show || sel == null) return false;
        select(null);
        return true;
    }

    void musicChanged() { for (El e : els) if (e.type == MUSIC) e.view.invalidate(); }

    // ---- which pieces exist ------------------------------------------------------------------------

    boolean hasClock() { return prefs.getBoolean("homeClock", true); }
    boolean hasMusic() { return prefs.getBoolean("homeMusic", true); }
    void setClock(boolean on) { prefs.edit().putBoolean("homeClock", on).apply(); sync(); }
    void setMusic(boolean on) { prefs.edit().putBoolean("homeMusic", on).apply(); sync(); }

    private El find(String key) { for (El e : els) if (e.key.equals(key)) return e; return null; }

    /** Bring the pieces in line with the settings: the clock, music controls, widgets and home shortcuts. */
    void sync() {
        List<El> want = new ArrayList<>();
        if (hasClock()) want.add(el("clock", CLOCK, null, 0));
        if (hasMusic()) want.add(el("music", MUSIC, null, 0));
        for (int id : widgets.idList()) { El e = el("w:" + id, WIDGET, null, id); if (e != null) want.add(e); }
        for (Item it : xmb.home) if (it.key != null) want.add(el(it.key, APP, it, 0));

        for (El e : els) if (!want.contains(e)) { if (sel == e) sel = null; removeView(e.view); }
        els.clear(); els.addAll(want);

        // forget the places of pieces that are gone (apps are judged by the saved list: their icons load late)
        Set<String> keep = new HashSet<>();
        for (El e : els) keep.add(e.key);
        keep.add("monitor");
        for (String k : prefs.getString("home", "").split("\n")) if (!k.isEmpty()) keep.add(k.startsWith("@") ? "f:" + k.substring(1) : "a:" + k);
        if (pos.keySet().retainAll(keep)) savePos();
        requestLayout(); invalidate();
    }

    private El el(String key, int type, Item item, int widgetId) {
        El e = find(key);
        if (e == null) {
            e = new El(); e.key = key; e.type = type; e.widgetId = widgetId;
            switch (type) {
                case CLOCK: e.view = new ClockView(act); break;
                case MUSIC: e.view = new MusicView(act); break;
                case APP: e.view = new AppView(act, e); break;
                default:
                    e.view = widgets.view(widgetId);
                    if (e.view == null) return null;
            }
            int[] p = pos.get(key);
            if (p != null) { e.x = p[0]; e.y = p[1]; e.w = p[2]; e.h = p[3]; }
            addView(e.view);
        }
        if (item != null) { e.item = item; e.view.invalidate(); }
        return e;
    }

    // ---- remembered places ---------------------------------------------------------------------------

    private void loadPos() {
        pos.clear();
        for (String line : prefs.getString("homePos", "").split("\n")) {
            int t = line.lastIndexOf('\t');
            if (t <= 0) continue;
            String[] n = line.substring(t + 1).split(",");
            if (n.length != 4) continue;
            try { pos.put(line.substring(0, t), new int[]{Integer.parseInt(n[0]), Integer.parseInt(n[1]), Integer.parseInt(n[2]), Integer.parseInt(n[3])}); }
            catch (NumberFormatException ignored) { }
        }
    }

    private void savePos() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, int[]> e : pos.entrySet()) {
            int[] p = e.getValue();
            if (b.length() > 0) b.append('\n');
            b.append(e.getKey()).append('\t').append(p[0]).append(',').append(p[1]).append(',').append(p[2]).append(',').append(p[3]);
        }
        prefs.edit().putString("homePos", b.toString()).putInt("homeCols", cols).apply();
    }

    private void remember(El e) { pos.put(e.key, new int[]{e.x, e.y, e.w, e.h}); savePos(); }

    // ---- the grid ----------------------------------------------------------------------------------------

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        setMeasuredDimension(w, h);
        if (h <= w || w == 0) return;   // landscape: the home screen isn't shown
        // about four app shortcuts per 360dp of width; every shortcut is 4 × 4 cells
        int c = 4 * Math.max(4, Math.round(w / dp / 90f));
        if (c != cols) {
            int old = cols == 0 ? prefs.getInt("homeCols", c) : cols;
            cols = c;
            if (old != c && old > 0) rescale(old);
        }
        cell = w / (float) cols;
        rows = Math.max(8, (int) (h / cell));
        placeNew();
        for (El e : els) {
            int[] r = shown(e);
            e.view.measure(MeasureSpec.makeMeasureSpec(Math.round(r[2] * cell), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(Math.round(r[3] * cell), MeasureSpec.EXACTLY));
        }
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        if (cols == 0 || getHeight() <= getWidth()) return;
        for (El e : els) {
            int[] s = shown(e);
            int x = Math.round(s[0] * cell), y = Math.round(s[1] * cell);
            e.view.layout(x, y, x + e.view.getMeasuredWidth(), y + e.view.getMeasuredHeight());
        }
    }

    /** Where a piece is drawn: its saved place, pulled back on screen if the screen got shorter. */
    private int[] shown(El e) {
        int w = Math.max(1, Math.min(e.w, cols)), h = Math.max(1, Math.min(e.h, rows));
        return new int[]{Math.max(0, Math.min(e.x, cols - w)), Math.max(0, Math.min(e.y, rows - h)), w, h};
    }

    /** The screen's width in cells changed (another display size): keep everything in proportion. */
    private void rescale(int old) {
        float f = cols / (float) old;
        for (int[] p : pos.values()) { p[0] = Math.round(p[0] * f); p[1] = Math.round(p[1] * f); p[2] = Math.max(MIN, Math.round(p[2] * f)); p[3] = Math.max(MIN, Math.round(p[3] * f)); }
        for (El e : els) { int[] p = pos.get(e.key); if (p != null) { e.x = p[0]; e.y = p[1]; e.w = p[2]; e.h = p[3]; } }
        savePos();
    }

    private boolean free(int x, int y, int w, int h, El except) {
        if (x < 0 || y < 0 || x + w > cols || y + h > rows) return false;
        for (El o : els) {
            if (o == except || !o.placed()) continue;
            if (x < o.x + o.w && o.x < x + w && y < o.y + o.h && o.y < y + h) return false;
        }
        return true;
    }

    /** Gives every new piece a size and the first free spot. */
    private void placeNew() {
        boolean any = false, full = false;
        for (El e : els) {
            if (e.placed()) continue;
            any = true;
            int minY = 0; boolean centre = false;
            switch (e.type) {
                case CLOCK: e.w = Math.min(cols, 14); e.h = 7; centre = true; minY = firstRun ? 1 : 0; break;
                case MUSIC: e.w = Math.min(cols, 14); e.h = 5; centre = true; break;
                case APP:
                    e.w = 4; e.h = 4;
                    // shortcuts start under the clock and music controls, not beside them
                    for (El o : els) if (o.placed() && o.type != APP && o.type != WIDGET) minY = Math.max(minY, o.y + o.h);
                    break;
                default: {
                    AppWidgetProviderInfo info = widgets.info(e.widgetId);
                    int old = prefs.getInt("wh_" + e.widgetId, -1);   // height from before the home screen became a free layout
                    float hPx = old > 0 ? old * dp : info != null ? info.minHeight : 4 * cell;
                    e.w = old > 0 || info == null ? cols : Math.max(4, Math.min(cols, (int) Math.ceil(info.minWidth / cell)));
                    e.h = Math.max(MIN, Math.min(rows, (int) Math.ceil(hPx / cell)));
                    centre = true;
                }
            }
            // the first layout keeps the old order: clock, music controls, widgets, then the shortcuts
            if (firstRun && e.type != CLOCK) for (El o : els) if (o.placed()) minY = Math.max(minY, o.y + o.h);
            e.h = Math.min(e.h, rows);
            if (!spot(e, minY, centre) && !spot(e, 0, centre)) { e.x = 0; e.y = Math.max(0, rows - e.h); full = true; }
            pos.put(e.key, new int[]{e.x, e.y, e.w, e.h});
            if (e.type == WIDGET) sized(e);
        }
        if (any) { firstRun = false; savePos(); }
        if (full && show) act.toast("The home screen is full: drag or resize things to make room");
    }

    private boolean spot(El e, int minY, boolean centre) {
        int cx = (cols - e.w) / 2;
        for (int y = minY; y + e.h <= rows; y++) {
            if (centre && free(cx, y, e.w, e.h, e)) { e.x = cx; e.y = y; return true; }
            for (int x = 0; x + e.w <= cols; x++) if (free(x, y, e.w, e.h, e)) { e.x = x; e.y = y; return true; }
        }
        return false;
    }

    private void sized(El e) {
        if (e.type == WIDGET) widgets.resized(e.view, Math.round(e.w * cell / dp), Math.round(e.h * cell / dp));
    }

    // ---- touch: tap, long-press, drag, resize ---------------------------------------------------------

    private El sel;                 // the picked piece (shows handles and buttons)
    private El target;              // the piece under the finger at touch-down
    private float downX, downY, lastX, lastY;
    private boolean moved, longFired, dragging, resizing, forwarding, justDeselected, wasPicked;
    private int chip = -1, hx, hy;
    private int sx, sy, sw, sh;     // the piece's place when a drag or resize began
    private int gx, gy; private boolean valid; private El intoFolder;

    private final Runnable longPress = this::longPressed;
    private void longPressed() {
        longFired = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        cancelChildren();
        if (target == null) { if (xmb.onHomeLongPress != null) xmb.onHomeLongPress.run(); return; }
        select(target);
        startDrag();
    }

    private El elAt(float x, float y) {
        for (int i = getChildCount() - 1; i >= 0; i--) {
            View v = getChildAt(i);
            if (x >= v.getLeft() && x < v.getRight() && y >= v.getTop() && y < v.getBottom())
                for (El e : els) if (e.view == v) return e;
        }
        return null;
    }

    private void select(El e) {
        if (sel == e) return;
        sel = e;
        if (e != null) e.view.bringToFront();
        invalidate();
    }

    private void startDrag() {
        dragging = true; valid = true; intoFolder = null;
        sx = sel.x; sy = sel.y; sw = sel.w; sh = sel.h; gx = sx; gy = sy;
        invalidate();
    }

    private void cancelChildren() {
        if (!forwarding) return;
        forwarding = false;
        MotionEvent c = MotionEvent.obtain(android.os.SystemClock.uptimeMillis(), android.os.SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, lastX, lastY, 0);
        super.dispatchTouchEvent(c);
        c.recycle();
    }

    private void cancelGesture() {
        removeCallbacks(longPress);
        if (dragging && sel != null) { sel.view.setTranslationX(0); sel.view.setTranslationY(0); }
        if (resizing && sel != null) { sel.x = sx; sel.y = sy; sel.w = sw; sel.h = sh; requestLayout(); }
        dragging = resizing = false; intoFolder = null; chip = -1;
        setPressed(target, false); target = null;
        invalidate();
    }

    private void setPressed(El e, boolean on) {
        if (e != null && e.view instanceof AppView) { ((AppView) e.view).down = on; e.view.invalidate(); }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        lastX = x; lastY = y;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                cancelGesture();
                downX = x; downY = y;
                moved = longFired = justDeselected = false; hx = hy = 0;
                wasPicked = sel != null;
                if (sel != null) {
                    chip = chipAt(x, y);
                    if (chip < 0 && handleAt(x, y)) { resizing = true; valid = true; sx = sel.x; sy = sel.y; sw = sel.w; sh = sel.h; }
                    else if (chip < 0 && elAt(x, y) != sel) { select(null); justDeselected = true; }
                }
                target = sel != null ? sel : elAt(x, y);
                forwarding = sel == null && !justDeselected && target != null && target.type == WIDGET;
                if (sel == null && !justDeselected) { postDelayed(longPress, ViewConfiguration.getLongPressTimeout()); setPressed(target, true); }
                if (forwarding) super.dispatchTouchEvent(e);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (resizing) { resizeTo(x, y); return true; }
                if (!moved && (Math.abs(x - downX) > slop || Math.abs(y - downY) > slop)) {
                    moved = true;
                    removeCallbacks(longPress);
                    setPressed(target, false);
                    // a picked piece can be dragged straight away
                    if (!dragging && sel != null && chip < 0 && !justDeselected) startDrag();
                }
                if (dragging) { dragTo(x, y); return true; }
                if (forwarding) super.dispatchTouchEvent(e);
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                if (forwarding) super.dispatchTouchEvent(e);
                forwarding = false;
                cancelGesture();
                return true;
            case MotionEvent.ACTION_UP: {
                removeCallbacks(longPress);
                El t = target;
                setPressed(t, false);
                if (forwarding) { super.dispatchTouchEvent(e); forwarding = false; }
                if (resizing) { endResize(); }
                else if (dragging) { endDrag(); }
                else if (longFired || justDeselected || wasPicked && chip < 0) { /* the menu opened, or the tap only put a piece down */ }
                else if (chip >= 0) { if (chipAt(x, y) == chip) pressChip(chip); }
                else if (moved) {
                    float dx = x - downX, dy = y - downY;
                    if ((t == null || t.type != WIDGET) && dy > 70 * dp && dy > Math.abs(dx) * 2 && xmb.onSwipeDown != null) xmb.onSwipeDown.run();
                }
                else if (t != null) tap(t, x, y);
                chip = -1; target = null;
                return true;
            }
        }
        return true;
    }

    private void tap(El t, float x, float y) {
        if (t.type == APP && t.item != null && t.item.onA != null) { Sounds.ok(); t.item.onA.run(); }
        else if (t.type == MUSIC) ((MusicView) t.view).tap(x - t.view.getLeft());
    }

    // ---- dragging -----------------------------------------------------------------------------------------

    private void dragTo(float x, float y) {
        float dx = x - downX, dy = y - downY;
        sel.view.setTranslationX(dx); sel.view.setTranslationY(dy);
        gx = Math.max(0, Math.min(cols - sw, Math.round(sx + dx / cell)));
        gy = Math.max(0, Math.min(rows - sh, Math.round(sy + dy / cell)));
        valid = free(gx, gy, sw, sh, sel);
        // an app held over a folder goes into it
        intoFolder = null;
        if (sel.key.startsWith("a:")) {
            for (El o : els) {
                if (o == sel || !o.key.startsWith("f:")) continue;
                View v = o.view;
                if (x >= v.getLeft() && x < v.getRight() && y >= v.getTop() && y < v.getBottom()) { intoFolder = o; break; }
            }
        }
        invalidate();
    }

    private void endDrag() {
        dragging = false;
        El e = sel, folder = intoFolder; intoFolder = null;
        e.view.setTranslationX(0); e.view.setTranslationY(0);
        if (moved) {
            if (folder != null) {
                select(null);
                act.homeIntoFolder(e.key.substring(2), folder.key.substring(2));
                return;
            }
            if (valid) { e.x = gx; e.y = gy; remember(e); requestLayout(); }
            else act.toast("No room there");
        }
        invalidate();
    }

    // ---- resizing -----------------------------------------------------------------------------------------

    private RectF rectOf(El e) {
        View v = e.view;
        return new RectF(v.getLeft() + v.getTranslationX(), v.getTop() + v.getTranslationY(), v.getRight() + v.getTranslationX(), v.getBottom() + v.getTranslationY());
    }

    /** True when the point is on one of the picked piece's eight handles; remembers which one in hx, hy. */
    private boolean handleAt(float x, float y) {
        RectF r = rectOf(sel);
        float best = 24 * dp; boolean hit = false;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            if (i == 0 && j == 0) continue;
            float px = i < 0 ? r.left : i > 0 ? r.right : r.centerX(), py = j < 0 ? r.top : j > 0 ? r.bottom : r.centerY();
            float d = (float) Math.hypot(x - px, y - py);
            if (d < best) { best = d; hx = i; hy = j; hit = true; }
        }
        return hit;
    }

    private void resizeTo(float x, float y) {
        int dx = Math.round((x - downX) / cell), dy = Math.round((y - downY) / cell);
        int l = sx, r = sx + sw, t = sy, b = sy + sh;
        if (hx < 0) l = Math.max(0, Math.min(r - MIN, l + dx));
        if (hx > 0) r = Math.max(l + MIN, Math.min(cols, r + dx));
        if (hy < 0) t = Math.max(0, Math.min(b - MIN, t + dy));
        if (hy > 0) b = Math.max(t + MIN, Math.min(rows, b + dy));
        if (l == sel.x && t == sel.y && r - l == sel.w && b - t == sel.h) return;
        sel.x = l; sel.y = t; sel.w = r - l; sel.h = b - t;
        valid = free(l, t, sel.w, sel.h, sel);
        requestLayout(); invalidate();
    }

    private void endResize() {
        resizing = false;
        if (!valid) { sel.x = sx; sel.y = sy; sel.w = sw; sel.h = sh; act.toast("No room to make it that big"); }
        else { remember(sel); sized(sel); }
        requestLayout(); invalidate();
    }

    // ---- the picked piece's buttons ------------------------------------------------------------------

    private final List<String> chipLabels = new ArrayList<>();
    private final List<RectF> chipRects = new ArrayList<>();

    private void layoutChips() {
        chipLabels.clear(); chipRects.clear();
        if (sel == null || dragging || resizing) return;
        boolean folder = sel.key.startsWith("f:");
        if (!folder && !sel.key.equals("monitor")) chipLabels.add("Remove");
        if (sel.type == APP && sel.item != null && sel.item.onOptions != null) chipLabels.add("More");
        if (sel.type == WIDGET && widgets.configurable(sel.widgetId)) chipLabels.add("Settings");
        if (chipLabels.isEmpty()) return;
        text.setTextSize(14 * dp); text.setTypeface(Typeface.DEFAULT_BOLD);
        float h = 38 * dp, gap = 8 * dp, total = -gap;
        float[] ws = new float[chipLabels.size()];
        for (int i = 0; i < ws.length; i++) { ws[i] = text.measureText(chipLabels.get(i)) + 28 * dp; total += ws[i] + gap; }
        RectF r = rectOf(sel);
        float x = Math.max(4 * dp, Math.min(getWidth() - total - 4 * dp, r.centerX() - total / 2));
        float y = r.top - h - 16 * dp;
        if (y < 0) y = r.bottom + 16 * dp;
        if (y + h > getHeight()) y = Math.max(0, r.top + 16 * dp);
        for (float w : ws) { chipRects.add(new RectF(x, y, x + w, y + h)); x += w + gap; }
    }

    private int chipAt(float x, float y) {
        layoutChips();
        for (int i = 0; i < chipRects.size(); i++) if (chipRects.get(i).contains(x, y)) return i;
        return -1;
    }

    private void pressChip(int i) {
        if (sel == null || i >= chipLabels.size()) return;
        El e = sel; String what = chipLabels.get(i);
        Sounds.ok();
        select(null);
        if (what.equals("More")) e.item.onOptions.run();
        else if (what.equals("Settings")) widgets.reconfigure(e.widgetId);
        else if (e.type == CLOCK) setClock(false);
        else if (e.type == MUSIC) setMusic(false);
        else if (e.type == WIDGET) widgets.remove(e.widgetId);
        else act.homeRemove(e.key.substring(2));
    }

    // ---- drawing the edit marks ----------------------------------------------------------------------

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    @Override protected void dispatchDraw(Canvas c) {
        if (els.isEmpty()) {
            text.setTypeface(Typeface.DEFAULT); text.setColor(0x99FFFFFF); text.setTextSize(13 * dp); text.setTextAlign(Paint.Align.CENTER);
            c.drawText("Long-press here to add apps, folders or widgets", getWidth() / 2f, getHeight() * 0.4f, text);
        }
        if (dragging && moved) {
            // where it will land
            RectF g = new RectF(gx * cell, gy * cell, (gx + sw) * cell, (gy + sh) * cell);
            g.inset(3 * dp, 3 * dp);
            if (intoFolder != null) { g = rectOf(intoFolder); p.setStyle(Paint.Style.FILL); p.setColor(0x55FFFFFF); c.drawRoundRect(g, 14 * dp, 14 * dp, p); }
            else {
                p.setStyle(Paint.Style.FILL); p.setColor(valid ? 0x22FFFFFF : 0x33FF5252); c.drawRoundRect(g, 14 * dp, 14 * dp, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * dp); p.setColor(valid ? 0xAAFFFFFF : 0xFFFF5252); c.drawRoundRect(g, 14 * dp, 14 * dp, p);
            }
        }
        super.dispatchDraw(c);
        if (sel == null) return;
        RectF r = rectOf(sel);
        boolean bad = (resizing || (dragging && moved)) && !valid && intoFolder == null;
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * dp); p.setColor(bad ? 0xFFFF5252 : Color.WHITE);
        c.drawRoundRect(r, 10 * dp, 10 * dp, p);
        if (!dragging) {
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                if (i == 0 && j == 0) continue;
                float px = i < 0 ? r.left : i > 0 ? r.right : r.centerX(), py = j < 0 ? r.top : j > 0 ? r.bottom : r.centerY();
                p.setStyle(Paint.Style.FILL); p.setColor(0x66000000); c.drawCircle(px, py, 8.5f * dp, p);
                p.setColor(bad ? 0xFFFF5252 : Color.WHITE); c.drawCircle(px, py, 7 * dp, p);
            }
        }
        layoutChips();
        text.setTextSize(14 * dp); text.setTypeface(Typeface.DEFAULT_BOLD); text.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < chipRects.size(); i++) {
            RectF k = chipRects.get(i);
            p.setStyle(Paint.Style.FILL); p.setColor(i == chip ? 0xFF555555 : 0xF0202020); c.drawRoundRect(k, k.height() / 2, k.height() / 2, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1 * dp); p.setColor(0x66FFFFFF); c.drawRoundRect(k, k.height() / 2, k.height() / 2, p);
            text.setColor(Color.WHITE);
            c.drawText(chipLabels.get(i), k.centerX(), k.centerY() + 5 * dp, text);
        }
    }

    // ---- the pieces PocketBar draws itself ------------------------------------------------------------

    /** The clock: the time, with the date under it when there's room. Fills whatever size it is given. */
    private final class ClockView extends View {
        private final Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final SimpleDateFormat time = new SimpleDateFormat("h:mm", Locale.getDefault());
        private final SimpleDateFormat date = new SimpleDateFormat("EEEE, MMMM d", Locale.getDefault());
        ClockView(Context c) {
            super(c);
            t.setColor(Color.WHITE); t.setTextAlign(Paint.Align.CENTER);
            t.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        }
        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            Date now = new Date();
            String a = time.format(now), b = date.format(now);
            boolean withDate = h >= 70 * dp;
            float ts = h * (withDate ? 0.6f : 0.8f);
            t.setTextSize(ts);
            float tw = t.measureText(a);
            if (tw > w * 0.94f) ts *= w * 0.94f / tw;
            float ds = ts * 0.26f;
            if (withDate) { t.setTextSize(ds); float dw = t.measureText(b); if (dw > w * 0.94f) ds *= w * 0.94f / dw; }
            float block = ts * 0.8f + (withDate ? ds * 1.7f : 0), top = (h - block) / 2;
            t.setShadowLayer(Math.max(2, ts * 0.06f), 0, 0, 0x66000000);
            t.setTextSize(ts); t.setAlpha(245);
            c.drawText(a, w / 2f, top + ts * 0.76f, t);
            if (withDate) { t.setTextSize(ds); t.setAlpha(225); c.drawText(b, w / 2f, top + ts * 0.8f + ds * 1.35f, t); }
            postInvalidateDelayed(1000 - System.currentTimeMillis() % 1000 + 20);
        }
    }

    /** Previous / play-pause / next, with the song's name above when there's room. */
    private final class MusicView extends View {
        private final Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint t = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        MusicView(Context c) { super(c); t.setColor(Color.WHITE); t.setTextAlign(Paint.Align.CENTER); }

        private MusicService music() { MusicService m = MusicService.instance; return m != null && m.hasQueue() ? m : null; }

        void tap(float x) {
            MusicService m = music();
            if (m == null) { act.toast("Pick a folder in Music to start"); return; }
            float k = x / getWidth();
            if (k < 0.36f) m.prev(); else if (k > 0.64f) m.next(); else m.toggle();
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            Sounds.ok(); invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            MusicService m = music();
            int dim = m == null ? 90 : 255;
            boolean title = h >= 84 * dp;
            float th = title ? Math.max(13 * dp, Math.min(18 * dp, h * 0.16f)) : 0;
            float top = title ? th * 1.9f : 0, room = h - top;
            if (title) {
                t.setTextSize(th); t.setAlpha(m == null ? 130 : 215);
                String s = m == null ? "Nothing playing" : (m.isPlaying() ? "♪ " : "Paused · ") + m.title();
                c.drawText(TextUtils.ellipsize(s, t, w * 0.92f, TextUtils.TruncateAt.END).toString(), w / 2f, th * 1.3f, t);
            }
            float r0 = Math.min(room * 0.44f, w * 0.13f), y = top + room / 2f;
            for (int k = -1; k <= 1; k++) {
                float x = w / 2f + k * w * 0.3f, r = k == 0 ? r0 : r0 * 0.78f;
                q.setStyle(Paint.Style.FILL); q.setColor(k == 0 ? 0x40FFFFFF : 0x26FFFFFF); q.setAlpha(q.getAlpha() * dim / 255); c.drawCircle(x, y, r, q);
                q.setStyle(Paint.Style.STROKE); q.setStrokeWidth(1.5f * dp); q.setColor(0x80FFFFFF); q.setAlpha(q.getAlpha() * dim / 255); c.drawCircle(x, y, r, q);
                q.setStyle(Paint.Style.FILL); q.setColor(Color.WHITE); q.setAlpha(dim);
                float s = r * 0.42f;
                if (k == 0) {
                    if (m != null && m.isPlaying()) { c.drawRect(x - s * 0.8f, y - s, x - s * 0.25f, y + s, q); c.drawRect(x + s * 0.25f, y - s, x + s * 0.8f, y + s, q); }
                    else { path.reset(); path.moveTo(x - s * 0.6f, y - s); path.lineTo(x + s, y); path.lineTo(x - s * 0.6f, y + s); path.close(); c.drawPath(path, q); }
                } else {
                    float d = k;   // -1 = previous (points left), 1 = next (points right)
                    path.reset(); path.moveTo(x - d * s * 0.7f, y - s); path.lineTo(x + d * s * 0.5f, y); path.lineTo(x - d * s * 0.7f, y + s); path.close(); c.drawPath(path, q);
                    c.drawRect(Math.min(x + d * s * 0.5f, x + d * s * 0.8f), y - s, Math.max(x + d * s * 0.5f, x + d * s * 0.8f), y + s, q);
                }
            }
        }
    }

    /** An app shortcut or a folder: its icon with the name under it, scaled to its size. */
    private final class AppView extends View {
        private final El el;
        private final Paint q = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final TextPaint t = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        boolean down;
        AppView(Context c, El el) {
            super(c); this.el = el;
            t.setColor(Color.WHITE); t.setTextAlign(Paint.Align.CENTER);
        }
        @Override protected void onDraw(Canvas c) {
            Item it = el.item;
            if (it == null) return;
            int w = getWidth(), h = getHeight();
            if (down) { q.setColor(0x44FFFFFF); c.drawRoundRect(new RectF(3 * dp, 3 * dp, w - 3 * dp, h - 3 * dp), 12 * dp, 12 * dp, q); }
            boolean label = h >= 64 * dp;
            float ls = Math.max(11.5f * dp, Math.min(16 * dp, h * 0.13f)), lh = label ? ls * 1.9f : 0;
            float side = Math.max(8 * dp, Math.min(w - 16 * dp, h - lh - 12 * dp)), s = side / 2;
            float ix = w / 2f, iy = (h - lh) / 2f + (label ? 3 * dp : 0);
            Bitmap b = it.icon;
            if (b != null) {
                float sc = Math.min(side / b.getWidth(), side / b.getHeight()), bw = b.getWidth() * sc / 2, bh = b.getHeight() * sc / 2;
                q.setAlpha(255); c.drawBitmap(b, null, new RectF(ix - bw, iy - bh, ix + bw, iy + bh), q);
            } else {
                q.setColor(0x33FFFFFF); c.drawRoundRect(new RectF(ix - s, iy - s, ix + s, iy + s), s * 0.45f, s * 0.45f, q);
                xmb.drawGlyph(c, it.glyph >= 0 ? it.glyph : XmbView.G_FOLDER, ix, iy, s * 1.2f, 255);
            }
            if (label) {
                t.setTextSize(ls); t.setAlpha(235); t.setShadowLayer(4 * dp, 0, 0, 0xAA000000);
                c.drawText(TextUtils.ellipsize(it.title, t, w - 6 * dp, TextUtils.TruncateAt.END).toString(), ix, h - lh * 0.32f, t);
            }
        }
    }
}

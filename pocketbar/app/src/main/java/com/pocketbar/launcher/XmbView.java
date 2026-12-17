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
import android.view.HapticFeedbackConstants;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.OverScroller;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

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
        public boolean grid;                  // portrait: show as an icon grid (All apps)
        public float scroll;                  // portrait: remembered scroll position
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
    /** Lighter wave for slower devices: about half the frames and a coarser line. */
    public boolean waveLite = false;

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
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        minFling = ViewConfiguration.get(c).getScaledMinimumFlingVelocity() * 2f;
        scroller = new OverScroller(c);
    }

    // ---- portrait (phone-style) mode ----------------------------------------------------------

    /** Portrait tabs: panel tabs (Photos, Music, Videos, Games) show a list; the rest just launch something. */
    public interface TabHandler { boolean isPanel(int i); void open(int i); }
    public TabHandler tabs;
    public boolean portraitAllowed = true;
    public boolean panelOpen;
    /** Swipe down on an empty spot (MainActivity shows Android's bars, then quick settings). */
    public Runnable onSwipeDown;
    /** Portrait home screen shortcuts (apps and folders), and the long-press-on-empty-space action. */
    public Supplier<List<Item>> homeSource;
    public List<Item> home = new ArrayList<>();
    public Runnable onHomeLongPress;
    private int homeIdx = -1;

    /** Show a list in the portrait panel under one tab (used by home folders and the app picker). */
    public void openPanel(int catIdx, Level l) {
        closeMenu();
        cat = catIdx; Category c = cats.get(catIdx);
        while (c.stack.size() > 1) c.stack.remove(c.stack.size() - 1);
        push(l); panelOpen = true; invalidate();
    }
    /** Show a category's own top list in the portrait panel (e.g. PocketBar's Settings). */
    public void showPanel(int catIdx) {
        closeMenu(); cat = catIdx; Category c = cats.get(catIdx);
        while (c.stack.size() > 1) c.stack.remove(c.stack.size() - 1);
        c.top().scroll = 0; panelOpen = true; invalidate();
    }
    public void closePanel() {
        Category c = current();
        while (c.stack.size() > 1) c.stack.remove(c.stack.size() - 1);
        panelOpen = false; invalidate();
    }
    private boolean wasPortrait;

    public boolean portrait() { return portraitAllowed && getHeight() > getWidth(); }

    /** Open (or launch) a bottom tab. */
    public void tab(int i) {
        if (i < 0 || i >= cats.size()) return;
        closeMenu();
        cat = i; Sounds.ok();
        Category c = cats.get(i);
        while (c.stack.size() > 1) c.stack.remove(c.stack.size() - 1);
        if (tabs != null && tabs.isPanel(i)) { panelOpen = true; c.top().scroll = 0; tabs.open(i); }
        else { panelOpen = false; if (tabs != null) tabs.open(i); }
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        boolean p = portrait();
        if (p != wasPortrait) {   // switching layouts: start every category from its top list
            for (Category c : cats) while (c.stack.size() > 1) c.stack.remove(c.stack.size() - 1);
            panelOpen = false; menuLabels = null; menuActions = null; wasPortrait = p;
        }
    }

    private float u() { return Math.min(getWidth(), getHeight()); }
    /** Room taken by Android's status bar (top) and nav buttons (bottom), so nothing hides under them. */
    private float insTop() { if (Compat.SDK < 23) return 0; android.view.WindowInsets i = getRootWindowInsets(); return i == null ? 0 : i.getStableInsetTop(); }
    private float insBottom() { if (Compat.SDK < 23) return 0; android.view.WindowInsets i = getRootWindowInsets(); return i == null ? 0 : i.getStableInsetBottom(); }
    private float tabTop() { return getHeight() - insBottom() - tabH(); }
    private float tabH() { return 72 * dp; }
    private float listTop() { return insTop() + u() * 0.12f + 52 * dp; }
    private float listBottom() { return tabTop(); }
    private int cols() { return Math.max(3, (int) (getWidth() / (96 * dp))); }
    private float rowH() { return level().grid ? 104 * dp : 64 * dp; }
    private float contentH() {
        Level l = level(); int n = l.items.size();
        return l.grid ? (float) Math.ceil(n / (double) cols()) * rowH() : n * rowH();
    }
    private float maxScroll() { return Math.max(0, contentH() - (listBottom() - listTop())); }

    private void ensureVisible() {
        Level l = level(); float r = rowH();
        int row = l.grid ? l.sel / cols() : l.sel;
        float top = row * r, view = listBottom() - listTop();
        if (top < l.scroll) l.scroll = top;
        else if (top + r > l.scroll + view) l.scroll = top + r - view;
        l.scroll = Math.max(0, Math.min(maxScroll(), l.scroll));
    }

    /** Where the widget stack starts on the portrait home screen (right under the clock / music controls). */
    private float widgetTop() { return insTop() + getHeight() * 0.26f + getWidth() * (music() != null ? 0.42f : 0.24f); }
    /** Height the widget stack takes; the app shortcuts start below it. */
    public float widgetsH;
    /** Tells MainActivity where (and whether) to show the home screen widgets: show, top, room left above the tab bar. */
    public interface WidgetArea { void place(boolean show, int top, int bottomGap); }
    public WidgetArea widgetArea;
    private boolean lastShow; private int lastTop = -1, lastGap = -1;
    private void placeWidgets(boolean show) {
        int top = (int) widgetTop(), gap = (int) (getHeight() - tabTop());
        if (show == lastShow && (!show || (top == lastTop && gap == lastGap))) return;
        lastShow = show; lastTop = top; lastGap = gap;
        if (widgetArea != null) post(() -> widgetArea.place(show, top, gap));
    }
    private float homeTop() { return widgetTop() + (widgetsH > 0 ? widgetsH + 8 * dp : 0); }
    private float homeCell() { return 104 * dp; }
    /** Index of the home shortcut under a point, or -1 (empty space). */
    private int homeAt(float x, float y) {
        if (y < homeTop() || y > tabTop()) return -1;
        int cols = cols();
        int i = (int) ((y - homeTop()) / homeCell()) * cols + (int) (x / (getWidth() / (float) cols));
        return i >= 0 && i < home.size() ? i : -1;
    }
    private boolean onMusicControls(float y) { return music() != null && ctrlY > 0 && Math.abs(y - ctrlY) < 44 * dp; }

    /** Index of the item under a touch point inside the panel, or -1. */
    private int itemAt(float x, float y) {
        if (y < listTop() || y > listBottom()) return -1;
        Level l = level(); float r = rowH();
        int row = (int) ((y - listTop() + l.scroll) / r);
        int i = l.grid ? row * cols() + (int) (x / (getWidth() / (float) cols())) : row;
        return i >= 0 && i < l.items.size() ? i : -1;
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
        if (portrait()) { portraitSide(-1); return; }
        if (current().stack.size() > 1) { back(); return; }
        if (cat > 0) { cat--; Sounds.tick(); }
        invalidate();
    }

    public void right() {
        if (menuOpen()) return;
        if (portrait()) { portraitSide(1); return; }
        if (current().stack.size() > 1) return;
        if (cat < cats.size() - 1) { cat++; Sounds.tick(); }
        invalidate();
    }

    public void up() { move(portrait() && panelOpen && level().grid && !menuOpen() ? -cols() : -1); }
    public void down() { move(portrait() && panelOpen && level().grid && !menuOpen() ? cols() : 1); }

    /** Portrait left/right: walk an icon grid, otherwise move along the tab bar. */
    private void portraitSide(int d) {
        if (panelOpen && level().grid) { move(d); return; }
        int n = Math.max(0, Math.min(cats.size() - 1, cat + d));
        if (n == cat) return;
        Sounds.tick();
        if (panelOpen && tabs != null && tabs.isPanel(n)) tab(n);   // list tabs follow along
        else { cat = n; panelOpen = false; invalidate(); }         // launch tabs wait for A
    }

    public void move(int d) {
        if (menuOpen()) {
            menuSel = Math.max(0, Math.min(menuLabels.size() - 1, menuSel + d));
        } else {
            Level l = level();
            int n = Math.max(0, Math.min(l.items.size() - 1, l.sel + d));
            if (n != l.sel) Sounds.tick();
            l.sel = n;
            if (portrait()) ensureVisible();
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
        if (portrait() && !panelOpen) { tab(cat); return; }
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
        if (portrait() && panelOpen) { panelOpen = false; Sounds.back(); invalidate(); return true; }
        return false;
    }

    public void options() {
        if (menuOpen()) { closeMenu(); return; }
        if (portrait() && !panelOpen) return;
        Item it = selected();
        if (it == null) return;
        if (it.onOptions != null) it.onOptions.run();
        else if (it.onA != null) { // every item gets a menu, even if it's just Open
            List<String> l = new ArrayList<>(); List<Runnable> a = new ArrayList<>();
            l.add("Open"); a.add(it.onA); l.add("Close"); a.add(null);
            openMenu(l, a);
        }
    }

    public void push(Level l) { l.scroll = 0; current().stack.add(l); invalidate(); }

    /** Re-run the current list's rebuild (if any), keeping the selection where possible. */
    public void refresh() {
        for (Category c : cats) for (Level l : c.stack) if (l.rebuild != null) l.items = l.rebuild.get();
        if (homeSource != null) home = homeSource.get();
        invalidate();
    }

    public void openMenu(List<String> labels, List<Runnable> actions) {
        menuLabels = labels; menuActions = actions; menuSel = 0; shownLabels = labels;
        Sounds.ok(); invalidate();
    }

    public void closeMenu() { menuLabels = null; menuActions = null; invalidate(); }

    // ---- touch ---------------------------------------------------------------------------
    //
    // Landscape: drag up/down scrolls the list smoothly (with fling), swipe sideways changes
    // category (or backs out of a folder), one tap opens an item, long press = options.
    // Portrait: a normal scrolling list/grid above a bottom tab bar.

    private final float slop, minFling;
    private final OverScroller scroller;
    private VelocityTracker vt;
    private float downX, downY, lastY, dragAcc; private boolean moved, horizontal, longFired, emptyStart;
    private int pressIdx = -1;
    private final Runnable longPress = () -> {
        longFired = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (portrait()) {
            if (pressIdx >= 0) { level().sel = pressIdx; options(); }
            else if (!panelOpen && homeIdx >= 0) { Item it = home.get(homeIdx); if (it.onOptions != null) it.onOptions.run(); }
            else if (!panelOpen && onHomeLongPress != null) onHomeLongPress.run();
        } else {
            int i = landscapeItemAt(downY);
            if (i >= 0) level().sel = i;
            options();
        }
    };

    // landscape fling: keeps stepping items with a decaying speed
    private float flingV, flingAcc; private long flingT;
    private final Runnable flingStep = new Runnable() {
        @Override public void run() {
            long now = System.currentTimeMillis();
            float dt = Math.min(0.05f, (now - flingT) / 1000f); flingT = now;
            flingAcc += flingV * dt;
            flingV *= (float) Math.pow(0.04, dt);          // strong friction: ~1s glide
            while (flingAcc >= 1) { flingAcc -= 1; stepQuiet(1); }
            while (flingAcc <= -1) { flingAcc += 1; stepQuiet(-1); }
            if (Math.abs(flingV) > 2f) postOnAnimation(this);
        }
    };
    private void stopFling() { removeCallbacks(flingStep); flingV = 0; flingAcc = 0; }
    /** Moves the selection without a tick for every row (a fling would sound like a rattle). */
    private void stepQuiet(int d) {
        Level l = level(); int n = Math.max(0, Math.min(l.items.size() - 1, l.sel + d));
        if (n == l.sel) { flingV = 0; return; }
        l.sel = n; invalidate();
    }

    private int landscapeItemAt(float y) {
        Level l = level(); float step = getHeight() * 0.11f;
        int best = -1; float bd = step * 0.55f;
        for (int i = 0; i < l.items.size(); i++) {
            float d = Math.abs(y - itemY(i, l.sel));
            if (d < bd) { bd = d; best = i; }
        }
        return best;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (vt == null) vt = VelocityTracker.obtain();
        vt.addMovement(e);
        boolean r = portrait() ? portraitTouch(e) : landscapeTouch(e);
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) { vt.recycle(); vt = null; }
        return r;
    }

    private boolean landscapeTouch(MotionEvent e) {
        float step = getHeight() * 0.11f;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                stopFling();
                downX = e.getX(); downY = lastY = e.getY(); dragAcc = 0; moved = horizontal = longFired = false;
                emptyStart = !menuOpen() && e.getY() < catY() - getHeight() * 0.09f;   // strip above the category icons
                if (!menuOpen()) postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (!moved && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                    moved = true; horizontal = Math.abs(dx) > Math.abs(dy); removeCallbacks(longPress);
                }
                if (moved && !horizontal && !longFired && !emptyStart) {
                    // follow the finger: one item per ~half a row of travel
                    dragAcc += lastY - e.getY(); lastY = e.getY();
                    float unit = step * 0.55f;
                    while (dragAcc > unit) { dragAcc -= unit; move(1); }
                    while (dragAcc < -unit) { dragAcc += unit; move(-1); }
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL: removeCallbacks(longPress); return true;
            case MotionEvent.ACTION_UP: {
                removeCallbacks(longPress);
                if (longFired) return true;
                float dx = e.getX() - downX;
                if (moved && !horizontal && emptyStart) {
                    if (e.getY() - downY > 60 * dp && onSwipeDown != null) onSwipeDown.run();
                    return true;
                }
                if (moved && horizontal) {
                    if (Math.abs(dx) > 40 * dp) { if (dx < 0) right(); else left(); }
                    return true;
                }
                if (moved) {
                    vt.computeCurrentVelocity(1000);
                    float vy = -vt.getYVelocity();
                    if (Math.abs(vy) > minFling && !menuOpen()) {
                        flingV = vy / (step * 0.55f); flingAcc = 0; flingT = System.currentTimeMillis();
                        postOnAnimation(flingStep);
                    }
                    return true;
                }
                if (menuOpen()) {
                    int i = (int) Math.floor((e.getY() - menuTop) / menuRowH);
                    if (e.getX() > menuLeft && i >= 0 && i < menuLabels.size()) { menuSel = i; a(); }
                    else closeMenu();
                    return true;
                }
                // tap the breadcrumb (top-left) to go back out of a folder
                if (current().stack.size() > 1 && e.getY() < getHeight() * 0.13f && e.getX() < getWidth() * 0.65f) { back(); return true; }
                // tap a category icon
                if (Math.abs(e.getY() - catY()) < getHeight() * 0.1f && current().stack.size() == 1) {
                    int i = cat + Math.round((e.getX() - catX()) / catGap());
                    if (i >= 0 && i < cats.size() && i != cat) { cat = i; Sounds.tick(); invalidate(); return true; }
                }
                // one tap opens an item
                if (e.getX() > catX() - catGap() * 0.5f) {
                    int i = landscapeItemAt(e.getY());
                    if (i >= 0) { level().sel = i; itemAnim = i; a(); }
                }
                return true;
            }
        }
        return true;
    }

    private boolean portraitTouch(MotionEvent e) {
        float tabTop = tabTop();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                scroller.forceFinished(true);
                downX = e.getX(); downY = lastY = e.getY(); moved = longFired = false;
                pressIdx = panelOpen && !menuOpen() ? itemAt(e.getX(), e.getY()) : -1;
                homeIdx = !panelOpen && !menuOpen() ? homeAt(e.getX(), e.getY()) : -1;
                // "empty" = home space with no shortcut, the panel header, or the panel below the last item
                emptyStart = !menuOpen() && (panelOpen
                        ? (e.getY() < listTop() || (itemAt(e.getX(), e.getY()) < 0 && e.getY() > listTop() + contentH() - level().scroll))
                        : homeIdx < 0 && !onMusicControls(e.getY()));
                boolean homeSpace = !panelOpen && !menuOpen() && e.getY() < tabTop() && !onMusicControls(e.getY());
                if (pressIdx >= 0 || homeSpace) postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (!moved && (Math.abs(e.getX() - downX) > slop || Math.abs(e.getY() - downY) > slop)) {
                    moved = true; removeCallbacks(longPress); pressIdx = -1; homeIdx = -1;
                }
                if (moved && panelOpen && !menuOpen() && downY < tabTop && downY > listTop()) {
                    Level l = level();
                    l.scroll = Math.max(0, Math.min(maxScroll(), l.scroll + lastY - e.getY()));
                    invalidate();
                }
                lastY = e.getY();
                return true;
            }
            case MotionEvent.ACTION_CANCEL: removeCallbacks(longPress); pressIdx = -1; invalidate(); return true;
            case MotionEvent.ACTION_UP: {
                removeCallbacks(longPress);
                int pressed = pressIdx; pressIdx = -1;
                if (longFired) { invalidate(); return true; }
                if (moved) {
                    float dx = e.getX() - downX, dy = e.getY() - downY;
                    if (panelOpen && Math.abs(dx) > 80 * dp && Math.abs(dx) > Math.abs(dy) * 1.5f && dx > 0) { back(); return true; } // swipe right = back
                    if (dy > 70 * dp && dy > Math.abs(dx) * 2 && downY < tabTop && emptyStart) { if (onSwipeDown != null) onSwipeDown.run(); return true; }
                    if (panelOpen && downY > listTop() && downY < tabTop) {
                        vt.computeCurrentVelocity(1000);
                        Level l = level();
                        scroller.fling(0, (int) l.scroll, 0, (int) -vt.getYVelocity(), 0, 0, 0, (int) maxScroll());
                        invalidate();
                    }
                    return true;
                }
                if (menuOpen()) {
                    int i = (int) Math.floor((e.getY() - menuTop) / menuRowH);
                    if (e.getX() > menuLeft && i >= 0 && i < menuLabels.size()) { menuSel = i; a(); }
                    else closeMenu();
                    return true;
                }
                if (e.getY() >= tabTop + tabH()) return true;   // under Android's buttons
                if (e.getY() >= tabTop) {                       // tab bar
                    int i = (int) (e.getX() / (getWidth() / (float) cats.size()));
                    if (i == cat && panelOpen) { Category cc = current(); while (cc.stack.size() > 1) cc.stack.remove(cc.stack.size() - 1); panelOpen = false; Sounds.back(); invalidate(); }
                    else tab(i);
                    return true;
                }
                if (!panelOpen) {
                    int hi = homeAt(e.getX(), e.getY());
                    if (hi >= 0 && home.get(hi).onA != null) { Sounds.ok(); home.get(hi).onA.run(); }
                    else musicTap(e.getX(), e.getY());
                    return true;
                }
                if (e.getY() < listTop()) {                      // header: back arrow
                    if (e.getX() < getWidth() * 0.5f) back();
                    return true;
                }
                if (pressed >= 0) { level().sel = pressed; a(); }
                return true;
            }
        }
        return true;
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
            placeWidgets(false);
            fullscreen.over(c, w, h);
            drawStatus(c, w, h);
            postInvalidateOnAnimation();
            return;
        }

        if (portrait()) { drawPortrait(c, w, h); return; }
        placeWidgets(false);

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
        else if (waveOn) postInvalidateDelayed(waveLite ? 66 : 33);
    }

    // ---- portrait drawing ---------------------------------------------------------------------

    private final SimpleDateFormat bigClock = new SimpleDateFormat("h:mm", Locale.getDefault());
    private final SimpleDateFormat bigDate = new SimpleDateFormat("EEEE, MMMM d", Locale.getDefault());

    private void drawPortrait(Canvas c, int w, int h) {
        boolean animating = false;
        if (panelOpen) {
            Level lv = level();
            if (scroller.computeScrollOffset()) { lv.scroll = scroller.getCurrY(); animating = true; }
            lv.scroll = Math.max(0, Math.min(maxScroll(), lv.scroll));
            drawPanel(c, w, h, lv);
        } else {
            // home: big clock in the upper third, like a phone home screen
            float cy0 = insTop() + h * 0.26f;
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(w * 0.2f); text.setAlpha(245);
            text.setShadowLayer(12 * dp, 0, 0, 0x66000000);
            c.drawText(bigClock.format(new Date()), w / 2f, cy0, text);
            text.setTextSize(w * 0.05f); text.setAlpha(220);
            c.drawText(bigDate.format(new Date()), w / 2f, cy0 + w * 0.09f, text);
            if (nowPlaying != null) {
                text.setTextSize(w * 0.04f); text.setAlpha(200);
                c.drawText(ellipsize("♪ " + nowPlaying, w * 0.8f), w / 2f, cy0 + w * 0.17f, text);
            }
            text.clearShadowLayer();
            text.setTextAlign(Paint.Align.LEFT);
            drawMusicControls(c, w, cy0 + w * 0.3f);
            drawHome(c, w);
        }
        placeWidgets(!panelOpen && !menuOpen() && menuAnim == 0);
        drawTabBar(c, w, h);
        drawStatus(c, w, h);
        float target = menuOpen() ? 1f : 0f;
        menuAnim += (target - menuAnim) * 0.35f;
        if (Math.abs(target - menuAnim) < 0.01f) menuAnim = target; else animating = true;
        if (menuAnim > 0 && shownLabels != null) drawMenu(c, w, h);
        if (animating) postInvalidateOnAnimation();
        else if (waveOn) postInvalidateDelayed(waveLite ? 66 : 33);
        else postInvalidateDelayed(1000);     // keep the clock fresh
    }

    private void drawPanel(Canvas c, int w, int h, Level lv) {
        Category cur = current();
        float top = listTop(), bottom = listBottom(), hdrTop = insTop() + u() * 0.12f;
        // translucent sheet behind the list so text stays readable over the waves
        p.setColor(0x66000000);
        c.drawRect(0, hdrTop, w, bottom, p);
        // header: back arrow + title
        boolean nested = cur.stack.size() > 1;
        float hy = hdrTop + 26 * dp;
        float tx = 16 * dp;
        p.setColor(Color.WHITE); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.5f * dp); p.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(tx + 10 * dp, hy - 8 * dp, tx + 2 * dp, hy, p);
        c.drawLine(tx + 2 * dp, hy, tx + 10 * dp, hy + 8 * dp, p);
        p.setStyle(Paint.Style.FILL);
        text.setTextSize(19 * dp); text.setAlpha(255);
        String title = nested ? cur.name + "  ›  " + lv.title : cur.name;
        c.drawText(ellipsize(title, w - 60 * dp), tx + 22 * dp, hy + 7 * dp, text);
        p.setColor(0x33FFFFFF);
        c.drawRect(0, top - 1 * dp, w, top, p);

        c.save();
        c.clipRect(0, top, w, bottom);
        float r = rowH();
        if (lv.items.isEmpty()) {
            text.setTextSize(15 * dp); text.setAlpha(170);
            c.drawText("(empty)", 20 * dp, top + 40 * dp, text);
        }
        if (lv.grid) {
            int cols = cols(); float cw = w / (float) cols;
            for (int i = 0; i < lv.items.size(); i++) {
                float y = top + (i / cols) * r - lv.scroll;
                if (y + r < top || y > bottom) continue;
                float x = (i % cols) * cw;
                Item it = lv.items.get(i);
                boolean on = (i == lv.sel && !menuOpen()) || i == pressIdx;
                if (on) { p.setColor(i == pressIdx ? 0x44FFFFFF : 0x2EFFFFFF); c.drawRoundRect(new RectF(x + 4 * dp, y + 4 * dp, x + cw - 4 * dp, y + r - 4 * dp), 12 * dp, 12 * dp, p); }
                float s = 26 * dp, ix = x + cw / 2, iy = y + 12 * dp + s;
                if (it.icon != null) { p.setAlpha(255); c.drawBitmap(it.icon, null, fit(it.icon, new RectF(ix - s, iy - s, ix + s, iy + s)), p); }
                else drawGlyph(c, it.glyph >= 0 ? it.glyph : cur.glyph, ix, iy, s * 1.4f, 255);
                text.setTextAlign(Paint.Align.CENTER); text.setTextSize(12 * dp); text.setAlpha(235);
                c.drawText(ellipsize(it.title, cw - 8 * dp), ix, y + r - 14 * dp, text);
                text.setTextAlign(Paint.Align.LEFT);
            }
        } else {
            for (int i = 0; i < lv.items.size(); i++) {
                float y = top + i * r - lv.scroll;
                if (y + r < top || y > bottom) continue;
                Item it = lv.items.get(i);
                boolean on = (i == lv.sel && !menuOpen()) || i == pressIdx;
                if (on) { p.setColor(i == pressIdx ? 0x44FFFFFF : 0x2EFFFFFF); c.drawRect(0, y, w, y + r, p); p.setColor(Color.WHITE); c.drawRect(0, y, 4 * dp, y + r, p); }
                float s = 20 * dp, ix = 20 * dp + s, iy = y + r / 2;
                if (it.icon != null) { p.setAlpha(255); c.drawBitmap(it.icon, null, fit(it.icon, new RectF(ix - s, iy - s, ix + s, iy + s)), p); }
                else drawGlyph(c, it.glyph >= 0 ? it.glyph : cur.glyph, ix, iy, s * 1.3f, 255);
                float tx2 = ix + s + 16 * dp, maxW = w - tx2 - 16 * dp;
                String sub = it.sub != null ? it.sub.get() : null;
                text.setTextSize(16 * dp); text.setAlpha(255);
                c.drawText(ellipsize(it.title, maxW), tx2, iy + (sub == null ? 6 * dp : -3 * dp), text);
                if (sub != null) { text.setTextSize(12.5f * dp); text.setAlpha(180); c.drawText(ellipsize(sub, maxW), tx2, iy + 16 * dp, text); }
                p.setColor(0x1AFFFFFF); c.drawRect(tx2, y + r - 1, w, y + r, p);
            }
        }
        c.restore();
        // thin scroll indicator
        float ms = maxScroll();
        if (ms > 0) {
            float view = bottom - top, bar = Math.max(30 * dp, view * view / contentH());
            float by = top + (view - bar) * (lv.scroll / ms);
            p.setColor(0x66FFFFFF); c.drawRoundRect(new RectF(w - 5 * dp, by, w - 2 * dp, by + bar), 2 * dp, 2 * dp, p);
        }
        text.setAlpha(255);
    }

    // ---- portrait music controls (previous / play-pause / next) ---------------------------

    private float ctrlY = -1;
    private static MusicService music() { MusicService m = MusicService.instance; return m != null && m.hasQueue() ? m : null; }

    private void drawMusicControls(Canvas c, int w, float y) {
        MusicService m = music();
        if (m == null) { ctrlY = -1; return; }
        ctrlY = y;
        float gap = 96 * dp, cx = w / 2f;
        for (int k = -1; k <= 1; k++) {
            float x = cx + k * gap, r = k == 0 ? 36 * dp : 28 * dp;
            p.setColor(k == 0 ? 0x40FFFFFF : 0x26FFFFFF); c.drawCircle(x, y, r, p);
            p.setColor(0x80FFFFFF); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f * dp); c.drawCircle(x, y, r, p);
            p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE);
            float s = r * 0.42f;
            if (k == 0) {
                if (m.isPlaying()) { c.drawRect(x - s * 0.8f, y - s, x - s * 0.25f, y + s, p); c.drawRect(x + s * 0.25f, y - s, x + s * 0.8f, y + s, p); }
                else { path.reset(); path.moveTo(x - s * 0.6f, y - s); path.lineTo(x + s, y); path.lineTo(x - s * 0.6f, y + s); path.close(); c.drawPath(path, p); }
            } else {
                float d = k;   // -1 = previous (points left), 1 = next (points right)
                path.reset(); path.moveTo(x - d * s * 0.7f, y - s); path.lineTo(x + d * s * 0.5f, y); path.lineTo(x - d * s * 0.7f, y + s); path.close(); c.drawPath(path, p);
                c.drawRect(Math.min(x + d * s * 0.5f, x + d * s * 0.8f), y - s, Math.max(x + d * s * 0.5f, x + d * s * 0.8f), y + s, p);
            }
        }
    }

    private void musicTap(float x, float y) {
        MusicService m = music();
        if (m == null || ctrlY < 0 || Math.abs(y - ctrlY) > 44 * dp) return;
        float k = (x - getWidth() / 2f) / (96 * dp);
        if (Math.abs(k) < 0.5f) m.toggle(); else if (k <= -0.5f && k > -1.5f) m.prev(); else if (k >= 0.5f && k < 1.5f) m.next(); else return;
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        Sounds.ok(); invalidate();
    }

    private void drawHome(Canvas c, int w) {
        int cols = cols(); float cw = w / (float) cols, r = homeCell(), top = homeTop(), bottom = tabTop();
        if (home.isEmpty()) {
            text.setTextAlign(Paint.Align.CENTER); text.setTextSize(13 * dp); text.setAlpha(150);
            c.drawText("Long-press here to add apps, folders or widgets", w / 2f, top + 40 * dp, text);
            text.setTextAlign(Paint.Align.LEFT); text.setAlpha(255);
            return;
        }
        for (int i = 0; i < home.size(); i++) {
            float y = top + (i / cols) * r, x = (i % cols) * cw;
            if (y + r > bottom) break;                      // out of room
            Item it = home.get(i);
            if (i == homeIdx) { p.setColor(0x44FFFFFF); c.drawRoundRect(new RectF(x + 4 * dp, y + 4 * dp, x + cw - 4 * dp, y + r - 4 * dp), 12 * dp, 12 * dp, p); }
            float s = 26 * dp, ix = x + cw / 2, iy = y + 12 * dp + s;
            if (it.icon != null) { p.setAlpha(255); c.drawBitmap(it.icon, null, fit(it.icon, new RectF(ix - s, iy - s, ix + s, iy + s)), p); }
            else {
                p.setColor(0x33FFFFFF); c.drawRoundRect(new RectF(ix - s, iy - s, ix + s, iy + s), 12 * dp, 12 * dp, p);
                drawGlyph(c, it.glyph >= 0 ? it.glyph : G_FOLDER, ix, iy, s * 1.2f, 255);
            }
            text.setTextAlign(Paint.Align.CENTER); text.setTextSize(12 * dp); text.setAlpha(235);
            text.setShadowLayer(4 * dp, 0, 0, 0xAA000000);
            c.drawText(ellipsize(it.title, cw - 8 * dp), ix, y + r - 14 * dp, text);
            text.clearShadowLayer(); text.setTextAlign(Paint.Align.LEFT);
        }
        text.setAlpha(255);
    }

    private void drawTabBar(Canvas c, int w, int h) {
        float top = tabTop();
        p.setShader(new LinearGradient(0, top, 0, h, (darken(themeColor, 0.6f) & 0x00FFFFFF) | 0xE6000000,
                (darken(themeColor, 0.25f) & 0x00FFFFFF) | 0xF2000000, Shader.TileMode.CLAMP));
        c.drawRect(0, top, w, h, p);
        p.setShader(null);
        p.setColor(0x55FFFFFF); c.drawRect(0, top, w, top + 1 * dp, p);
        float tw = w / (float) cats.size();
        for (int i = 0; i < cats.size(); i++) {
            float x = tw * i + tw / 2;
            boolean on = i == cat;
            if (on) { p.setColor(0x30FFFFFF); c.drawRoundRect(new RectF(tw * i + 4 * dp, top + 6 * dp, tw * (i + 1) - 4 * dp, h - 6 * dp), 14 * dp, 14 * dp, p); }
            drawGlyph(c, cats.get(i).glyph, x, top + 28 * dp, 28 * dp, on ? 255 : 170);
            text.setTextAlign(Paint.Align.CENTER); text.setTextSize(11.5f * dp); text.setAlpha(on ? 255 : 170);
            c.drawText(ellipsize(cats.get(i).name, tw - 4 * dp), x, top + 60 * dp, text);
            text.setTextAlign(Paint.Align.LEFT);
        }
        text.setAlpha(255);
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
            int step = waveLite ? 24 : 8;
            for (int x = 0; x <= w + step; x += step) {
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

    private void drawStatus(Canvas c, int w, int h0) {
        float h = u();   // sizes follow the short side, so portrait isn't giant
        text.setTextSize(h * 0.032f); text.setAlpha(240);
        text.setTextAlign(Paint.Align.RIGHT);
        float right = w - w * 0.025f, y = h * 0.065f + (portrait() ? insTop() : 0);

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

    private float menuRowH = 1;

    private void drawMenu(Canvas c, int w, int h0) {
        float h = u(); int fullH = getHeight();
        float mw = w * (portrait() ? 0.72f : 0.34f);
        float e = 1 - (1 - menuAnim) * (1 - menuAnim);          // ease out
        menuLeft = w - mw * e;
        List<String> labels = shownLabels;
        // dim what's behind, then the panel in the current theme color
        p.setColor(Color.argb((int) (90 * e), 0, 0, 0));
        c.drawRect(0, 0, w, fullH, p);
        p.setShader(new LinearGradient(menuLeft, 0, w, 0, (themeColor & 0x00FFFFFF) | 0xF0000000,
                (darken(themeColor, 0.45f) & 0x00FFFFFF) | 0xF0000000, Shader.TileMode.CLAMP));
        c.drawRect(menuLeft, 0, w, fullH, p);
        p.setShader(null);
        p.setColor(0x66FFFFFF);
        c.drawRect(menuLeft, 0, menuLeft + 2 * dp, fullH, p);
        float rowH = Math.max(h * 0.08f, 48 * dp);   // big enough to hit with a thumb
        menuRowH = rowH;
        menuTop = fullH * 0.5f - rowH * labels.size() / 2f;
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
        c.drawText(portrait() ? "Tap to pick · tap outside to close" : "A select   B / △ close", menuLeft + h * 0.06f, fullH - h * 0.04f, text);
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

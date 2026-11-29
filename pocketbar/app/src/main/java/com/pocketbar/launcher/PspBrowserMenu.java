package com.pocketbar.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * The PSP browser's menu, drawn over the page: a grey title + address bar at the top and a
 * row of icons at the bottom. Triangle (Y) shows and hides it. Also draws the pop-up lists
 * (tabs, bookmarks, history, tools) and the controls help screen.
 */
public class PspBrowserMenu extends View {

    public interface Host {
        String title(); String url(); boolean isPrivate(); int tab(); int[] tabColors(); boolean tabOpen(int i);
        void icon(int which);       // one of the I_ constants
        void address();             // the address field was picked
    }

    public static final int I_TABS = 0, I_BACK = 1, I_FWD = 2, I_RELOAD = 3, I_HOME = 4, I_BOOKMARKS = 5,
            I_HISTORY = 6, I_SEARCH = 7, I_TEXT = 8, I_TOOLS = 9, I_HELP = 10;
    private static final String[] NAMES = {"Tab list", "Back", "Forward", "Reload", "Home page", "Bookmarks",
            "History", "Search", "Text size", "Tools", "Help"};
    private static final int ADDRESS = -1;

    private final Host host;
    private final float dp;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    private boolean menu;               // header + icon bar up
    private int focus = I_BACK;
    private long peekUntil;             // header shown briefly after a tab switch
    private float slide;                // 0 hidden .. 1 shown

    // pop-up list
    private String listTitle; private List<String> listItems, listSubs; private ListPick listPick;
    private int listSel, listTop;
    public interface ListPick { void pick(int index); }

    private boolean help;

    public PspBrowserMenu(Context c, Host h) {
        super(c); host = h; dp = c.getResources().getDisplayMetrics().density;
    }

    public boolean menuOpen() { return menu; }
    public boolean listOpen() { return listItems != null; }
    public boolean helpOpen() { return help; }
    public boolean busy() { return menu || listOpen() || help; }

    public void toggleMenu() { menu = !menu; if (menu) focus = I_BACK; Sounds.tick(); kick(); }
    public void closeMenu() { if (menu) { menu = false; kick(); } }
    public void peek() { peekUntil = System.currentTimeMillis() + 1600; kick(); }

    public void showList(String title, List<String> items, List<String> subs, int sel, ListPick pick) {
        listTitle = title; listItems = items; listSubs = subs; listPick = pick;
        listSel = Math.max(0, Math.min(sel, items.size() - 1)); listTop = 0; Sounds.ok(); kick();
    }
    public void closeList() { listItems = null; kick(); }
    public void showHelp() { help = true; Sounds.ok(); kick(); }

    private void kick() { invalidate(); }

    // ---- buttons ------------------------------------------------------------------------

    /** Key down while something of ours is open. */
    public boolean key(int code) {
        if (help) {
            if (code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_A
                    || code == KeyEvent.KEYCODE_BUTTON_Y) { help = false; Sounds.back(); kick(); }
            return true;
        }
        if (listItems != null) {
            int n = listItems.size();
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_UP: if (n > 0) { listSel = (listSel - 1 + n) % n; Sounds.tick(); } break;
                case KeyEvent.KEYCODE_DPAD_DOWN: if (n > 0) { listSel = (listSel + 1) % n; Sounds.tick(); } break;
                case KeyEvent.KEYCODE_BUTTON_L1: listSel = Math.max(0, listSel - 6); break;
                case KeyEvent.KEYCODE_BUTTON_R1: listSel = Math.min(n - 1, listSel + 6); break;
                case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER:
                    if (n > 0) { ListPick lp = listPick; int s = listSel; listItems = null; Sounds.ok(); lp.pick(s); } break;
                case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_BUTTON_Y:
                    listItems = null; Sounds.back(); break;
            }
            kick(); return true;
        }
        if (menu) {
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_LEFT: if (focus == ADDRESS) break; focus = (focus + 10) % 11; Sounds.tick(); break;
                case KeyEvent.KEYCODE_DPAD_RIGHT: if (focus == ADDRESS) break; focus = (focus + 1) % 11; Sounds.tick(); break;
                case KeyEvent.KEYCODE_DPAD_UP: if (focus != ADDRESS) { focus = ADDRESS; Sounds.tick(); } break;
                case KeyEvent.KEYCODE_DPAD_DOWN: if (focus == ADDRESS) { focus = I_BACK; Sounds.tick(); } break;
                case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER:
                    Sounds.ok();
                    if (focus == ADDRESS) host.address(); else host.icon(focus);
                    break;
                case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_BUTTON_Y:
                    menu = false; Sounds.back(); break;
                default: return false;   // L1/R1 etc. still work for the page
            }
            kick(); return true;
        }
        return false;
    }

    // ---- touch --------------------------------------------------------------------------

    private final RectF[] iconRects = new RectF[11];
    private final RectF addrRect = new RectF();

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!busy()) return false;
        if (e.getAction() != MotionEvent.ACTION_UP) return true;
        float x = e.getX(), y = e.getY();
        if (help) { help = false; kick(); return true; }
        if (listItems != null) {
            float rowH = 40 * dp, top = getHeight() * 0.18f + 44 * dp;
            int i = listTop + (int) ((y - top) / rowH);
            if (y >= top && i >= 0 && i < listItems.size()) { ListPick lp = listPick; listItems = null; lp.pick(i); }
            else listItems = null;
            kick(); return true;
        }
        if (addrRect.contains(x, y)) { host.address(); return true; }
        for (int i = 0; i < 11; i++) if (iconRects[i] != null && iconRects[i].contains(x, y)) { focus = i; host.icon(i); kick(); return true; }
        float hh = 64 * dp, bh = 54 * dp;
        if (y > hh && y < getHeight() - bh) { menu = false; kick(); }   // tap the page: put the menu away
        return true;
    }

    // ---- drawing --------------------------------------------------------------------------

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        boolean peeking = System.currentTimeMillis() < peekUntil;
        float target = menu ? 1 : peeking ? 0.5f : 0;
        slide += (target - slide) * 0.35f;
        if (Math.abs(target - slide) < 0.01f) slide = target; else postInvalidateOnAnimation();
        if (peeking) postInvalidateDelayed(200);

        float headShow = Math.min(1, slide * 2);       // header shows when peeking too
        float barShow = menu ? slide : 0;
        if (headShow > 0) drawHeader(c, w, headShow);
        if (barShow > 0) drawToolbar(c, w, h, barShow);
        if (listItems != null) drawList(c, w, h);
        if (help) drawHelp(c, w, h);
    }

    private void drawHeader(Canvas c, int w, float show) {
        float hh = 64 * dp, top = -hh * (1 - show);
        boolean priv = host.isPrivate();
        p.setShader(new LinearGradient(0, top, 0, top + hh,
                priv ? 0xF0453A60 : 0xF0E4E7EC, priv ? 0xF0251D38 : 0xF0A9B0BB, Shader.TileMode.CLAMP));
        c.drawRect(0, top, w, top + hh, p); p.setShader(null);
        p.setColor(priv ? 0x40FFFFFF : 0x80FFFFFF); c.drawRect(0, top, w, top + 1.5f * dp, p);
        int ink = priv ? Color.WHITE : 0xFF2B2F36;

        // globe + title
        float gx = 18 * dp, gy = top + 17 * dp, gr = 8 * dp;
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.6f * dp); p.setColor(ink);
        c.drawCircle(gx, gy, gr, p); c.drawOval(new RectF(gx - gr * 0.45f, gy - gr, gx + gr * 0.45f, gy + gr), p);
        c.drawLine(gx - gr, gy, gx + gr, gy, p); p.setStyle(Paint.Style.FILL);
        tp.setColor(ink); tp.setTextSize(17 * dp); tp.setTextAlign(Paint.Align.LEFT);
        String title = host.title(); if (title == null || title.isEmpty()) title = host.url();
        if (priv) title = "Private  ·  " + title;
        // colored tab chips on the right
        int[] tc = host.tabColors(); float chip = 14 * dp, cx = w - 16 * dp - 3 * (chip + 6 * dp);
        for (int i = 0; i < 3; i++) {
            float x = cx + i * (chip + 6 * dp);
            p.setColor(tc[i]); p.setAlpha(host.tabOpen(i) || i == host.tab() ? 255 : 90);
            RectF r = new RectF(x, gy - chip / 2, x + chip, gy + chip / 2);
            c.drawRoundRect(r, 3 * dp, 3 * dp, p);
            if (i == host.tab()) { p.setStyle(Paint.Style.STROKE); p.setColor(ink); p.setAlpha(255); c.drawRoundRect(r, 3 * dp, 3 * dp, p); p.setStyle(Paint.Style.FILL); }
        }
        p.setAlpha(255);
        c.drawText(TextUtils.ellipsize(title, tp, cx - gx - 30 * dp, TextUtils.TruncateAt.END).toString(), gx + 14 * dp, gy + 6 * dp, tp);

        // Address  [ url pill ]
        tp.setTextSize(13 * dp); tp.setColor(priv ? 0xDDFFFFFF : 0xFF4A505A);
        float ay = top + 46 * dp;
        c.drawText("Address", 12 * dp, ay + 4.5f * dp, tp);
        float px = 12 * dp + tp.measureText("Address") + 10 * dp;
        addrRect.set(px, ay - 9 * dp, w - 12 * dp, ay + 9 * dp);
        boolean on = menu && focus == ADDRESS;
        p.setColor(on ? 0xFFFFFFFF : priv ? 0x55FFFFFF : 0xFFD5D9DF);
        c.drawRoundRect(addrRect, 9 * dp, 9 * dp, p);
        if (on) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * dp); p.setColor(0xFF3B7BE0); c.drawRoundRect(addrRect, 9 * dp, 9 * dp, p); p.setStyle(Paint.Style.FILL); }
        tp.setColor(on || !priv ? 0xFF6A707A : Color.WHITE); tp.setTextSize(12.5f * dp);
        c.drawText(TextUtils.ellipsize(host.url(), tp, addrRect.width() - 20 * dp, TextUtils.TruncateAt.END).toString(),
                addrRect.left + 10 * dp, ay + 4.5f * dp, tp);
    }

    private void drawToolbar(Canvas c, int w, int h, float show) {
        float bh = 54 * dp, top = h - bh * show;
        p.setShader(new LinearGradient(0, top, 0, top + bh, 0xF08E96A3, 0xF05B6370, Shader.TileMode.CLAMP));
        c.drawRect(0, top, w, h, p); p.setShader(null);
        p.setColor(0x60FFFFFF); c.drawRect(0, top, w, top + 1.5f * dp, p);
        // groups like the PSP: [tabs] [back fwd reload] [home bookmarks history search] [text tools help]
        int[] group = {0, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3};
        float slot = 40 * dp, gap = 26 * dp, total = slot * 11 + gap * 3, x0 = (w - total) / 2f, cy = top + bh / 2;
        for (int i = 0; i < 11; i++) {
            float cx = x0 + i * slot + group[i] * gap + slot / 2;
            RectF r = new RectF(cx - slot / 2 + 2 * dp, cy - 21 * dp, cx + slot / 2 - 2 * dp, cy + 21 * dp);
            iconRects[i] = r;
            if (focus == i) {
                p.setColor(0x70FFFFFF); c.drawRoundRect(r, 8 * dp, 8 * dp, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f * dp); p.setColor(0xD0FFFFFF);
                c.drawRoundRect(r, 8 * dp, 8 * dp, p); p.setStyle(Paint.Style.FILL);
            }
            drawIcon(c, i, cx, cy, 11 * dp);
        }
        // name of the focused icon, in a little tag above the bar
        if (focus >= 0) {
            RectF r = iconRects[focus];
            tp.setTextSize(13 * dp); tp.setTextAlign(Paint.Align.CENTER);
            float tw = tp.measureText(NAMES[focus]) + 18 * dp, ty = top - 30 * dp;
            float tx = Math.max(tw / 2 + 4 * dp, Math.min(w - tw / 2 - 4 * dp, r.centerX()));
            p.setColor(0xE0202630); c.drawRoundRect(new RectF(tx - tw / 2, ty, tx + tw / 2, ty + 24 * dp), 6 * dp, 6 * dp, p);
            tp.setColor(Color.WHITE); c.drawText(NAMES[focus], tx, ty + 17 * dp, tp);
            tp.setTextAlign(Paint.Align.LEFT);
        }
    }

    /** White icons with a dark edge, roughly like the PSP's. */
    private void drawIcon(Canvas c, int i, float x, float y, float s) {
        for (int pass = 0; pass < 2; pass++) {
            boolean edge = pass == 0;
            p.setColor(edge ? 0xFF3A414C : Color.WHITE);
            p.setStrokeWidth((edge ? 4.6f : 2.2f) * dp);
            p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
            path.reset();
            switch (i) {
                case I_TABS: {
                    p.setStyle(Paint.Style.STROKE);
                    c.drawRoundRect(new RectF(x - s * 0.8f, y - s, x + s * 0.8f, y + s), 2 * dp, 2 * dp, p);
                    for (int k = 0; k < 3; k++) c.drawLine(x - s * 0.4f, y - s * 0.45f + k * s * 0.45f, x + s * 0.4f, y - s * 0.45f + k * s * 0.45f, p);
                    break;
                }
                case I_BACK: case I_FWD: {
                    float d = i == I_FWD ? 1 : -1;
                    p.setStyle(Paint.Style.STROKE); c.drawCircle(x, y, s, p);
                    c.drawLine(x - s * 0.5f * d, y, x + s * 0.5f * d, y, p);
                    path.moveTo(x, y - s * 0.45f); path.lineTo(x + s * 0.5f * d, y); path.lineTo(x, y + s * 0.45f);
                    c.drawPath(path, p); break;
                }
                case I_RELOAD: {
                    p.setStyle(Paint.Style.STROKE);
                    c.drawArc(new RectF(x - s * 0.85f, y - s * 0.85f, x + s * 0.85f, y + s * 0.85f), -60, 280, false, p);
                    path.moveTo(x + s * 0.2f, y - s * 1.05f); path.lineTo(x + s * 0.6f, y - s * 0.7f); path.lineTo(x + s * 0.15f, y - s * 0.35f);
                    c.drawPath(path, p); break;
                }
                case I_HOME: {
                    p.setStyle(edge ? Paint.Style.STROKE : Paint.Style.FILL);
                    path.moveTo(x, y - s); path.lineTo(x + s, y - s * 0.05f); path.lineTo(x + s * 0.7f, y - s * 0.05f);
                    path.lineTo(x + s * 0.7f, y + s); path.lineTo(x - s * 0.7f, y + s); path.lineTo(x - s * 0.7f, y - s * 0.05f);
                    path.lineTo(x - s, y - s * 0.05f); path.close(); c.drawPath(path, p);
                    if (!edge) { p.setColor(0xFF3A414C); c.drawRect(x - s * 0.2f, y + s * 0.35f, x + s * 0.2f, y + s, p); }
                    break;
                }
                case I_BOOKMARKS: {
                    p.setStyle(edge ? Paint.Style.STROKE : Paint.Style.FILL);
                    path.moveTo(x, y + s); path.cubicTo(x - s * 1.6f, y - s * 0.1f, x - s * 0.6f, y - s * 1.3f, x, y - s * 0.4f);
                    path.cubicTo(x + s * 0.6f, y - s * 1.3f, x + s * 1.6f, y - s * 0.1f, x, y + s); c.drawPath(path, p); break;
                }
                case I_HISTORY: {
                    p.setStyle(Paint.Style.STROKE);
                    c.drawArc(new RectF(x - s * 0.9f, y - s * 0.9f, x + s * 0.9f, y + s * 0.9f), 200, 300, false, p);
                    c.drawLine(x, y, x, y - s * 0.5f, p); c.drawLine(x, y, x + s * 0.4f, y + s * 0.2f, p);
                    path.moveTo(x - s * 1.05f, y - s * 0.75f); path.lineTo(x - s * 0.85f, y - s * 0.25f); path.lineTo(x - s * 0.35f, y - s * 0.4f);
                    c.drawPath(path, p); break;
                }
                case I_SEARCH: {
                    p.setStyle(Paint.Style.STROKE);
                    c.drawCircle(x - s * 0.2f, y - s * 0.2f, s * 0.6f, p);
                    c.drawLine(x + s * 0.25f, y + s * 0.25f, x + s * 0.9f, y + s * 0.9f, p); break;
                }
                case I_TEXT: {
                    p.setStyle(edge ? Paint.Style.STROKE : Paint.Style.FILL);
                    RectF r = new RectF(x - s, y - s * 0.85f, x + s, y + s * 0.85f);
                    c.drawRoundRect(r, 3 * dp, 3 * dp, p);
                    if (!edge) {
                        tp.setColor(0xFF3A414C); tp.setTextSize(s * 1.5f); tp.setFakeBoldText(true); tp.setTextAlign(Paint.Align.CENTER);
                        c.drawText("A", x, y + s * 0.52f, tp); tp.setFakeBoldText(false); tp.setTextAlign(Paint.Align.LEFT);
                    }
                    break;
                }
                case I_TOOLS: {
                    p.setStyle(edge ? Paint.Style.STROKE : Paint.Style.FILL);
                    c.drawRoundRect(new RectF(x - s, y - s * 0.4f, x + s, y + s * 0.8f), 2 * dp, 2 * dp, p);
                    p.setStyle(Paint.Style.STROKE);
                    c.drawRoundRect(new RectF(x - s * 0.4f, y - s * 0.85f, x + s * 0.4f, y - s * 0.4f), 2 * dp, 2 * dp, p);
                    if (!edge) { p.setColor(0xFF3A414C); p.setStrokeWidth(1.4f * dp); c.drawLine(x - s, y + s * 0.15f, x + s, y + s * 0.15f, p); }
                    break;
                }
                case I_HELP: {
                    p.setStyle(Paint.Style.STROKE);
                    c.drawArc(new RectF(x - s * 0.55f, y - s, x + s * 0.55f, y), 180, 250, false, p);
                    c.drawLine(x + s * 0.1f, y - s * 0.05f, x, y + s * 0.35f, p);
                    c.drawPoint(x, y + s * 0.85f, p); break;
                }
            }
        }
        p.setStyle(Paint.Style.FILL);
    }

    private void drawList(Canvas c, int w, int h) {
        c.drawColor(0x90000000);
        float lw = Math.min(w * 0.7f, 640 * dp), lx = (w - lw) / 2, top = h * 0.18f, rowH = 40 * dp;
        int rows = (int) ((h * 0.7f - 44 * dp) / rowH);
        if (listSel < listTop) listTop = listSel;
        if (listSel >= listTop + rows) listTop = listSel - rows + 1;
        int shown = Math.min(rows, listItems.size());
        RectF box = new RectF(lx, top, lx + lw, top + 44 * dp + Math.max(1, shown) * rowH + 8 * dp);
        p.setShader(new LinearGradient(0, box.top, 0, box.bottom, 0xF5E8EBF0, 0xF5B8BFCA, Shader.TileMode.CLAMP));
        c.drawRoundRect(box, 12 * dp, 12 * dp, p); p.setShader(null);
        tp.setColor(0xFF2B2F36); tp.setTextSize(16 * dp); tp.setFakeBoldText(true);
        c.drawText(listTitle, lx + 16 * dp, top + 28 * dp, tp); tp.setFakeBoldText(false);
        if (listItems.isEmpty()) {
            tp.setTextSize(14 * dp); tp.setColor(0xFF666C76); c.drawText("Nothing here yet", lx + 16 * dp, top + 44 * dp + 26 * dp, tp);
        }
        for (int k = 0; k < shown; k++) {
            int i = listTop + k; float y = top + 44 * dp + k * rowH;
            if (i == listSel) {
                p.setShader(new LinearGradient(0, y, 0, y + rowH, 0xFF6FA8F0, 0xFF2D6FD8, Shader.TileMode.CLAMP));
                c.drawRoundRect(new RectF(lx + 6 * dp, y, lx + lw - 6 * dp, y + rowH - 2 * dp), 8 * dp, 8 * dp, p); p.setShader(null);
            }
            boolean sub = listSubs != null && listSubs.get(i) != null && !listSubs.get(i).isEmpty();
            tp.setColor(i == listSel ? Color.WHITE : 0xFF2B2F36); tp.setTextSize(14.5f * dp);
            c.drawText(TextUtils.ellipsize(listItems.get(i), tp, lw * (sub ? 0.55f : 0.9f), TextUtils.TruncateAt.END).toString(),
                    lx + 16 * dp, y + rowH * 0.62f, tp);
            if (sub) {
                tp.setTextSize(12 * dp); tp.setColor(i == listSel ? 0xDDFFFFFF : 0xFF6A707A); tp.setTextAlign(Paint.Align.RIGHT);
                c.drawText(TextUtils.ellipsize(listSubs.get(i), tp, lw * 0.38f, TextUtils.TruncateAt.END).toString(), lx + lw - 16 * dp, y + rowH * 0.62f, tp);
                tp.setTextAlign(Paint.Align.LEFT);
            }
        }
        tp.setTextSize(12 * dp); tp.setColor(0xCCFFFFFF);
        c.drawText("✕ (A) choose     ○ (B) back", lx + 4 * dp, box.bottom + 20 * dp, tp);
    }

    private static final String[][] HELP = {
            {"L1", "Back"}, {"R1", "Forward"}, {"△  (Y)", "Display menu"}, {"○  (B)", "Back / close browser"},
            {"✕  (A)", "Enter / open links"}, {"Left stick", "Move the pointer"}, {"D-pad", "Jump to the next link"},
            {"Right stick", "Scroll"}, {"□ (X) + L1 / R1", "Previous / next tab"}, {"Select", "Bookmark this page"},
            {"Start", "Reload"},
    };

    private void drawHelp(Canvas c, int w, int h) {
        p.setShader(new LinearGradient(0, 0, 0, h, 0xFFE9ECF1, 0xFFB9C0CB, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p); p.setShader(null);
        tp.setColor(0xFF2B2F36); tp.setTextSize(18 * dp); tp.setFakeBoldText(true);
        c.drawText("?  Internet Browser Help", 20 * dp, 34 * dp, tp); tp.setFakeBoldText(false);
        p.setColor(0x40000000); c.drawRect(20 * dp, 44 * dp, w - 20 * dp, 45 * dp, p);
        float rowH = Math.min(30 * dp, (h - 100 * dp) / HELP.length), y = 72 * dp, colX = w * 0.42f;
        for (String[] r : HELP) {
            tp.setTextSize(15 * dp); tp.setColor(0xFF1C3D8C); tp.setTextAlign(Paint.Align.RIGHT);
            c.drawText(r[0], colX - 12 * dp, y, tp);
            tp.setTextAlign(Paint.Align.LEFT); tp.setColor(0xFF2B2F36);
            c.drawText(":  " + r[1], colX, y, tp);
            y += rowH;
        }
        tp.setTextSize(13 * dp); tp.setColor(0xFF4A505A); tp.setTextAlign(Paint.Align.RIGHT);
        c.drawText("○ (B) Back", w - 20 * dp, h - 16 * dp, tp); tp.setTextAlign(Paint.Align.LEFT);
    }

    public static List<String> list(String... s) { List<String> l = new ArrayList<>(); for (String x : s) l.add(x); return l; }
}

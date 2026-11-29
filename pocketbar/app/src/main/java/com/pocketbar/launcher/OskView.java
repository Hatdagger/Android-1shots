package com.pocketbar.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * PSP-style on-screen keyboard: a 3x4 phone keypad driven by the buttons.
 *
 *   D-pad  move between keys        A      press key (again = next letter)
 *   R1     lock in the letter / cursor right   L1   cursor left
 *   X      delete    Y  space    Start  enter    B  cancel
 *   Select tap: lowercase / UPPERCASE / numbers   Select hold: T9 word guessing on/off
 */
public class OskView extends View {

    public interface Listener { void onDone(String text); void onCancel(); }

    private static final String[][] KEYS = {
            {".,?!'-1", "abc2", "def3"},
            {"ghi4", "jkl5", "mno6"},
            {"pqrs7", "tuv8", "wxyz9"},
            {"@/:_*#", "0", "()&+=\""},
    };
    private static final String[][] NUM = {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}, {".", "0", "-"}};
    private static final int LOWER = 0, UPPER = 1, NUMBERS = 2;
    private static final long TAP_TIMEOUT = 1000;

    private Listener listener;
    private String prompt = "";
    private boolean password;
    private final StringBuilder buf = new StringBuilder();
    private int cursor;
    private int row = 1, col = 1, mode = LOWER;
    private boolean t9;

    // multi-tap
    private int pendKey = -1, pendIdx;
    private long pendTime;
    // T9
    private final StringBuilder t9Seq = new StringBuilder();
    private int t9Start, t9Len, t9Choice;
    private List<String> t9Cands = new ArrayList<>();

    private String toast; private long toastUntil;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;

    private static HashMap<String, List<String>> dict; // digit sequence -> words, most common first

    public OskView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        tp.setColor(Color.WHITE);
        setVisibility(GONE);
        final Context app = c.getApplicationContext();
        if (dict == null) new Thread(() -> loadDict(app)).start();
    }

    private static synchronized void loadDict(Context c) {
        if (dict != null) return;
        HashMap<String, List<String>> d = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("words.txt")))) {
            String w;
            while ((w = r.readLine()) != null) {
                w = w.trim();
                if (w.isEmpty()) continue;
                String seq = digits(w);
                if (seq == null) continue;
                List<String> l = d.get(seq);
                if (l == null) { l = new ArrayList<>(2); d.put(seq, l); }
                if (l.size() < 8) l.add(w);
            }
        } catch (Exception ignored) { }
        dict = d;
    }

    private static String digits(String w) {
        StringBuilder s = new StringBuilder();
        for (char ch : w.toLowerCase().toCharArray()) {
            int k = -1;
            for (int i = 2; i <= 9; i++) if (keyLetters(i).indexOf(ch) >= 0) { k = i; break; }
            if (k < 0) return null;
            s.append(k);
        }
        return s.toString();
    }

    private static String keyLetters(int digit) {
        int idx = digit - 1; // keys 1..9 are rows 0..2
        String s = KEYS[idx / 3][idx % 3];
        return s.substring(0, s.length() - 1);
    }

    public boolean isOpen() { return getVisibility() == VISIBLE; }

    public void open(String prompt, String initial, boolean password, Listener l) {
        this.prompt = prompt; this.password = password; this.listener = l;
        buf.setLength(0); if (initial != null) buf.append(initial);
        cursor = buf.length(); pendKey = -1; t9Seq.setLength(0);
        row = 1; col = 1;
        setVisibility(VISIBLE); bringToFront(); invalidate();
    }

    private void close() { setVisibility(GONE); }

    // ---- editing --------------------------------------------------------------------

    private void commitPending() { pendKey = -1; if (t9Seq.length() > 0) { t9Seq.setLength(0); } }

    private void insert(String s) {
        buf.insert(cursor, s); cursor += s.length();
    }

    private String applyCase(String s) { return mode == UPPER ? s.toUpperCase() : s; }

    private void press(int r, int c) {
        int key = r * 3 + c;
        if (mode == NUMBERS) { commitPending(); insert(NUM[r][c]); return; }
        String set = KEYS[r][c];
        boolean letterKey = key >= 1 && key <= 8;
        if (t9 && letterKey) { t9Press(key + 1); return; }
        if (t9Seq.length() > 0) commitPending();
        long now = System.currentTimeMillis();
        if (pendKey == key && now - pendTime < TAP_TIMEOUT && cursor > 0) {
            pendIdx = (pendIdx + 1) % set.length();
            buf.setCharAt(cursor - 1, applyCase(String.valueOf(set.charAt(pendIdx))).charAt(0));
        } else {
            pendKey = key; pendIdx = 0;
            insert(applyCase(String.valueOf(set.charAt(0))));
        }
        pendTime = now;
        postDelayed(this::invalidate, TAP_TIMEOUT + 20);
    }

    private void t9Press(int digit) {
        pendKey = -1;
        if (t9Seq.length() == 0) { t9Start = cursor; t9Len = 0; }
        t9Seq.append(digit); t9Choice = 0;
        t9Show();
    }

    private void t9Show() {
        String seq = t9Seq.toString();
        t9Cands = new ArrayList<>();
        if (dict != null && dict.containsKey(seq)) t9Cands.addAll(dict.get(seq));
        if (t9Cands.isEmpty()) { // no word: fall back to the first letter of each key
            StringBuilder s = new StringBuilder();
            for (char ch : seq.toCharArray()) s.append(keyLetters(ch - '0').charAt(0));
            t9Cands.add(s.toString());
        }
        String word = applyCase(t9Cands.get(t9Choice % t9Cands.size()));
        buf.replace(t9Start, t9Start + t9Len, word);
        t9Len = word.length(); cursor = t9Start + t9Len;
    }

    private void delete() {
        if (t9Seq.length() > 0) {
            t9Seq.setLength(t9Seq.length() - 1);
            if (t9Seq.length() == 0) { buf.delete(t9Start, t9Start + t9Len); cursor = t9Start; }
            else { t9Choice = 0; t9Show(); }
            return;
        }
        pendKey = -1;
        if (cursor > 0) { buf.deleteCharAt(cursor - 1); cursor--; }
    }

    private void flash(String s) { toast = s; toastUntil = System.currentTimeMillis() + 1200; postDelayed(this::invalidate, 1250); }

    // ---- buttons ----------------------------------------------------------------------

    private boolean selectHeld, selectLong;
    private final Runnable selectHold = () -> {
        selectLong = true; commitPending(); t9 = !t9;
        if (t9 && mode == NUMBERS) mode = LOWER;
        flash(t9 ? "T9 on" : "Multi-tap"); invalidate();
    };

    /** Returns true if the key was used. Call for every key down while open. */
    public boolean key(int code, KeyEvent e) {
        if (!isOpen()) return false;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: row = (row + 3) % 4; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: row = (row + 1) % 4; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: col = (col + 2) % 3; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: col = (col + 1) % 3; break;
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: press(row, col); break;
            case KeyEvent.KEYCODE_BUTTON_R1:
                if (t9Seq.length() > 0 && t9Cands.size() > 1) { t9Choice++; t9Show(); }
                else if (pendKey >= 0 || t9Seq.length() > 0) commitPending();
                else if (cursor < buf.length()) cursor++;
                break;
            case KeyEvent.KEYCODE_BUTTON_L1: commitPending(); if (cursor > 0) cursor--; break;
            case KeyEvent.KEYCODE_BUTTON_X: case KeyEvent.KEYCODE_DEL: delete(); break;
            case KeyEvent.KEYCODE_BUTTON_Y: case KeyEvent.KEYCODE_SPACE: commitPending(); insert(" "); break;
            case KeyEvent.KEYCODE_BUTTON_START: case KeyEvent.KEYCODE_ENTER: done(); return true;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                if (e != null && e.getRepeatCount() > 0) return true;
                selectHeld = true; selectLong = false; postDelayed(selectHold, 600); return true;
            case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_ESCAPE:
                close(); if (listener != null) listener.onCancel(); return true;
            default:
                // a real keyboard plugged in still works
                if (e != null && e.getUnicodeChar() != 0) { commitPending(); insert(String.valueOf((char) e.getUnicodeChar())); break; }
                return true;
        }
        invalidate();
        return true;
    }

    public boolean keyUp(int code) {
        if (!isOpen()) return false;
        if (code == KeyEvent.KEYCODE_BUTTON_SELECT && selectHeld) {
            selectHeld = false; removeCallbacks(selectHold);
            if (!selectLong) {
                commitPending();
                mode = t9 ? (mode == LOWER ? UPPER : LOWER) : (mode + 1) % 3;
                flash(mode == LOWER ? "abc" : mode == UPPER ? "ABC" : "123");
            }
            invalidate();
        }
        return true;
    }

    private void done() {
        commitPending(); close();
        if (listener != null) listener.onDone(buf.toString());
    }

    // ---- touch ------------------------------------------------------------------------

    private final RectF[] keyRects = new RectF[12];
    private final RectF[] btnRects = new RectF[6];
    private static final String[] BTN = {"Space", "Delete", "◀", "▶", "Aa/123", "Enter"};

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_UP) return true;
        for (int i = 0; i < 12; i++) if (keyRects[i] != null && keyRects[i].contains(e.getX(), e.getY())) {
            row = i / 3; col = i % 3; press(row, col); invalidate(); return true;
        }
        for (int i = 0; i < 6; i++) if (btnRects[i] != null && btnRects[i].contains(e.getX(), e.getY())) {
            int[] codes = {KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_L1,
                    KeyEvent.KEYCODE_BUTTON_R1, -1, KeyEvent.KEYCODE_BUTTON_START};
            if (codes[i] == -1) { commitPending(); mode = (mode + 1) % 3; invalidate(); }
            else key(codes[i], null);
            return true;
        }
        return true;
    }

    // ---- drawing ------------------------------------------------------------------------

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        c.drawColor(0xB0000000);
        if (pendKey >= 0 && System.currentTimeMillis() - pendTime >= TAP_TIMEOUT) pendKey = -1;

        // text line
        float lx = w * 0.08f, ly = h * 0.08f, lw = w * 0.84f, lh = h * 0.1f;
        tp.setTextSize(h * 0.03f); tp.setAlpha(200);
        c.drawText(prompt, lx, ly - h * 0.015f, tp);
        p.setColor(0xFFF4F4F4);
        c.drawRoundRect(new RectF(lx, ly, lx + lw, ly + lh), 6 * dp, 6 * dp, p);
        String shown = password ? mask() : buf.toString();
        tp.setColor(0xFF111111); tp.setAlpha(255); tp.setTextSize(lh * 0.5f);
        String before = shown.substring(0, Math.min(cursor, shown.length()));
        float scroll = Math.max(0, tp.measureText(before) - (lw - 30 * dp));
        c.save(); c.clipRect(lx, ly, lx + lw, ly + lh);
        float tx = lx + 12 * dp - scroll, ty = ly + lh * 0.68f;
        // highlight the letter still being picked, or the T9 word
        int hs = -1, he = -1;
        if (pendKey >= 0 && cursor > 0) { hs = cursor - 1; he = cursor; }
        if (t9Seq.length() > 0) { hs = t9Start; he = t9Start + t9Len; }
        if (hs >= 0 && he <= shown.length()) {
            float x1 = tx + tp.measureText(shown, 0, hs), x2 = tx + tp.measureText(shown, 0, he);
            p.setColor(0xFF9EC9FF); c.drawRect(x1, ly + lh * 0.18f, x2, ly + lh * 0.82f, p);
        }
        c.drawText(shown, tx, ty, tp);
        float cx = tx + tp.measureText(before);
        p.setColor(0xFF1C3D8C); c.drawRect(cx, ly + lh * 0.15f, cx + 2 * dp, ly + lh * 0.85f, p);
        c.restore();
        tp.setColor(Color.WHITE);

        // mode badge
        tp.setTextSize(h * 0.03f); tp.setTextAlign(Paint.Align.RIGHT);
        String badge = (t9 ? "T9  " : "") + (mode == LOWER ? "abc" : mode == UPPER ? "ABC" : "123");
        c.drawText(badge, lx + lw, ly - h * 0.015f, tp);
        tp.setTextAlign(Paint.Align.LEFT);

        // keypad
        float kw = h * 0.2f, kh = h * 0.13f, gap = h * 0.015f;
        float gx = (w - (kw * 3 + gap * 2)) / 2f, gy = h * 0.26f;
        for (int r = 0; r < 4; r++) for (int col2 = 0; col2 < 3; col2++) {
            RectF k = new RectF(gx + col2 * (kw + gap), gy + r * (kh + gap), gx + col2 * (kw + gap) + kw, gy + r * (kh + gap) + kh);
            keyRects[r * 3 + col2] = k;
            boolean on = r == row && col2 == col;
            p.setColor(on ? 0xFFFFFFFF : 0x40FFFFFF);
            c.drawRoundRect(k, 8 * dp, 8 * dp, p);
            tp.setColor(on ? 0xFF111111 : Color.WHITE);
            String label = mode == NUMBERS ? NUM[r][col2] : applyCase(KEYS[r][col2]);
            tp.setTextSize(kh * (label.length() > 5 ? 0.3f : 0.4f));
            tp.setTextAlign(Paint.Align.CENTER);
            c.drawText(label, k.centerX(), k.centerY() + kh * 0.14f, tp);
            tp.setTextAlign(Paint.Align.LEFT);
        }
        tp.setColor(Color.WHITE);

        // button help + touch buttons
        float by = gy + 4 * (kh + gap) + gap, bw = (w * 0.84f - gap * 5) / 6f, bh = h * 0.08f;
        String[] hint = {"Y", "X", "L1", "R1", "Select", "Start"};
        for (int i = 0; i < 6; i++) {
            RectF b = new RectF(lx + i * (bw + gap), by, lx + i * (bw + gap) + bw, by + bh);
            btnRects[i] = b;
            p.setColor(0x30FFFFFF); c.drawRoundRect(b, 6 * dp, 6 * dp, p);
            tp.setTextSize(bh * 0.34f); tp.setTextAlign(Paint.Align.CENTER);
            c.drawText(hint[i] + "  " + BTN[i], b.centerX(), b.centerY() + bh * 0.12f, tp);
        }
        tp.setTextAlign(Paint.Align.LEFT);
        tp.setTextSize(h * 0.026f); tp.setAlpha(170);
        c.drawText("A press   B cancel   hold Select: T9" + (t9 ? "   R1: next word" : ""), lx, h - h * 0.025f, tp);
        tp.setAlpha(255);

        if (toast != null && System.currentTimeMillis() < toastUntil) {
            tp.setTextSize(h * 0.05f); tp.setTextAlign(Paint.Align.CENTER);
            p.setColor(0xE0000000);
            float tw = tp.measureText(toast);
            c.drawRoundRect(new RectF(w / 2f - tw / 2 - 30 * dp, h * 0.45f, w / 2f + tw / 2 + 30 * dp, h * 0.57f), 10 * dp, 10 * dp, p);
            c.drawText(toast, w / 2f, h * 0.53f, tp);
            tp.setTextAlign(Paint.Align.LEFT);
        }
    }

    private String mask() {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < buf.length(); i++) s.append((pendKey >= 0 && i == cursor - 1) ? buf.charAt(i) : '•');
        return s.toString();
    }
}

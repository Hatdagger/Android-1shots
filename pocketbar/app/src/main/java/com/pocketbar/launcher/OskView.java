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
        if (getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) {
            systemKeyboard(prompt, initial, password, l); return;   // portrait: the user's own keyboard
        }
        this.prompt = prompt; this.password = password; this.listener = l;
        buf.setLength(0); if (initial != null) buf.append(initial);
        cursor = buf.length(); pendKey = -1; t9Seq.setLength(0);
        row = 1; col = 1;
        setVisibility(VISIBLE); bringToFront(); invalidate();
    }

    /** Portrait: a plain text box that brings up the user's default Android keyboard. */
    private void systemKeyboard(String prompt, String initial, boolean password, Listener l) {
        final android.widget.EditText et = new android.widget.EditText(getContext());
        et.setSingleLine(true);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | (password ? android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD : 0));
        if (initial != null) { et.setText(initial); et.setSelection(initial.length()); }
        final boolean[] done = {false};
        final android.app.AlertDialog d = new android.app.AlertDialog.Builder(getContext())
                .setTitle(prompt).setView(et)
                .setPositiveButton("OK", (x, w) -> { done[0] = true; l.onDone(et.getText().toString()); })
                .setNegativeButton("Cancel", null)
                .create();
        d.setOnDismissListener(x -> { if (!done[0]) l.onCancel(); });   // on the dialog itself: works back to Android 4.1
        et.setOnEditorActionListener((v, a, e) -> {
            done[0] = true; l.onDone(et.getText().toString()); d.dismiss(); return true; });
        if (d.getWindow() != null) d.getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.show();
        et.requestFocus();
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
        if (showHelp) { showHelp = false; invalidate(); return true; }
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
    private final RectF[] btnRects = new RectF[8];
    // top two rows of the PSP keyboard: Mode, Enter, Cancel / ◀, Space, ▶, Delete, ?
    private static final int B_MODE = 0, B_ENTER = 1, B_CANCEL = 2, B_LEFT = 3, B_SPACE = 4, B_RIGHT = 5, B_DEL = 6, B_HELP = 7;
    private boolean showHelp;

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_UP) return true;
        if (showHelp) { showHelp = false; invalidate(); return true; }
        for (int i = 0; i < 12; i++) if (keyRects[i] != null && keyRects[i].contains(e.getX(), e.getY())) {
            row = i / 3; col = i % 3; press(row, col); invalidate(); return true;
        }
        for (int i = 0; i < 8; i++) if (btnRects[i] != null && btnRects[i].contains(e.getX(), e.getY())) {
            switch (i) {
                case B_MODE: commitPending(); mode = t9 ? (mode == LOWER ? UPPER : LOWER) : (mode + 1) % 3; break;
                case B_ENTER: key(KeyEvent.KEYCODE_BUTTON_START, null); break;
                case B_CANCEL: key(KeyEvent.KEYCODE_BUTTON_B, null); break;
                case B_LEFT: key(KeyEvent.KEYCODE_BUTTON_L1, null); break;
                case B_SPACE: key(KeyEvent.KEYCODE_BUTTON_Y, null); break;
                case B_RIGHT: key(KeyEvent.KEYCODE_BUTTON_R1, null); break;
                case B_DEL: key(KeyEvent.KEYCODE_BUTTON_X, null); break;
                case B_HELP: showHelp = true; break;
            }
            invalidate(); return true;
        }
        return true;
    }

    // ---- drawing: the PSP's light-blue keyboard --------------------------------------------

    private final android.graphics.Path stripe = new android.graphics.Path();

    /** Shiny pale key with the label in the bottom-right corner, like the PSP. */
    private void drawKey(Canvas c, RectF k0, String label, boolean on, int base, String badge) {
        float r = 4 * dp;
        RectF k = new RectF(k0);
        if (on) {
            // the key you're on: grows a little, glows, and turns deep blue like the PSP's cursor key
            k.inset(-3 * dp, -3 * dp);
            p.setColor(0x55FFFFFF); c.drawRoundRect(new RectF(k.left - 4 * dp, k.top - 4 * dp, k.right + 4 * dp, k.bottom + 4 * dp), r * 2, r * 2, p);
            p.setShader(new android.graphics.LinearGradient(0, k.top, 0, k.bottom, 0xFF4F8FE6, 0xFF1C4FA8, android.graphics.Shader.TileMode.CLAMP));
        } else {
            p.setShader(new android.graphics.LinearGradient(0, k.top, 0, k.bottom, lighten(base, 0.45f), base, android.graphics.Shader.TileMode.CLAMP));
        }
        c.drawRoundRect(k, r, r, p); p.setShader(null);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth((on ? 3 : 1) * dp);
        p.setColor(on ? 0xFFFFFFFF : 0x50FFFFFF); c.drawRoundRect(k, r, r, p); p.setStyle(Paint.Style.FILL);
        tp.setColor(on ? Color.WHITE : 0xFF1E5BB8); tp.setFakeBoldText(true);
        tp.setTextSize(Math.min(k.height() * 0.42f, k.width() / Math.max(3.2f, label.length() * 0.62f)));
        tp.setTextAlign(Paint.Align.RIGHT);
        c.drawText(label, k.right - 7 * dp, k.bottom - k.height() * 0.2f, tp);
        tp.setFakeBoldText(false);
        if (badge != null) {
            int bc = on ? 0xFFDDE8FF : 0xFF4A6E9E;
            tp.setTextSize(k.height() * 0.26f); tp.setTextAlign(Paint.Align.LEFT); tp.setColor(bc);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1 * dp); p.setColor(bc);
            float bw = tp.measureText(badge) + 6 * dp;
            c.drawRect(k.left + 5 * dp, k.top + 4 * dp, k.left + 5 * dp + bw, k.top + 4 * dp + k.height() * 0.3f, p);
            p.setStyle(Paint.Style.FILL);
            c.drawText(badge, k.left + 8 * dp, k.top + 4 * dp + k.height() * 0.24f, tp);
        }
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private static int lighten(int c, float f) {
        return Color.rgb((int) (Color.red(c) + (255 - Color.red(c)) * f), (int) (Color.green(c) + (255 - Color.green(c)) * f), (int) (Color.blue(c) + (255 - Color.blue(c)) * f));
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (pendKey >= 0 && System.currentTimeMillis() - pendTime >= TAP_TIMEOUT) pendKey = -1;

        // sky-blue background with faint diagonal stripes
        p.setShader(new android.graphics.LinearGradient(0, 0, 0, h, 0xFFA9D3F2, 0xFF7FB6E2, android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p); p.setShader(null);
        p.setColor(0x14FFFFFF); p.setStrokeWidth(3 * dp); p.setStyle(Paint.Style.STROKE);
        for (float x = -h; x < w; x += 9 * dp) c.drawLine(x, h, x + h, 0, p);
        p.setStyle(Paint.Style.FILL);

        float pad = h * 0.05f, gap = h * 0.018f;
        float leftW = Math.min(w * 0.5f, h * 1.05f);
        float kw = (leftW - gap * 2) / 3f;
        float topH = h * 0.12f, arrowH = h * 0.11f, keyH = (h - pad * 2 - topH - arrowH - gap * 6) / 4f;
        float x0 = pad, y = pad;

        // row 1: mode / Enter / Cancel
        String modeName = mode == LOWER ? "abc" : mode == UPPER ? "ABC" : "123";
        float tw = (leftW - gap * 2) / 3f;
        btnRects[B_MODE] = new RectF(x0, y, x0 + tw, y + topH);
        btnRects[B_ENTER] = new RectF(x0 + tw + gap, y, x0 + tw * 2 + gap, y + topH);
        btnRects[B_CANCEL] = new RectF(x0 + (tw + gap) * 2, y, x0 + tw * 3 + gap * 2, y + topH);
        drawKey(c, btnRects[B_MODE], (t9 ? "T9 " : "") + modeName, false, 0xFF7EC3EE, "SELECT");
        drawKey(c, btnRects[B_ENTER], "Enter", false, 0xFFB6CC4A, "START");
        drawKey(c, btnRects[B_CANCEL], "Cancel", false, 0xFFB6CC4A, "○");
        y += topH + gap;

        // row 2: ◀  Space  ▶  Delete  ?
        float aw = (leftW - gap * 4) / 5f;
        String[] al = {"◀", "␣", "▶", "⇤", "?"}; String[] ab = {"L", "△", "R", "□", null};
        int[] ids = {B_LEFT, B_SPACE, B_RIGHT, B_DEL, B_HELP};
        for (int i = 0; i < 5; i++) {
            RectF r = new RectF(x0 + i * (aw + gap), y, x0 + i * (aw + gap) + aw, y + arrowH);
            btnRects[ids[i]] = r;
            drawKey(c, r, al[i], false, 0xFF6FB8EC, ab[i]);
        }
        y += arrowH + gap;

        // keypad
        RectF selKey = null; String selLabel = null;
        for (int r = 0; r < 4; r++) for (int col2 = 0; col2 < 3; col2++) {
            RectF k = new RectF(x0 + col2 * (kw + gap), y + r * (keyH + gap), x0 + col2 * (kw + gap) + kw, y + r * (keyH + gap) + keyH);
            keyRects[r * 3 + col2] = k;
            String label = mode == NUMBERS ? NUM[r][col2] : applyCase(KEYS[r][col2]);
            if (mode != NUMBERS && r < 3 && !(r == 0 && col2 == 0)) label = label.toUpperCase();   // PSP shows "ABC2"
            if (r == row && col2 == col) { selKey = k; selLabel = label; continue; }
            drawKey(c, k, label, false, 0xFFC9DAEC, null);
        }
        if (selKey != null) drawKey(c, selKey, selLabel, true, 0, null);

        // right side: text box
        float rx = x0 + leftW + gap * 2, rw = w - rx - pad, ry = pad, rh = h * 0.42f;
        RectF box = new RectF(rx, ry, rx + rw, ry + rh);
        p.setColor(0xFFF6F8FA); c.drawRect(box, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f * dp); p.setColor(0xFFFFFFFF); c.drawRect(box, p); p.setStyle(Paint.Style.FILL);
        String shown = password ? mask() : buf.toString();
        tp.setTextSize(Math.min(h * 0.06f, rw / 16f)); tp.setColor(0xFF3A4250);
        // wrap the text into lines that fit the box, tracking where the cursor lands
        float lineH = tp.getTextSize() * 1.35f, tx = rx + 10 * dp, maxW = rw - 26 * dp;
        int hs = -1, he = -1;
        if (pendKey >= 0 && cursor > 0) { hs = cursor - 1; he = cursor; }
        if (t9Seq.length() > 0) { hs = t9Start; he = t9Start + t9Len; }
        java.util.List<int[]> lines = new java.util.ArrayList<>();
        int st = 0;
        while (st < shown.length()) {
            int n = Math.max(1, tp.breakText(shown, st, shown.length(), true, maxW, null));
            lines.add(new int[]{st, st + n}); st += n;
        }
        if (lines.isEmpty() || (cursor == shown.length() && tp.measureText(shown, lines.get(lines.size() - 1)[0], shown.length()) > maxW - 4 * dp))
            lines.add(new int[]{shown.length(), shown.length()});
        int curLine = lines.size() - 1;
        for (int i = 0; i < lines.size(); i++) if (cursor >= lines.get(i)[0] && cursor <= lines.get(i)[1]) { curLine = i; break; }
        int maxLines = Math.max(1, (int) ((rh - 16 * dp) / lineH));
        int first = Math.max(0, curLine - maxLines + 1);
        c.save(); c.clipRect(box);
        for (int i = first; i < lines.size() && i < first + maxLines; i++) {
            int a = lines.get(i)[0], b = lines.get(i)[1];
            float ly = ry + 10 * dp + (i - first + 1) * lineH - lineH * 0.25f;
            if (hs >= 0 && he > a && hs < b) {
                float x1 = tx + tp.measureText(shown, a, Math.max(a, hs)), x2 = tx + tp.measureText(shown, a, Math.min(b, he));
                p.setColor(0xFFFFE070); c.drawRect(x1, ly - tp.getTextSize(), x2, ly + tp.getTextSize() * 0.25f, p);
            }
            c.drawText(shown, a, b, tx, ly, tp);
            if (i == curLine) {
                float cx = tx + tp.measureText(shown, a, Math.min(cursor, b));
                // the PSP's little ◁ cursor
                android.graphics.Path tri = new android.graphics.Path();
                float ts = tp.getTextSize() * 0.4f, cy = ly - tp.getTextSize() * 0.35f;
                tri.moveTo(cx + 2 * dp, cy); tri.lineTo(cx + 2 * dp + ts, cy - ts * 0.8f); tri.lineTo(cx + 2 * dp + ts, cy + ts * 0.8f); tri.close();
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.4f * dp); p.setColor(0xFF6A7A90); c.drawPath(tri, p); p.setStyle(Paint.Style.FILL);
            }
        }
        c.restore();

        // candidates: the letters on the current key, or T9 word choices
        float cy0 = ry + rh + gap, ch = h * 0.3f;
        String cand = null;
        if (t9Seq.length() > 0 && t9Cands.size() > 0) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < t9Cands.size(); i++) sb.append(i == t9Choice % t9Cands.size() ? "[" + applyCase(t9Cands.get(i)) + "]" : applyCase(t9Cands.get(i))).append("   ");
            cand = sb.toString();
        } else if (mode != NUMBERS) {
            String set = applyCase(KEYS[row][col]); StringBuilder sb = new StringBuilder();
            for (int i = 0; i < set.length(); i++) {
                String ch1 = String.valueOf(set.charAt(i));
                sb.append(pendKey == row * 3 + col && i == pendIdx ? "[" + ch1 + "]" : ch1).append("  ");
            }
            cand = sb.toString();
        }
        if (cand != null) {
            RectF cb = new RectF(rx + 6 * dp, cy0, rx + rw - 6 * dp, cy0 + ch);
            p.setColor(0xFF52B4DE); c.drawRect(cb, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * dp); p.setColor(0xFFF4F8FB); c.drawRect(cb, p); p.setStyle(Paint.Style.FILL);
            tp.setColor(Color.WHITE); tp.setTextSize(Math.min(h * 0.05f, rw / 18f)); tp.setFakeBoldText(true);
            float ly = cb.top + tp.getTextSize() * 1.5f; int s0 = 0;
            while (s0 < cand.length() && ly < cb.bottom) {
                int n = Math.max(1, tp.breakText(cand, s0, cand.length(), true, cb.width() - 24 * dp, null));
                c.drawText(cand, s0, s0 + n, cb.left + 12 * dp, ly, tp); s0 += n; ly += tp.getTextSize() * 1.4f;
            }
            tp.setFakeBoldText(false);
        }

        // label bottom-right, like "Address" on the PSP
        tp.setTextSize(h * 0.05f); tp.setColor(0xCCFFFFFF); tp.setTextAlign(Paint.Align.RIGHT);
        c.drawText(prompt, rx + rw, h - pad - h * 0.02f, tp);
        p.setColor(0xCCFFFFFF); c.drawRect(rx, h - pad, rx + rw, h - pad + 1.5f * dp, p);
        tp.setTextAlign(Paint.Align.LEFT);

        if (showHelp) drawHelp(c, w, h);

        if (toast != null && System.currentTimeMillis() < toastUntil) {
            tp.setTextSize(h * 0.05f); tp.setTextAlign(Paint.Align.CENTER); tp.setColor(Color.WHITE);
            p.setColor(0xE0203050);
            float tw2 = tp.measureText(toast);
            c.drawRoundRect(new RectF(w / 2f - tw2 / 2 - 30 * dp, h * 0.45f, w / 2f + tw2 / 2 + 30 * dp, h * 0.57f), 10 * dp, 10 * dp, p);
            c.drawText(toast, w / 2f, h * 0.53f, tp);
            tp.setTextAlign(Paint.Align.LEFT);
        }
    }

    private void drawHelp(Canvas c, int w, int h) {
        p.setColor(0xF0E8F2FA); RectF r = new RectF(w * 0.12f, h * 0.1f, w * 0.88f, h * 0.9f);
        c.drawRoundRect(r, 12 * dp, 12 * dp, p);
        String[][] rows = {{"D-pad", "Pick a key"}, {"✕ (A)", "Type (again for the next letter)"}, {"R", "Lock the letter in / move right"},
                {"L", "Move left"}, {"□ (X)", "Delete"}, {"△ (Y)", "Space"}, {"START", "Enter"}, {"○ (B)", "Cancel"},
                {"SELECT", "abc / ABC / 123"}, {"Hold SELECT", "T9 word guessing on / off"}};
        float y = r.top + h * 0.09f, step = (r.height() - h * 0.12f) / rows.length, mid = r.left + r.width() * 0.36f;
        tp.setTextSize(Math.min(step * 0.55f, h * 0.045f));
        for (String[] row2 : rows) {
            tp.setColor(0xFF1E5BB8); tp.setTextAlign(Paint.Align.RIGHT); c.drawText(row2[0], mid, y, tp);
            tp.setColor(0xFF2B2F36); tp.setTextAlign(Paint.Align.LEFT); c.drawText(":  " + row2[1], mid + 8 * dp, y, tp);
            y += step;
        }
    }

    private String mask() {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < buf.length(); i++) s.append((pendKey >= 0 && i == cursor - 1) ? buf.charAt(i) : '•');
        return s.toString();
    }
}

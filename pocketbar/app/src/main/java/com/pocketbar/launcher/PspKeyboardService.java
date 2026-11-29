package com.pocketbar.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * The PSP keyboard as a system keyboard, for every app. Same keys and buttons as in PocketBar:
 *   D-pad move · A press (again = next letter) · R1 lock letter / cursor right · L1 cursor left
 *   X delete · Y space · Start enter · B hide · Select tap abc/ABC/123 · Select hold T9 on/off
 * The letter being picked is shown underlined in the app's own text box.
 */
public class PspKeyboardService extends InputMethodService {

    private static final String[][] KEYS = {
            {".,?!'-1", "abc2", "def3"},
            {"ghi4", "jkl5", "mno6"},
            {"pqrs7", "tuv8", "wxyz9"},
            {"@/:_*#", "0", "()&+=\""},
    };
    private static final String[][] NUM = {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}, {".", "0", "-"}};
    private static final int LOWER = 0, UPPER = 1, NUMBERS = 2;
    private static final long TAP_TIMEOUT = 1000;

    private Pad pad;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int row = 1, col = 1, mode = LOWER;
    private boolean t9;
    private int pendKey = -1, pendIdx; private long pendTime;
    private final StringBuilder t9Seq = new StringBuilder();
    private int t9Choice; private List<String> t9Cands = new ArrayList<>();
    private String toast; private long toastUntil;
    private static HashMap<String, List<String>> dict;

    @Override public void onCreate() {
        super.onCreate();
        new Thread(() -> loadDict(getApplicationContext())).start();
    }

    @Override public boolean onEvaluateFullscreenMode() { return false; } // keep the app visible in landscape

    @Override public View onCreateInputView() { pad = new Pad(this); return pad; }

    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        pendKey = -1; t9Seq.setLength(0);
        int cls = info.inputType & EditorInfo.TYPE_MASK_CLASS;
        if (cls == EditorInfo.TYPE_CLASS_NUMBER || cls == EditorInfo.TYPE_CLASS_PHONE) mode = NUMBERS;
        else if (mode == NUMBERS) mode = LOWER;
        if (pad != null) pad.invalidate();
    }

    @Override public void onFinishInput() { commit(); super.onFinishInput(); }

    // ---- dictionary for T9 ---------------------------------------------------------------

    private static synchronized void loadDict(Context c) {
        if (dict != null) return;
        HashMap<String, List<String>> d = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("words.txt")))) {
            String w;
            while ((w = r.readLine()) != null) {
                w = w.trim();
                String seq = digits(w);
                if (w.isEmpty() || seq == null) continue;
                List<String> l = d.get(seq);
                if (l == null) { l = new ArrayList<>(2); d.put(seq, l); }
                if (l.size() < 8) l.add(w);
            }
        } catch (Exception ignored) { }
        dict = d;
    }

    private static String letters(int digit) { String s = KEYS[(digit - 1) / 3][(digit - 1) % 3]; return s.substring(0, s.length() - 1); }

    private static String digits(String w) {
        StringBuilder s = new StringBuilder();
        for (char ch : w.toLowerCase().toCharArray()) {
            int k = -1;
            for (int i = 2; i <= 9; i++) if (letters(i).indexOf(ch) >= 0) { k = i; break; }
            if (k < 0) return null;
            s.append(k);
        }
        return s.toString();
    }

    // ---- typing into the app -----------------------------------------------------------------

    private InputConnection ic() { return getCurrentInputConnection(); }
    private String cased(String s) { return mode == UPPER ? s.toUpperCase() : s; }

    /** Lock in whatever letter or T9 word is still being picked. */
    private void commit() {
        InputConnection ic = ic();
        if ((pendKey >= 0 || t9Seq.length() > 0) && ic != null) ic.finishComposingText();
        pendKey = -1; t9Seq.setLength(0);
    }

    private void press(int r, int c) {
        InputConnection ic = ic(); if (ic == null) return;
        if (mode == NUMBERS) { commit(); ic.commitText(NUM[r][c], 1); return; }
        int key = r * 3 + c;
        String set = KEYS[r][c];
        if (t9 && key >= 1 && key <= 8) {
            pendKey = -1;
            t9Seq.append(key + 1); t9Choice = 0;
            showT9(); return;
        }
        if (t9Seq.length() > 0) commit();
        long now = System.currentTimeMillis();
        if (pendKey == key && now - pendTime < TAP_TIMEOUT) pendIdx = (pendIdx + 1) % set.length();
        else { commit(); pendKey = key; pendIdx = 0; }
        ic.setComposingText(cased(String.valueOf(set.charAt(pendIdx))), 1);
        pendTime = now;
        final long stamp = now;
        ui.postDelayed(() -> { if (pendKey >= 0 && pendTime == stamp) { commit(); if (pad != null) pad.invalidate(); } }, TAP_TIMEOUT);
    }

    private void showT9() {
        String seq = t9Seq.toString();
        t9Cands = new ArrayList<>();
        if (dict != null && dict.containsKey(seq)) t9Cands.addAll(dict.get(seq));
        if (t9Cands.isEmpty()) {
            StringBuilder s = new StringBuilder();
            for (char ch : seq.toCharArray()) s.append(letters(ch - '0').charAt(0));
            t9Cands.add(s.toString());
        }
        InputConnection ic = ic();
        if (ic != null) ic.setComposingText(cased(t9Cands.get(t9Choice % t9Cands.size())), 1);
    }

    private void delete() {
        InputConnection ic = ic(); if (ic == null) return;
        if (t9Seq.length() > 0) {
            t9Seq.setLength(t9Seq.length() - 1);
            if (t9Seq.length() == 0) { ic.setComposingText("", 1); ic.finishComposingText(); }
            else { t9Choice = 0; showT9(); }
            return;
        }
        if (pendKey >= 0) { ic.setComposingText("", 1); ic.finishComposingText(); pendKey = -1; return; }
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL);
    }

    private void enter() {
        commit();
        EditorInfo ei = getCurrentInputEditorInfo();
        int action = ei != null ? ei.imeOptions & EditorInfo.IME_MASK_ACTION : EditorInfo.IME_ACTION_NONE;
        boolean multiLine = ei != null && (ei.inputType & EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        boolean noAction = ei != null && (ei.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0;
        if (!multiLine && !noAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED && ic() != null)
            ic().performEditorAction(action);
        else sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
    }

    private void flash(String s) { toast = s; toastUntil = System.currentTimeMillis() + 1200; if (pad != null) pad.postDelayed(pad::invalidate, 1250); }

    // ---- buttons ---------------------------------------------------------------------------

    private boolean selectHeld, selectLong;
    private final Runnable selectHold = () -> {
        selectLong = true; commit(); t9 = !t9;
        if (t9 && mode == NUMBERS) mode = LOWER;
        flash(t9 ? "T9 on" : "Multi-tap"); if (pad != null) pad.invalidate();
    };

    private boolean ours(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN: case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BUTTON_X: case KeyEvent.KEYCODE_BUTTON_Y:
            case KeyEvent.KEYCODE_BUTTON_L1: case KeyEvent.KEYCODE_BUTTON_R1: case KeyEvent.KEYCODE_BUTTON_START:
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                return true;
        }
        return false;
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (isInputViewShown() && ours(code) && Keys.drop(e, true)) return true;
        if (!isInputViewShown() || !ours(code)) return super.onKeyDown(code, e);
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: row = (row + 3) % 4; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: row = (row + 1) % 4; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: col = (col + 2) % 3; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: col = (col + 1) % 3; break;
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: press(row, col); break;
            case KeyEvent.KEYCODE_BUTTON_R1:
                if (t9Seq.length() > 0 && t9Cands.size() > 1) { t9Choice++; showT9(); }
                else if (pendKey >= 0 || t9Seq.length() > 0) commit();
                else sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_RIGHT);
                break;
            case KeyEvent.KEYCODE_BUTTON_L1: commit(); sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_LEFT); break;
            case KeyEvent.KEYCODE_BUTTON_X: delete(); break;
            case KeyEvent.KEYCODE_BUTTON_Y: commit(); if (ic() != null) ic().commitText(" ", 1); break;
            case KeyEvent.KEYCODE_BUTTON_START: enter(); break;
            case KeyEvent.KEYCODE_BUTTON_B: commit(); requestHideSelf(0); break;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                if (e.getRepeatCount() == 0) { selectHeld = true; selectLong = false; ui.postDelayed(selectHold, 600); }
                return true;
        }
        if (pad != null) pad.invalidate();
        return true;
    }

    @Override public boolean onKeyUp(int code, KeyEvent e) {
        Keys.drop(e);
        if (!isInputViewShown() || !ours(code)) return super.onKeyUp(code, e);
        if (code == KeyEvent.KEYCODE_BUTTON_SELECT && selectHeld) {
            selectHeld = false; ui.removeCallbacks(selectHold);
            if (!selectLong) {
                commit();
                mode = t9 ? (mode == LOWER ? UPPER : LOWER) : (mode + 1) % 3;
                flash(mode == LOWER ? "abc" : mode == UPPER ? "ABC" : "123");
            }
            if (pad != null) pad.invalidate();
        }
        return true;
    }

    // ---- the keypad panel ------------------------------------------------------------------------

    private class Pad extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float dp;
        private final RectF[] keys = new RectF[12], btns = new RectF[6];
        private final String[] hint = {"Y", "X", "L1", "R1", "Select", "Start"};
        private final String[] name = {"Space", "Delete", "◀", "▶", "Aa/123", "Enter"};

        Pad(Context c) { super(c); dp = c.getResources().getDisplayMetrics().density; tp.setColor(Color.WHITE); }

        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            int screenH = getResources().getDisplayMetrics().heightPixels;
            setMeasuredDimension(w, (int) (screenH * 0.46f));
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() != MotionEvent.ACTION_UP) return true;
            for (int i = 0; i < 12; i++) if (keys[i] != null && keys[i].contains(e.getX(), e.getY())) {
                row = i / 3; col = i % 3; press(row, col); invalidate(); return true;
            }
            for (int i = 0; i < 6; i++) if (btns[i] != null && btns[i].contains(e.getX(), e.getY())) {
                switch (i) {
                    case 0: commit(); if (ic() != null) ic().commitText(" ", 1); break;
                    case 1: delete(); break;
                    case 2: commit(); sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_LEFT); break;
                    case 3: if (pendKey >= 0 || t9Seq.length() > 0) commit(); else sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_RIGHT); break;
                    case 4: commit(); mode = (mode + 1) % 3; break;
                    case 5: enter(); break;
                }
                invalidate(); return true;
            }
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            c.drawColor(0xF0101830);
            p.setColor(0x55FFFFFF); c.drawRect(0, 0, w, 1.5f * dp, p);
            float gap = h * 0.025f, kh = h * 0.17f, kw = kh * 1.55f;
            float gx = w * 0.06f, gy = gap * 1.5f;
            for (int r = 0; r < 4; r++) for (int k = 0; k < 3; k++) {
                RectF b = new RectF(gx + k * (kw + gap), gy + r * (kh + gap), gx + k * (kw + gap) + kw, gy + r * (kh + gap) + kh);
                keys[r * 3 + k] = b;
                boolean on = r == row && k == col;
                p.setColor(on ? 0xFFFFFFFF : 0x40FFFFFF);
                c.drawRoundRect(b, 8 * dp, 8 * dp, p);
                String label = mode == NUMBERS ? NUM[r][k] : cased(KEYS[r][k]);
                tp.setColor(on ? 0xFF111111 : Color.WHITE);
                tp.setTextSize(kh * (label.length() > 5 ? 0.32f : 0.42f)); tp.setTextAlign(Paint.Align.CENTER);
                c.drawText(label, b.centerX(), b.centerY() + kh * 0.15f, tp);
            }
            // buttons and help on the right
            float bx = gx + 3 * (kw + gap) + gap * 2, bw = w - bx - w * 0.04f, bh = kh * 0.62f;
            tp.setColor(Color.WHITE);
            for (int i = 0; i < 6; i++) {
                RectF b = new RectF(bx + (i % 2) * (bw / 2 + gap / 2), gy + (i / 2) * (bh + gap), bx + (i % 2) * (bw / 2 + gap / 2) + bw / 2 - gap / 2, gy + (i / 2) * (bh + gap) + bh);
                btns[i] = b;
                p.setColor(0x30FFFFFF); c.drawRoundRect(b, 6 * dp, 6 * dp, p);
                tp.setTextSize(bh * 0.36f); tp.setTextAlign(Paint.Align.CENTER);
                c.drawText(hint[i] + "  " + name[i], b.centerX(), b.centerY() + bh * 0.13f, tp);
            }
            tp.setTextAlign(Paint.Align.LEFT); tp.setTextSize(h * 0.06f);
            float ty = gy + 3 * (bh + gap) + h * 0.08f;
            c.drawText((t9 ? "T9  " : "Multi-tap  ") + (mode == LOWER ? "abc" : mode == UPPER ? "ABC" : "123"), bx, ty, tp);
            tp.setTextSize(h * 0.045f); tp.setAlpha(170);
            c.drawText("A press   B hide", bx, ty + h * 0.08f, tp);
            c.drawText("hold Select: T9" + (t9 ? "   R1: next word" : ""), bx, ty + h * 0.15f, tp);
            tp.setAlpha(255);
            if (toast != null && System.currentTimeMillis() < toastUntil) {
                tp.setTextSize(h * 0.09f); tp.setTextAlign(Paint.Align.CENTER);
                float tw = tp.measureText(toast);
                p.setColor(0xE0000000);
                c.drawRoundRect(new RectF(w / 2f - tw / 2 - 30 * dp, h * 0.38f, w / 2f + tw / 2 + 30 * dp, h * 0.6f), 10 * dp, 10 * dp, p);
                c.drawText(toast, w / 2f, h * 0.53f, tp);
                tp.setTextAlign(Paint.Align.LEFT);
            }
        }
    }
}

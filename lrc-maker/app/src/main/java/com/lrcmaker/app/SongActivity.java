package com.lrcmaker.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** One song: play it with its lyrics, make them, tap the times in by hand, and fix mistakes. */
public class SongActivity extends Activity implements WorkService.Listener {
    /** People tap a moment after they hear the line start. */
    private static final long REACTION = 120;

    private Song song;
    private Lrc lrc = new Lrc();
    private boolean dirty, tapping, following = true, dragging;
    private int current = -2, selected = -1, next;
    private final ArrayList<Integer> tapped = new ArrayList<>();
    private final ArrayList<Long> before = new ArrayList<>();

    private MediaPlayer player;
    private boolean prepared, playWhenReady;
    private AudioManager audio;
    private Object focus;
    private final Handler h = new Handler(Looper.getMainLooper());

    private LinearLayout lines, actions, linePanel, tapPanel, work, blank;
    private ScrollView scroll;
    private TextView time, length, save, stage, lineTitle, note, blankText;
    private Button play, tap, slow;
    private SeekBar seek;
    private ProgressBar bar;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.frame(this);
        song = new Song();
        song.path = getIntent().getStringExtra("path");
        song.title = getIntent().getStringExtra("title");
        song.artist = getIntent().getStringExtra("artist");
        song.album = getIntent().getStringExtra("album");
        song.duration = getIntent().getLongExtra("duration", 0);
        song.tagged = getIntent().getBooleanExtra("tagged", true);
        if (song.path == null) { finish(); return; }
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        build();
        if (b != null && b.getString("lrc") != null) { lrc = fromState(b); dirty = b.getBoolean("dirty"); }
        else read();
        show();
        openPlayer(b == null ? 0 : b.getInt("at"));
    }

    @Override protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        int n = lrc.lines.size();
        long[] t = new long[n];
        for (int i = 0; i < n; i++) t[i] = lrc.lines.get(i).time;
        b.putString("lrc", text(false));
        b.putLongArray("times", t);
        b.putBoolean("dirty", dirty); b.putBoolean("google", lrc.google);
        b.putInt("at", (int) now());
    }

    private Lrc fromState(Bundle b) {
        Lrc l = new Lrc();
        long[] t = b.getLongArray("times");
        l.google = b.getBoolean("google");
        String[] s = b.getString("lrc").split("\n", -1);
        for (int i = 0; t != null && i < t.length && i < s.length; i++) l.lines.add(new Lrc.Line(t[i], s[i]));
        return l;
    }

    private String text(boolean trim) {
        StringBuilder x = new StringBuilder();
        for (Lrc.Line l : lrc.lines) x.append(l.text).append('\n');
        return trim ? x.toString().trim() : x.toString();
    }

    private void read() {
        File f = song.lrc();
        lrc = new Lrc();
        if (f.exists()) try { lrc = Lrc.parse(Store.read(f)); } catch (Exception e) { toast("Couldn't read the lyrics file: " + e.getMessage()); }
        dirty = false;
    }

    @Override protected void onResume() {
        super.onResume();
        WorkService.listen(this, true);
        onWork();
        h.post(tick);
    }

    @Override protected void onPause() {
        super.onPause();
        WorkService.listen(this, false);
        h.removeCallbacks(tick);
        pause();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (player != null) player.release();
        player = null;
        dropFocus();
    }

    // ------------------------------------------------------------ the screen

    private void build() {
        LinearLayout page = Ui.col(this);
        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        TextView back = Ui.link(this, "\u2190", v -> onBackPressed());
        back.setTextSize(22);
        back.setContentDescription("Back");
        top.addView(back);
        LinearLayout n = Ui.col(this);
        n.addView(Ui.one(Ui.bold(Ui.text(this, song.title, 18, Ui.TEXT))));
        n.addView(Ui.one(Ui.text(this, song.artist.isEmpty() ? new File(song.path).getParentFile().getName() : song.artist, 14, Ui.DIM)));
        top.addView(n, Ui.lp(0, Ui.WRAP, 1));
        save = Ui.link(this, "Save", v -> save());
        save.setTextColor(Ui.SUNG);
        top.addView(save);
        top.addView(Ui.link(this, "More", v -> more()));
        page.addView(top);

        note = Ui.text(this, "", 14, Ui.WARN);
        note.setPadding(Ui.dp(this, 20), Ui.dp(this, 4), Ui.dp(this, 20), Ui.dp(this, 8));
        page.addView(note);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(Ui.dp(this, 40));
        scroll.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_MOVE) { following = false; h.removeCallbacks(follow); h.postDelayed(follow, 4000); }
            return false;
        });
        LinearLayout in = Ui.col(this);
        lines = Ui.col(this);
        lines.setPadding(Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 160));
        blank = Ui.col(this);
        blank.setGravity(Gravity.CENTER_VERTICAL);
        blank.setPadding(Ui.dp(this, 28), 0, Ui.dp(this, 28), Ui.dp(this, 24));
        blank.addView(Ui.bold(Ui.text(this, "No lyrics yet", 24, Ui.TEXT)));
        blankText = Ui.text(this, "Make them automatically, or add the words and tap along to time them.", 16, Ui.DIM);
        blankText.setLineSpacing(0, 1.2f);
        blank.addView(blankText, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.WRAP, 0), 0, 8, 0, 20));
        Button auto = Ui.button(this, "Make lyrics automatically", true), add = Ui.button(this, "Add the words myself", false);
        auto.setOnClickListener(v -> make(null));
        add.setOnClickListener(v -> editWords());
        blank.addView(auto, Ui.lp(Ui.MATCH, Ui.dp(this, 52), 0));
        blank.addView(add, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.dp(this, 52), 0), 0, 10, 0, 0));
        in.addView(lines);
        in.addView(blank, Ui.lp(Ui.MATCH, 0, 1));
        scroll.addView(in);
        page.addView(scroll, Ui.lp(Ui.MATCH, 0, 1));

        LinearLayout foot = Ui.col(this);
        foot.setBackgroundColor(Ui.CARD);
        foot.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 12));

        work = Ui.col(this);
        LinearLayout wr = Ui.row(this);
        stage = Ui.one(Ui.text(this, "", 15, Ui.TEXT));
        wr.addView(stage, Ui.lp(0, Ui.WRAP, 1));
        wr.addView(Ui.link(this, "Stop", v -> WorkService.stopAll()));
        work.addView(wr);
        bar = Ui.bar(this);
        work.addView(bar, Ui.lp(Ui.MATCH, Ui.dp(this, 12), 0));
        foot.addView(work);

        // fixing one line
        linePanel = Ui.col(this);
        LinearLayout lt = Ui.row(this);
        lineTitle = Ui.one(Ui.bold(Ui.text(this, "", 15, Ui.SUNG)));
        lt.addView(lineTitle, Ui.lp(0, Ui.WRAP, 1));
        lt.addView(Ui.link(this, "Done", v -> select(-1)));
        linePanel.addView(lt);
        LinearLayout l1 = Ui.row(this);
        cell(l1, "\u2212 0.1 s", v -> nudge(-100));
        cell(l1, "+ 0.1 s", v -> nudge(100));
        cell(l1, "Starts now", v -> setTime(now()));
        linePanel.addView(l1);
        LinearLayout l2 = Ui.row(this);
        cell(l2, "Edit", v -> editLine());
        cell(l2, "Add below", v -> addLine());
        cell(l2, "Delete", v -> deleteLine());
        linePanel.addView(l2, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.WRAP, 0), 0, 8, 0, 6));
        foot.addView(linePanel);

        // tapping along
        tapPanel = Ui.col(this);
        LinearLayout th = Ui.row(this);
        th.addView(Ui.text(this, "Tap when the yellow line starts", 14, Ui.DIM), Ui.lp(0, Ui.WRAP, 1));
        th.addView(Ui.link(this, "Undo", v -> undoTap()));
        th.addView(Ui.link(this, "Done", v -> stopTapping()));
        tapPanel.addView(th);
        tap = Ui.button(this, "Tap", true);
        tap.setTextSize(20);
        // on touch, not on release, so the time is when the finger lands
        tap.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { v.setPressed(true); tapLine(); }
            else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) v.setPressed(false);
            return true;
        });
        tap.setOnClickListener(v -> tapLine());      // screen readers and keyboards
        tapPanel.addView(tap, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.dp(this, 96), 0), 0, 4, 0, 8));
        foot.addView(tapPanel);

        LinearLayout sr = Ui.row(this);
        time = Ui.text(this, "0:00", 13, Ui.DIM);
        length = Ui.text(this, Ui.clock(song.duration), 13, Ui.DIM);
        seek = new SeekBar(this);
        seek.setMax((int) Math.max(1, song.duration));
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.SUNG));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.SUNG));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) time.setText(Ui.clock(p)); }
            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar s) { dragging = false; drawn = -1; seekTo(s.getProgress()); }
        });
        sr.addView(time);
        sr.addView(seek, Ui.lp(0, Ui.dp(this, 40), 1));
        sr.addView(length);
        foot.addView(sr);

        LinearLayout pr = Ui.row(this);
        cell(pr, "\u2212 5 s", v -> seekTo(now() - 5000));
        play = cell(pr, "Play", v -> { if (playing()) pause(); else start(); });
        cell(pr, "+ 5 s", v -> seekTo(now() + 5000));
        slow = cell(pr, "Slower", v -> { slowOn = !slowOn; speed(); });
        foot.addView(pr);

        actions = Ui.row(this);
        cell(actions, "Tap times", v -> startTapping());
        cell(actions, "Edit words", v -> editWords());
        cell(actions, "Automatic", v -> automatic());
        foot.addView(actions, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.WRAP, 0), 0, 8, 0, 0));
        page.addView(foot);
        setContentView(page);
    }

    private Button cell(LinearLayout r, String s, View.OnClickListener l) {
        Button b = Ui.button(this, s, false);
        b.setPadding(0, 0, 0, 0);
        b.setSingleLine(true);
        b.setOnClickListener(l);
        r.addView(b, Ui.gap(this, Ui.lp(0, Ui.dp(this, 48), 1), r.getChildCount() == 0 ? 0 : 8, 0, 0, 0));
        return b;
    }

    /** Draws everything again after the lyrics changed. */
    private void show() {
        lines.removeAllViews();
        current = -2;
        for (int i = 0; i < lrc.lines.size(); i++) {
            final int k = i;
            LinearLayout r = Ui.row(this);
            r.setPadding(Ui.dp(this, 8), Ui.dp(this, 7), Ui.dp(this, 8), Ui.dp(this, 7));
            r.setMinimumHeight(Ui.dp(this, 48));
            TextView t = Ui.text(this, "", 13, Ui.DIM);
            t.setFontFeatureSettings("tnum");
            r.addView(t, Ui.lp(Ui.dp(this, 62), Ui.WRAP, 0));
            boolean twin = lrc.twin(i);                 // a translation: smaller, close under its line
            if (twin) { r.setMinimumHeight(0); r.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), Ui.dp(this, 9)); }
            r.addView(Ui.text(this, "", twin ? 16 : 19, Ui.TEXT), Ui.lp(0, Ui.WRAP, 1));
            r.setOnClickListener(v -> {
                if (tapping) { next = head(k); paint(); return; }
                if (selected >= 0) select(k);
                long at = lrc.lines.get(k).time;
                if (at >= 0) { seekTo(at); start(); } else select(k);
            });
            r.setOnLongClickListener(v -> { if (!tapping) select(k); return !tapping; });
            lines.addView(r);
        }
        boolean none = lrc.lines.isEmpty();
        blank.setVisibility(none ? View.VISIBLE : View.GONE);
        lines.setVisibility(none ? View.GONE : View.VISIBLE);
        if (selected >= lrc.lines.size()) selected = -1;
        paint();
    }

    private void paint() {
        for (int i = 0; i < lines.getChildCount(); i++) {
            LinearLayout r = (LinearLayout) lines.getChildAt(i);
            Lrc.Line l = lrc.lines.get(i);
            TextView t = (TextView) r.getChildAt(0), w = (TextView) r.getChildAt(1);
            t.setText(lrc.twin(i) ? "" : l.time < 0 ? "\u2013:\u2013\u2013" : Ui.fine(l.time) + (l.guessed ? " ?" : ""));
            t.setTextColor(l.guessed ? Ui.WARN : Ui.DIM);
            boolean hot = together(i, tapping ? next : current);
            w.setText(l.text.isEmpty() ? "\u266a" : l.text);
            w.setTextColor(hot ? Ui.SUNG : l.text.isEmpty() ? Ui.DIM : Ui.TEXT);
            w.setAlpha(hot || tapping && i > next || !tapping && (current < 0 || i > current) ? 1f : 0.55f);
            r.setBackground(Ui.press(i == selected ? Ui.round(this, Ui.LINE, 0, 10) : null));
        }
        boolean busy = WorkService.waiting(song.path), none = lrc.lines.isEmpty();
        save.setVisibility(dirty ? View.VISIBLE : View.GONE);
        linePanel.setVisibility(selected >= 0 && !tapping ? View.VISIBLE : View.GONE);
        tapPanel.setVisibility(tapping ? View.VISIBLE : View.GONE);
        actions.setVisibility(none || tapping || selected >= 0 || busy ? View.GONE : View.VISIBLE);
        ((View) blank.getChildAt(2)).setVisibility(busy ? View.GONE : View.VISIBLE);
        ((View) blank.getChildAt(3)).setVisibility(busy ? View.GONE : View.VISIBLE);
        if (selected >= 0 && selected < lrc.lines.size()) {
            Lrc.Line l = lrc.lines.get(selected);
            lineTitle.setText((l.time < 0 ? "No time yet" : "Starts at " + Lrc.stamp(l.time)) + "  " + l.text);
        }
        String why = WorkService.whyFailed(song.path);
        int un = lrc.untimed(), q = 0;
        for (Lrc.Line l : lrc.lines) if (l.guessed) q++;
        String n = none && why != null && !busy ? why + "."
                : !none && un > 0 && !tapping ? (lrc.noTimes() ? "These lines have no times yet. Tap them in, or let Automatic time them." : un + (un == 1 ? " line has" : " lines have") + " no time yet.")
                : q > 0 && !tapping ? "Times with a ? were estimated because those lines weren't heard clearly."
                : !none && Store.toCheck(this).contains(song.path) && !tapping ? "Written by ear. Play it once and fix any wrong words, then save." : "";
        note.setTextColor(n.isEmpty() ? Ui.DIM : Ui.WARN);
        if (lrc.google && !tapping) n = (n.isEmpty() ? "" : n + " ") + "English translated automatically by Google Translate.";
        note.setText(n);
        note.setVisibility(n.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private boolean together(int i, int k) {
        if (i == k) return true;
        if (k < 0 || k >= lrc.lines.size()) return false;
        for (int j = Math.min(i, k) + 1; j <= Math.max(i, k); j++) if (!lrc.twin(j)) return false;
        return true;
    }

    /** The first line of the group this one shows with. */
    private int head(int i) { while (i > 0 && lrc.twin(i)) i--; return i; }

    private void center(int i, boolean smooth) {
        if (i < 0 || i >= lines.getChildCount()) return;
        i = head(i);
        View v = lines.getChildAt(i);
        int y = Math.max(0, lines.getTop() + v.getTop() - scroll.getHeight() / 3);
        if (smooth) scroll.smoothScrollTo(0, y); else scroll.scrollTo(0, y);
    }

    private final Runnable follow = () -> following = true;

    private long drawn = -1;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            long t = now();
            if (!dragging && t != drawn) {
                if (t / 1000 != drawn / 1000 || drawn < 0) time.setText(Ui.clock(t));
                drawn = t;
                seek.setProgress((int) t);
            }
            int c = lrc.at(t);
            if (c != current && !tapping) {
                current = c;
                paint();
                if (following && playing() && selected < 0) center(c, true);
            }
            h.postDelayed(this, 40);
        }
    };

    // ------------------------------------------------------------ playing

    private boolean slowOn;

    private void openPlayer(final int at) {
        player = new MediaPlayer();
        try {
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            player.setDataSource(song.path);
            player.setOnPreparedListener(p -> {
                prepared = true;
                if (p.getDuration() > 0) {
                    song.duration = p.getDuration();
                    seek.setMax(p.getDuration());
                    length.setText(Ui.clock(p.getDuration()));
                }
                if (at > 0) p.seekTo(at);
                if (playWhenReady) start();
            });
            player.setOnCompletionListener(p -> { play.setText("Play"); if (tapping) stopTapping(); });
            player.setOnErrorListener((p, a, b) -> { prepared = false; toast("Android can't play this file"); return true; });
            player.prepareAsync();
        } catch (Exception e) { toast("Android can't play this file"); }
    }

    private long now() { try { return prepared ? player.getCurrentPosition() : 0; } catch (Exception e) { return 0; } }
    private boolean playing() { try { return prepared && player.isPlaying(); } catch (Exception e) { return false; } }

    private void start() {
        if (!prepared) { playWhenReady = true; return; }
        takeFocus();
        player.start();
        speed();
        play.setText("Pause");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void pause() {
        playWhenReady = false;
        if (playing()) player.pause();
        play.setText("Play");
        if (!WorkService.running) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void seekTo(long ms) {
        if (!prepared) return;
        int t = (int) Math.max(0, Math.min(ms, Math.max(0, song.duration - 200)));
        if (Build.VERSION.SDK_INT >= 26) player.seekTo(t, MediaPlayer.SEEK_CLOSEST); else player.seekTo(t);
        following = true;
    }

    private void speed() {
        slow.setTextColor(slowOn ? Ui.SUNG : Ui.TEXT);
        // setting a speed starts a paused player, so only while it plays
        if (playing()) try { player.setPlaybackParams(player.getPlaybackParams().setSpeed(slowOn ? 0.7f : 1f)); } catch (Exception ignored) { }
    }

    private final AudioManager.OnAudioFocusChangeListener onFocus = g -> { if (g == AudioManager.AUDIOFOCUS_LOSS || g == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause(); };

    @SuppressWarnings("deprecation") private void takeFocus() {
        if (Build.VERSION.SDK_INT >= 26) {
            if (focus == null) focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setOnAudioFocusChangeListener(onFocus).build();
            audio.requestAudioFocus((AudioFocusRequest) focus);
        } else audio.requestAudioFocus(onFocus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
    }

    @SuppressWarnings("deprecation") private void dropFocus() {
        if (audio == null) return;
        if (Build.VERSION.SDK_INT >= 26) { if (focus != null) audio.abandonAudioFocusRequest((AudioFocusRequest) focus); }
        else audio.abandonAudioFocus(onFocus);
    }

    // ------------------------------------------------------------ tapping times in

    private void startTapping() {
        select(-1);
        boolean some = false;
        for (Lrc.Line l : lrc.lines) some |= l.time >= 0;
        if (some && lrc.untimed() == 0) {
            dialog("Tap the times again?", "Choose where to start. Lines after that point get new times as you tap.")
                    .setPositiveButton("From the beginning", (d, w) -> tapFrom(0))
                    .setNeutralButton("From here", (d, w) -> tapFrom(head(Math.max(0, lrc.at(now())))))
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        int i = 0;
        while (some && i < lrc.lines.size() && lrc.lines.get(i).time >= 0) i++;
        tapFrom(i);
    }

    private void tapFrom(int i) {
        tapping = true;
        next = i;
        skipBlank();
        tapped.clear();
        before.clear();
        seekTo(i == 0 ? 0 : Math.max(0, lrc.lines.get(i - 1).time - 1000));
        start();
        paint();
        center(next, true);
    }

    private void skipBlank() { while (next < lrc.lines.size() && lrc.lines.get(next).text.isEmpty()) next++; }

    private void tapLine() {
        if (!tapping || next >= lrc.lines.size() || !playing()) { if (tapping && !playing()) start(); return; }
        tap.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        long t = Math.max(0, now() - (long) (REACTION * (slowOn ? 0.7f : 1f)));
        Lrc.Line l = lrc.lines.get(next);
        for (int i = next - 1; i >= 0 && t < lrc.lines.get(i).time; i--) t = lrc.lines.get(i).time;
        t = apart(next, t);
        tapped.add(next);
        before.add(l.time);
        int end = next + 1;
        while (end < lrc.lines.size() && lrc.twin(end)) end++;
        for (int i = next; i < end; i++) { lrc.lines.get(i).time = t; lrc.lines.get(i).guessed = false; }
        dirty = true;
        next = end;
        skipBlank();
        if (next >= lrc.lines.size()) { stopTapping(); toast("All lines have a time. Play it to check, then save."); return; }
        paint();
        center(next, true);
    }

    private void undoTap() {
        if (tapped.isEmpty()) return;
        int i = tapped.remove(tapped.size() - 1);
        long was = before.remove(before.size() - 1);
        int end = i + 1;
        while (end < lrc.lines.size() && lrc.twin(end)) end++;
        for (int k = i; k < end; k++) lrc.lines.get(k).time = was;
        next = i;
        seekTo(now() - 4000);
        start();
        paint();
        center(next, true);
    }

    private void stopTapping() {
        tapping = false;
        current = -2;
        settle();
        show();
    }

    /** After tapping: blank lines get a time in the pause they mark, and later lines can't come before earlier ones. */
    private void settle() {
        long last = -1;
        for (int i = 0; i < lrc.lines.size(); i++) {
            Lrc.Line l = lrc.lines.get(i);
            if (l.text.isEmpty()) {
                long to = i + 1 < lrc.lines.size() ? lrc.lines.get(i + 1).time : -1;
                l.time = last < 0 ? 0 : to > last ? last + (to - last) * 2 / 3 : to < 0 ? -1 : last;
            } else if (l.time >= 0 && l.time < last) l.time = -1;
            if (l.time >= 0) last = l.time;
        }
    }

    // ------------------------------------------------------------ fixing one line

    private void select(int i) { selected = i; paint(); }

    private void nudge(long by) {
        Lrc.Line l = lrc.lines.get(selected);
        if (l.time < 0) { toast("Use Starts now first"); return; }
        setTime(l.time + by);
        seekTo(l.time);
        start();
    }

    private void setTime(long t) {
        Lrc.Line l = lrc.lines.get(selected);
        int first = head(selected), end = selected + 1;
        while (end < lrc.lines.size() && lrc.twin(end)) end++;
        t = apart(first, Math.max(0, t));
        for (int i = first; i < end; i++) { lrc.lines.get(i).time = t; lrc.lines.get(i).guessed = false; }
        dirty = true;
        if (lrc.untimed() == 0) { settleBlanks(); lrc.sort(); selected = lrc.lines.indexOf(l); show(); } else paint();
    }

    /** Lines with the very same time count as one line and its translation, so others keep a moment between them. */
    private long apart(int first, long t) {
        int end = first + 1;
        while (end < lrc.lines.size() && lrc.twin(end)) end++;
        t = (t + 5) / 10 * 10;                              // what the file can hold
        for (int i = 0; i < lrc.lines.size(); i++) if ((i < first || i >= end) && (lrc.lines.get(i).time + 5) / 10 == t / 10 && !lrc.lines.get(i).text.isEmpty()) { t += 10; i = -1; }
        return t;
    }

    private void settleBlanks() { for (Lrc.Line l : lrc.lines) if (l.time < 0) { settle(); return; } }

    private void editLine() {
        Lrc.Line l = lrc.lines.get(selected);
        ask("Edit this line", l.text, false, s -> { l.text = s.trim(); dirty = true; paint(); });
    }

    private void addLine() {
        int at = selected;
        ask("New line", "", false, s -> {
            lrc.lines.add(at + 1, new Lrc.Line(-1, s.trim()));
            selected = at + 1;
            dirty = true;
            show();
        });
    }

    private void deleteLine() {
        lrc.lines.remove(selected);
        selected = -1;
        dirty = true;
        show();
    }

    // ------------------------------------------------------------ words, automatic, saving

    private void editWords() {
        select(-1);
        ask(lrc.lines.isEmpty() ? "Paste or type the words, one line each" : "Edit the words", text(true), true, s -> {
            Lrc n = lrc.lines.isEmpty() ? Lrc.parse(s) : lrc.withText(s);
            if (n.lines.isEmpty() && lrc.lines.isEmpty()) return;
            lrc = n;
            dirty = true;
            show();
        });
    }

    private interface Got { void got(String s); }

    private void ask(String title, String text, boolean many, Got g) {
        EditText e = new EditText(this);
        e.setText(text);
        e.setTextSize(16);
        e.setTextColor(Ui.TEXT);
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | (many ? android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        if (many) { e.setMinLines(8); e.setGravity(Gravity.TOP); e.setSingleLine(false); }
        else e.setSelection(text.length());
        LinearLayout l = Ui.col(this);
        l.setPadding(Ui.dp(this, 20), Ui.dp(this, 4), Ui.dp(this, 20), 0);
        l.addView(e);
        AlertDialog d = dialog(title, null).setView(l).setPositiveButton("OK", (x, w) -> g.got(e.getText().toString())).setNegativeButton("Cancel", null).create();
        d.setCanceledOnTouchOutside(false);
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
        e.requestFocus();
    }

    private void automatic() {
        dialog("Automatic", null).setItems(new String[]{"Time these words by listening", "Start over: find or write new lyrics"}, (d, i) -> {
            if (i == 0) make(lrc.folded()); else make(null);
        }).show();
    }

    private void make(String words) {
        Runnable go = () -> MainActivity.whenReady(this, () -> {
            if (words != null && !Store.listen(this)) { toast("Turn on listening in Settings first"); return; }
            List<WorkService.Job> j = new ArrayList<>(Collections.singletonList(new WorkService.Job(song, words)));
            mine = true;
            WorkService.add(this, j);
            paint();
        });
        if (lrc.lines.isEmpty() && !song.lrc().exists()) go.run();
        else dialog("Replace the current " + (words == null ? "lyrics?" : "times?"), "The .lrc file for this song will be overwritten if this works.")
                .setPositiveButton("Replace", (d, w) -> go.run()).setNegativeButton("Cancel", null).show();
    }

    private boolean mine, wasBusy;

    @Override public void onWork() {
        boolean busy = WorkService.waiting(song.path);
        Song c = WorkService.current;
        work.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (busy) {
            boolean me = c != null && c.path.equals(song.path);
            stage.setText(!me ? "Waiting for the songs before this one" : WorkService.stage + (WorkService.percent >= 0 ? ", " + WorkService.percent + "%" : ""));
            bar.setIndeterminate(!me || WorkService.percent < 0);
            bar.setProgress(Math.max(0, WorkService.percent));
        }
        if (wasBusy && !busy) {
            String why = WorkService.whyFailed(song.path);
            if (why == null && song.lrc().exists() && (mine || !dirty)) { read(); show(); }
            else if (why != null) toast(why);
            else paint();
            mine = false;
        } else if (busy != wasBusy) paint();
        wasBusy = busy;
    }

    private boolean save() {
        if (tapping) stopTapping();
        int un = lrc.untimed();
        if (un > 0 && !lrc.noTimes()) { toast(un + (un == 1 ? " line still has" : " lines still have") + " no time. Tap times to add them."); return false; }
        if (un > 0) { toast("Add times first: Tap times, or Automatic"); return false; }
        try {
            settleBlanks();
            lrc.sort();
            Store.write(this, song.lrc(), lrc.format(song.title, song.artist, song.album, song.duration));
            Store.setCheck(this, song.path, false);
            dirty = false;
            for (Lrc.Line l : lrc.lines) l.guessed = false;
            show();
            toast("Saved as " + song.lrc().getName());
            return true;
        } catch (Store.NeedsFolder e) {
            dialog("Allow saving on the SD card", "On the next screen choose the SD card itself, then tap Select or Allow.")
                    .setPositiveButton("Choose the SD card", (d, w) -> startActivityForResult(new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE), 3))
                    .setNegativeButton("Not now", null).show();
        } catch (Exception e) { toast("Didn't save: " + e.getMessage()); }
        return false;
    }

    @Override protected void onActivityResult(int code, int res, android.content.Intent i) {
        if (code != 3 || res != RESULT_OK || i == null || i.getData() == null) return;
        getContentResolver().takePersistableUriPermission(i.getData(),
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if (dirty) save();
    }

    private void more() {
        List<String> n = new ArrayList<>();
        n.add("Search online by name");
        if (!lrc.lines.isEmpty()) { n.add("Move all times"); n.add("Mark as checked"); n.add("Delete lyrics file"); }
        String ja = !Store.english(this) ? "Write in romaji" : (Store.romaji(this) ? "Write in romaji and t" : "T") + "ranslate with Google";
        if (Japanese.is(lrc)) n.add(ja);
        dialog(song.title, null).setItems(n.toArray(new String[0]), (d, i) -> {
            if (n.get(i).equals(ja)) readable();
            else if (i == 0) ask("Search online", (song.artist + " " + Names.title(song.title)).trim(), false, this::searchFor);
            else if (i == 1) moveAll();
            else if (i == 2) { Store.setCheck(this, song.path, false); paint(); }
            else dialog("Delete the lyrics file?", song.lrc().getName()).setPositiveButton("Delete", (x, w) -> {
                if (song.lrc().exists() && !Store.delete(this, song.lrc())) { toast("Couldn't delete it"); return; }
                Store.setCheck(this, song.path, false);
                read();
                selected = -1;
                show();
            }).setNegativeButton("Cancel", null).show();
        }).show();
    }

    /** Turns the Japanese lines on screen into what Settings asks for. */
    private void readable() {
        if (!lrc.isTimed()) { toast("Give these lines their times first"); return; }
        if (!Store.romaji(this) && !Store.english(this)) { toast("Both are switched off in Settings"); return; }
        toast("Working on it…");
        Lrc work = new Lrc();
        work.google = lrc.google;
        for (Lrc.Line l : lrc.lines) work.lines.add(new Lrc.Line(l.time, l.text));
        Lrc from = lrc;
        new Thread(() -> {
            String problem;
            try { problem = Maker.readable(getApplicationContext(), work, this::isFinishing, (t, p) -> { }); }
            catch (Throwable e) { problem = "That didn't work: " + e.getMessage(); }
            String said = problem;
            runOnUiThread(() -> {
                if (isFinishing() || lrc != from) return;
                lrc = work;
                dirty = true;
                selected = -1;
                show();
                toast(said != null ? said : "Done. Save to keep it.");
            });
        }, "readable").start();
    }

    private void moveAll() {
        LinearLayout l = Ui.col(this);
        l.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), 0);
        TextView t = Ui.text(this, "If every line shows too late, move them earlier.", 15, Ui.DIM);
        l.addView(t);
        LinearLayout r = Ui.row(this);
        long[] sum = {0};
        for (long by : new long[]{-500, -100, 100, 500}) cell(r, (by < 0 ? "\u2212 " : "+ ") + Math.abs(by) / 1000f, v -> {
            sum[0] += by;
            for (Lrc.Line x : lrc.lines) if (x.time >= 0) x.time += by;
            dirty = true;
            t.setText("Moved " + String.format(java.util.Locale.US, "%.1f", Math.abs(sum[0]) / 1000f) + " s " + (sum[0] < 0 ? "earlier" : "later"));
            paint();
        });
        l.addView(r, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.WRAP, 0), 0, 14, 0, 8));
        dialog("Move all times", null).setView(l).setPositiveButton("Done", null)
                .setOnDismissListener(d -> { for (Lrc.Line x : lrc.lines) if (x.time < 0 && !x.text.isEmpty()) x.time = 0; paint(); }).show();
    }

    private void searchFor(String q) {
        if (q.trim().isEmpty()) return;
        toast("Searching…");
        new Thread(() -> {
            List<Online.Hit> r = null;
            try { r = Online.search(q.trim()); } catch (Exception ignored) { }
            final List<Online.Hit> hits = r;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (hits == null) { toast("Couldn't reach the lyrics site"); return; }
                if (hits.isEmpty()) { toast("Nothing found for that"); return; }
                String[] n = new String[hits.size()];
                for (int i = 0; i < n.length; i++) {
                    Online.Hit x = hits.get(i);
                    n[i] = x.title + "\n" + x.artist + ", " + Ui.clock(x.duration) + (x.synced.isEmpty() ? ", words only" : ", timed");
                }
                dialog("This song is " + Ui.clock(song.duration) + " long", null).setItems(n, (d, i) -> {
                    Online.Hit x = hits.get(i);
                    lrc = Lrc.parse(x.synced.isEmpty() ? x.plain : x.synced);
                    dirty = true;
                    selected = -1;
                    show();
                }).setNegativeButton("Cancel", null).show();
            });
        }, "search").start();
    }

    @Override public void onBackPressed() {
        if (tapping) { stopTapping(); return; }
        if (selected >= 0) { select(-1); return; }
        if (!dirty) { super.onBackPressed(); return; }
        dialog("Save your changes?", null).setPositiveButton("Save", (d, w) -> { if (save()) finish(); })
                .setNegativeButton("Discard", (d, w) -> finish()).setNeutralButton("Keep editing", null).show();
    }

    private AlertDialog.Builder dialog(String title, String text) {
        AlertDialog.Builder b = MainActivity.dialog(this).setTitle(title);
        if (text != null) b.setMessage(text);
        return b;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}

package com.lrcmaker.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The song list, and making lyrics for many songs at once. */
public class MainActivity extends Activity implements WorkService.Listener, Updater.Listener {
    static List<Song> songs = new ArrayList<>();

    private static final int ALL = 0, MISSING = 1, HAVE = 2, CHECK = 3;
    private static final String[] FILTERS = {"All", "No lyrics", "Has lyrics", "Check words"};

    private final List<Song> shown = new ArrayList<>();
    private Set<String> check = Collections.emptySet();
    private int filter = ALL;
    private boolean loading, wasRunning;
    private FrameLayout root;
    private TextView count, empty, stageText, songText, result, update;
    private EditText search;
    private final TextView[] chips = new TextView[4];
    private Button makeAll;
    private LinearLayout work, resultBox;
    private ProgressBar bar;
    private Adapter list;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.frame(this);
        root = new FrameLayout(this);
        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        WorkService.listen(this, true);
        Updater.setListener(this);
        if (!Store.canRead(this)) { askAccess(); return; }
        if (list == null) build();
        load();
        onWork();
        Updater.check(this, true);
    }

    @Override protected void onPause() {
        super.onPause();
        WorkService.listen(this, false);
        Updater.setListener(null);
    }

    // ------------------------------------------------------------ first start

    private void askAccess() {
        list = null;
        root.removeAllViews();
        LinearLayout l = Ui.col(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        int p = Ui.dp(this, 28);
        l.setPadding(p, p, p, p);
        l.addView(Ui.bold(Ui.text(this, "Timed lyrics for the songs on this device", 26, Ui.TEXT)));
        TextView t = Ui.text(this, "LRC Maker reads your music and puts an .lrc file next to each song, so any player that shows lyrics can find it."
                + (Build.VERSION.SDK_INT >= 30 ? " Android calls this \u201cAll files access\u201d. Turn it on for LRC Maker, then come back." : ""), 16, Ui.DIM);
        t.setLineSpacing(0, 1.25f);
        l.addView(t, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.WRAP, 0), 0, 14, 0, 24));
        Button b = Ui.button(this, "Allow access to my music", true);
        b.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
                } catch (Exception e) { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
            } else requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        });
        l.addView(b, Ui.lp(Ui.WRAP, Ui.WRAP, 0));
        root.addView(l, new FrameLayout.LayoutParams(Math.min(Ui.dp(this, 560), getResources().getDisplayMetrics().widthPixels), Ui.MATCH, Gravity.CENTER));
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] ok) {
        if (code == 1 && !Store.canRead(this) && !shouldShowRequestPermissionRationale(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            toast("Turn on Storage under Permissions");
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        }
    }

    // ------------------------------------------------------------ the list

    private void build() {
        root.removeAllViews();
        LinearLayout page = Ui.col(this);
        int side = Ui.dp(this, 16);

        LinearLayout top = Ui.row(this);
        top.setPadding(side, Ui.dp(this, 10), Ui.dp(this, 6), 0);
        LinearLayout names = Ui.col(this);
        names.addView(Ui.bold(Ui.text(this, "LRC Maker", 24, Ui.TEXT)));
        count = Ui.text(this, "", 14, Ui.DIM);
        names.addView(count);
        top.addView(names, Ui.lp(0, Ui.WRAP, 1));
        top.addView(Ui.link(this, "Settings", v -> settings()));
        page.addView(top);

        update = Ui.bold(Ui.text(this, "", 14, Ui.SUNG));
        update.setPadding(side, Ui.dp(this, 10), side, Ui.dp(this, 10));
        update.setVisibility(View.GONE);
        update.setOnClickListener(v -> Updater.install(this));
        page.addView(update);

        search = new EditText(this);
        search.setHint("Search songs, artists or folders");
        search.setHintTextColor(Ui.DIM);
        search.setTextColor(Ui.TEXT);
        search.setTextSize(16);
        search.setSingleLine(true);
        search.setBackground(Ui.round(this, Ui.CARD, 0, 12));
        search.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { refilter(); }
            @Override public void afterTextChanged(Editable e) { }
        });
        page.addView(search, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.dp(this, 48), 0), 16, 10, 16, 0));

        LinearLayout chipRow = Ui.row(this);
        for (int i = 0; i < 4; i++) {
            final int f = i;
            TextView t = Ui.bold(Ui.text(this, FILTERS[i], 14, Ui.TEXT));
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
            t.setOnClickListener(v -> { filter = f; refilter(); });
            chips[i] = t;
            chipRow.addView(t, Ui.gap(this, Ui.lp(Ui.WRAP, Ui.dp(this, 40), 0), i == 0 ? 0 : 8, 0, 0, 0));
        }
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setPadding(side, Ui.dp(this, 10), side, Ui.dp(this, 6));
        hs.addView(chipRow);
        page.addView(hs);

        FrameLayout mid = new FrameLayout(this);
        ListView lv = new ListView(this);
        lv.setDivider(null);
        lv.setSelector(android.R.color.transparent);
        lv.setFastScrollEnabled(true);
        list = new Adapter();
        lv.setAdapter(list);
        lv.setOnItemClickListener((p, v, i, id) -> open(shown.get(i)));
        mid.addView(lv);
        empty = Ui.text(this, "", 16, Ui.DIM);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(side * 2, side, side * 2, side);
        mid.addView(empty, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        lv.setEmptyView(empty);
        page.addView(mid, Ui.lp(Ui.MATCH, 0, 1));

        resultBox = Ui.col(this);
        resultBox.setPadding(side, Ui.dp(this, 12), side, Ui.dp(this, 4));
        result = Ui.text(this, "", 14, Ui.TEXT);
        result.setLineSpacing(0, 1.2f);
        resultBox.addView(result);
        LinearLayout rb = Ui.row(this);
        rb.addView(Ui.link(this, "See what didn't work", v -> failures()));
        rb.addView(Ui.link(this, "Close", v -> { WorkService.total = 0; onWork(); }));
        resultBox.addView(rb);
        page.addView(resultBox);

        work = Ui.col(this);
        work.setPadding(side, Ui.dp(this, 12), side, Ui.dp(this, 12));
        work.setBackgroundColor(Ui.CARD);
        LinearLayout wr = Ui.row(this);
        LinearLayout wt = Ui.col(this);
        songText = Ui.one(Ui.bold(Ui.text(this, "", 16, Ui.TEXT)));
        stageText = Ui.one(Ui.text(this, "", 14, Ui.DIM));
        wt.addView(songText);
        wt.addView(stageText);
        wr.addView(wt, Ui.lp(0, Ui.WRAP, 1));
        wr.addView(Ui.link(this, "Stop", v -> WorkService.stopAll()));
        work.addView(wr);
        bar = Ui.bar(this);
        work.addView(bar, Ui.lp(Ui.MATCH, Ui.dp(this, 12), 0));
        page.addView(work);

        makeAll = Ui.button(this, "", true);
        makeAll.setOnClickListener(v -> makeAll());
        page.addView(makeAll, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.dp(this, 52), 0), 16, 8, 16, 12));
        root.addView(page);
    }

    private void load() {
        if (loading) return;
        loading = true;
        if (songs.isEmpty()) empty.setText("Looking for songs…");
        new Thread(() -> {
            List<Song> l;
            try { l = Song.all(getApplicationContext()); } catch (Exception e) { l = new ArrayList<>(); }
            final List<Song> r = l;
            runOnUiThread(() -> {
                loading = false;
                songs = r;
                if (list != null) refilter();
            });
        }, "songs").start();
    }

    private void refilter() {
        check = Store.toCheck(this);
        String[] q = search.getText().toString().toLowerCase(Locale.getDefault()).trim().split("\\s+");
        shown.clear();
        int have = 0;
        for (Song s : songs) {
            if (s.hasLrc) have++;
            if (filter == MISSING && s.hasLrc || filter == HAVE && !s.hasLrc || filter == CHECK && !(s.hasLrc && check.contains(s.path))) continue;
            String in = (s.title + " " + s.artist + " " + s.album + " " + s.path).toLowerCase(Locale.getDefault());
            boolean ok = true;
            for (String w : q) ok &= in.contains(w);
            if (ok) shown.add(s);
        }
        count.setText(songs.isEmpty() ? "" : songs.size() + (songs.size() == 1 ? " song, " : " songs, ") + have + " with lyrics");
        if (!loading || !songs.isEmpty())
            empty.setText(songs.isEmpty() ? "No music found on this device yet. Copy some songs over, then open this again."
                    : filter == CHECK ? "Nothing to check. Songs whose words were made by ear show up here." : filter == HAVE ? "No songs with lyrics here yet." : "No songs match.");
        for (int i = 0; i < 4; i++) {
            boolean on = i == filter;
            chips[i].setTextColor(on ? Ui.INK : Ui.TEXT);
            chips[i].setBackground(Ui.press(Ui.round(this, on ? Ui.SUNG : Ui.CARD, 0, 20)));
        }
        list.notifyDataSetChanged();
        int n = missing().size();
        makeAll.setText(n == 1 ? "Make lyrics for 1 song" : "Make lyrics for " + n + " songs");
        makeAll.setVisibility(n > 0 && !WorkService.running ? View.VISIBLE : View.GONE);
    }

    private List<Song> missing() {
        List<Song> r = new ArrayList<>();
        for (Song s : shown) if (!s.hasLrc) r.add(s);
        return r;
    }

    private void open(Song s) {
        startActivity(new Intent(this, SongActivity.class).putExtra("path", s.path).putExtra("title", s.title).putExtra("artist", s.artist)
                .putExtra("album", s.album).putExtra("duration", s.duration).putExtra("tagged", s.tagged));
    }

    private class Adapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View v, ViewGroup g) {
            MainActivity c = MainActivity.this;
            TextView[] t;
            if (v == null) {
                LinearLayout r = Ui.row(c);
                r.setPadding(Ui.dp(c, 16), Ui.dp(c, 9), Ui.dp(c, 16), Ui.dp(c, 9));
                r.setMinimumHeight(Ui.dp(c, 60));
                LinearLayout n = Ui.col(c);
                t = new TextView[]{Ui.one(Ui.text(c, "", 16, Ui.TEXT)), Ui.one(Ui.text(c, "", 14, Ui.DIM)), Ui.text(c, "", 13, Ui.DIM)};
                n.addView(t[0]);
                n.addView(t[1]);
                r.addView(n, Ui.lp(0, Ui.WRAP, 1));
                r.addView(t[2], Ui.gap(c, Ui.lp(Ui.WRAP, Ui.WRAP, 0), 12, 0, 0, 0));
                r.setBackground(Ui.press(null));
                r.setTag(t);
                v = r;
            } else t = (TextView[]) v.getTag();
            Song s = shown.get(i);
            t[0].setText(s.title);
            String sub = s.artist.isEmpty() ? s.file().getParentFile().getName() : s.artist;
            String why = WorkService.whyFailed(s.path);
            t[1].setText(!s.hasLrc && why != null ? why : sub);
            t[1].setTextColor(!s.hasLrc && why != null ? Ui.WARN : Ui.DIM);
            boolean wait = WorkService.waiting(s.path);
            t[2].setText(wait ? (WorkService.current != null && WorkService.current.path.equals(s.path) ? "Working" : "Waiting")
                    : s.hasLrc ? (check.contains(s.path) ? "Check words" : "Lyrics") : "");
            t[2].setTextColor(wait ? Ui.SUNG : check.contains(s.path) ? Ui.WARN : Ui.GOOD);
            return v;
        }
    }

    // ------------------------------------------------------------ making lyrics

    private void makeAll() {
        final List<Song> todo = missing();
        whenReady(this, () -> {
            List<WorkService.Job> jobs = new ArrayList<>();
            for (Song s : todo) jobs.add(new WorkService.Job(s, null));
            WorkService.add(this, jobs);
        });
    }

    /** Asks about the listening pack the first time, then goes on. */
    static void whenReady(Activity a, Runnable go) {
        if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !Store.prefs(a).getBoolean("askedNote", false)) {
            Store.prefs(a).edit().putBoolean("askedNote", true).apply();
            a.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
        }
        if (!Store.listen(a) || Models.have(a, Models.chosen(a)) || Store.prefs(a).getBoolean("askedPack", false)) { go.run(); return; }
        LinearLayout l = Ui.col(a);
        int p = Ui.dp(a, 24);
        l.setPadding(p, Ui.dp(a, 8), p, 0);
        TextView t = Ui.text(a, "Songs are looked up online first. For the rest, this device can listen to the song and write the timed words itself. "
                + "That needs a one-time download.", 15, Ui.TEXT);
        t.setLineSpacing(0, 1.2f);
        l.addView(t);
        AlertDialog d = dialog(a).setTitle("Let it listen to songs?").setView(l).create();
        String[] names = {"Accurate, 190 MB (recommended)", "Quick, 60 MB, gets more words wrong", "Only look online"};
        for (int i = 0; i < 3; i++) {
            final int k = i;
            Button b = Ui.button(a, names[i], i == 0);
            b.setOnClickListener(v -> {
                if (k == 2) Store.prefs(a).edit().putBoolean("listen", false).apply(); else Models.choose(a, k == 0 ? Models.ACCURATE : Models.QUICK);
                Store.prefs(a).edit().putBoolean("askedPack", true).apply();
                d.dismiss();
                go.run();
            });
            l.addView(b, Ui.gap(a, Ui.lp(Ui.MATCH, Ui.WRAP, 0), 0, i == 0 ? 18 : 8, 0, i == 2 ? 20 : 0));
        }
        d.show();
    }

    static AlertDialog.Builder dialog(Activity a) { return new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert); }

    @Override public void onWork() {
        if (list == null) return;
        boolean on = WorkService.running;
        work.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (on) {
            Song s = WorkService.current;
            songText.setText(s == null ? "Starting" : s.title);
            int total = WorkService.total;
            stageText.setText((total > 1 ? Math.min(WorkService.done + 1, total) + " of " + total + " · " : "") + WorkService.stage);
            bar.setIndeterminate(WorkService.percent < 0);
            bar.setProgress(Math.max(0, WorkService.percent));
        }
        int bad;
        synchronized (WorkService.failed) { bad = WorkService.failed.size(); }
        boolean report = !on && WorkService.done > 0 && WorkService.total > 0;
        resultBox.setVisibility(report ? View.VISIBLE : View.GONE);
        if (report) {
            StringBuilder b = new StringBuilder();
            b.append(WorkService.made == 1 ? "Made lyrics for 1 song" : "Made lyrics for " + WorkService.made + " songs");
            if (WorkService.made > 0) {
                List<String> how = new ArrayList<>();
                if (WorkService.online > 0) how.add(WorkService.online + " found online");
                if (WorkService.timed > 0) how.add(WorkService.timed + " timed by listening");
                if (WorkService.byEar > 0) how.add(WorkService.byEar + " written by ear");
                b.append(": ").append(android.text.TextUtils.join(", ", how));
            }
            b.append('.');
            if (WorkService.byEar > 0) b.append(" Look over the ones written by ear, some words will be wrong.");
            if (bad > 0) b.append(bad == 1 ? " 1 song didn't work." : " " + bad + " songs didn't work.");
            if (WorkService.packProblem != null) b.append(' ').append(WorkService.packProblem).append('.');
            result.setText(b);
            ((ViewGroup) resultBox.getChildAt(1)).getChildAt(0).setVisibility(bad > 0 ? View.VISIBLE : View.GONE);
        }
        String now = (WorkService.current == null ? "" : WorkService.current.path) + WorkService.done + on;
        if (!now.equals(lastState)) {
            lastState = now;
            for (Song s : songs) if (!s.hasLrc && s.lrc().exists()) s.hasLrc = true;
            refilter();
        }
        if (wasRunning && !on && WorkService.needsFolder) pickFolder();
        wasRunning = on;
    }

    private String lastState = "";

    private void failures() {
        StringBuilder b = new StringBuilder();
        synchronized (WorkService.failed) {
            for (WorkService.Failed f : WorkService.failed) b.append(f.song.title).append('\n').append(f.why).append("\n\n");
        }
        dialog(this).setTitle("What didn't work").setMessage(b.toString().trim()).setPositiveButton("Close", null)
                .setNeutralButton("Try these again", (d, w) -> {
                    List<WorkService.Job> jobs = new ArrayList<>();
                    synchronized (WorkService.failed) { for (WorkService.Failed f : WorkService.failed) jobs.add(new WorkService.Job(f.song, null)); }
                    whenReady(this, () -> WorkService.add(this, jobs));
                }).show();
    }

    private void pickFolder() {
        dialog(this).setTitle("Allow saving on the SD card").setMessage("Some songs are on the SD card, where Android wants your OK before an app can save. "
                + "On the next screen choose the SD card itself, then tap Select or Allow. After that, try those songs again.")
                .setPositiveButton("Choose the SD card", (d, w) -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 3))
                .setNegativeButton("Not now", null).show();
    }

    @Override protected void onActivityResult(int code, int res, Intent i) {
        if (code != 3 || res != RESULT_OK || i == null || i.getData() == null) return;
        getContentResolver().takePersistableUriPermission(i.getData(), Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        toast("Saved. Tap Make lyrics to try again");
    }

    // ------------------------------------------------------------ settings

    private static final String[][] LANGS = {{"auto", "Work it out"}, {"en", "English"}, {"es", "Spanish"}, {"fr", "French"}, {"de", "German"},
            {"it", "Italian"}, {"pt", "Portuguese"}, {"nl", "Dutch"}, {"sv", "Swedish"}, {"pl", "Polish"}, {"ru", "Russian"}, {"el", "Greek"},
            {"tr", "Turkish"}, {"ar", "Arabic"}, {"he", "Hebrew"}, {"hi", "Hindi"}, {"ja", "Japanese"}, {"ko", "Korean"}, {"zh", "Chinese"},
            {"tl", "Tagalog"}, {"id", "Indonesian"}, {"vi", "Vietnamese"}, {"la", "Latin"}, {"sw", "Swahili"}};

    private void settings() {
        LinearLayout l = Ui.col(this);
        int p = Ui.dp(this, 24);
        l.setPadding(p, Ui.dp(this, 8), p, p / 2);
        l.addView(toggle("Look for lyrics online first", "online", true));
        note(l, "Uses LRCLIB, a free lyrics database. Only the song's name, artist, album and length are sent.");
        l.addView(toggle("Listen to songs that aren't found", "listen", true));
        note(l, "Runs on this device. Your music isn't sent anywhere.");

        Button model = Ui.button(this, "", false), lang = Ui.button(this, "", false);
        Runnable show = () -> {
            int m = Models.chosen(this);
            model.setText("Listening pack: " + (m == Models.ACCURATE ? "Accurate" : "Quick") + (Models.have(this, m) ? "" : " (not downloaded)"));
            for (String[] x : LANGS) if (x[0].equals(Store.language(this))) lang.setText("Song language: " + x[1]);
        };
        show.run();
        model.setOnClickListener(v -> dialog(this).setTitle("Listening pack")
                .setItems(new String[]{"Accurate, 190 MB", "Quick, 60 MB, gets more words wrong", "Delete downloaded packs"}, (d, i) -> {
                    if (i == 2) {
                        if (WorkService.running) { toast("Stop the current songs first"); return; }
                        Models.file(this, Models.QUICK).delete();
                        Models.file(this, Models.ACCURATE).delete();
                    } else Models.choose(this, i == 0 ? Models.ACCURATE : Models.QUICK);
                    show.run();
                }).show());
        l.addView(model, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.WRAP, 0), 0, 8, 0, 0));
        lang.setOnClickListener(v -> {
            String[] n = new String[LANGS.length];
            for (int i = 0; i < n.length; i++) n[i] = LANGS[i][1];
            dialog(this).setTitle("Song language").setItems(n, (d, i) -> {
                Store.prefs(this).edit().putString("language", LANGS[i][0]).apply();
                show.run();
            }).show();
        });
        l.addView(lang, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.WRAP, 0), 0, 8, 0, 0));
        l.addView(Ui.bold(Ui.text(this, "Japanese songs", 16, Ui.TEXT)), Ui.gap(this, Ui.lp(Ui.MATCH, Ui.WRAP, 0), 0, 20, 0, 0));
        l.addView(toggle("Write the words in romaji", "romaji", true));
        l.addView(toggle("Add an English translation", "english", true));
        l.addView(toggle("Keep the Japanese writing too", "keepJapanese", false));
        note(l, "Each goes on its own line with the same time. English is translated automatically by Google Translate, on this device after a one-time download of about 50 MB.");
        TextView legal = Ui.text(this, "This service may contain translations powered by Google. Google disclaims all warranties related to the translations, express or implied, including any warranties of accuracy, reliability, and any implied warranties of merchantability, fitness for a particular purpose and noninfringement.", 11, Ui.DIM);
        l.addView(legal, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.WRAP, 0), 0, 6, 0, 0));
        Button up = Ui.button(this, "Check for updates", false);
        up.setOnClickListener(v -> { Updater.check(this, false); toast("Checking…"); });
        l.addView(up, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.WRAP, 0), 0, 8, 0, 0));
        note(l, "Version 1." + Updater.installedBuild(this));
        ScrollView s = new ScrollView(this);
        s.addView(l);
        dialog(this).setTitle("Settings").setView(s).setPositiveButton("Done", null).show();
    }

    private CheckBox toggle(String text, String key, boolean def) {
        CheckBox c = new CheckBox(this);
        c.setText(text);
        c.setTextSize(16);
        c.setTextColor(Ui.TEXT);
        c.setMinHeight(Ui.dp(this, 48));
        c.setChecked(Store.prefs(this).getBoolean(key, def));
        c.setOnCheckedChangeListener((b, on) -> Store.prefs(this).edit().putBoolean(key, on).apply());
        return c;
    }

    private void note(LinearLayout l, String s) {
        TextView t = Ui.text(this, s, 13, Ui.DIM);
        l.addView(t, Ui.gap(this, Ui.lp(Ui.MATCH, Ui.WRAP, 0), 0, 2, 0, 8));
    }

    @Override public void onUpdaterChanged() {
        if (list == null) return;
        String m = Updater.message;
        if (Updater.downloading) m = "Downloading the update" + (Updater.percent >= 0 ? ", " + Updater.percent + "%" : "");
        else if (m == null && Updater.updateAvailable(this)) m = "Version 1." + Updater.latest + " is ready. Tap to update";
        update.setText(m == null ? "" : m);
        update.setVisibility(m == null ? View.GONE : View.VISIBLE);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}

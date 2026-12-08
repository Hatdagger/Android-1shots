package com.parallelbible.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.SectionIndexer;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Two translations side by side. The list has one row per verse, with the left
 * translation in the left half and the right translation in the right half, so
 * both sides always scroll together and every verse starts level with its partner.
 */
public class MainActivity extends Activity {

    private static final float MIN_SIZE = 11f, MAX_SIZE = 34f;

    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private int loadGeneration;

    private String leftId, rightId;
    private Bible left, right;
    /** Row keys in Bible order. A key with verse 0 is a chapter heading. */
    private int[] rows = new int[0];

    private float textSize;
    private boolean light, serif, numbers;
    /** The verse the reader tapped (0 = none). Both halves of its row are highlighted. */
    private int picked;

    // colours for the current theme
    private int cBg, cBar, cText, cNum, cDim, cLine, cHead, cPick;

    private LinearLayout root, bar;
    private TextView leftBtn, placeBtn, rightBtn, menuBtn, loading;
    private LinearLayout refBar;
    private TextView refText, refCopy;
    private ListView list;
    private final RowAdapter adapter = new RowAdapter();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("pb", MODE_PRIVATE);
        leftId = validId(prefs.getString("left", "kjv"), "kjv");
        rightId = validId(prefs.getString("right", "web"), "web");
        textSize = prefs.getFloat("size", isTablet() ? 19f : 16f);
        light = prefs.getBoolean("light", false);
        serif = prefs.getBoolean("serif", true);
        numbers = prefs.getBoolean("numbers", true);

        buildUi();
        applyTheme();
        reload(prefs.getInt("pos", Bible.key(43, 1, 0)), prefs.getInt("off", 0));
    }

    @Override
    protected void onPause() {
        super.onPause();
        savePlace();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        worker.shutdownNow();
    }

    private static String validId(String id, String fallback) {
        return Bible.indexOf(id) >= 0 ? id : fallback;
    }

    private boolean isTablet() {
        return getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    // ---------------------------------------------------------------- layout

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        leftBtn = barButton();
        placeBtn = barButton();
        rightBtn = barButton();
        menuBtn = barButton();
        menuBtn.setText("\u22EE");
        menuBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        menuBtn.setContentDescription("Menu");
        placeBtn.setTypeface(Typeface.DEFAULT_BOLD);

        bar.addView(leftBtn, new LinearLayout.LayoutParams(0, dp(52), 1f));
        bar.addView(placeBtn, new LinearLayout.LayoutParams(0, dp(52), 1.3f));
        bar.addView(rightBtn, new LinearLayout.LayoutParams(0, dp(52), 1f));
        bar.addView(menuBtn, new LinearLayout.LayoutParams(dp(48), dp(52)));
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        leftBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickTranslation(true); }
        });
        rightBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickTranslation(false); }
        });
        placeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickBook(); }
        });
        menuBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMenu(); }
        });

        FrameLayout frame = new FrameLayout(this);
        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setFastScrollEnabled(true);
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setAdapter(adapter);
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) { }
            @Override public void onScroll(AbsListView v, int first, int count, int total) { showPlace(); }
        });
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= rows.length) return;
                pick(rows[pos] == picked ? 0 : rows[pos]);
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
                copyVerse(pos);
                return true;
            }
        });
        frame.addView(list, new FrameLayout.LayoutParams(-1, -1));

        loading = new TextView(this);
        loading.setGravity(Gravity.CENTER);
        loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        loading.setText("Opening\u2026");
        frame.addView(loading, new FrameLayout.LayoutParams(-1, -1));

        root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Shown when a verse is tapped: its reference, plus Copy.
        refBar = new LinearLayout(this);
        refBar.setOrientation(LinearLayout.HORIZONTAL);
        refBar.setGravity(Gravity.CENTER_VERTICAL);
        refText = barButton();
        refText.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        refText.setPadding(dp(16), 0, dp(8), 0);
        refText.setTypeface(Typeface.DEFAULT_BOLD);
        refCopy = barButton();
        refCopy.setText("Copy");
        refCopy.setPadding(dp(16), 0, dp(16), 0);
        TextView refClose = barButton();
        refClose.setText("\u2715");
        refClose.setContentDescription("Close");
        refBar.addView(refText, new LinearLayout.LayoutParams(0, dp(48), 1f));
        refBar.addView(refCopy, new LinearLayout.LayoutParams(-2, dp(48)));
        refBar.addView(refClose, new LinearLayout.LayoutParams(dp(48), dp(48)));
        refBar.setVisibility(View.GONE);
        root.addView(refBar, new LinearLayout.LayoutParams(-1, -2));
        refText.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (picked != 0) list.setSelectionFromTop(rowFor(picked), dp(40)); }
        });
        refCopy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (picked != 0) copyVerse(rowFor(picked)); }
        });
        refClose.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pick(0); }
        });
        setContentView(root);
    }

    private TextView barButton() {
        TextView t = new TextView(this);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(dp(6), 0, dp(6), 0);
        t.setFocusable(true);
        t.setClickable(true);
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        t.setBackgroundResource(tv.resourceId);
        return t;
    }

    private void applyTheme() {
        if (light) {
            cBg = 0xFFFAF6EE; cBar = 0xFFEFE7D8; cText = 0xFF2B2620; cNum = 0xFF9A6B1E;
            cDim = 0xFFA09886; cLine = 0xFFDDD3C2; cHead = 0xFF7A5216; cPick = 0xFFF1DFB4;
        } else {
            cBg = 0xFF15171B; cBar = 0xFF0F1114; cText = 0xFFE6E1D6; cNum = 0xFFE0B354;
            cDim = 0xFF6B7078; cLine = 0xFF2A2E35; cHead = 0xFFE0B354; cPick = 0xFF3A3220;
        }
        root.setBackgroundColor(cBg);
        bar.setBackgroundColor(cBar);
        list.setBackgroundColor(cBg);
        loading.setTextColor(cDim);
        loading.setBackgroundColor(cBg);
        refBar.setBackgroundColor(cBar);
        for (int i = 0; i < refBar.getChildCount(); i++) ((TextView) refBar.getChildAt(i)).setTextColor(cText);
        refText.setTextColor(cHead);
        for (TextView t : new TextView[]{leftBtn, placeBtn, rightBtn, menuBtn}) t.setTextColor(cText);
        placeBtn.setTextColor(cHead);
        getWindow().setStatusBarColor(cBar);
        getWindow().setNavigationBarColor(cBg);
        if (Build.VERSION.SDK_INT >= 23) {
            View d = getWindow().getDecorView();
            int f = d.getSystemUiVisibility();
            f = light ? (f | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR) : (f & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
            d.setSystemUiVisibility(f);
        }
        adapter.notifyDataSetChanged();
    }

    // ---------------------------------------------------------------- loading

    /** Load both translations in the background, then show them at the given row key. */
    private void reload(final int atKey, final int offset) {
        final int gen = ++loadGeneration;
        final String l = leftId, r = rightId;
        leftBtn.setText(Bible.shortName(l) + " \u25BE");
        rightBtn.setText(Bible.shortName(r) + " \u25BE");
        if (rows.length == 0) loading.setVisibility(View.VISIBLE);
        worker.execute(new Runnable() {
            @Override public void run() {
                try {
                    final Bible lb = Bible.get(MainActivity.this, l);
                    final Bible rb = Bible.get(MainActivity.this, r);
                    final int[] merged = mergeRows(lb.keys, rb.keys);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (gen != loadGeneration || isFinishing()) return;
                            left = lb;
                            right = rb;
                            rows = merged;
                            adapter.notifyDataSetChanged();
                            loading.setVisibility(View.GONE);
                            list.setSelectionFromTop(rowFor(atKey), offset);
                            showPlace();
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            loading.setVisibility(View.VISIBLE);
                            loading.setText("Couldn't open the Bible text:\n" + e);
                        }
                    });
                }
            }
        });
    }

    /** Every verse either side has, in order, with a heading row before each chapter. */
    static int[] mergeRows(int[] a, int[] b) {
        int[] out = new int[a.length + b.length + 1200];
        int n = 0, i = 0, j = 0, lastChapter = -1;
        while (i < a.length || j < b.length) {
            int k;
            if (j >= b.length || (i < a.length && a[i] < b[j])) k = a[i++];
            else if (i >= a.length || b[j] < a[i]) k = b[j++];
            else { k = a[i]; i++; j++; }
            int chapterKey = k - Bible.verse(k);
            if (chapterKey != lastChapter) {
                out[n++] = chapterKey;
                lastChapter = chapterKey;
            }
            if (k != chapterKey) out[n++] = k;
        }
        return Arrays.copyOf(out, n);
    }

    /** The row for a key, or the nearest one after it. */
    private int rowFor(int key) {
        if (rows.length == 0) return 0;
        int i = Arrays.binarySearch(rows, key);
        if (i < 0) i = -i - 1;
        return Math.max(0, Math.min(rows.length - 1, i));
    }

    private int topKey() {
        int p = list.getFirstVisiblePosition();
        return p >= 0 && p < rows.length ? rows[p] : Bible.key(43, 1, 0);
    }

    private int topOffset() {
        View c = list.getChildAt(0);
        return c == null ? 0 : c.getTop();
    }

    private void savePlace() {
        if (rows.length == 0) return;
        prefs.edit().putInt("pos", topKey()).putInt("off", topOffset()).apply();
    }

    private void showPlace() {
        if (rows.length == 0) return;
        int k = topKey();
        placeBtn.setText(Books.name(Bible.book(k)) + " " + Bible.chapter(k));
    }

    // ---------------------------------------------------------------- navigation

    private void goTo(int book, int chapter) {
        list.setSelectionFromTop(rowFor(Bible.key(book, chapter, 0)), 0);
        showPlace();
    }

    private void stepChapter(int dir) {
        if (rows.length == 0) return;
        int k = topKey();
        int b = Bible.book(k), c = Bible.chapter(k) + dir;
        if (c < 1) {
            if (b == 1) return;
            b--;
            c = Books.chapters(b);
        } else if (c > Books.chapters(b)) {
            if (b == Books.COUNT) return;
            b++;
            c = 1;
        }
        goTo(b, c);
    }

    private void pickBook() {
        final AlertDialog[] dlg = new AlertDialog[1];
        GridView g = grid(dp(118));
        final String[] items = Books.NAMES;
        g.setAdapter(new GridAdapter(items.length) {
            @Override String label(int i) { return items[i]; }
            @Override boolean marked(int i) { return rows.length > 0 && Bible.book(topKey()) == i + 1; }
            @Override boolean nt(int i) { return i + 1 >= Books.FIRST_NT; }
        });
        g.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                dlg[0].dismiss();
                int book = pos + 1;
                if (Books.chapters(book) == 1) goTo(book, 1);
                else pickChapter(book);
            }
        });
        dlg[0] = new AlertDialog.Builder(this).setTitle("Book").setView(g).create();
        dlg[0].show();
        g.setSelection(Math.max(0, Bible.book(topKey()) - 1));
    }

    private void pickChapter(final int book) {
        final AlertDialog[] dlg = new AlertDialog[1];
        GridView g = grid(dp(60));
        g.setAdapter(new GridAdapter(Books.chapters(book)) {
            @Override String label(int i) { return String.valueOf(i + 1); }
            @Override boolean marked(int i) {
                int k = topKey();
                return Bible.book(k) == book && Bible.chapter(k) == i + 1;
            }
            @Override boolean nt(int i) { return false; }
        });
        g.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                dlg[0].dismiss();
                goTo(book, pos + 1);
            }
        });
        dlg[0] = new AlertDialog.Builder(this).setTitle(Books.name(book)).setView(g)
                .setNegativeButton("Books", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) { pickBook(); }
                }).create();
        dlg[0].show();
    }

    private GridView grid(int colWidth) {
        GridView g = new GridView(this);
        g.setColumnWidth(colWidth);
        g.setNumColumns(GridView.AUTO_FIT);
        g.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        g.setHorizontalSpacing(dp(4));
        g.setVerticalSpacing(dp(4));
        g.setPadding(dp(12), dp(8), dp(12), dp(8));
        g.setClipToPadding(false);
        return g;
    }

    private abstract class GridAdapter extends BaseAdapter {
        private final int count;
        GridAdapter(int count) { this.count = count; }
        abstract String label(int i);
        abstract boolean marked(int i);
        abstract boolean nt(int i);
        @Override public int getCount() { return count; }
        @Override public Object getItem(int i) { return label(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View v, ViewGroup parent) {
            TextView t = v instanceof TextView ? (TextView) v : new TextView(MainActivity.this);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(44));
            t.setPadding(dp(4), dp(4), dp(4), dp(4));
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            t.setText(label(i));
            boolean m = marked(i);
            t.setTypeface(m ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            t.setTextColor(m ? 0xFF1A1206 : (nt(i) ? 0xFFF3E3BD : 0xFFE6E1D6));
            t.setBackgroundColor(m ? 0xFFE0B354 : (nt(i) ? 0xFF3A3122 : 0xFF2A2E35));
            return t;
        }
    }

    private void pickTranslation(final boolean isLeft) {
        String current = isLeft ? leftId : rightId;
        String[] labels = new String[Bible.TRANSLATIONS.length];
        for (int i = 0; i < labels.length; i++)
            labels[i] = Bible.TRANSLATIONS[i][1] + " \u2013 " + Bible.TRANSLATIONS[i][2];
        new AlertDialog.Builder(this)
                .setTitle(isLeft ? "Left side" : "Right side")
                .setSingleChoiceItems(labels, Bible.indexOf(current), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        d.dismiss();
                        String id = Bible.TRANSLATIONS[which][0];
                        if (isLeft) leftId = id; else rightId = id;
                        prefs.edit().putString("left", leftId).putString("right", rightId).apply();
                        reload(topKey(), topOffset());
                    }
                })
                .show();
    }

    private void showMenu() {
        PopupMenu m = new PopupMenu(this, menuBtn);
        m.getMenu().add(0, 1, 0, "Swap sides");
        m.getMenu().add(0, 2, 0, "Bigger text");
        m.getMenu().add(0, 3, 0, "Smaller text");
        m.getMenu().add(0, 4, 0, light ? "Dark theme" : "Light theme");
        m.getMenu().add(0, 5, 0, serif ? "Plain font" : "Book font");
        m.getMenu().add(0, 9, 0, numbers ? "Hide verse numbers" : "Show verse numbers");
        m.getMenu().add(0, 6, 0, "Previous chapter");
        m.getMenu().add(0, 7, 0, "Next chapter");
        m.getMenu().add(0, 10, 0, "Check for updates");
        m.getMenu().add(0, 8, 0, "About");
        m.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override public boolean onMenuItemClick(android.view.MenuItem item) {
                switch (item.getItemId()) {
                    case 1: swap(); break;
                    case 2: resize(1.5f); break;
                    case 3: resize(-1.5f); break;
                    case 4:
                        light = !light;
                        prefs.edit().putBoolean("light", light).apply();
                        applyTheme();
                        break;
                    case 5:
                        serif = !serif;
                        prefs.edit().putBoolean("serif", serif).apply();
                        keepPlace();
                        break;
                    case 6: stepChapter(-1); break;
                    case 7: stepChapter(1); break;
                    case 8: about(); break;
                    case 10: checkUpdate(); break;
                    case 9:
                        numbers = !numbers;
                        prefs.edit().putBoolean("numbers", numbers).apply();
                        keepPlace();
                        break;
                }
                return true;
            }
        });
        m.show();
    }

    private void swap() {
        String t = leftId;
        leftId = rightId;
        rightId = t;
        prefs.edit().putString("left", leftId).putString("right", rightId).apply();
        reload(topKey(), topOffset());
    }

    private void resize(float by) {
        float s = Math.max(MIN_SIZE, Math.min(MAX_SIZE, textSize + by));
        if (s == textSize) return;
        textSize = s;
        prefs.edit().putFloat("size", s).apply();
        keepPlace();
    }

    /** Redraw every row but stay on the same verse. */
    private void keepPlace() {
        int k = topKey();
        adapter.notifyDataSetChanged();
        list.setSelectionFromTop(rowFor(k), 0);
    }

    private void checkUpdate() {
        android.widget.Toast.makeText(this, "Checking for updates\u2026", android.widget.Toast.LENGTH_SHORT).show();
        Updater.check(this, new Updater.Result() {
            @Override public void onResult(String msg, final Runnable install) {
                if (isFinishing()) return;
                if (install == null) {
                    new AlertDialog.Builder(MainActivity.this).setTitle("Updates").setMessage(msg)
                            .setPositiveButton("OK", null).show();
                    return;
                }
                new AlertDialog.Builder(MainActivity.this).setTitle("Update available").setMessage(msg)
                        .setPositiveButton("Download and install", new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(android.content.DialogInterface d, int w) {
                                if (!Updater.canInstall(MainActivity.this)) {
                                    android.widget.Toast.makeText(MainActivity.this,
                                            "Allow Parallel Bible to install apps, then choose Check for updates again",
                                            android.widget.Toast.LENGTH_LONG).show();
                                    try {
                                        startActivity(new android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                                android.net.Uri.parse("package:" + getPackageName())));
                                    } catch (Exception ignored) { }
                                } else install.run();
                            }
                        })
                        .setNegativeButton("Not now", null).show();
            }
        });
    }

    private void about() {
        StringBuilder s = new StringBuilder();
        s.append("Two translations side by side, lined up verse by verse.\n\n");
        s.append("Tap a translation name at the top to change that side. Tap the book name to jump. ");
        s.append("Drag the scroll handle on the right to move through the books quickly. ");
        s.append("Tap a verse to highlight it and see its reference; press and hold to copy it in both translations. ");
        s.append("Hide the verse numbers in the menu to read it like a normal book.\n\n");
        s.append("Controller / keyboard: L1 and R1 go to the previous or next chapter, Y opens the book list, ");
        s.append("X opens this menu.\n\n");
        s.append("Translations (all stored in the app, no internet needed):\n");
        for (String[] t : Bible.TRANSLATIONS) s.append("\u2022 ").append(t[1]).append(" \u2013 ").append(t[2]).append('\n');
        s.append("\nAll are public domain except SMK, a plain modern-English rewording of the KJV New Testament written by Claude (an AI) for this app. It is a paraphrase of the KJV's English, not a new translation from the Greek.\n");
        s.append("\nCLT (Claude's Literal Translation) is a new, word-for-word-leaning English translation that Claude (an AI) is making for this app straight from the Greek above and, later, the Hebrew. It follows that Greek text, so verses the Greek leaves out show a dash. It is still being written: books not done yet show dashes too.\n");
        s.append("\nGreek: The SBL Greek New Testament, copyright 2010 Society of Biblical Literature and Logos Bible Software, used under the Creative Commons Attribution 4.0 license (creativecommons.org/licenses/by/4.0). Text-critical signs were removed. It has no Old Testament.\n");
        s.append("\nHebrew: The Westminster Leningrad Codex (public domain), from the Open Scriptures Hebrew Bible project. Its verse numbers are shifted to match the English (for example, psalm titles join verse 1). It has no New Testament.\n");
        s.append("\nThis is build 1." + Updater.currentVersion(this) + ". Use Check for updates in the menu to get the newest one.\n");
        s.append("\nA dash marks a verse that a translation leaves out (for example Matthew 17:21 in the WEB and BSB).");
        new AlertDialog.Builder(this).setTitle("Parallel Bible").setMessage(s.toString())
                .setPositiveButton("OK", null).show();
    }

    /** Highlight a verse and show its reference at the bottom (0 clears it). */
    private void pick(int key) {
        picked = key;
        if (key == 0) {
            refBar.setVisibility(View.GONE);
        } else {
            refText.setText(reference(key) + "   " + Bible.shortName(leftId)
                    + (rightId.equals(leftId) ? "" : " / " + Bible.shortName(rightId)));
            refBar.setVisibility(View.VISIBLE);
        }
        adapter.notifyDataSetChanged();
    }

    private static String reference(int k) {
        return Books.name(Bible.book(k)) + " " + Bible.chapter(k) + ":" + Bible.verse(k);
    }

    private void copyVerse(int pos) {
        if (pos < 0 || pos >= rows.length) return;
        int k = rows[pos];
        if (Bible.verse(k) == 0) return;
        String ref = reference(k);
        StringBuilder s = new StringBuilder(ref);
        String a = left.text(k), b = right.text(k);
        s.append("\n").append(Bible.shortName(leftId)).append(": ").append(a == null ? "\u2014" : a);
        if (!rightId.equals(leftId))
            s.append("\n").append(Bible.shortName(rightId)).append(": ").append(b == null ? "\u2014" : b);
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText(ref, s.toString()));
        Toast.makeText(this, "Copied " + ref, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onBackPressed() {
        if (picked != 0) pick(0);
        else super.onBackPressed();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_L1:
                stepChapter(-1);
                return true;
            case KeyEvent.KEYCODE_BUTTON_R1:
                stepChapter(1);
                return true;
            case KeyEvent.KEYCODE_BUTTON_Y:
                pickBook();
                return true;
            case KeyEvent.KEYCODE_BUTTON_X:
            case KeyEvent.KEYCODE_MENU:
                showMenu();
                return true;
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_BUTTON_L2:
                list.smoothScrollBy(-list.getHeight() * 9 / 10, 200);
                return true;
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_BUTTON_R2:
                list.smoothScrollBy(list.getHeight() * 9 / 10, 200);
                return true;
        }
        return super.onKeyDown(code, e);
    }

    // ---------------------------------------------------------------- rows

    private final class RowAdapter extends BaseAdapter implements SectionIndexer {
        @Override public int getCount() { return left == null ? 0 : rows.length; }
        @Override public Object getItem(int p) { return rows[p]; }
        @Override public long getItemId(int p) { return rows[p]; }
        @Override public boolean hasStableIds() { return false; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int p) { return Bible.verse(rows[p]) == 0 ? 0 : 1; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int p) { return Bible.verse(rows[p]) != 0; }

        @Override
        public View getView(int p, View v, ViewGroup parent) {
            int k = rows[p];
            Typeface face = serif ? Typeface.SERIF : Typeface.SANS_SERIF;
            if (Bible.verse(k) == 0) {
                TextView t = v instanceof TextView ? (TextView) v : new TextView(MainActivity.this);
                t.setGravity(Gravity.CENTER);
                t.setPadding(dp(12), dp(Bible.chapter(k) == 1 ? 28 : 18), dp(12), dp(8));
                t.setTypeface(face, Typeface.BOLD);
                t.setTextColor(cHead);
                boolean first = Bible.chapter(k) == 1;
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSize * (first ? 1.5f : 1.2f));
                t.setText(Books.name(Bible.book(k)) + " " + Bible.chapter(k));
                return t;
            }
            Holder h;
            if (v == null || !(v.getTag() instanceof Holder)) {
                h = new Holder();
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                h.a = cell();
                h.line = new View(MainActivity.this);
                h.b = cell();
                row.addView(h.a, new LinearLayout.LayoutParams(0, -2, 1f));
                row.addView(h.line, new LinearLayout.LayoutParams(Math.max(1, dp(1)), -1));
                row.addView(h.b, new LinearLayout.LayoutParams(0, -2, 1f));
                row.setTag(h);
                v = row;
            } else {
                h = (Holder) v.getTag();
            }
            h.line.setBackgroundColor(cLine);
            v.setBackgroundColor(k == picked ? cPick : Color.TRANSPARENT);
            int pad = numbers ? dp(5) : dp(2);
            h.a.setPadding(dp(12), pad, dp(12), pad);
            h.b.setPadding(dp(12), pad, dp(12), pad);
            fill(h.a, k, left.text(k), face);
            fill(h.b, k, right.text(k), face);
            return v;
        }

        private TextView cell() {
            TextView t = new TextView(MainActivity.this);
            t.setPadding(dp(12), dp(5), dp(12), dp(5));
            t.setLineSpacing(0, 1.2f);
            return t;
        }

        private void fill(TextView t, int k, String text, Typeface face) {
            SpannableStringBuilder s = new SpannableStringBuilder();
            if (numbers) {
                String num = String.valueOf(Bible.verse(k));
                s.append(num);
                s.setSpan(new ForegroundColorSpan(cNum), 0, num.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                s.setSpan(new RelativeSizeSpan(0.72f), 0, num.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                s.setSpan(new StyleSpan(Typeface.BOLD), 0, num.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                s.append("\u2002");
            }
            if (text == null) {
                int st = s.length();
                s.append("\u2014");
                s.setSpan(new ForegroundColorSpan(cDim), st, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                s.append(text);
            }
            t.setTypeface(face);
            t.setTextColor(cText);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSize);
            t.setText(s);
        }

        // Fast-scroll handle: one section per book.
        @Override public Object[] getSections() { return Books.SHORT; }
        @Override public int getPositionForSection(int s) {
            return rowFor(Bible.key(Math.max(0, Math.min(Books.COUNT - 1, s)) + 1, 1, 0));
        }
        @Override public int getSectionForPosition(int p) {
            if (rows.length == 0) return 0;
            return Bible.book(rows[Math.max(0, Math.min(rows.length - 1, p))]) - 1;
        }
    }

    private static final class Holder {
        TextView a, b;
        View line;
    }
}

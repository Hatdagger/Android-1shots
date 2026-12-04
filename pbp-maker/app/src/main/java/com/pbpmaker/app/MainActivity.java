package com.pbpmaker.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.text.InputFilter;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.pbpmaker.core.Disc;
import com.pbpmaker.core.GameId;
import com.pbpmaker.core.PbpWriter;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int REQ_IN = 1, REQ_OUT = 2, REQ_ICON = 3;
    private static final int BG = 0xFF101418, CARD = 0xFF1B2129, ACCENT = 0xFF4FC3F7,
            TEXT = 0xFFECEFF1, DIM = 0xFF90A4AE, GOOD = 0xFF81C784, BAD = 0xFFE57373;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private Uri inTree, outTree;

    private TextView inLabel, outLabel, info, progressText;
    private LinearLayout list, progressBox;
    private ProgressBar progress;
    private Button convertAll;

    private final List<Games.Game> games = new ArrayList<>();
    private final List<Games.Game> queue = new ArrayList<>();
    private volatile boolean cancel;
    private boolean working;
    private int scanToken;
    private Games.Game iconFor;
    private ImageView iconPreview;
    private PbpWriter.Parts parts;

    // ------------------------------------------------------------------ setup

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("pbp", MODE_PRIVATE);
        inTree = uri(prefs.getString("in", null));
        outTree = uri(prefs.getString("out", null));
        buildUi();
        showFolders();
        if (inTree != null) scan();
        else info.setText("Pick the folder with your PS1 games (.cue/.bin, .iso, .img or .m3u).");
    }

    private static Uri uri(String s) { return s == null ? null : Uri.parse(s); }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private GradientDrawable box(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String s, int color) {
        Button bt = new Button(this);
        bt.setText(s);
        bt.setAllCaps(false);
        bt.setTextColor(color == ACCENT ? 0xFF0B1A22 : TEXT);
        bt.setBackground(box(color, 10));
        bt.setPadding(dp(14), dp(8), dp(14), dp(8));
        return bt;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(16), dp(16), dp(12));

        root.addView(text("PBP Maker", 26, TEXT, true));
        root.addView(text("PS1 games → PSP EBOOT.PBP", 14, DIM, false));

        LinearLayout folders = new LinearLayout(this);
        folders.setOrientation(LinearLayout.VERTICAL);
        folders.setPadding(0, dp(12), 0, dp(4));
        inLabel = folderRow(folders, "Games folder", v -> pick(REQ_IN));
        outLabel = folderRow(folders, "Save to", v -> pick(REQ_OUT));
        root.addView(folders);

        info = text("", 13, DIM, false);
        info.setPadding(dp(2), dp(6), dp(2), dp(6));
        root.addView(info);

        ScrollView sv = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        progressBox = new LinearLayout(this);
        progressBox.setOrientation(LinearLayout.VERTICAL);
        progressBox.setPadding(0, dp(8), 0, 0);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progressBox.addView(progress);
        progressText = text("", 13, TEXT, false);
        progressBox.addView(progressText);
        progressBox.setVisibility(View.GONE);
        root.addView(progressBox);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, dp(10), 0, 0);
        Button rescan = button("Rescan", CARD);
        rescan.setOnClickListener(v -> { if (!working && inTree != null) scan(); });
        convertAll = button("Convert all", ACCENT);
        convertAll.setOnClickListener(v -> onConvertAllOrCancel());
        bar.addView(rescan, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        View gap = new View(this);
        bar.addView(gap, new LinearLayout.LayoutParams(dp(10), 1));
        bar.addView(convertAll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2));
        root.addView(bar);

        setContentView(root);
    }

    private TextView folderRow(LinearLayout parent, String title, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackground(box(CARD, 12));
        row.setPadding(dp(14), dp(10), dp(14), dp(10));
        row.addView(text(title, 12, ACCENT, true));
        TextView v = text("", 15, TEXT, false);
        row.addView(v);
        row.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        parent.addView(row, lp);
        return v;
    }

    private void showFolders() {
        inLabel.setText(inTree == null ? "Tap to pick" : Saf.label(inTree));
        outLabel.setText(outTree == null
                ? "Tap to pick — your PSP's memory stick, or any folder"
                : Saf.label(outTree) + (hasPspFolder() ? "  → PSP/GAME" : ""));
    }

    private boolean pspCached;
    private Uri pspCheckedFor;

    private boolean hasPspFolder() {
        if (outTree == null) return false;
        if (!outTree.equals(pspCheckedFor)) {
            pspCheckedFor = outTree;
            Saf.Entry e = Saf.child(getContentResolver(), outTree, Saf.rootDocId(outTree), "PSP");
            pspCached = e != null && e.isDir();
        }
        return pspCached;
    }

    // ------------------------------------------------------------------ pickers

    private void pick(int req) {
        if (working) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, req);
        } catch (Exception e) {
            toast("This device has no folder picker");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        if (req == REQ_ICON) {
            Games.Game g = iconFor;
            if (g == null) return;
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            g.customIcon = u;
            g.noIcon = false;
            loadPreview(g, iconPreview);
            return;
        }
        int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            getContentResolver().takePersistableUriPermission(u, flags);
        } catch (Exception e) {
            try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (Exception ignored) { }
        }
        if (req == REQ_IN) {
            inTree = u;
            prefs.edit().putString("in", u.toString()).apply();
            if (outTree == null) {
                outTree = u;
                prefs.edit().putString("out", u.toString()).apply();
            }
            showFolders();
            scan();
        } else if (req == REQ_OUT) {
            outTree = u;
            prefs.edit().putString("out", u.toString()).apply();
            showFolders();
        }
    }

    // ------------------------------------------------------------------ scanning

    private void scan() {
        final int token = ++scanToken;
        final Uri tree = inTree;
        final ContentResolver cr = getContentResolver();
        games.clear();
        list.removeAllViews();
        info.setText("Looking for games…");
        new Thread(() -> {
            final List<Games.Game> found = Games.scan(cr, tree, name ->
                    ui.post(() -> { if (token == scanToken) info.setText("Looking in " + (name.isEmpty() ? "folder" : name) + "…"); }));
            ui.post(() -> {
                if (token != scanToken) return;
                games.addAll(found);
                info.setText(found.isEmpty()
                        ? "No PS1 games found here. Games can be .cue + .bin, .bin, .img, .iso or .m3u, up to 3 folders deep."
                        : found.size() + (found.size() == 1 ? " game" : " games") + " found. Tap a game to check its name, ID and icon.");
                for (Games.Game g : games) list.addView(card(g));
            });
            for (final Games.Game g : found) {
                if (token != scanToken) return;
                Games.readIds(g);
                ui.post(this::refreshCards);
            }
        }).start();
    }

    // ------------------------------------------------------------------ game list

    private View card(final Games.Game g) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(box(CARD, 12));
        c.setPadding(dp(14), dp(10), dp(14), dp(10));
        c.setTag(g);
        TextView t = text("", 16, TEXT, true);
        TextView d = text("", 13, DIM, false);
        TextView s = text("", 13, DIM, false);
        c.addView(t);
        c.addView(d);
        c.addView(s);
        c.setOnClickListener(v -> { if (!working) showGame(g); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        c.setLayoutParams(lp);
        fill(c, g);
        return c;
    }

    private void fill(View card, Games.Game g) {
        LinearLayout c = (LinearLayout) card;
        ((TextView) c.getChildAt(0)).setText(g.title);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < g.ids.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(GameId.valid(g.ids.get(i)) ? g.ids.get(i) : "no ID yet");
        }
        sb.append(" · ");
        sb.append(g.discFiles.size() == 1 ? g.discFiles.get(0) : g.discFiles.size() + " discs");
        if (!g.folderName.isEmpty()) sb.append("  (").append(g.folderName).append(")");
        ((TextView) c.getChildAt(1)).setText(sb);
        TextView s = (TextView) c.getChildAt(2);
        String status = g.status;
        if (status.isEmpty() && g.idsMissing()) status = "Needs a game ID — tap to type it";
        s.setText(status);
        s.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
        s.setTextColor(g.state == 2 ? GOOD : g.state == 3 ? BAD : g.state == 1 ? ACCENT : DIM);
    }

    private void refreshCards() {
        for (int i = 0; i < list.getChildCount(); i++) {
            View v = list.getChildAt(i);
            fill(v, (Games.Game) v.getTag());
        }
    }

    // ------------------------------------------------------------------ one game

    private void showGame(final Games.Game g) {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(dp(20), dp(12), dp(20), 0);

        f.addView(text("Title on the PSP", 12, ACCENT, true));
        final EditText title = new EditText(this);
        title.setText(g.title);
        title.setSingleLine();
        title.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        f.addView(title);

        final List<EditText> idEdits = new ArrayList<>();
        for (int i = 0; i < g.discFiles.size(); i++) {
            String file = g.discFiles.get(i);
            String label = g.discFiles.size() == 1 ? "Game ID" : "Disc " + (i + 1) + " ID";
            TextView l = text(label + "  ·  " + file, 12, ACCENT, true);
            l.setPadding(0, dp(10), 0, 0);
            f.addView(l);
            if (file.toLowerCase(Locale.ROOT).endsWith(".iso")) {
                f.addView(text("2048-byte .iso: videos and voice may not play. A .bin/.cue is better if you have one.", 12, DIM, false));
            }
            EditText e = new EditText(this);
            e.setText(GameId.valid(g.ids.get(i)) ? g.ids.get(i) : "");
            e.setHint("like SLUS00594");
            e.setSingleLine();
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
            f.addView(e);
            idEdits.add(e);
        }

        TextView il = text("Icon", 12, ACCENT, true);
        il.setPadding(0, dp(10), 0, dp(4));
        f.addView(il);
        LinearLayout iconRow = new LinearLayout(this);
        iconRow.setGravity(Gravity.CENTER_VERTICAL);
        final ImageView img = new ImageView(this);
        img.setBackground(box(0xFF2A323C, 6));
        iconRow.addView(img, new LinearLayout.LayoutParams(dp(64), dp(64)));
        Button pickIcon = button("Pick picture", CARD);
        Button none = button("No icon", CARD);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(10);
        iconRow.addView(pickIcon, blp);
        iconRow.addView(none, blp);
        f.addView(iconRow);
        pickIcon.setOnClickListener(v -> {
            iconFor = g;
            iconPreview = img;
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("image/*");
            try { startActivityForResult(i, REQ_ICON); } catch (Exception e) { toast("No picture picker found"); }
        });
        none.setOnClickListener(v -> { g.noIcon = true; g.customIcon = null; loadPreview(g, img); });
        loadPreview(g, img);

        ScrollView sv = new ScrollView(this);
        sv.addView(f);
        final AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(g.discFiles.size() == 1 ? "Convert game" : "Convert " + g.discFiles.size() + "-disc game")
                .setView(sv)
                .setPositiveButton("Convert", null)
                .setNegativeButton("Close", null)
                .create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!apply(g, title, idEdits, false)) return;
            d.dismiss();
            refreshCards();
            start(java.util.Collections.singletonList(g));
        }));
        d.setOnDismissListener(x -> { if (!working) { apply(g, title, idEdits, true); refreshCards(); } });
        d.show();
    }

    /** Saves the dialog's fields into the game; false (with a message) if an ID is wrong. */
    private boolean apply(Games.Game g, EditText title, List<EditText> ids, boolean quiet) {
        String t = title.getText().toString().trim();
        if (!t.isEmpty()) g.title = t;
        boolean ok = true;
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i).getText().toString().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
            if (GameId.valid(id)) g.ids.set(i, id);
            else ok = false;
        }
        if (!ok && !quiet) toast("A game ID is 4 letters and 5 numbers, like SLUS00594. It's printed on the disc and case.");
        return ok;
    }

    private void loadPreview(final Games.Game g, final ImageView img) {
        if (img == null) return;
        img.setImageBitmap(null);
        final Uri src = iconUri(g);
        if (src == null) return;
        final ContentResolver cr = getContentResolver();
        new Thread(() -> {
            final Bitmap b = Icons.load(cr, src);
            ui.post(() -> img.setImageBitmap(b));
        }).start();
    }

    private Uri iconUri(Games.Game g) {
        if (g.noIcon) return null;
        if (g.customIcon != null) return g.customIcon;
        if (g.image != null) return Saf.doc(inTree, g.image.docId);
        return null;
    }

    // ------------------------------------------------------------------ converting

    private void onConvertAllOrCancel() {
        if (working) {
            cancel = true;
            convertAll.setText("Stopping…");
            return;
        }
        List<Games.Game> todo = new ArrayList<>();
        for (Games.Game g : games) if (g.state != 2 && !g.idsMissing()) todo.add(g);
        if (todo.isEmpty()) {
            toast(games.isEmpty() ? "No games to convert" : "Nothing left to convert (games without an ID need one first)");
            return;
        }
        start(todo);
    }

    private void start(List<Games.Game> todo) {
        if (outTree == null) {
            toast("Pick where to save first");
            pick(REQ_OUT);
            return;
        }
        if (parts == null) {
            try {
                parts = loadParts();
            } catch (IOException e) {
                toast("App files missing: " + e.getMessage());
                return;
            }
        }
        queue.clear();
        queue.addAll(todo);
        for (Games.Game g : todo) { g.state = 0; g.status = "Waiting"; }
        refreshCards();
        working = true;
        cancel = false;
        convertAll.setText("Cancel");
        progressBox.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final ContentResolver cr = getContentResolver();
        final Uri in = inTree, out = outTree;
        new Thread(() -> {
            int ok = 0, n = queue.size();
            for (int i = 0; i < n; i++) {
                Games.Game g = queue.get(i);
                if (cancel) { g.status = ""; continue; }
                if (convert(cr, in, out, g, i, n)) ok++;
                ui.post(this::refreshCards);
            }
            final int done = ok;
            final boolean stopped = cancel;
            ui.post(() -> {
                working = false;
                convertAll.setText("Convert all");
                progressBox.setVisibility(View.GONE);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                for (Games.Game g : games) if (g.state == 0 && "Waiting".equals(g.status)) g.status = "";
                refreshCards();
                info.setText(stopped ? "Stopped. " + done + " of " + n + " converted."
                        : done + " of " + n + " converted. Copy the PSP folder to your memory stick if you didn't save straight to it.");
                showFolders();
            });
        }).start();
    }

    private boolean convert(ContentResolver cr, Uri inTree, Uri outTree, final Games.Game g, final int index, final int count) {
        g.state = 1;
        g.status = "Opening…";
        ui.post(this::refreshCards);
        List<PbpWriter.DiscEntry> discs = new ArrayList<>();
        Uri file = null;
        String where = null;
        try {
            for (int i = 0; i < g.discFiles.size(); i++) {
                Disc d = Disc.open(g.files, g.discFiles.get(i));
                discs.add(new PbpWriter.DiscEntry(d, g.ids.get(i)));
            }
            Uri icon = iconUri(g);
            byte[] icon0 = icon == null ? null : Icons.png(Icons.load(cr, icon));

            // PSP/GAME/<ID>/EBOOT.PBP when saving to a memory stick, else <ID>/EBOOT.PBP
            String root = Saf.rootDocId(outTree);
            String parent = root;
            where = "";
            Saf.Entry psp = Saf.child(cr, outTree, root, "PSP");
            if (psp != null && psp.isDir()) {
                parent = Saf.folder(cr, outTree, psp.docId, "GAME");
                where = "PSP/GAME/";
            }
            String id = g.ids.get(0);
            String dir = Saf.folder(cr, outTree, parent, id);
            file = Saf.file(cr, outTree, dir, "EBOOT.PBP");
            where += id + "/EBOOT.PBP";

            final long[] last = {0};
            ParcelFileDescriptor pfd = cr.openFileDescriptor(file, "rw");
            if (pfd == null) throw new FileNotFoundException("Can't write " + where);
            long size;
            try (FileOutputStream fos = new FileOutputStream(pfd.getFileDescriptor())) {
                FileChannel ch = fos.getChannel();
                new PbpWriter(parts).level(9).write(ch, discs, g.title, icon0, null, (disc, done, total) -> {
                    long now = System.currentTimeMillis();
                    if (now - last[0] > 150 || done >= total) {
                        last[0] = now;
                        final int pm = (int) (done * 1000 / Math.max(1, total));
                        final String msg = (count > 1 ? "Game " + (index + 1) + " of " + count + " · " : "")
                                + g.title + (g.discFiles.size() > 1 ? " · disc " + (disc + 1) : "")
                                + " · " + pm / 10 + "%";
                        g.status = "Converting " + pm / 10 + "%";
                        ui.post(() -> {
                            progress.setProgress(pm);
                            progressText.setText(msg);
                            refreshCards();
                        });
                    }
                    return !cancel;
                });
                size = ch.size();
            } finally {
                pfd.close();
            }
            g.state = 2;
            g.status = "Done ✓  " + where + "  (" + mb(size) + ")";
            return true;
        } catch (PbpWriter.Cancelled e) {
            g.state = 0;
            g.status = "Cancelled";
            deleteQuietly(cr, file);
            return false;
        } catch (Exception | OutOfMemoryError e) {
            g.state = 3;
            String m = e.getMessage();
            g.status = "Failed: " + (m == null ? e.getClass().getSimpleName() : m);
            deleteQuietly(cr, file);
            return false;
        } finally {
            for (PbpWriter.DiscEntry d : discs) {
                try { d.disc.close(); } catch (Exception ignored) { }
            }
        }
    }

    private static void deleteQuietly(ContentResolver cr, Uri file) {
        if (file == null) return;
        try { DocumentsContract.deleteDocument(cr, file); } catch (Exception ignored) { }
    }

    private static String mb(long bytes) {
        return String.format(Locale.US, "%.0f MB", bytes / 1048576.0);
    }

    private PbpWriter.Parts loadParts() throws IOException {
        PbpWriter.Parts p = new PbpWriter.Parts();
        p.dataPsp = asset("datapsp.bin");
        p.psTitle = asset("pstitledata.bin");
        p.startHeader = asset("startdatheader.bin");
        p.startFooter = asset("startdatfooter.bin");
        p.logo = asset("logo.bin");
        return p;
    }

    private byte[] asset(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    @Override
    public void onBackPressed() {
        if (working) {
            toast("Still converting — tap Cancel to stop first");
            return;
        }
        super.onBackPressed();
    }

}

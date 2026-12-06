package com.longbox.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Turns a set of pictures into a comic file. CBZ is a ZIP of the pictures.
 * The "CBR" choice is also ZIP inside: real RAR files can only be made by WinRAR itself,
 * but comic readers check what's inside rather than the name, so they open it fine.
 */
public class MakerActivity extends Activity {

    private static final int PICK = 1;

    private static final class Page {
        Uri uri;
        String name;
    }

    private final List<Page> pages = new ArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService thumbs = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> thumbCache = new LruCache<String, Bitmap>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
    };
    private final Set<String> loading = new HashSet<>();

    private EditText nameBox;
    private TextView saveLabel, countLabel;
    private TextView dirLtr, dirRtl, dirStrip, fmtCbz, fmtCbr;
    private int direction = Store.MODE_LTR;
    private boolean asCbr;
    private File saveDir;
    private ListView list;
    private PageAdapter adapter;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        saveDir = new File(Environment.getExternalStorageDirectory(), "Comics");
        buildUi();
        refresh();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        thumbs.shutdownNow();
    }

    // ------------------------------------------------------------------ adding pictures

    private void pickPictures() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, PICK);
        } catch (Exception e) {
            Intent g = new Intent(Intent.ACTION_GET_CONTENT);
            g.setType("image/*");
            g.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(Intent.createChooser(g, "Pick pictures"), PICK);
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK || res != RESULT_OK || data == null) return;
        List<Page> got = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) got.add(page(clip.getItemAt(i).getUri()));
        } else if (data.getData() != null) {
            got.add(page(data.getData()));
        }
        sortByName(got);
        pages.addAll(got);
        refresh();
    }

    private Page page(Uri uri) {
        Page p = new Page();
        p.uri = uri;
        p.name = null;
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) p.name = c.getString(0);
        } catch (Exception ignored) {}
        if (p.name == null) p.name = uri.getLastPathSegment() == null ? "picture" : uri.getLastPathSegment();
        return p;
    }

    private void useFolder() {
        chooseFolder(null, "Use this folder", new FolderPicked() {
            @Override public void picked(File folder) {
                File[] all = folder.listFiles();
                List<Page> got = new ArrayList<>();
                if (all != null) {
                    for (File f : all) {
                        if (!f.isFile() || !Util.isImage(f.getName())) continue;
                        Page p = new Page();
                        p.uri = Uri.fromFile(f);
                        p.name = f.getName();
                        got.add(p);
                    }
                }
                if (got.isEmpty()) {
                    Toast.makeText(MakerActivity.this, "No pictures in that folder.", Toast.LENGTH_SHORT).show();
                    return;
                }
                sortByName(got);
                pages.addAll(got);
                if (nameBox.getText().toString().trim().isEmpty()) nameBox.setText(folder.getName());
                if (folder.getParentFile() != null) saveDir = folder.getParentFile();
                refresh();
            }
        });
    }

    private static void sortByName(List<Page> l) {
        Collections.sort(l, new Comparator<Page>() {
            @Override public int compare(Page a, Page b) { return Util.natural(a.name, b.name); }
        });
    }

    // ------------------------------------------------------------------ folder chooser

    private interface FolderPicked { void picked(File folder); }

    private void chooseFolder(File start, final String okText, final FolderPicked cb) {
        showFolder(start, okText, cb);
    }

    private void showFolder(final File at, final String okText, final FolderPicked cb) {
        final List<File> targets = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        if (at == null) {
            List<File> roots = Util.storageRoots(this);
            for (int i = 0; i < roots.size(); i++) {
                targets.add(roots.get(i));
                labels.add(i == 0 ? "📁  Internal storage" : "📁  SD card / USB (" + roots.get(i).getName() + ")");
            }
        } else {
            targets.add(null);
            labels.add("‹  Up");
            File[] all = at.listFiles();
            List<File> dirs = new ArrayList<>();
            if (all != null) for (File f : all) if (f.isDirectory() && !f.getName().startsWith(".")) dirs.add(f);
            Collections.sort(dirs, new Comparator<File>() {
                @Override public int compare(File a, File b) { return Util.natural(a.getName(), b.getName()); }
            });
            for (File d : dirs) {
                targets.add(d);
                int n = 0;
                File[] kids = d.listFiles();
                if (kids != null) for (File k : kids) if (k.isFile() && Util.isImage(k.getName())) n++;
                labels.add("📁  " + d.getName() + (n > 0 ? "   (" + n + " pictures)" : ""));
            }
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(at == null ? "Choose a drive" : at.getAbsolutePath())
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        File t = targets.get(which);
                        if (t == null) {
                            File up = Util.isRoot(MakerActivity.this, at) ? null : at.getParentFile();
                            showFolder(up, okText, cb);
                        } else {
                            showFolder(t, okText, cb);
                        }
                    }
                })
                .setNegativeButton("Cancel", null);
        if (at != null) {
            b.setPositiveButton(okText, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) { cb.picked(at); }
            });
        }
        b.show();
    }

    // ------------------------------------------------------------------ making the file

    private void make() {
        if (pages.isEmpty()) {
            Toast.makeText(this, "Add some pictures first.", Toast.LENGTH_SHORT).show();
            return;
        }
        String name = nameBox.getText().toString().trim();
        if (name.isEmpty()) name = "My comic";
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        //noinspection ResultOfMethodCallIgnored
        saveDir.mkdirs();
        String ext = asCbr ? ".cbr" : ".cbz";
        File out = new File(saveDir, name + ext);
        for (int n = 2; out.exists(); n++) out = new File(saveDir, name + " " + n + ext);

        final File target = out;
        final String title = name;
        final List<Page> snapshot = new ArrayList<>(pages);
        final int dirMode = direction;

        final TextView status = new TextView(this);
        status.setPadding(Util.dp(24), Util.dp(20), Util.dp(24), Util.dp(8));
        status.setTextSize(16);
        status.setText("Packing pages…");
        final AlertDialog dlg = new AlertDialog.Builder(this).setView(status).setCancelable(false).show();

        new Thread(new Runnable() {
            @Override public void run() {
                String error = null;
                try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(target))) {
                    zip.setLevel(Deflater.NO_COMPRESSION);   // pictures are already compressed
                    int digits = Math.max(3, String.valueOf(snapshot.size()).length());
                    for (int i = 0; i < snapshot.size(); i++) {
                        Page p = snapshot.get(i);
                        String e = Util.ext(p.name);
                        if (e.isEmpty()) e = "jpg";
                        String entry = String.format(Locale.US, "%0" + digits + "d.%s", i + 1, e);
                        zip.putNextEntry(new ZipEntry(entry));
                        try (InputStream in = getContentResolver().openInputStream(p.uri)) {
                            if (in == null) throw new java.io.IOException("Can't read " + p.name);
                            Util.copy(in, zip);
                        }
                        zip.closeEntry();
                        final int done = i + 1;
                        main.post(new Runnable() {
                            @Override public void run() { status.setText("Packing pages… " + done + " / " + snapshot.size()); }
                        });
                    }
                    zip.setLevel(Deflater.DEFAULT_COMPRESSION);
                    zip.putNextEntry(new ZipEntry("ComicInfo.xml"));
                    zip.write(comicInfo(title, snapshot.size(), dirMode).getBytes("UTF-8"));
                    zip.closeEntry();
                } catch (Exception ex) {
                    error = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                }
                final String err = error;
                main.post(new Runnable() {
                    @Override public void run() {
                        dlg.dismiss();
                        if (err != null) {
                            new AlertDialog.Builder(MakerActivity.this)
                                    .setTitle("Couldn't make the comic")
                                    .setMessage(err)
                                    .setPositiveButton("OK", null).show();
                            return;
                        }
                        new Store(MakerActivity.this).mode(target.getAbsolutePath(), dirMode);
                        new AlertDialog.Builder(MakerActivity.this)
                                .setTitle("Comic made")
                                .setMessage("Saved as\n" + target.getAbsolutePath())
                                .setPositiveButton("Read it", new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d, int w) {
                                        Intent i = new Intent(MakerActivity.this, ReaderActivity.class);
                                        i.putExtra(ReaderActivity.EXTRA_PATH, target.getAbsolutePath());
                                        startActivity(i);
                                    }
                                })
                                .setNegativeButton("Done", null).show();
                    }
                });
            }
        }, "make-comic").start();
    }

    /** Standard comic info file, so other readers know the title and reading direction too. */
    private static String comicInfo(String title, int count, int mode) {
        String t = title.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        sb.append("<ComicInfo xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\">\n");
        sb.append("  <Title>").append(t).append("</Title>\n");
        sb.append("  <PageCount>").append(count).append("</PageCount>\n");
        sb.append("  <Manga>").append(mode == Store.MODE_RTL ? "YesAndRightToLeft" : "No").append("</Manga>\n");
        if (mode == Store.MODE_STRIP) sb.append("  <Format>Webtoon</Format>\n");
        sb.append("</ComicInfo>\n");
        return sb.toString();
    }

    // ------------------------------------------------------------------ screen

    private void refresh() {
        countLabel.setText(pages.isEmpty() ? "No pages yet" : pages.size() + (pages.size() == 1 ? " page" : " pages"));
        saveLabel.setText("Save in: " + saveDir.getAbsolutePath());
        style(dirLtr, direction == Store.MODE_LTR);
        style(dirRtl, direction == Store.MODE_RTL);
        style(dirStrip, direction == Store.MODE_STRIP);
        style(fmtCbz, !asCbr);
        style(fmtCbr, asCbr);
        adapter.notifyDataSetChanged();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, Util.dp(8), 0, 0);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(Util.dp(16), Util.dp(8), Util.dp(16), Util.dp(8));

        TextView title = new TextView(this);
        title.setText("Make a comic");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.WHITE);
        head.addView(title);

        head.addView(label("1. Add pictures"));
        LinearLayout add = row();
        TextView pick = chip("＋ Pick pictures");
        pick.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickPictures(); }
        });
        TextView folder = chip("📁 A whole folder");
        folder.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { useFolder(); }
        });
        add.addView(pick);
        add.addView(folder);
        head.addView(scroller(add));

        head.addView(label("2. Name"));
        nameBox = new EditText(this);
        nameBox.setHint("My comic");
        nameBox.setTextColor(Color.WHITE);
        nameBox.setHintTextColor(0xFF6E6A7A);
        nameBox.setSingleLine(true);
        nameBox.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        head.addView(nameBox);

        head.addView(label("3. How it reads"));
        LinearLayout dirs = row();
        dirLtr = chip("Left → right");
        dirRtl = chip("Right ← left (manga)");
        dirStrip = chip("↓ Long strip");
        dirLtr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { direction = Store.MODE_LTR; refresh(); }
        });
        dirRtl.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { direction = Store.MODE_RTL; refresh(); }
        });
        dirStrip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { direction = Store.MODE_STRIP; refresh(); }
        });
        dirs.addView(dirLtr);
        dirs.addView(dirRtl);
        dirs.addView(dirStrip);
        head.addView(scroller(dirs));

        head.addView(label("4. File type"));
        LinearLayout fmts = row();
        fmtCbz = chip("CBZ");
        fmtCbr = chip("CBR");
        fmtCbz.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { asCbr = false; refresh(); }
        });
        fmtCbr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { asCbr = true; refresh(); }
        });
        fmts.addView(fmtCbz);
        fmts.addView(fmtCbr);
        head.addView(fmts);
        TextView note = new TextView(this);
        note.setText("Both open in any comic reader. A CBR made here has ZIP inside: only WinRAR can make real RAR files.");
        note.setTextColor(0xFF9A96A6);
        note.setTextSize(12);
        note.setPadding(0, Util.dp(6), 0, 0);
        head.addView(note);

        LinearLayout saveRow = row();
        saveRow.setPadding(0, Util.dp(12), 0, 0);
        saveRow.setGravity(Gravity.CENTER_VERTICAL);
        saveLabel = new TextView(this);
        saveLabel.setTextColor(0xFFDDDDDD);
        saveLabel.setTextSize(13);
        saveRow.addView(saveLabel, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView change = chip("Change");
        change.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                chooseFolder(null, "Save here", new FolderPicked() {
                    @Override public void picked(File f) { saveDir = f; refresh(); }
                });
            }
        });
        style(change, false);
        saveRow.addView(change);
        head.addView(saveRow);

        LinearLayout tools = row();
        tools.setPadding(0, Util.dp(16), 0, Util.dp(4));
        tools.setGravity(Gravity.CENTER_VERTICAL);
        countLabel = new TextView(this);
        countLabel.setTextColor(Color.WHITE);
        countLabel.setTextSize(16);
        countLabel.setTypeface(Typeface.DEFAULT_BOLD);
        countLabel.setPadding(0, 0, Util.dp(12), 0);
        tools.addView(countLabel);
        TextView sort = chip("Sort by name");
        sort.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sortByName(pages); refresh(); }
        });
        TextView rev = chip("Reverse");
        rev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { Collections.reverse(pages); refresh(); }
        });
        TextView clear = chip("Clear");
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pages.clear(); refresh(); }
        });
        style(sort, false);
        style(rev, false);
        style(clear, false);
        tools.addView(sort);
        tools.addView(rev);
        tools.addView(clear);
        head.addView(scroller(tools));

        list = new ListView(this);
        list.setDivider(null);
        list.setItemsCanFocus(true);
        list.addHeaderView(head, null, false);
        adapter = new PageAdapter();
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));

        TextView makeBtn = new TextView(this);
        makeBtn.setText("Make comic");
        makeBtn.setTextSize(18);
        makeBtn.setGravity(Gravity.CENTER);
        makeBtn.setPadding(0, Util.dp(14), 0, Util.dp(14));
        style(makeBtn, true);
        makeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { make(); }
        });
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-1, -2);
        mp.setMargins(Util.dp(16), Util.dp(8), Util.dp(16), Util.dp(16));
        root.addView(makeBtn, mp);

        setContentView(root);
    }

    private TextView label(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(0xFFFFB300);
        t.setTextSize(14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, Util.dp(16), 0, Util.dp(6));
        return t;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    private View scroller(View content) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(content);
        return hs;
    }

    private TextView chip(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(14);
        t.setPadding(Util.dp(14), Util.dp(9), Util.dp(14), Util.dp(9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = Util.dp(8);
        t.setLayoutParams(lp);
        style(t, false);
        return t;
    }

    private void style(TextView t, boolean on) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(Util.dp(20));
        g.setColor(on ? 0xFFFFB300 : 0xFF2A2733);
        t.setBackground(g);
        t.setTextColor(on ? Color.BLACK : Color.WHITE);
        t.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    // ------------------------------------------------------------------ page list

    private void move(int i, int by) {
        int j = i + by;
        if (i < 0 || j < 0 || i >= pages.size() || j >= pages.size()) return;
        Collections.swap(pages, i, j);
        refresh();
    }

    private final class PageAdapter extends BaseAdapter {
        @Override public int getCount() { return pages.size(); }
        @Override public Object getItem(int i) { return pages.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int pos, View convert, ViewGroup parent) {
            PageRow r = convert instanceof PageRow ? (PageRow) convert : new PageRow();
            r.bind(pos);
            return r;
        }
    }

    private final class PageRow extends LinearLayout {
        final ImageView img;
        final TextView name;
        int pos;

        PageRow() {
            super(MakerActivity.this);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Util.dp(16), Util.dp(4), Util.dp(8), Util.dp(4));
            img = new ImageView(getContext());
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setBackgroundColor(0xFF221F2A);
            addView(img, new LayoutParams(Util.dp(44), Util.dp(60)));
            name = new TextView(getContext());
            name.setTextColor(Color.WHITE);
            name.setTextSize(14);
            name.setMaxLines(2);
            name.setPadding(Util.dp(12), 0, Util.dp(8), 0);
            addView(name, new LayoutParams(0, -2, 1f));
            addView(button("↑", new OnClickListener() {
                @Override public void onClick(View v) { move(pos, -1); }
            }));
            addView(button("↓", new OnClickListener() {
                @Override public void onClick(View v) { move(pos, 1); }
            }));
            addView(button("✕", new OnClickListener() {
                @Override public void onClick(View v) {
                    if (pos < pages.size()) { pages.remove(pos); refresh(); }
                }
            }));
        }

        private TextView button(String s, OnClickListener l) {
            TextView t = new TextView(getContext());
            t.setText(s);
            t.setTextSize(18);
            t.setTextColor(Color.WHITE);
            t.setGravity(Gravity.CENTER);
            t.setOnClickListener(l);
            t.setLayoutParams(new LayoutParams(Util.dp(44), Util.dp(44)));
            return t;
        }

        void bind(int p) {
            pos = p;
            final Page pg = pages.get(p);
            name.setText((p + 1) + ".  " + pg.name);
            final String key = pg.uri.toString();
            img.setTag(key);
            Bitmap hit = thumbCache.get(key);
            img.setImageBitmap(hit);
            if (hit != null || loading.contains(key)) return;
            loading.add(key);
            thumbs.execute(new Runnable() {
                @Override public void run() {
                    final Bitmap b = Images.thumb(MakerActivity.this, pg.uri, Util.dp(60));
                    main.post(new Runnable() {
                        @Override public void run() {
                            loading.remove(key);
                            if (b == null) return;
                            thumbCache.put(key, b);
                            if (key.equals(img.getTag())) img.setImageBitmap(b);
                        }
                    });
                }
            });
        }
    }
}

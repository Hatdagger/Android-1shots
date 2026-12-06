package com.longbox.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** Remembers reading progress, reading mode per comic, and the recent list. */
final class Store {
    static final int MODE_LTR = 0, MODE_RTL = 1, MODE_STRIP = 2, MODE_AUTO = -1;

    private final SharedPreferences p;

    Store(Context c) { p = c.getSharedPreferences("longbox", Context.MODE_PRIVATE); }

    int page(String path) { return p.getInt("p:" + path, 0); }
    int pages(String path) { return p.getInt("n:" + path, 0); }
    boolean finished(String path) { return p.getBoolean("f:" + path, false); }

    void progress(String path, int page, int count, boolean finished) {
        SharedPreferences.Editor e = p.edit().putInt("p:" + path, page).putInt("n:" + path, count);
        if (finished) e.putBoolean("f:" + path, true);
        e.apply();
    }

    int mode(String path) { return p.getInt("m:" + path, MODE_AUTO); }
    void mode(String path, int mode) { p.edit().putInt("m:" + path, mode).apply(); }

    /** For ordinary paged comics: left-to-right or right-to-left. */
    int defaultPaged() { return p.getInt("defaultPaged", MODE_LTR); }
    void defaultPaged(int m) { p.edit().putInt("defaultPaged", m).apply(); }

    boolean fitWidth() { return p.getBoolean("fitWidth", false); }
    void fitWidth(boolean b) { p.edit().putBoolean("fitWidth", b).apply(); }

    String lastDir() { return p.getString("lastDir", null); }
    void lastDir(String d) { p.edit().putString("lastDir", d).apply(); }

    int tab() { return p.getInt("tab", 0); }
    void tab(int t) { p.edit().putInt("tab", t).apply(); }

    List<String> recents() {
        List<String> out = new ArrayList<>();
        String s = p.getString("recents", "");
        for (String line : s.split("\n")) if (!line.isEmpty()) out.add(line);
        return out;
    }

    void addRecent(String path) {
        List<String> r = recents();
        r.remove(path);
        r.add(0, path);
        while (r.size() > 40) r.remove(r.size() - 1);
        save(r);
    }

    void removeRecent(String path) {
        List<String> r = recents();
        r.remove(path);
        save(r);
    }

    private void save(List<String> r) {
        StringBuilder sb = new StringBuilder();
        for (String s : r) sb.append(s).append('\n');
        p.edit().putString("recents", sb.toString()).apply();
    }
}

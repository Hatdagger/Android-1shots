package com.rocksync.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** The transfer queue, kept in memory and saved to a small JSON file. All methods are thread-safe. */
public class QueueStore {
    public interface Listener { void onQueueChanged(); }

    private static QueueStore instance;
    private final File file;
    private final List<Item> items = new ArrayList<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private long nextId = 1;
    private boolean notifyPending;
    private long lastNotify;

    public static synchronized QueueStore get(Context c) {
        if (instance == null) instance = new QueueStore(c.getApplicationContext());
        return instance;
    }

    private QueueStore(Context c) {
        file = new File(c.getFilesDir(), "queue.json");
        try {
            if (file.exists()) {
                FileInputStream in = new FileInputStream(file);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                in.close();
                JSONArray a = new JSONArray(bo.toString("UTF-8"));
                for (int i = 0; i < a.length(); i++) {
                    Item it = Item.fromJson(a.getJSONObject(i));
                    items.add(it);
                    nextId = Math.max(nextId, it.id + 1);
                }
            }
        } catch (Exception ignored) { }
    }

    public void addListener(Listener l) { listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    public synchronized List<Item> snapshot() { return new ArrayList<>(items); }

    public synchronized Item find(long id) {
        for (Item i : items) if (i.id == id) return i;
        return null;
    }

    public void add(Item it) {
        synchronized (this) {
            it.id = nextId++;
            items.add(it);
        }
        changed(true);
    }

    /** Puts new items where an old one was (a playlist turning into its songs). */
    public void replace(Item old, List<Item> with) {
        synchronized (this) {
            int at = items.indexOf(old);
            if (at < 0) at = items.size(); else items.remove(at);
            for (Item w : with) { w.id = nextId++; items.add(at++, w); }
        }
        changed(true);
    }

    public void remove(Item it) {
        synchronized (this) { items.remove(it); }
        changed(true);
    }

    /** Next item that needs downloading or converting. */
    public synchronized Item nextWaiting() {
        for (Item i : items) if (i.state == Item.WAITING && !i.isRemoval()) return i;
        return null;
    }

    public synchronized List<Item> readyToSync() {
        List<Item> out = new ArrayList<>();
        for (Item i : items) if (i.state == Item.READY) out.add(i);
        return out;
    }

    public synchronized boolean hasPlayerRemoval(String docId) {
        for (Item i : items) if (i.isRemoval() && docId.equals(i.deviceDocId)) return true;
        return false;
    }

    public synchronized boolean anyWaiting() {
        for (Item i : items) if ((i.state == Item.WAITING || i.state == Item.WORKING) && !i.isRemoval()) return true;
        return false;
    }

    /** Clears items that already went to the player. */
    public void clearSent() {
        synchronized (this) {
            for (int i = items.size() - 1; i >= 0; i--) if (items.get(i).state == Item.SENT) items.remove(i);
        }
        changed(true);
    }

    /** Call after changing an item. Saves (if asked) and tells the screens, at most ~6 times a second. */
    public void changed(boolean save) {
        if (save) save();
        synchronized (this) {
            if (notifyPending) return;
            notifyPending = true;
        }
        long wait = Math.max(0, 160 - (System.currentTimeMillis() - lastNotify));
        main.postDelayed(new Runnable() {
            @Override public void run() {
                synchronized (QueueStore.this) { notifyPending = false; }
                lastNotify = System.currentTimeMillis();
                for (Listener l : listeners) l.onQueueChanged();
            }
        }, wait);
    }

    private synchronized void save() {
        try {
            JSONArray a = new JSONArray();
            for (Item i : items) a.put(i.toJson());
            File tmp = new File(file.getPath() + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(a.toString().getBytes("UTF-8"));
            out.close();
            tmp.renameTo(file);
        } catch (Exception ignored) { }
    }
}

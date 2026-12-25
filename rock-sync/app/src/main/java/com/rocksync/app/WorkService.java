package com.rocksync.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Runs downloads/conversions (one at a time) and the sync to the player in the background, with a notification,
 * so both keep going when the screen is off or another app is open.
 */
public class WorkService extends Service {
    public static final String ACTION_WORK = "work", ACTION_SYNC = "sync", ACTION_STOP_SYNC = "stopSync",
            ACTION_CANCEL_ITEM = "cancelItem", ACTION_EXPORT = "export";

    /** Live sync progress for the Sync screen. */
    public static class SyncState {
        public volatile boolean running, finished;
        public volatile int done, total, sent, removed, skipped, failed;
        public volatile long bytesDone, bytesTotal, speed;
        public volatile String current = "", currentKind = Item.MUSIC, message;
        /** Drive and folder the files went to, e.g. "iPod Video › Music". */
        public volatile String where;
    }

    public interface SyncListener {
        void onSyncProgress();
        /** One file finished (for the radar's blips). */
        void onFileSent(boolean video);
    }

    public static final SyncState SYNC = new SyncState();
    private static final CopyOnWriteArrayList<SyncListener> syncListeners = new CopyOnWriteArrayList<>();
    public static void addSyncListener(SyncListener l) { syncListeners.add(l); }
    public static void removeSyncListener(SyncListener l) { syncListeners.remove(l); }

    private static final String CHANNEL = "work";
    private static final int NOTE_ID = 7;

    private final Handler main = new Handler(Looper.getMainLooper());
    private QueueStore store;
    private Prefs prefs;
    private Thread downloadThread, syncThread, exportThread;
    private volatile boolean stopSync;
    private PowerManager.WakeLock wake;
    private long lastNote;
    private String downloadText = null;

    public static void kick(Context c) {
        Intent i = new Intent(c, WorkService.class).setAction(ACTION_WORK);
        start(c, i);
    }

    public static void sync(Context c) { start(c, new Intent(c, WorkService.class).setAction(ACTION_SYNC)); }

    public static void stopSync(Context c) { start(c, new Intent(c, WorkService.class).setAction(ACTION_STOP_SYNC)); }

    /** Saves the queue's finished downloads into the folder on this device. */
    public static void export(Context c) { start(c, new Intent(c, WorkService.class).setAction(ACTION_EXPORT)); }

    /** Saves a folder of the player, with everything in it, into the folder on this device. */
    public static void exportFromPlayer(Context c, String docId) {
        start(c, new Intent(c, WorkService.class).setAction(ACTION_EXPORT).putExtra("playerFolder", docId));
    }

    private static void start(Context c, Intent i) {
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        store = QueueStore.get(this);
        prefs = new Prefs(this);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Downloads and sync", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RockSync:work");
        wake.setReferenceCounted(false);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTE_ID, note("Getting ready…", -1));
        String a = intent == null ? ACTION_WORK : intent.getAction();
        if (ACTION_SYNC.equals(a)) startSync();
        else if (ACTION_STOP_SYNC.equals(a)) stopSync = true;
        else if (ACTION_EXPORT.equals(a)) startExport(intent.getStringExtra("playerFolder"));
        startDownloads();
        maybeStop();
        return START_NOT_STICKY;
    }

    // ---------------------------------------------------------------- downloads

    private synchronized void startDownloads() {
        if (downloadThread != null && downloadThread.isAlive()) return;
        if (!store.anyWaiting()) return;
        wake.acquire(6 * 3600 * 1000L);
        downloadThread = new Thread(new Runnable() {
            @Override public void run() {
                Downloader dl = new Downloader(WorkService.this);
                Item it;
                while ((it = store.nextWaiting()) != null) process(dl, it);
                if (autoSaver != null) { autoSaver.writePlaylists(); autoSaver = null; }
                downloadText = null;
                main.post(new Runnable() { @Override public void run() { maybeStop(); } });
            }
        }, "downloads");
        downloadThread.start();
    }

    private void process(Downloader dl, final Item it) {
        it.state = Item.WORKING;
        it.error = null;
        it.progress = 0;
        store.changed(true);
        Downloader.Progress p = new Downloader.Progress() {
            @Override public void update(String stage, float pct) {
                it.stage = stage;
                it.progress = pct;
                store.changed(false);
                downloadText = stage + (pct >= 0 ? " " + Math.round(pct) + "%" : "") + " · " + it.title;
                updateNote();
            }
        };
        try {
            if (Item.FROM_PHONE.equals(it.source)) {
                File f = dl.convertPhoneVideo(it, p);
                it.localPath = f.getAbsolutePath();
                it.ext = "mpg";
                it.size = f.length();
                it.state = Item.READY;
                store.changed(true);
                return;
            }
            if (it.playlist) {
                // Split the playlist into one queue item per song, so each gets its own progress and can be retried
                Downloader.Playlist pl = dl.readPlaylist(it, p);
                if (store.find(it.id) == null) return;
                List<Item> songs = new ArrayList<>();
                int n = 0;
                for (String[] e : pl.entries) {
                    Item s = new Item();
                    s.kind = it.kind;
                    s.source = Item.FROM_YOUTUBE;
                    s.videoId = e[0];
                    s.url = "https://www.youtube.com/watch?v=" + e[0];
                    s.title = e[1].isEmpty() ? e[0] : e[1];
                    s.album = pl.title;
                    s.track = ++n;
                    s.ext = it.ext;
                    s.state = Item.WAITING;
                    songs.add(s);
                }
                store.replace(it, songs);
                return;
            }
            List<Downloader.Result> res = dl.download(it, p);
            if (store.find(it.id) == null) { cleanup(res); return; }  // removed from the queue meanwhile
            if (res.size() == 1 && !it.playlist) {
                Downloader.Result r = res.get(0);
                fill(it, r);
                if (it.title == null || it.title.isEmpty() || it.title.startsWith("http")) it.title = r.title;
                autoSave(it, r, p);
                if (store.find(it.id) == null) { cleanup(res); return; }
                it.state = Item.READY;
                store.changed(true);
            } else {
                List<Item> songs = new ArrayList<>();
                for (Downloader.Result r : res) {
                    Item s = new Item();
                    s.kind = it.kind;
                    s.source = Item.FROM_YOUTUBE;
                    s.title = r.title;
                    s.album = it.album;
                    fill(s, r);
                    autoSave(s, r, p);
                    s.state = Item.READY;
                    songs.add(s);
                }
                store.replace(it, songs);
            }
        } catch (Throwable e) {
            if (store.find(it.id) == null) return;
            it.state = Item.FAILED;
            it.error = shortError(e);
            store.changed(true);
        }
    }

    private static void fill(Item it, Downloader.Result r) {
        it.localPath = r.file.getAbsolutePath();
        it.size = r.file.length();
        it.ext = Downloader.extOf(r.file.getName());
        if (r.artist != null && !r.artist.equals("Unknown") && !r.artist.equals("NA")) it.artist = r.artist;
    }

    private static void cleanup(List<Downloader.Result> res) {
        for (Downloader.Result r : res) {
            r.file.delete();
            if (r.original != null) r.original.delete();
        }
    }

    // ---------------------------------------------------------------- saving on this device

    /** Used by the download thread only. */
    private Exporter autoSaver;

    /** Saves a new download into the folder on this device, when that's switched on. A problem here never fails the download. */
    private void autoSave(Item it, Downloader.Result r, Downloader.Progress p) {
        try {
            if (!prefs.autoExport()) return;
            p.update("Saving on this device", -1);
            if (autoSaver == null) autoSaver = new Exporter(this);
            // The MP4 plays in any video app; the Rockbox version mostly doesn't
            autoSaver.save(it, r.original != null ? r.original : r.file);
            it.exported = true;
        } catch (Exception e) {
            autoSaver = null;
            Exporter.STATE.message = "Couldn't save " + it.title + ": " + shortError(e);
        } finally {
            if (r.original != null) r.original.delete();
        }
    }

    private synchronized void startExport(final String playerFolder) {
        if (exportThread != null && exportThread.isAlive()) return;
        final Exporter.State s = Exporter.STATE;
        Exporter.stop = false;
        s.done = s.total = s.saved = s.skipped = s.failed = 0;
        s.message = null;
        s.current = "Getting ready…";
        s.running = true;
        wake.acquire(6 * 3600 * 1000L);
        exportThread = new Thread(new Runnable() {
            @Override public void run() {
                String problem = null;
                try {
                    Exporter ex = new Exporter(WorkService.this);
                    problem = playerFolder == null ? exportQueue(ex) : exportPlayer(ex, playerFolder);
                    ex.writePlaylists();
                } catch (Throwable e) {
                    problem = shortError(e);
                }
                StringBuilder b = new StringBuilder();
                if (s.saved > 0) b.append(s.saved).append(" saved");
                if (s.skipped > 0) b.append(b.length() > 0 ? " · " : "").append(s.skipped).append(" already there");
                if (s.failed > 0) b.append(b.length() > 0 ? " · " : "").append(s.failed).append(" failed");
                if (Exporter.stop) problem = "Stopped";
                if (problem != null) b.append(b.length() > 0 ? " · " : "").append(problem);
                s.message = b.length() == 0 ? "Nothing to save" : b.toString();
                s.running = false;
                store.changed(true);
                main.post(new Runnable() { @Override public void run() { maybeStop(); } });
            }
        }, "export");
        exportThread.start();
        store.changed(false);
    }

    /** Returns the last problem, or null. */
    private String exportQueue(Exporter ex) {
        Exporter.State s = Exporter.STATE;
        List<Item> todo = Exporter.exportable(store);
        s.total = todo.size();
        String problem = null;
        for (Item it : todo) {
            if (Exporter.stop) break;
            tellExport(it.title);
            try {
                File f = new File(it.localPath);
                if (!f.exists()) throw new Exception("The downloaded file is gone");
                if (ex.save(it, f)) s.saved++; else s.skipped++;
                it.exported = true;
            } catch (Exception e) {
                s.failed++;
                problem = shortError(e);
            }
            s.done++;
        }
        return problem;
    }

    private String exportPlayer(Exporter ex, String folder) throws Exception {
        Exporter.State s = Exporter.STATE;
        Device.Player pl = Device.scan(this).player;
        if (pl == null) throw new Exception("Your player isn't connected");
        ContentResolver cr = getContentResolver();
        List<Device.Entry> files = new ArrayList<>();
        List<String> dirs = new ArrayList<>();
        dirs.add(folder);
        while (!dirs.isEmpty() && !Exporter.stop) {
            for (Device.Entry e : Device.list(cr, pl, dirs.remove(dirs.size() - 1))) {
                if (e.name == null || e.name.startsWith(".")) continue;
                if (e.isDir()) dirs.add(e.docId);
                else if (Exporter.isMedia(e.name)) files.add(e);
            }
        }
        s.total = files.size();
        String problem = null;
        for (Device.Entry e : files) {
            if (Exporter.stop) break;
            tellExport(e.name);
            try {
                if (ex.saveFromPlayer(pl, e, pl.pathOf(e.docId))) s.saved++; else s.skipped++;
            } catch (Exception x) {
                s.failed++;
                problem = shortError(x);
                if (!Device.exists(cr, pl, pl.rootId)) throw new Exception("The player was unplugged");
            }
            s.done++;
        }
        return problem;
    }

    private void tellExport(String name) {
        Exporter.STATE.current = name;
        store.changed(false);
        updateNote();
    }

    static String shortError(Throwable e) {
        String m = e.getMessage();
        if (m == null) return e.getClass().getSimpleName();
        // yt-dlp prints a lot; keep the line that says what went wrong
        String best = null;
        for (String line : m.split("\n")) if (line.contains("ERROR")) best = line;
        if (best == null) { String[] l = m.trim().split("\n"); best = l[l.length - 1]; }
        best = best.replace("ERROR: ", "").trim();
        if (best.contains("Sign in to confirm")) best = "YouTube wants a sign-in for this one. Try again later, or update the downloader in Settings.";
        if (best.contains("Unable to resolve host") || best.contains("Failed to resolve") || best.contains("No address associated"))
            best = "No internet connection";
        return best.length() > 220 ? best.substring(0, 220) + "…" : best;
    }

    // ---------------------------------------------------------------- sync

    private synchronized void startSync() {
        if (syncThread != null && syncThread.isAlive()) return;
        stopSync = false;
        SYNC.running = true;
        SYNC.finished = false;
        SYNC.message = null;
        SYNC.where = null;
        SYNC.done = SYNC.sent = SYNC.removed = SYNC.skipped = SYNC.failed = 0;
        SYNC.bytesDone = 0;
        SYNC.speed = 0;
        SYNC.current = "Looking for your player…";
        wake.acquire(6 * 3600 * 1000L);
        syncThread = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    runSync();
                } catch (Throwable e) {
                    SYNC.message = shortError(e);
                }
                SYNC.running = false;
                SYNC.finished = true;
                tellSync(false, false);
                main.post(new Runnable() { @Override public void run() { maybeStop(); } });
            }
        }, "sync");
        syncThread.start();
        tellSync(false, false);
    }

    private void runSync() throws Exception {
        Device.Status st = Device.scan(this);
        Device.Player pl = st.player;
        if (pl == null) throw new Exception("Your player isn't connected");
        ContentResolver cr = getContentResolver();
        List<Item> todo = store.readyToSync();
        SYNC.total = todo.size();
        long total = 0;
        for (Item i : todo) if (!i.isRemoval()) total += i.size;
        SYNC.bytesTotal = total;
        tellSync(false, false);

        long startT = System.currentTimeMillis();
        for (Item it : todo) {
            if (stopSync) { SYNC.message = "Stopped. What was sent stays on the player."; break; }
            if (store.find(it.id) == null) continue;
            SYNC.current = it.isRemoval() ? "Removing " + it.title : it.title;
            SYNC.currentKind = it.kind;
            it.state = Item.SENDING;
            it.progress = 0;
            store.changed(false);
            tellSync(false, false);
            try {
                if (it.isRemoval()) {
                    if (!Device.delete(cr, pl, it.deviceDocId)) throw new Exception("Couldn't remove it");
                    SYNC.removed++;
                } else {
                    long before = SYNC.bytesDone;
                    boolean copied = send(cr, pl, it, startT);
                    SYNC.bytesDone = before + it.size;
                    if (copied) SYNC.sent++; else SYNC.skipped++;
                    if (!prefs.keepCopies() && it.localPath != null) {
                        File f = new File(it.localPath);
                        f.delete();
                        File dir = f.getParentFile();
                        // remove the empty job folders the download left behind
                        for (int up = 0; up < 2 && dir != null && !dir.equals(Downloader.stagingDir(this)); up++) {
                            String[] left = dir.list();
                            if (left != null && left.length == 0) dir.delete();
                            dir = dir.getParentFile();
                        }
                    }
                }
                it.state = Item.SENT;
            } catch (Exception e) {
                if (stopSync) { it.state = Item.READY; SYNC.message = "Stopped. What was sent stays on the player."; store.changed(true); break; }
                it.state = Item.FAILED;
                it.error = "Sync: " + shortError(e);
                SYNC.failed++;
            }
            SYNC.done++;
            store.changed(true);
            tellSync(true, it.isVideo());
        }
        store.clearSent();
        writePlaylists(cr, pl);
        // fresh free space for the screen
        Device.Status after = Device.scan(this);
        if (after.player != null) { pl.free = after.player.free; }
    }

    /** Playlist folders touched in this sync: folder doc id -> playlist name. */
    private final java.util.Map<String, String> albumDirs = new java.util.HashMap<>();

    /** Writes a Rockbox playlist (.m3u8) into each playlist folder, listing its songs in track order. */
    private void writePlaylists(ContentResolver cr, Device.Player pl) {
        for (java.util.Map.Entry<String, String> e : albumDirs.entrySet()) Exporter.writePlaylist(cr, pl, e.getKey(), e.getValue());
        albumDirs.clear();
    }

    /** Copies one item into its folder on the player. Returns false when the same file was already there. */
    private boolean send(ContentResolver cr, Device.Player pl, Item it, long startT) throws Exception {
        String folder;
        if (it.isVideo()) folder = prefs.videoFolder();
        else folder = prefs.musicFolder();
        if (it.album != null) folder += "/" + Device.safeName(it.album);   // a playlist gets its own folder
        else if (!it.isVideo() && prefs.artistFolders() && it.artist != null) folder += "/" + Device.safeName(it.artist);
        String dirId = Device.ensureDir(cr, pl, folder);

        String name;
        InputStream in;
        if (it.localPath != null) {
            File f = new File(it.localPath);
            if (!f.exists()) throw new Exception("The downloaded file is gone. Remove it and add it again.");
            name = f.getName();
            in = new FileInputStream(f);
        } else {
            Uri u = Uri.parse(it.uri);
            name = Downloader.nameAndSize(cr, u)[0];
            in = cr.openInputStream(u);
        }
        name = Exporter.fileName(it, name);
        if (it.album != null) albumDirs.put(dirId, Device.safeName(it.album));

        Device.Entry existing = Device.child(cr, pl, dirId, name);
        if (existing != null) {
            if (!existing.isDir() && existing.size == it.size && it.size > 0) { in.close(); return false; }
            Device.delete(cr, pl, existing.docId);
        }
        // octet-stream keeps the file name exactly as given
        Uri made = DocumentsContract.createDocument(cr, pl.docUri(dirId), "application/octet-stream", name);
        if (made == null) { in.close(); throw new Exception("Couldn't create the file on the player"); }
        OutputStream out = cr.openOutputStream(made, "w");
        long base = SYNC.bytesDone, mine = 0, lastTell = 0;
        byte[] buf = new byte[256 * 1024];
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                if (stopSync) throw new Exception("Stopped");
                out.write(buf, 0, n);
                mine += n;
                SYNC.bytesDone = base + mine;
                long now = System.currentTimeMillis();
                if (now - lastTell > 200) {
                    lastTell = now;
                    long el = Math.max(1, now - startT);
                    SYNC.speed = SYNC.bytesDone * 1000 / el;
                    if (it.size > 0) it.progress = mine * 100f / it.size;
                    store.changed(false);
                    tellSync(false, false);
                }
            }
            out.flush();
        } catch (Exception e) {
            try { out.close(); } catch (Exception ignored) { }
            in.close();
            try { DocumentsContract.deleteDocument(cr, made); } catch (Exception ignored) { }
            throw e;
        }
        out.close();
        in.close();
        // Only call it sent when the player really has all of it (the phone's copy is deleted afterwards)
        Device.Entry there = Device.child(cr, pl, dirId, name);
        if (there == null || there.size != mine) throw new Exception("The player didn't keep the whole file. Try the sync again.");
        SYNC.where = pl.name + " › " + folder.substring(0, folder.indexOf('/') < 0 ? folder.length() : folder.indexOf('/'));
        return true;
    }

    private void tellSync(final boolean fileDone, final boolean video) {
        updateNote();
        main.post(new Runnable() {
            @Override public void run() {
                for (SyncListener l : syncListeners) {
                    l.onSyncProgress();
                    if (fileDone) l.onFileSent(video);
                }
            }
        });
    }

    // ---------------------------------------------------------------- notification

    private void updateNote() {
        long now = System.currentTimeMillis();
        if (now - lastNote < 500) return;
        lastNote = now;
        String text;
        int pct = -1;
        if (SYNC.running) {
            text = "Syncing " + Math.min(SYNC.done + 1, Math.max(1, SYNC.total)) + " of " + SYNC.total + " · " + SYNC.current;
            if (SYNC.bytesTotal > 0) pct = (int) (SYNC.bytesDone * 100 / SYNC.bytesTotal);
        } else if (Exporter.STATE.running) {
            Exporter.State s = Exporter.STATE;
            text = "Saving " + Math.min(s.done + 1, Math.max(1, s.total)) + " of " + s.total + " on this device · " + s.current;
            if (s.total > 0) pct = s.done * 100 / s.total;
        } else if (downloadText != null) {
            text = downloadText;
        } else text = "Working…";
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTE_ID, note(text, pct));
    }

    private Notification note(String text, int pct) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        b.setSmallIcon(R.drawable.ic_note).setContentTitle("RockSync").setContentText(text)
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open);
        if (pct >= 0) b.setProgress(100, pct, false);
        return b.build();
    }

    private void maybeStop() {
        boolean dl = downloadThread != null && downloadThread.isAlive();
        boolean sy = syncThread != null && syncThread.isAlive();
        boolean ex = exportThread != null && exportThread.isAlive();
        if (dl || sy || ex) return;
        if (store.anyWaiting()) { startDownloads(); return; }
        if (wake.isHeld()) wake.release();
        stopForeground(true);
        stopSelf();
    }

    @Override public void onDestroy() {
        if (wake != null && wake.isHeld()) wake.release();
        super.onDestroy();
    }
}

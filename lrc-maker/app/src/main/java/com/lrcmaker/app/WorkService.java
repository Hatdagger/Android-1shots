package com.lrcmaker.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Makes lyrics one song at a time, also with the screen off. */
public class WorkService extends Service {
    public interface Listener { void onWork(); }

    public static class Job {
        final Song song;
        final String words;
        Job(Song s, String words) { song = s; this.words = words; }
    }

    public static class Failed {
        public final Song song;
        public final String why;
        Failed(Song s, String w) { song = s; why = w; }
    }

    private static final ArrayDeque<Job> queue = new ArrayDeque<>();
    private static final List<Listener> listeners = new ArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());

    // what the screens show; written by the worker, read on the main thread
    public static volatile boolean running, needsFolder;
    public static volatile Song current;
    public static volatile String stage = "";
    public static volatile int percent = -1, done, total, made, online, timed, byEar;
    public static volatile String packProblem;
    private static volatile boolean packFailed;
    public static final List<Failed> failed = new ArrayList<>();
    private static volatile boolean stop;

    public static void listen(Listener l, boolean on) { listeners.remove(l); if (on) listeners.add(l); }

    private static void tell() { main.post(() -> { for (Listener l : new ArrayList<>(listeners)) l.onWork(); }); }

    public static void add(Context c, List<Job> jobs) {
        synchronized (queue) {
            if (!running && queue.isEmpty()) {
                done = total = made = online = timed = byEar = 0;
                packProblem = null;
                packFailed = false;
                needsFolder = false;
                synchronized (failed) { failed.clear(); }
            }
            queue.addAll(jobs);
            total += jobs.size();
            stop = false;
        }
        Intent i = new Intent(c, WorkService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    public static void stopAll() {
        synchronized (queue) { queue.clear(); stop = true; }
        Ears.stop();
        stage = "Stopping";
        percent = -1;
        tell();
    }

    public static boolean waiting(String path) {
        Song s = current;
        if (s != null && s.path.equals(path)) return true;
        synchronized (queue) { for (Job j : queue) if (j.song.path.equals(path)) return true; }
        return false;
    }

    public static String whyFailed(String path) {
        synchronized (failed) { for (Failed f : failed) if (f.song.path.equals(path)) return f.why; }
        return null;
    }

    private static final int NOTE = 1;
    private Thread worker;
    private PowerManager.WakeLock lock;
    private long lastNote;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        startForeground(NOTE, note());
        if (i != null && "stop".equals(i.getAction())) stopAll();
        synchronized (queue) {
            if (worker == null) {
                if (queue.isEmpty()) { stopForeground(true); stopSelf(); return START_NOT_STICKY; }
                running = true;
                worker = new Thread(this::work, "make-lyrics");
                worker.start();
            }
        }
        return START_NOT_STICKY;
    }

    private void work() {
        android.os.Process.setThreadPriority(5);      // the screen stays smooth; the listening threads inherit this
        lock = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lrcmaker:work");
        lock.acquire(12 * 3600 * 1000L);
        try {
            while (true) {
                Job j;
                synchronized (queue) {
                    j = queue.poll();
                    if (j == null) {
                        // from here on a new job starts a new worker
                        worker = null;
                        running = false;
                        current = null;
                        break;
                    }
                    stop = false;
                    Ears.resume();
                }
                current = j.song;
                one(j);
                done++;
                current = null;
                tell();
            }
        } finally {
            if (lock.isHeld()) lock.release();
        }
        tell();
        main.post(() -> {
            synchronized (queue) {
                if (worker != null) return;
                Maker.release();
                stopForeground(true);
                stopSelf();
            }
        });
    }

    private void one(Job j) {
        try {
            int size = Models.chosen(this);
            if (Store.listen(this) && !Models.have(this, size) && !packFailed) {
                try {
                    Models.download(this, size, () -> stop, p -> show("Downloading the listening pack (once)", p));
                } catch (Exception e) { if (!stop) packFailed = true;
                    if (!stop) packProblem = "The listening pack didn't download: " + e.getMessage(); }
            }
            Maker.Result r = Maker.make(this, j.song, j.words, () -> stop, this::show);
            Store.write(this, j.song.lrc(), r.lrc.format(j.song.title, j.song.artist, j.song.album, j.song.duration));
            Store.setCheck(this, j.song.path, r.how == Maker.BY_EAR || (r.how == Maker.TIMED && r.heard < 0.45f));
            j.song.hasLrc = true;
            if (r.note != null) packProblem = r.note;
            made++;
            if (r.how == Maker.ONLINE) online++; else if (r.how == Maker.TIMED) timed++; else byEar++;
        } catch (Maker.Problem e) {
            if (!stop) fail(j.song, e.getMessage());
        } catch (Store.NeedsFolder e) {
            needsFolder = true;
            fail(j.song, e.getMessage());
        } catch (Exception e) { fail(j.song, e.getMessage() == null ? "Something went wrong" : e.getMessage()); }
    }

    private static void fail(Song s, String why) { synchronized (failed) { failed.add(new Failed(s, why)); } }

    private void show(String text, int pct) {
        if (stop) return;
        stage = text;
        percent = pct == 0 ? -1 : pct;        // a moving bar until there is something to show
        tell();
        long now = System.currentTimeMillis();
        if (now - lastNote > 900) {
            lastNote = now;
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTE, note());
        }
    }

    private Notification note() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("work", "Making lyrics", NotificationManager.IMPORTANCE_LOW);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
            b = new Notification.Builder(this, "work");
        } else b = new Notification.Builder(this);
        int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), fl);
        PendingIntent end = PendingIntent.getService(this, 1, new Intent(this, WorkService.class).setAction("stop"), fl);
        Song s = current;
        b.setSmallIcon(R.drawable.ic_note).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .setContentTitle(s == null ? "Making lyrics" : s.title)
                .setContentText((total > 1 ? Math.min(done + 1, total) + " of " + total + " · " : "") + stage)
                .setProgress(100, Math.max(0, percent), percent < 0)
                .addAction(new Notification.Action.Builder(null, "Stop", end).build());
        return b.build();
    }
}

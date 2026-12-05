package com.pocketbar.launcher;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Binder;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Plays a folder of songs in the background, with the usual Android media notification.
 * The launcher talks to it through the static instance; the notification buttons send intents.
 */
public class MusicService extends Service implements AudioManager.OnAudioFocusChangeListener {

    public static MusicService instance;
    public static Runnable onChange; // the launcher redraws its now-playing line

    private static final String CH = "music";
    private static final String ACT_TOGGLE = "toggle", ACT_NEXT = "next", ACT_PREV = "prev", ACT_STOP = "stop";

    private MediaPlayer mp;
    private MediaSession session;
    private AudioManager am;
    private AudioFocusRequest focusReq;
    private final List<File> queue = new ArrayList<>();
    private List<File> original = new ArrayList<>();
    private int index;
    public boolean shuffle, repeat = true, repeatOne;

    /** Repeat all → repeat one → off → repeat all. */
    public void cycleRepeat() {
        if (repeat && !repeatOne) repeatOne = true;
        else if (repeatOne) { repeatOne = false; repeat = false; }
        else repeat = true;
        changed();
    }

    public String repeatName() { return repeatOne ? "Repeat one" : repeat ? "Repeat all" : "Repeat off"; }
    /** When true the music ducks instead of pausing when a game takes the sound. */
    public static boolean keepPlayingOverGames;

    @Override public IBinder onBind(Intent i) { return new Binder(); }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (Compat.SDK >= 21) {   // lock-screen / headset media controls (Android 5.0+)
            session = new MediaSession(this, "PocketBar");
            session.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() { resume(); }
                @Override public void onPause() { pause(); }
                @Override public void onSkipToNext() { next(); }
                @Override public void onSkipToPrevious() { prev(); }
                @Override public void onStop() { stopAll(); }
            });
            session.setActive(true);
        }
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        String a = i != null ? i.getAction() : null;
        if (ACT_TOGGLE.equals(a)) toggle();
        else if (ACT_NEXT.equals(a)) next();
        else if (ACT_PREV.equals(a)) prev();
        else if (ACT_STOP.equals(a)) stopAll();
        return START_NOT_STICKY;
    }

    // ---- control ---------------------------------------------------------------------

    public void playList(List<File> files, int start) {
        original = new ArrayList<>(files);
        queue.clear(); queue.addAll(files);
        index = Math.max(0, Math.min(start, queue.size() - 1));
        if (shuffle) shuffleKeepingCurrent();
        playCurrent();
    }

    public void setShuffle(boolean s) {
        if (s == shuffle) return;
        shuffle = s;
        if (queue.isEmpty()) return;
        File cur = queue.get(index);
        if (s) shuffleKeepingCurrent();
        else { queue.clear(); queue.addAll(original); index = Math.max(0, queue.indexOf(cur)); }
        changed();
    }

    private void shuffleKeepingCurrent() {
        File cur = queue.remove(index);
        Collections.shuffle(queue);
        queue.add(0, cur); index = 0;
    }

    private void playCurrent() {
        if (queue.isEmpty()) return;
        logEnd(false);
        release();
        File f = queue.get(index);
        logFile = f; logStart = System.currentTimeMillis();
        mp = new MediaPlayer();
        if (Compat.SDK >= 21) mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
        else mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
        mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        try {
            mp.setDataSource(f.getAbsolutePath());
            mp.setOnPreparedListener(m -> { if (requestFocus()) m.start(); changed(); });
            mp.setOnCompletionListener(m -> { logEnd(true); onSongDone(); });
            mp.setOnErrorListener((m, w, x) -> { logFile = null; onSongDone(); return true; });
            mp.prepareAsync();
        } catch (Exception e) { logFile = null; onSongDone(); return; }
        if (session != null) session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title())
                .putString(MediaMetadata.METADATA_KEY_ALBUM, f.getParentFile() != null ? f.getParentFile().getName() : "")
                .build());
        changed();
    }

    private void onSongDone() {
        if (repeatOne && !queue.isEmpty()) { playCurrent(); }
        else if (index < queue.size() - 1) { index++; playCurrent(); }
        else if (repeat && !queue.isEmpty()) { index = 0; playCurrent(); }
        else { release(); changed(); }
    }

    public void toggle() { if (isPlaying()) pause(); else resume(); }

    public void pause() { if (mp != null && mp.isPlaying()) mp.pause(); changed(); }

    public void resume() {
        if (mp == null) { playCurrent(); return; }
        if (requestFocus()) mp.start();
        changed();
    }

    public void next() { if (queue.isEmpty()) return; index = (index + 1) % queue.size(); playCurrent(); }

    public void prev() {
        if (queue.isEmpty()) return;
        if (mp != null && mp.getCurrentPosition() > 3000) { mp.seekTo(0); return; }
        index = (index - 1 + queue.size()) % queue.size(); playCurrent();
    }

    public void stopAll() {
        logEnd(false);
        release(); queue.clear();
        abandonFocus();
        stopForeground(true);
        changed();
        stopSelf();
    }

    public boolean isPlaying() { try { return mp != null && mp.isPlaying(); } catch (IllegalStateException e) { return false; } }
    public int position() { try { return mp != null ? mp.getCurrentPosition() : 0; } catch (IllegalStateException e) { return 0; } }
    public int duration() { try { return mp != null ? mp.getDuration() : 0; } catch (IllegalStateException e) { return 0; } }
    public boolean hasQueue() { return !queue.isEmpty(); }
    public File current() { return queue.isEmpty() ? null : queue.get(index); }
    public int queueIndex() { return index; }
    public int queueSize() { return queue.size(); }
    public int sessionId() { try { return mp != null ? mp.getAudioSessionId() : 0; } catch (IllegalStateException e) { return 0; } }

    public String title() {
        if (queue.isEmpty()) return null;
        String n = queue.get(index).getName();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    // ---- listening history: what you finish and what you skip shapes the playlist mixes ----------

    private File logFile;
    private long logStart;

    private void logEnd(boolean completed) {
        File f = logFile;
        logFile = null;
        if (f == null) return;
        int dur = duration();
        long played = completed ? dur : position();
        if (dur <= 0 && !completed) return;   // never got going
        try { Hero.get(this).recordPlay(f, logStart, played, dur, completed); } catch (Exception ignored) { }
    }

    private void release() {
        if (mp != null) { try { mp.release(); } catch (Exception ignored) { } mp = null; }
    }

    // ---- audio focus: pause when a game or video takes the sound -----------------------

    @SuppressWarnings("deprecation")
    private boolean requestFocus() {
        if (Compat.SDK < 26)
            return am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                    || keepPlayingOverGames;
        focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(this).build();
        return am.requestAudioFocus(focusReq) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED || keepPlayingOverGames;
    }

    @SuppressWarnings("deprecation")
    private void abandonFocus() {
        if (Compat.SDK < 26) am.abandonAudioFocus(this);
        else if (focusReq != null) am.abandonAudioFocusRequest(focusReq);
    }

    private boolean pausedByFocus;

    @Override public void onAudioFocusChange(int change) {
        if (mp == null) return;
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            if (keepPlayingOverGames) { mp.setVolume(0.35f, 0.35f); return; }
            if (mp.isPlaying()) { mp.pause(); pausedByFocus = true; changed(); }
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            mp.setVolume(0.3f, 0.3f);
        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
            mp.setVolume(1f, 1f);
            if (pausedByFocus) { pausedByFocus = false; mp.start(); changed(); }
        }
    }

    // ---- notification -------------------------------------------------------------------

    private void changed() {
        boolean playing = isPlaying();
        if (session != null) session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_STOP)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        mp != null ? safePos() : 0, 1f).build());
        if (!queue.isEmpty()) {
            Notification.Builder nb = Compat.notification(this, CH, "Music")
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle(title())
                    .setContentText(playing ? "Playing" : "Paused")
                    .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                    .setDeleteIntent(pi(ACT_STOP))
                    .setOngoing(playing);
            int pp = playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play;
            if (Compat.SDK >= 23) {
                nb.addAction(new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_previous), "Previous", pi(ACT_PREV)).build())
                  .addAction(new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, pp), playing ? "Pause" : "Play", pi(ACT_TOGGLE)).build())
                  .addAction(new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_next), "Next", pi(ACT_NEXT)).build());
            } else {
                oldActions(nb, pp, playing);
            }
            if (session != null)
                nb.setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
            Notification n = nb.build();
            if (playing) startForeground(1, n);
            else { stopForeground(false); ((NotificationManager) getSystemService(android.content.Context.NOTIFICATION_SERVICE)).notify(1, n); }
        }
        if (onChange != null) onChange.run();
    }

    @SuppressWarnings("deprecation")
    private void oldActions(Notification.Builder nb, int pp, boolean playing) {   // Android 4.1 – 5.1
        nb.addAction(android.R.drawable.ic_media_previous, "Previous", pi(ACT_PREV))
          .addAction(pp, playing ? "Pause" : "Play", pi(ACT_TOGGLE))
          .addAction(android.R.drawable.ic_media_next, "Next", pi(ACT_NEXT));
    }

    private long safePos() { try { return mp.getCurrentPosition(); } catch (IllegalStateException e) { return 0; } }

    private PendingIntent pi(String action) {
        return PendingIntent.getService(this, action.hashCode(), new Intent(this, MusicService.class).setAction(action), PendingIntent.FLAG_IMMUTABLE);
    }

    @Override public void onDestroy() {
        logEnd(false);
        release(); abandonFocus(); if (session != null) session.release();
        if (instance == this) instance = null;
        if (onChange != null) onChange.run();
        super.onDestroy();
    }
}

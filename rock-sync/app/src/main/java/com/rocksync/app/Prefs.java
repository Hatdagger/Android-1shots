package com.rocksync.app;

import android.content.Context;
import android.content.SharedPreferences;

/** The app's settings. */
public class Prefs {
    /** Music formats offered: Rockbox plays all of them; MP3 works on every player. */
    public static final String[] MUSIC_FORMATS = {"mp3", "m4a", "opus"};
    public static final String[] MUSIC_FORMAT_NAMES = {"MP3 (works everywhere)", "M4A / AAC (smaller)", "Opus (smallest)"};

    /** Screen sizes for Rockbox video. First entry = pick automatically from the connected player. */
    public static final String[] SCREENS = {"auto", "320x240", "240x320", "220x176", "176x220", "176x132", "160x128", "128x128", "480x272", "640x480"};
    public static final String[] SCREEN_NAMES = {"Automatic (from your player)", "320×240 (iPod Video / Classic, most players)",
            "240×320 (Sansa Fuze+, FiiO M3K, portrait)", "220×176 (iPod Color, Sansa Fuze)", "176×220 (Sansa e200, portrait)",
            "176×132 (iPod Nano)", "160×128 (iriver H10 5GB)", "128×128 (iriver H100, small screens)", "480×272 (wide players)", "640×480 (big screens)"};

    private final SharedPreferences p;

    public Prefs(Context c) { p = c.getSharedPreferences("settings", Context.MODE_PRIVATE); }

    public String musicFormat() { return p.getString("musicFormat", "mp3"); }
    public void setMusicFormat(String v) { p.edit().putString("musicFormat", v).apply(); }

    /** True = convert videos to Rockbox's MPEG format; false = keep MP4. */
    public boolean rockboxVideo() { return p.getBoolean("rockboxVideo", true); }
    public void setRockboxVideo(boolean v) { p.edit().putBoolean("rockboxVideo", v).apply(); }

    public String screen() { return p.getString("screen", "auto"); }
    public void setScreen(String v) { p.edit().putString("screen", v).apply(); }

    /** Size of the last connected player's screen, used when the screen setting is automatic. */
    public String lastPlayerScreen() { return p.getString("lastPlayerScreen", "320x240"); }
    public void setLastPlayerScreen(String v) { p.edit().putString("lastPlayerScreen", v).apply(); }

    /** Rockbox name of the player to show themes for (the last one connected, or the one picked). */
    public String themeTarget() { return p.getString("themeTarget", "ipodvideo"); }
    public void setThemeTarget(String v) { if (!v.equals(themeTarget())) p.edit().putString("themeTarget", v).apply(); }

    /** The video size to convert to: {width, height}. */
    public int[] videoSize() {
        String s = screen();
        if ("auto".equals(s)) s = lastPlayerScreen();
        try {
            String[] wh = s.split("x");
            return new int[]{Integer.parseInt(wh[0]), Integer.parseInt(wh[1])};
        } catch (Exception e) {
            return new int[]{320, 240};
        }
    }

    public String musicFolder() { return clean(p.getString("musicFolder", "Music"), "Music"); }
    public void setMusicFolder(String v) { p.edit().putString("musicFolder", v).apply(); }
    public String videoFolder() { return clean(p.getString("videoFolder", "Videos"), "Videos"); }
    public void setVideoFolder(String v) { p.edit().putString("videoFolder", v).apply(); }

    /** Put each song in a folder named after its artist on the player. */
    public boolean artistFolders() { return p.getBoolean("artistFolders", true); }
    public void setArtistFolders(boolean v) { p.edit().putBoolean("artistFolders", v).apply(); }

    /** Keep the downloaded files on the phone after they've been sent. */
    public boolean keepCopies() { return p.getBoolean("keepCopies", false); }
    public void setKeepCopies(boolean v) { p.edit().putBoolean("keepCopies", v).apply(); }

    /** The folder on this phone or tablet that music and videos are saved into (its storage access address), or null. */
    public String exportTree() { return p.getString("exportTree", null); }
    public void setExportTree(String v) { p.edit().putString("exportTree", v).apply(); }

    /** Save every new download into that folder too. */
    public boolean autoExport() { return exportTree() != null && p.getBoolean("autoExport", false); }
    public void setAutoExport(boolean v) { p.edit().putBoolean("autoExport", v).apply(); }

    public long lastDownloaderUpdate() { return p.getLong("lastYtdlpUpdate", 0); }
    public void setLastDownloaderUpdate(long t) { p.edit().putLong("lastYtdlpUpdate", t).apply(); }

    private static String clean(String s, String def) {
        if (s == null) return def;
        s = s.trim().replace('\\', '/');
        while (s.startsWith("/")) s = s.substring(1);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s.isEmpty() ? def : s;
    }
}

package com.rocksync.app;

import org.json.JSONException;
import org.json.JSONObject;

/** One entry in the transfer queue: something to send to the player, or something to remove from it. */
public class Item {
    public static final String MUSIC = "music", VIDEO = "video", REMOVE = "remove";
    public static final String FROM_YOUTUBE = "yt", FROM_PHONE = "phone", FROM_PLAYER = "player";

    /** Waiting to be downloaded or converted. */
    public static final int WAITING = 0;
    /** Downloading or converting now (see {@link #stage}). */
    public static final int WORKING = 1;
    /** On the phone, ready to go to the player at the next sync. */
    public static final int READY = 2;
    /** Being copied to the player right now. */
    public static final int SENDING = 3;
    public static final int SENT = 4;
    public static final int FAILED = 5;

    public long id;
    public String kind = MUSIC;
    public String source = FROM_YOUTUBE;
    public String title = "";
    /** YouTube page address (YouTube items). */
    public String url;
    /** YouTube video id, for the thumbnail. */
    public String videoId;
    /** content:// address of a file picked on the phone. */
    public String uri;
    /** The finished file on the phone, ready to copy. */
    public String localPath;
    /** For removals: the file's document id on the player, and its path for display. */
    public String deviceDocId, devicePath;
    /** Artist folder on the player for music (from YouTube metadata). */
    public String artist;
    /** File extension of the finished file, e.g. "mp3". */
    public String ext = "";
    public long size;
    public int state = WAITING;
    /** 0-100 for the current stage. */
    public float progress;
    public String stage = "";
    public String error;
    /** True when the YouTube link is a whole playlist (split into its songs before downloading). */
    public boolean playlist;
    /** For songs from a playlist: the playlist's name (their folder on the player) and position in it. */
    public String album;
    public int track;
    /** Already saved into the folder on this device. */
    public boolean exported;

    public boolean isRemoval() { return REMOVE.equals(kind); }
    public boolean isVideo() { return VIDEO.equals(kind); }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id).put("kind", kind).put("source", source).put("title", title)
                    .put("url", url).put("videoId", videoId).put("uri", uri).put("localPath", localPath)
                    .put("deviceDocId", deviceDocId).put("devicePath", devicePath).put("artist", artist)
                    .put("ext", ext).put("size", size).put("state", state).put("error", error)
                    .put("playlist", playlist).put("album", album).put("track", track).put("exported", exported);
        } catch (JSONException ignored) { }
        return o;
    }

    public static Item fromJson(JSONObject o) {
        Item i = new Item();
        i.id = o.optLong("id");
        i.kind = o.optString("kind", MUSIC);
        i.source = o.optString("source", FROM_YOUTUBE);
        i.title = o.optString("title", "");
        i.url = str(o, "url");
        i.videoId = str(o, "videoId");
        i.uri = str(o, "uri");
        i.localPath = str(o, "localPath");
        i.deviceDocId = str(o, "deviceDocId");
        i.devicePath = str(o, "devicePath");
        i.artist = str(o, "artist");
        i.ext = o.optString("ext", "");
        i.size = o.optLong("size");
        i.state = o.optInt("state", WAITING);
        i.error = str(o, "error");
        i.playlist = o.optBoolean("playlist");
        i.album = str(o, "album");
        i.track = o.optInt("track");
        i.exported = o.optBoolean("exported");
        // Work that was cut off when the app closed starts again
        if (i.state == WORKING) i.state = WAITING;
        if (i.state == SENDING) i.state = READY;
        return i;
    }

    private static String str(JSONObject o, String k) {
        return o.isNull(k) ? null : o.optString(k, null);
    }
}

package com.rocksync.app;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Finds the plugged-in player (a Rockbox player in USB disk mode shows up as a USB drive) and reads and writes
 * its files through Android's storage access, which needs one "Allow access" tap per player.
 */
public class Device {
    public static final String AUTHORITY = "com.android.externalstorage.documents";

    /** What the radar found. */
    public static class Status {
        /** The player we can use (null when none). */
        public Player player;
        /** A USB drive is plugged in but the app may not use it yet. */
        public StorageVolume needsAccess;
        public String needsAccessName;
        /** Some removable drive (maybe just the SD card) is there that the app may not use. */
        public boolean otherDrives;
    }

    /** A connected player we have access to. */
    public static class Player {
        public Uri tree;
        /** Document id of the top folder, e.g. "1A2B-3C4D:". */
        public String rootId;
        public String uuid;
        public String name = "USB drive";
        public boolean rockbox;
        public String rockboxVersion;
        public String target;
        /** Screen size like "320x240" when we know the model. */
        public String screen;
        public long free = -1, capacity = -1;

        public String docId(String relPath) {
            if (relPath == null || relPath.isEmpty()) return rootId;
            return rootId.endsWith(":") ? rootId + relPath : rootId + "/" + relPath;
        }

        public Uri docUri(String docId) { return DocumentsContract.buildDocumentUriUsingTree(tree, docId); }

        /** Path shown to people, e.g. "Music/Daft Punk/Song.mp3". */
        public String pathOf(String docId) {
            if (docId.startsWith(rootId)) {
                String p = docId.substring(rootId.length());
                while (p.startsWith("/")) p = p.substring(1);
                return p;
            }
            int c = docId.indexOf(':');
            return c >= 0 ? docId.substring(c + 1) : docId;
        }
    }

    /** A file or folder on the player. */
    public static class Entry {
        public String docId, name, mime;
        public long size;
        public boolean isDir() { return Document.MIME_TYPE_DIR.equals(mime); }
    }

    /** Rockbox target name -> {friendly name, screen size}. */
    private static final Map<String, String[]> TARGETS = new HashMap<>();
    static {
        t("ipodvideo", "iPod Video", "320x240"); t("ipod6g", "iPod Classic", "320x240");
        t("ipodcolor", "iPod Color", "220x176"); t("ipodnano1g", "iPod Nano", "176x132");
        t("ipodnano2g", "iPod Nano 2G", "176x132"); t("ipodmini1g", "iPod Mini", "138x110");
        t("ipodmini2g", "iPod Mini 2G", "138x110"); t("ipod4g", "iPod 4G", "160x128");
        t("ipod3g", "iPod 3G", "160x128"); t("ipod1g2g", "iPod 1G/2G", "160x128");
        t("sansae200", "Sansa e200", "176x220"); t("sansae200v2", "Sansa e200 v2", "176x220");
        t("sansac200", "Sansa c200", "132x80"); t("sansac200v2", "Sansa c200 v2", "132x80");
        t("sansafuze", "Sansa Fuze", "220x176"); t("sansafuzev2", "Sansa Fuze v2", "220x176");
        t("sansafuzeplus", "Sansa Fuze+", "240x320"); t("sansaclip", "Sansa Clip", "128x64");
        t("sansaclipv2", "Sansa Clip v2", "128x64"); t("sansaclipplus", "Sansa Clip+", "128x64");
        t("sansaclipzip", "Sansa Clip Zip", "96x96"); t("sansam200v4", "Sansa m200", "128x64");
        t("iriverh10", "iriver H10 20GB", "160x128"); t("iriverh10_5gb", "iriver H10 5GB", "128x128");
        t("iriverh100", "iriver H100", "160x128"); t("iriverh120", "iriver H120", "160x128");
        t("iriverh300", "iriver H300", "220x176"); t("gigabeatfx", "Gigabeat F/X", "240x320");
        t("gigabeats", "Gigabeat S", "320x240"); t("cowond2", "Cowon D2", "320x240");
        t("iaudiox5", "iAudio X5", "160x128"); t("iaudiom5", "iAudio M5", "160x128");
        t("zenxfi2", "Zen X-Fi2", "240x400"); t("zenxfi3", "Zen X-Fi3", "128x128");
        t("fiiom3k", "FiiO M3K", "240x320"); t("erosqnative", "AIGO Eros Q / K", "320x240");
        t("shanlingq1", "Shanling Q1", "360x400"); t("xduoox3", "xDuoo X3", "128x64");
        t("xduoox3ii", "xDuoo X3 II", "320x240"); t("xduoox20", "xDuoo X20", "320x240");
        t("agptekrocker", "AGPTek Rocker", "128x160"); t("mrobe100", "m:robe 100", "160x128");
        t("ipodnano3g", "iPod Nano 3G", "320x240"); t("ipodnano4g", "iPod Nano 4G", "320x240");
        t("samsungypr0", "Samsung YP-R0", "240x320"); t("samsungypr1", "Samsung YP-R1", "240x400");
        t("vibe500", "Packard Bell Vibe 500", "160x128"); t("hifietmam3", "HiFi E.T. MA8", "320x240");
    }
    private static void t(String id, String name, String screen) { TARGETS.put(id, new String[]{name, screen}); }

    /** Looks for a plugged-in player. Safe to call often; does a few quick provider queries. */
    public static Status scan(Context c) { return scan(c, null); }

    /** Like {@link #scan(Context)}, but when onlyUuid is set, only that volume counts. */
    public static Status scan(Context c, String onlyUuid) {
        Status st = new Status();
        ContentResolver cr = c.getContentResolver();
        StorageManager sm = (StorageManager) c.getSystemService(Context.STORAGE_SERVICE);

        List<StorageVolume> removable = new ArrayList<>();
        try {
            for (StorageVolume v : sm.getStorageVolumes()) {
                if (v.isPrimary() || !v.isRemovable() || v.getUuid() == null) continue;
                if (!Environment.MEDIA_MOUNTED.equals(v.getState())) continue;
                if (onlyUuid != null && !onlyUuid.equalsIgnoreCase(v.getUuid())) continue;
                removable.add(v);
            }
        } catch (Exception ignored) { }

        // Drives we were already allowed to use and that answer right now. One with Rockbox on it wins; a drive we
        // can't recognise only counts when it isn't the device's own SD card and nothing else is plugged in.
        java.util.Set<String> allowed = new java.util.HashSet<>();
        Player other = null, unsure = null;
        String exportTree = new Prefs(c).exportTree();
        for (UriPermission perm : cr.getPersistedUriPermissions()) {
            Uri tree = perm.getUri();
            if (!AUTHORITY.equals(tree.getAuthority()) || !perm.isWritePermission()) continue;
            if (tree.toString().equals(exportTree)) continue;  // the folder for playing on this device is never the player
            String rootId;
            try { rootId = DocumentsContract.getTreeDocumentId(tree); } catch (Exception e) { continue; }
            if (rootId.startsWith("primary:") || rootId.startsWith("home:")) continue;
            String uuid = rootId.substring(0, Math.max(0, rootId.indexOf(':')));
            if (onlyUuid != null && !onlyUuid.equalsIgnoreCase(uuid)) continue;
            StorageVolume vol = null;
            for (StorageVolume v : removable) if (uuid.equalsIgnoreCase(v.getUuid())) vol = v;
            if (vol == null && !removable.isEmpty()) continue;  // some phones don't list USB drives; then just try it
            Player p = new Player();
            p.tree = tree;
            p.rootId = rootId;
            p.uuid = uuid;
            if (!exists(cr, p, rootId)) continue;
            allowed.add(uuid.toUpperCase(Locale.ROOT));
            if (vol != null) p.name = vol.getDescription(c);
            readInfo(cr, p);
            if (p.rockbox) {
                // Rockbox files can end up on the SD card by accident; that still doesn't make it the player
                if (vol != null && onlyUuid == null && isSdCard(c, vol)) {
                    if (!saysSdCard(c, vol) && unsure == null) unsure = p;
                    continue;
                }
                readSpace(cr, p);
                st.player = p;
                return st;
            }
            if (other == null && (vol == null || onlyUuid != null || !isSdCard(c, vol))) other = p;
        }

        int best = -1;
        for (StorageVolume v : removable) {
            if (allowed.contains(v.getUuid().toUpperCase(Locale.ROOT))) continue;
            st.otherDrives = true;
            if (isSdCard(c, v)) continue;
            String d = String.valueOf(v.getDescription(c)).toLowerCase(Locale.ROOT);
            int score = d.contains("ipod") || d.contains("apple") ? 2 : d.contains("usb") ? 1 : 0;
            if (score > best) {
                best = score;
                st.needsAccess = v;
                st.needsAccessName = v.getDescription(c);
            }
        }
        if (st.needsAccess == null && other == null) other = unsure;
        if (st.needsAccess == null && other != null) {
            readSpace(cr, other);
            st.player = other;
        }
        return st;
    }

    private static boolean saysSdCard(Context c, StorageVolume v) {
        String d = String.valueOf(v.getDescription(c)).toLowerCase(Locale.ROOT);
        return d.contains("sd card") || d.contains("sdcard");
    }

    /** Is this the phone's or tablet's own SD card, and not something plugged in over USB? */
    private static boolean isSdCard(Context c, StorageVolume v) {
        String d = String.valueOf(v.getDescription(c)).toLowerCase(Locale.ROOT);
        if (saysSdCard(c, v)) return true;
        if (d.contains("usb") || d.contains("ipod")) return false;
        // A card can carry its own name; it's still a card when no USB drive is plugged in
        try {
            android.hardware.usb.UsbManager um = (android.hardware.usb.UsbManager) c.getSystemService(Context.USB_SERVICE);
            if (um == null) return false;
            for (android.hardware.usb.UsbDevice u : um.getDeviceList().values())
                for (int i = 0; i < u.getInterfaceCount(); i++)
                    if (u.getInterface(i).getInterfaceClass() == android.hardware.usb.UsbConstants.USB_CLASS_MASS_STORAGE) return false;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Is this folder on a plugged-in drive (so on the player), and not on the phone or its SD card? */
    public static boolean onPluggedInDrive(Context c, Uri tree) {
        if (!AUTHORITY.equals(tree.getAuthority())) return false;
        String id = DocumentsContract.getTreeDocumentId(tree);
        if (id.startsWith("primary:") || id.startsWith("home:")) return false;
        String uuid = id.substring(0, Math.max(0, id.indexOf(':')));
        for (StorageVolume v : removableVolumes(c)) if (uuid.equalsIgnoreCase(v.getUuid())) return !isSdCard(c, v);
        return true;
    }

    /** Every player we know: {Rockbox name, friendly name, screen size}, sorted by friendly name. */
    public static List<String[]> models() {
        List<String[]> out = new ArrayList<>();
        for (Map.Entry<String, String[]> e : TARGETS.entrySet()) out.add(new String[]{e.getKey(), e.getValue()[0], e.getValue()[1]});
        java.util.Collections.sort(out, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return out;
    }

    public static String modelName(String target) {
        String[] t = TARGETS.get(target);
        return t == null ? target : t[0];
    }

    /** The "Allow access" screen for a drive (opens on its top folder on Android 10+). */
    public static Intent accessIntent(StorageVolume v) {
        Intent i;
        if (v != null && Build.VERSION.SDK_INT >= 29) {
            i = v.createOpenDocumentTreeIntent();
        } else {
            i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        return i;
    }

    static boolean exists(ContentResolver cr, Player p, String docId) {
        Cursor q = null;
        try {
            q = cr.query(p.docUri(docId), new String[]{Document.COLUMN_DOCUMENT_ID}, null, null, null);
            return q != null && q.moveToFirst();
        } catch (Exception e) {
            return false;
        } finally {
            if (q != null) q.close();
        }
    }

    private static void readInfo(ContentResolver cr, Player p) {
        Entry rb = child(cr, p, p.rootId, ".rockbox");
        p.rockbox = rb != null && rb.isDir();
        if (!p.rockbox) return;
        Entry info = child(cr, p, rb.docId, "rockbox-info.txt");
        if (info == null) return;
        try {
            InputStream in = cr.openInputStream(p.docUri(info.docId));
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                int c = line.indexOf(':');
                if (c < 0) continue;
                String k = line.substring(0, c).trim().toLowerCase(Locale.US), v = line.substring(c + 1).trim();
                if (k.equals("target")) p.target = v;
                else if (k.equals("version")) p.rockboxVersion = v;
            }
            r.close();
        } catch (Exception ignored) { }
        if (p.target != null) {
            String[] t = TARGETS.get(p.target.toLowerCase(Locale.US));
            if (t != null) { p.name = t[0]; p.screen = t[1]; }
            else p.name = p.target;
        }
    }

    private static void readSpace(ContentResolver cr, Player p) {
        Cursor q = null;
        try {
            q = cr.query(DocumentsContract.buildRootsUri(AUTHORITY), null, null, null, null);
            if (q == null) return;
            int id = q.getColumnIndex(Root.COLUMN_ROOT_ID), av = q.getColumnIndex(Root.COLUMN_AVAILABLE_BYTES);
            int cap = q.getColumnIndex("capacity_bytes");
            while (q.moveToNext()) {
                if (id < 0 || !p.uuid.equalsIgnoreCase(q.getString(id))) continue;
                if (av >= 0 && !q.isNull(av)) p.free = q.getLong(av);
                if (cap >= 0 && !q.isNull(cap)) p.capacity = q.getLong(cap);
            }
        } catch (Exception ignored) {
        } finally {
            if (q != null) q.close();
        }
    }

    /** Lists a folder on the player. */
    public static List<Entry> list(ContentResolver cr, Player p, String docId) {
        List<Entry> out = new ArrayList<>();
        Cursor q = null;
        try {
            Uri u = DocumentsContract.buildChildDocumentsUriUsingTree(p.tree, docId);
            q = cr.query(u, new String[]{Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
                    Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE}, null, null, null);
            while (q != null && q.moveToNext()) {
                Entry e = new Entry();
                e.docId = q.getString(0);
                e.name = q.getString(1);
                e.mime = q.getString(2);
                e.size = q.isNull(3) ? 0 : q.getLong(3);
                out.add(e);
            }
        } catch (Exception ignored) {
        } finally {
            if (q != null) q.close();
        }
        return out;
    }

    /** Finds a child by name (case-insensitive, like the player's FAT file system). */
    public static Entry child(ContentResolver cr, Player p, String parentId, String name) {
        for (Entry e : list(cr, p, parentId)) if (e.name != null && e.name.equalsIgnoreCase(name)) return e;
        return null;
    }

    /** Makes sure a folder path like "Music/Daft Punk" exists; returns its document id. */
    public static String ensureDir(ContentResolver cr, Player p, String relPath) throws Exception {
        String cur = p.rootId;
        if (relPath == null) return cur;
        for (String part : relPath.split("/")) {
            if (part.isEmpty()) continue;
            Entry e = child(cr, p, cur, part);
            if (e != null && e.isDir()) { cur = e.docId; continue; }
            Uri made = DocumentsContract.createDocument(cr, p.docUri(cur), Document.MIME_TYPE_DIR, part);
            if (made == null) throw new Exception("Couldn't make the folder " + part + " on the player");
            cur = DocumentsContract.getDocumentId(made);
        }
        return cur;
    }

    /** Every removable drive Android knows about right now, mounted or not. */
    public static List<StorageVolume> removableVolumes(Context c) {
        List<StorageVolume> out = new ArrayList<>();
        try {
            StorageManager sm = (StorageManager) c.getSystemService(Context.STORAGE_SERVICE);
            for (StorageVolume v : sm.getStorageVolumes()) if (!v.isPrimary() && v.isRemovable()) out.add(v);
        } catch (Exception ignored) { }
        return out;
    }

    /** The saved "Allow access" for the top folder of the drive with this id, or null. */
    public static Uri grantedTree(ContentResolver cr, String uuid) {
        for (UriPermission perm : cr.getPersistedUriPermissions()) {
            Uri tree = perm.getUri();
            if (!AUTHORITY.equals(tree.getAuthority()) || !perm.isWritePermission()) continue;
            String rootId;
            try { rootId = DocumentsContract.getTreeDocumentId(tree); } catch (Exception e) { continue; }
            if (rootId.equalsIgnoreCase(uuid + ":")) return tree;
        }
        return null;
    }

    /** Opens the drive behind an allowed top folder, or null when it doesn't answer. */
    public static Player open(Context c, Uri tree) {
        ContentResolver cr = c.getContentResolver();
        Player p = new Player();
        try { p.rootId = DocumentsContract.getTreeDocumentId(tree); } catch (Exception e) { return null; }
        p.tree = tree;
        p.uuid = p.rootId.substring(0, Math.max(0, p.rootId.indexOf(':')));
        if (!exists(cr, p, p.rootId)) return null;
        for (StorageVolume v : removableVolumes(c))
            if (p.uuid.equalsIgnoreCase(v.getUuid())) p.name = v.getDescription(c);
        readInfo(cr, p);
        readSpace(cr, p);
        return p;
    }

    /** UUIDs of the removable drives mounted right now. */
    public static java.util.Set<String> mountedUuids(Context c) {
        java.util.Set<String> out = new java.util.HashSet<>();
        try {
            StorageManager sm = (StorageManager) c.getSystemService(Context.STORAGE_SERVICE);
            for (StorageVolume v : sm.getStorageVolumes())
                if (!v.isPrimary() && v.isRemovable() && v.getUuid() != null && Environment.MEDIA_MOUNTED.equals(v.getState()))
                    out.add(v.getUuid().toUpperCase(Locale.ROOT));
        } catch (Exception ignored) { }
        return out;
    }

    public static boolean delete(ContentResolver cr, Player p, String docId) {
        try {
            return DocumentsContract.deleteDocument(cr, p.docUri(docId));
        } catch (Exception e) {
            return false;
        }
    }

    /** Characters FAT (the player's file system) doesn't allow in names. */
    public static String safeName(String s) {
        if (s == null) return "Unknown";
        s = s.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1F]", "_").trim();
        while (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        if (s.length() > 120) s = s.substring(0, 120).trim();
        return s.isEmpty() ? "Unknown" : s;
    }
}

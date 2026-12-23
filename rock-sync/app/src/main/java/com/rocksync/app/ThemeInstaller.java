package com.rocksync.app;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Gets themes from themes.rockbox.org and puts them on the player. */
class ThemeInstaller {
    /** True while a theme is being copied; syncing waits for it. */
    static volatile boolean busy;

    static List<ThemeLogic.Theme> list(String target, String version) throws IOException {
        return ThemeLogic.parseList(new String(RockboxInstaller.get(ThemeLogic.listUrl(target, version), 8 << 20, null), "UTF-8"));
    }

    /** Downloads, copies and switches on a theme. Returns a note for the person, or null when all went well. */
    static String install(Context c, Device.Player player, ThemeLogic.Theme t, RockboxInstaller.Progress p) throws IOException {
        ContentResolver cr = c.getContentResolver();
        if (!player.rockbox) throw new IOException("Rockbox isn't on " + player.name + " yet");
        String url = ThemeLogic.fileUrl(t.archive);
        if (url == null) throw new IOException("This theme's download address looks wrong");
        File dir = new File(c.getCacheDir(), "themes");
        dir.mkdirs();
        File zip = new File(dir, "theme.zip"), fonts = new File(dir, "fonts.zip");
        try {
            RockboxInstaller.download(url, zip, "Downloading the theme", p);
            ThemeLogic.Package pack = ThemeLogic.inspect(zip, t.name);
            if (pack.files == 0) throw new IOException("This download has no theme files in it");
            if (player.free >= 0 && pack.unpackedSize + (4 << 20) > player.free)
                throw new IOException("Not enough free space on the player");

            RockboxInstaller.Unpacker u = new RockboxInstaller.Unpacker(cr, player);
            u.unpack(zip, "Copying to the player", p, ThemeLogic::allowed);

            String note = null;
            Set<String> need = lower(pack.missingFonts);
            Device.Entry rb = Device.child(cr, player, player.rootId, ".rockbox");
            if (rb == null) throw new IOException("The player stopped answering");
            Device.Entry fd = Device.child(cr, player, rb.docId, "fonts");
            if (fd != null && !need.isEmpty())
                for (Device.Entry e : Device.list(cr, player, fd.docId))
                    if (e.name != null) need.remove(e.name.toLowerCase(Locale.ROOT));
            if (!need.isEmpty()) {
                try {
                    String target = player.target == null ? "ipodvideo" : player.target.toLowerCase(Locale.ROOT);
                    RockboxInstaller.download(RockboxInstaller.find(target).fontsUrl, fonts, "Getting the theme's fonts", p);
                    int got = u.unpack(fonts, "Copying fonts", p, path -> {
                        String low = path.toLowerCase(Locale.ROOT);
                        return low.startsWith(".rockbox/fonts/") && need.contains(low.substring(low.lastIndexOf('/') + 1));
                    });
                    if (got < need.size()) note = "It uses a font Rockbox doesn't come with, so some text may look different.";
                } catch (IOException e) {
                    note = "Its fonts didn't download, so some text may look different.";
                }
            }

            if (pack.cfgPath == null)
                return "This theme has no settings file, so pick its screens on the player under Settings › Theme Settings.";
            p.update("Switching it on", -1);
            apply(cr, player, rb.docId, pack.cfgText);
            return note;
        } finally {
            zip.delete();
            fonts.delete();
        }
    }

    private static Set<String> lower(Set<String> in) {
        Set<String> out = new HashSet<>();
        for (String s : in) out.add(s.toLowerCase(Locale.ROOT));
        return out;
    }

    /**
     * Writes the new settings to config.cfg.new. Rockbox saves its own settings the same way: at the next start it
     * keeps the old config.cfg as config.cfg.old and takes the new file, so the current settings are never at risk.
     */
    private static void apply(ContentResolver cr, Device.Player p, String rockboxDir, String theme) throws IOException {
        Device.Entry cfg = null, pending = null;
        for (Device.Entry e : Device.list(cr, p, rockboxDir)) {
            if ("config.cfg".equalsIgnoreCase(e.name)) cfg = e;
            else if ("config.cfg.new".equalsIgnoreCase(e.name)) pending = e;
        }
        Device.Entry from = pending != null && pending.size > 0 ? pending : cfg;
        String current = "";
        if (from != null) {
            try (InputStream in = cr.openInputStream(p.docUri(from.docId))) {
                if (in == null) throw new IOException("Couldn't read the player's settings");
                current = ThemeLogic.readText(in);
            }
        }
        byte[] data = ThemeLogic.merge(current, theme).getBytes("UTF-8");
        if (pending != null && !Device.delete(cr, p, pending.docId)) throw new IOException("Couldn't update the player's settings");
        Uri made;
        try { made = DocumentsContract.createDocument(cr, p.docUri(rockboxDir), "application/octet-stream", "config.cfg.new"); }
        catch (Exception e) { made = null; }
        if (made == null) throw new IOException("Couldn't update the player's settings");
        String id = DocumentsContract.getDocumentId(made);
        boolean ok = false;
        try {
            if (!id.toLowerCase(Locale.ROOT).endsWith("/config.cfg.new"))
                throw new IOException("Android wouldn't save the settings under their own name");
            try (OutputStream out = cr.openOutputStream(made, "w")) {
                if (out == null) throw new IOException("Couldn't update the player's settings");
                out.write(data);
            }
            ok = true;
        } finally {
            if (!ok) Device.delete(cr, p, id);   // a half-written file would become the settings at the next start
        }
    }
}

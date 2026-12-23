package com.rocksync.app;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** The parts of theme handling that don't need Android: reading the theme list, theme zips and Rockbox settings. */
class ThemeLogic {
    static final String SITE = "https://themes.rockbox.org/";

    /** One theme on themes.rockbox.org. */
    static class Theme {
        String id = "", name = "", author = "", version = "", about = "", image = "", menuImage = "", archive = "";
        long size;
    }

    /** Folders inside .rockbox a theme may write to. Rockbox itself, its plugins and settings are off limits. */
    private static final Set<String> FOLDERS = new HashSet<>(Arrays.asList("wps", "themes", "backdrops", "icons", "fonts"));

    /** Settings Rockbox resets when it loads a theme (F_THEMESETTING in its settings list). */
    private static final Set<String> THEME_KEYS = new HashSet<>(Arrays.asList("selector type", "statusbar", "remote statusbar",
            "scrollbar", "scrollbar width", "list padding", "list separator height", "list separator color", "volume display",
            "battery display", "show icons", "foreground color", "background color", "line selector start color",
            "line selector end color", "line selector text color", "fms", "rfms", "wrs", "rwrs", "font", "remote font", "wps",
            "sbs", "rwps", "rsbs", "backdrop", "iconset", "viewers iconset", "remote iconset", "remote viewers iconset",
            "filetype colours", "ui viewport", "remote ui viewport"));

    // ------------------------------------------------------------------ the list

    /** The address Rockbox Utility uses to list the themes for a player. */
    static String listUrl(String target, String rockboxVersion) {
        String release = "", revision = "";
        String v = rockboxVersion == null ? "" : rockboxVersion.trim();
        if (v.isEmpty()) release = "4.0";
        else if (v.matches("\\d+\\.\\d+(\\.\\d+)?")) release = v;
        else revision = v.split("-")[0].replaceAll("[^A-Za-z0-9]", "");
        return SITE + "rbutilqt.php?target=" + target.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "")
                + "&release=" + release + "&revision=" + revision + "&rbutilver=1.5.1";
    }

    /** Reads the site's answer. Throws with the site's own words when it reports an error. */
    static List<Theme> parseList(String text) throws IOException {
        Map<String, Map<String, String>> sections = new LinkedHashMap<>();
        Map<String, String> cur = null;
        int at = 0, end = text.length();
        while (at < end) {
            int nl = text.indexOf('\n', at);
            if (nl < 0) nl = end;
            String line = text.substring(at, nl).trim();
            int start = at;
            at = nl + 1;
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue;
            if (line.startsWith("[") && line.endsWith("]")) {
                String id = line.substring(1, line.length() - 1).trim();
                cur = sections.get(id);
                if (cur == null) { cur = new LinkedHashMap<>(); sections.put(id, cur); }
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0 || cur == null) continue;
            String key = line.substring(0, eq).trim().toLowerCase(Locale.ROOT), value = line.substring(eq + 1).trim();
            if (value.startsWith("\"")) {
                // a quoted value runs to its closing quote at the end of a line; descriptions often span several lines
                int open = text.indexOf('"', start), close = open + 1;
                while (true) {
                    close = text.indexOf('"', close);
                    if (close < 0) { close = end; break; }
                    int stop = text.indexOf('\n', close);
                    if (text.substring(close + 1, stop < 0 ? end : stop).trim().isEmpty()) break;
                    close++;
                }
                value = text.substring(open + 1, close);
                int stop = text.indexOf('\n', close);
                at = stop < 0 ? end : stop + 1;
            }
            cur.put(key, clean(value));
        }
        Map<String, String> err = sections.get("error");
        if (err == null || err.get("code") == null) throw new IOException("The theme site's answer couldn't be read");
        if (!"0".equals(err.get("code"))) {
            String d = err.get("description");
            throw new IOException("The theme site says: " + (d == null || d.isEmpty() ? "error " + err.get("code") : d));
        }
        List<Theme> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> s : sections.entrySet()) {
            Map<String, String> m = s.getValue();
            Theme t = new Theme();
            t.id = s.getKey();
            t.name = get(m, "name");
            t.archive = get(m, "archive");
            if (t.name.isEmpty() || t.archive.isEmpty()) continue;
            t.author = get(m, "author");
            t.version = get(m, "version");
            t.about = get(m, "about");
            t.image = get(m, "image");
            t.menuImage = get(m, "image2");
            try { t.size = Long.parseLong(get(m, "size")); } catch (NumberFormatException ignored) { }
            out.add(t);
        }
        return out;
    }

    private static String get(Map<String, String> m, String k) { String v = m.get(k); return v == null ? "" : v; }

    /** Undoes escaping and the HTML the site leaves in names. */
    static String clean(String v) {
        v = v.replace("\r", "").replace("\\\"", "\"").replace("\\'", "'");
        v = v.replaceAll("(?i)<br\\s*/?>", "\n");
        v = v.replace("&quot;", "\"").replace("&#039;", "'").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&nbsp;", " ").replace("&amp;", "&");
        return v.trim();
    }

    /** Full address of a file named in the list, or null when it isn't on the theme site. */
    static String fileUrl(String path) {
        if (path == null || path.isEmpty()) return null;
        if (path.startsWith("http://themes.rockbox.org/")) path = path.substring("http://themes.rockbox.org/".length());
        if (path.startsWith(SITE)) path = path.substring(SITE.length());
        if (path.contains("://") || path.startsWith("//")) return null;
        while (path.startsWith("/") || path.startsWith("./")) path = path.substring(path.startsWith("/") ? 1 : 2);
        return SITE + path.replace(" ", "%20");
    }

    // ------------------------------------------------------------------ the zip

    /** What a theme zip holds. */
    static class Package {
        /** Zip path of the settings file that switches the theme on, e.g. ".rockbox/themes/iPod.cfg". */
        String cfgPath;
        String cfgText = "";
        /** Fonts the theme uses (file names) that aren't in the zip. */
        final Set<String> missingFonts = new LinkedHashSet<>();
        long unpackedSize;
        int files;
    }

    /** True for files that belong to a theme and may go on the player. */
    static boolean allowed(String path) {
        String[] p = path.toLowerCase(Locale.ROOT).split("/");
        if (p.length < 3 || !p[0].equals(".rockbox") || !FOLDERS.contains(p[1])) return false;
        for (String s : p) if (s.isEmpty() || s.equals("..") || s.equals(".")) return false;
        String f = p[p.length - 1];
        return !f.equals("thumbs.db") && !f.equals(".ds_store") && !f.startsWith("._");
    }

    static Package inspect(File zip, String themeName) throws IOException {
        Package out = new Package();
        Set<String> fonts = new HashSet<>();
        Set<String> used = new LinkedHashSet<>();
        String want = squash(themeName);
        int best = -1;
        try (ZipFile z = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String path = e.getName().replace('\\', '/');
                while (path.startsWith("/")) path = path.substring(1);
                if (e.isDirectory() || !allowed(path)) continue;
                out.files++;
                out.unpackedSize += Math.max(0, e.getSize());
                String low = path.toLowerCase(Locale.ROOT), file = low.substring(low.lastIndexOf('/') + 1);
                if (low.startsWith(".rockbox/fonts/")) fonts.add(file);
                if (low.startsWith(".rockbox/themes/") && low.endsWith(".cfg")) {
                    String base = squash(file.substring(0, file.length() - 4));
                    int score = base.equals(want) ? 2 : base.contains(want) || want.contains(base) ? 1 : 0;
                    if (score > best) { best = score; out.cfgPath = path; out.cfgText = read(z, e); }
                }
                if (low.matches("\\.rockbox/wps/[^/]+\\.(wps|sbs|fms|rwps|rsbs|rfms)")) {
                    Matcher m = Pattern.compile("%Fl[(|]\\s*\\d+\\s*[,|]\\s*([^,)|\\r\\n]+?)\\s*[,)|]").matcher(read(z, e));
                    while (m.find()) used.add(m.group(1));
                }
            }
        }
        for (String[] kv : lines(out.cfgText)) if (kv[0].equals("font") || kv[0].equals("remote font")) used.add(kv[1]);
        for (String f : used) {
            f = f.replace('\\', '/');
            String name = f.substring(f.lastIndexOf('/') + 1).trim();
            if (name.isEmpty() || name.equals("-")) continue;
            if (!name.toLowerCase(Locale.ROOT).endsWith(".fnt")) name += ".fnt";
            if (!fonts.contains(name.toLowerCase(Locale.ROOT))) out.missingFonts.add(name);
        }
        return out;
    }

    private static String squash(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""); }

    private static String read(ZipFile z, ZipEntry e) throws IOException {
        try (InputStream in = z.getInputStream(e)) { return readText(in); }
    }

    /** Reads a small text file (settings and skins are a few KB; anything past 1 MB is refused). */
    static String readText(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            b.write(buf, 0, n);
            if (b.size() > 1 << 20) throw new IOException("A settings file is far too big");
        }
        String s = b.toString("UTF-8");
        return s.startsWith("\uFEFF") ? s.substring(1) : s;
    }

    // ------------------------------------------------------------------ switching it on

    /** "name: value" lines, names in lower case. */
    private static List<String[]> lines(String cfg) {
        List<String[]> out = new ArrayList<>();
        for (String raw : cfg.split("\r\n|\r|\n")) {
            String l = raw.trim();
            int c = l.indexOf(':');
            if (l.startsWith("#") || c <= 0) continue;
            out.add(new String[]{l.substring(0, c).trim().toLowerCase(Locale.ROOT), l.substring(c + 1).trim()});
        }
        return out;
    }

    /**
     * The player's settings with this theme switched on: what Rockbox does when you pick a theme file. Old look
     * settings are dropped (so they fall back to defaults) and the theme's are added; everything else stays.
     */
    static String merge(String current, String theme) {
        Map<String, String> add = new LinkedHashMap<>();
        // Rockbox empties these when a theme doesn't mention them, instead of using their defaults
        add.put("backdrop", "-");
        for (String[] kv : lines(theme)) if (!kv[0].equals("volume")) add.put(kv[0], kv[1]);
        StringBuilder sb = new StringBuilder("# .cfg file created by RockSync\r\n\r\n");
        for (String raw : current.split("\r\n|\r|\n")) {
            String l = raw.trim();
            if (l.isEmpty() || l.startsWith("#")) continue;
            int c = l.indexOf(':');
            String k = c <= 0 ? "" : l.substring(0, c).trim().toLowerCase(Locale.ROOT);
            if (THEME_KEYS.contains(k) || add.containsKey(k)) continue;
            sb.append(l).append("\r\n");
        }
        for (Map.Entry<String, String> e : add.entrySet()) sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        return sb.toString();
    }
}

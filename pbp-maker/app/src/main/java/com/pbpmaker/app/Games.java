package com.pbpmaker.app;

import android.content.ContentResolver;
import android.net.Uri;

import com.pbpmaker.core.Disc;
import com.pbpmaker.core.FileAccess;
import com.pbpmaker.core.GameId;
import com.pbpmaker.core.Source;
import com.pbpmaker.core.Text;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds PS1 games in a folder tree and groups multi-disc games. */
final class Games {
    private Games() {}

    static final class Game {
        String title;
        final List<String> discFiles = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        FileAccess files;
        List<Saf.Entry> entries;
        String folderName;
        Saf.Entry image;           // a cover picture found next to the game
        Uri customIcon;            // a picture the user picked
        boolean noIcon;
        String status = "";
        int state;                 // 0 ready, 1 working, 2 done, 3 failed
        boolean idsMissing() {
            for (String id : ids) if (!GameId.valid(id)) return true;
            return false;
        }
    }

    private static final Pattern CUE_FILE = Pattern.compile("(?im)^\\s*FILE\\s+\"?([^\"\\r\\n]+?)\"?\\s+(BINARY|MOTOROLA|WAVE|MP3|AIFF)\\s*$");

    static List<Game> scan(ContentResolver cr, Uri tree, Callback cb) {
        List<Game> games = new ArrayList<>();
        walk(cr, tree, Saf.rootDocId(tree), "", 0, games, cb);
        Collections.sort(games, (a, b) -> a.title.compareToIgnoreCase(b.title));
        return games;
    }

    interface Callback { void folder(String name); }

    private static void walk(ContentResolver cr, Uri tree, String docId, String name, int depth,
                             List<Game> games, Callback cb) {
        if (cb != null) cb.folder(name);
        List<Saf.Entry> entries = Saf.list(cr, tree, docId);
        games.addAll(inFolder(cr, tree, entries, name));
        if (depth >= 3) return;
        for (Saf.Entry e : entries) {
            if (!e.isDir()) continue;
            String n = e.name;
            if (n.startsWith(".") || n.equalsIgnoreCase("Android") || n.equalsIgnoreCase("PSP")) continue;
            walk(cr, tree, e.docId, n, depth + 1, games, cb);
        }
    }

    private static String ext(String n) {
        int d = n.lastIndexOf('.');
        return d < 0 ? "" : n.substring(d + 1).toLowerCase(Locale.ROOT);
    }

    private static String base(String n) {
        int d = n.lastIndexOf('.');
        return d < 0 ? n : n.substring(0, d);
    }

    static List<Game> inFolder(ContentResolver cr, Uri tree, List<Saf.Entry> entries, String folderName) {
        FileAccess fa = Saf.access(cr, tree, entries);
        Set<String> used = new HashSet<>();
        List<List<String>> groups = new ArrayList<>();

        // .m3u playlists: one game, discs in the listed order
        for (Saf.Entry e : entries) {
            if (e.isDir() || !ext(e.name).equals("m3u")) continue;
            List<String> discs = new ArrayList<>();
            for (String line : readText(fa, e.name).split("\r\n|\r|\n")) {
                String l = line.trim();
                if (l.isEmpty() || l.startsWith("#")) continue;
                String real = fa.find(l);
                if (real != null && isDiscFile(real)) discs.add(real);
            }
            if (discs.isEmpty()) continue;
            for (String d : discs) markUsed(fa, d, used);
            used.add(e.name);
            groups.add(discs);
        }

        // cue sheets, then lone images
        List<String> singles = new ArrayList<>();
        for (Saf.Entry e : entries) {
            if (e.isDir() || used.contains(e.name) || !ext(e.name).equals("cue")) continue;
            markUsed(fa, e.name, used);
            singles.add(e.name);
        }
        for (Saf.Entry e : entries) {
            if (e.isDir() || used.contains(e.name)) continue;
            String x = ext(e.name);
            if ((x.equals("bin") || x.equals("img") || x.equals("iso")) && e.size >= 1024 * 1024) singles.add(e.name);
        }

        // group "(Disc 1)", "(Disc 2)"... of the same game
        Map<String, List<String>> byKey = new LinkedHashMap<>();
        for (String s : singles) {
            String key = Text.discNumber(s) > 0 ? Text.groupKey(s) : "\u0000" + s;
            List<String> l = byKey.get(key);
            if (l == null) byKey.put(key, l = new ArrayList<>());
            l.add(s);
        }
        for (List<String> l : byKey.values()) {
            Collections.sort(l, (a, b) -> Text.discNumber(a) - Text.discNumber(b));
            for (int i = 0; i < l.size(); i += 5) groups.add(new ArrayList<>(l.subList(i, Math.min(l.size(), i + 5))));
        }

        List<Game> out = new ArrayList<>();
        for (List<String> g : groups) {
            Game game = new Game();
            game.files = fa;
            game.entries = entries;
            game.folderName = folderName;
            game.discFiles.addAll(g);
            game.title = Text.titleFromName(g.get(0));
            for (String f : g) game.ids.add(GameId.fromName(f));
            out.add(game);
        }
        for (Game game : out) game.image = findImage(entries, game, out.size() == 1);
        return out;
    }

    private static boolean isDiscFile(String n) {
        String x = ext(n);
        return x.equals("cue") || x.equals("bin") || x.equals("img") || x.equals("iso");
    }

    private static void markUsed(FileAccess fa, String name, Set<String> used) {
        used.add(name);
        if (!ext(name).equals("cue")) return;
        Matcher m = CUE_FILE.matcher(readText(fa, name));
        boolean any = false;
        while (m.find()) {
            String real = fa.find(m.group(1).trim());
            if (real != null) { used.add(real); any = true; }
        }
        if (!any) {
            for (String x : new String[]{".bin", ".img", ".iso"}) {
                String real = fa.find(base(name) + x);
                if (real != null) used.add(real);
            }
        }
    }

    private static String readText(FileAccess fa, String name) {
        try (Source s = fa.open(name)) {
            byte[] b = new byte[(int) Math.min(s.size(), 64 * 1024)];
            s.read(0, b, 0, b.length);
            return new String(b, StandardCharsets.ISO_8859_1);
        } catch (Exception e) {
            return "";
        }
    }

    private static Saf.Entry findImage(List<Saf.Entry> entries, Game game, boolean onlyGame) {
        Set<String> names = new HashSet<>();
        for (String f : game.discFiles) names.add(base(f).toLowerCase(Locale.ROOT));
        names.add(game.title.toLowerCase(Locale.ROOT));
        Saf.Entry generic = null;
        for (Saf.Entry e : entries) {
            String x = ext(e.name);
            if (e.isDir() || !(x.equals("png") || x.equals("jpg") || x.equals("jpeg") || x.equals("webp"))) continue;
            String b = base(e.name).toLowerCase(Locale.ROOT);
            if (names.contains(b)) return e;
            if (onlyGame && (b.equals("cover") || b.equals("folder") || b.equals("icon0") || b.equals("boxart") || b.equals("front")))
                generic = e;
        }
        return generic;
    }

    /** Reads game IDs from the discs themselves (fills in what file names didn't give). */
    static void readIds(Game game) {
        for (int i = 0; i < game.discFiles.size(); i++) {
            try (Disc d = Disc.open(game.files, game.discFiles.get(i))) {
                String id = GameId.read(d.data);
                if (id != null) game.ids.set(i, id);
            } catch (Exception ignored) {
            }
        }
    }
}

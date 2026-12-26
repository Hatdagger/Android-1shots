package com.lrcmaker.app;

/** Tidies song names so they can be looked up. */
public class Names {
    private static final String JUNK = "(?i)official|lyrics?|audio|video|visuali[sz]er|hd|hq|4k|mv|m/v|remaster(ed)?|explicit|clean|full song|with lyrics|"
            + "karaoke|spotdown|spotifydown|y2mate|\\d{3}\\s?kbps|copyright free|music video|out now|free download|color coded|legendado|sub espa.ol|prod\\.?";

    /** "03 - Artist - Title (Official Video)" gives {Artist, Title}. The artist is empty when there isn't one. */
    public static String[] split(String name) {
        String s = name.replace('_', ' ').replaceAll("\\s+", " ").trim();
        s = s.replaceFirst("^\\d{1,3}\\s*[.\\-)]\\s+", "").replaceFirst("^0\\d\\s+", "");
        String[] p = s.split("\\s+[-–—]\\s+", 2);
        if (p.length == 2 && !p[0].trim().isEmpty() && !title(p[1]).isEmpty())
            return new String[]{p[0].trim(), title(p[1].replaceFirst("^\\d{1,3}\\s*[-–—]\\s+", ""))};
        return new String[]{"", title(s)};
    }

    /** The title without "(Official Video)", "[HD]", "feat. Someone" and so on. */
    public static String title(String t) {
        String s = t.trim();
        StringBuffer b = new StringBuffer();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\s*[(\\[]([^()\\[\\]]*)[)\\]]").matcher(s);
        while (m.find()) {
            String in = m.group(1).trim();
            boolean junk = java.util.regex.Pattern.compile("\\b(" + JUNK + ")\\b").matcher(in).find() || in.matches("(?i)(feat|ft|with)\\b.*");
            m.appendReplacement(b, junk ? "" : java.util.regex.Matcher.quoteReplacement(m.group()));
        }
        m.appendTail(b);
        String r = b.toString().replaceAll("(?i)\\s+(feat|ft)\\.?\\s.*$", "")
                .replaceAll("(?i)\\s*[-|]\\s*(" + JUNK + "|\\d{4} remaster(ed)?|remaster(ed)? \\d{4})(\\s+(" + JUNK + "))*\\s*$", "").replaceAll("\\s+", " ").trim();
        return r.isEmpty() ? s : r;
    }

    /** The first of several artists. */
    public static String artist(String a) {
        String s = a.replaceAll("(?i)\\s*-\\s*topic$", "").replaceAll("(?i)vevo$", "");
        s = s.split("(?i)\\s*(;|/|,|\\bfeat\\b|\\bft\\b|\\bfeaturing\\b)\\s*", 2)[0].trim();
        return s.isEmpty() ? a.trim() : s;
    }

    /** How alike two names are, 0 to 1, ignoring case, accents and punctuation. */
    public static float alike(String a, String b) {
        StringBuilder x = new StringBuilder(), y = new StringBuilder();
        for (String t : Aligner.tokens(a)) x.append(t);
        for (String t : Aligner.tokens(b)) y.append(t);
        if (x.length() == 0 || y.length() == 0) return 0;
        return Aligner.similarity(x.toString(), y.toString());
    }
}

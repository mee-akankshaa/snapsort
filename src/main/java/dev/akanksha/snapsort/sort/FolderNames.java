package dev.akanksha.snapsort.sort;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Folder-name rules shared with the browser (must match the JS rule in
 * static/js/fsops.js exactly). Order: forbidden chars and ASCII control chars
 * become spaces, ASCII whitespace collapses, edges lose spaces and dots, the
 * result is cut to 40 code points (never splitting a surrogate pair), edges are
 * stripped again, then Title Case. Empty results become {@link #OTHER}; Windows
 * reserved device names get " Files" appended. Only ASCII classes are used so
 * Java and JS agree.
 */
public final class FolderNames {

    public static final String OTHER = "Other";
    static final int MAX_LENGTH = 40;

    private static final String FORBIDDEN_OR_CONTROL = "[/\\\\:*?\"<>|\\x00-\\x1F\\x7F]";
    private static final String ASCII_WS = "[ \\t\\n\\r\\f\\x0B]+";
    private static final Pattern RESERVED = Pattern.compile("^(con|prn|aux|nul|com[1-9]|lpt[1-9])$");

    private FolderNames() {
    }

    /** Forbidden/control chars become spaces, whitespace collapses, trimmed. No casing, length or Other rules. */
    public static String sanitize(String raw) {
        return raw == null ? "" : trimEdges(raw.replaceAll(FORBIDDEN_OR_CONTROL, " ").replaceAll(ASCII_WS, " "), false);
    }

    public static String clean(String raw) {
        if (raw == null) {
            return OTHER;
        }
        String s = trimEdges(sanitize(raw), true);
        if (s.codePointCount(0, s.length()) > MAX_LENGTH) {
            s = trimEdges(s.substring(0, s.offsetByCodePoints(0, MAX_LENGTH)), true);
        }
        if (s.isEmpty()) {
            return OTHER;
        }
        s = titleCase(s);
        // Windows reserves CON, CON.txt, ...: the part before the first dot decides.
        int dot = s.indexOf('.');
        String stem = (dot < 0 ? s : s.substring(0, dot)).replaceAll(" +$", "");
        if (RESERVED.matcher(stem.toLowerCase(Locale.ROOT)).matches()) {
            s = s + " Files";
        }
        return s;
    }

    /** Strips leading/trailing spaces (and dots when asked), repeating until stable. */
    private static String trimEdges(String s, boolean dots) {
        int start = 0;
        int end = s.length();
        while (start < end && isEdge(s.charAt(start), dots)) {
            start++;
        }
        while (end > start && isEdge(s.charAt(end - 1), dots)) {
            end--;
        }
        return s.substring(start, end);
    }

    private static boolean isEdge(char c, boolean dots) {
        return c == ' ' || (dots && c == '.');
    }

    /**
     * Cleans every entry, drops {@link #OTHER}, drops case-insensitive duplicates
     * (keeping the first occurrence) and preserves order.
     */
    public static List<String> cleanAll(List<String> raw) {
        List<String> result = new ArrayList<>();
        if (raw == null) {
            return result;
        }
        Set<String> seen = new HashSet<>();
        for (String item : raw) {
            String name = clean(item);
            if (OTHER.equals(name)) {
                continue;
            }
            if (seen.add(name.toLowerCase(Locale.ROOT))) {
                result.add(name);
            }
        }
        return result;
    }

    private static String titleCase(String s) {
        String[] words = s.split(" ");
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < words.length; i++) {
            if (i > 0) {
                out.append(' ');
            }
            String w = words[i];
            int first = w.offsetByCodePoints(0, 1);
            out.append(w.substring(0, first).toUpperCase(Locale.ROOT))
                    .append(w.substring(first).toLowerCase(Locale.ROOT));
        }
        return out.toString();
    }
}

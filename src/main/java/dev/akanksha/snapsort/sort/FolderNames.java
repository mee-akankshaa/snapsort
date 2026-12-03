package dev.akanksha.snapsort.sort;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Folder-name rules shared with the browser (must match the JS rule exactly).
 * Forbidden characters and control chars become spaces, spaces collapse, the
 * result is trimmed, cut to 40 chars, trimmed again and Title Cased. Empty
 * results become {@link #OTHER}.
 */
public final class FolderNames {

    public static final String OTHER = "Other";
    static final int MAX_LENGTH = 40;

    private static final String FORBIDDEN_OR_CONTROL = "[/\\\\:*?\"<>|\\p{Cntrl}]";

    private FolderNames() {
    }

    /** Forbidden/control chars become spaces, whitespace collapses, trimmed. No casing, length or Other rules. */
    public static String sanitize(String raw) {
        return raw == null ? "" : raw.replaceAll(FORBIDDEN_OR_CONTROL, " ").replaceAll("\\s+", " ").trim();
    }

    public static String clean(String raw) {
        if (raw == null) {
            return OTHER;
        }
        String s = sanitize(raw);
        if (s.length() > MAX_LENGTH) {
            s = s.substring(0, MAX_LENGTH).trim();
        }
        if (s.isEmpty()) {
            return OTHER;
        }
        return titleCase(s);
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
            out.append(w.substring(0, 1).toUpperCase(Locale.ROOT))
                    .append(w.substring(1).toLowerCase(Locale.ROOT));
        }
        return out.toString();
    }
}

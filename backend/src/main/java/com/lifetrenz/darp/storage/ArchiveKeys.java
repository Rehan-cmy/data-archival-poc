package com.lifetrenz.darp.storage;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Key rules of plan 4.4. Pure functions; no disk access. */
public final class ArchiveKeys {

    /** The whole key, separators included (recorded in PROGRESS.md as an assumption to confirm). */
    public static final int MAX_LENGTH = 120;

    /** Suffix of temp files; no key may end a segment with it, so a temp file can never be a published file. */
    static final String TEMP_SUFFIX = ".darp-tmp";

    private static final Set<String> RESERVED = Set.of("CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    private ArchiveKeys() {
    }

    /** Validates a file key and returns its segments. */
    public static List<String> segments(String key) {
        if (key == null || key.isEmpty()) {
            throw new InvalidArchiveKeyException("Archive key is empty");
        }
        return parse(key);
    }

    /** Validates a directory prefix; the empty prefix means the root. */
    public static List<String> prefixSegments(String prefix) {
        if (prefix == null) {
            throw new InvalidArchiveKeyException("Archive key prefix is null");
        }
        return prefix.isEmpty() ? List.of() : parse(prefix);
    }

    private static List<String> parse(String key) {
        if (key.length() > MAX_LENGTH) {
            throw new InvalidArchiveKeyException("Archive key is " + key.length() + " characters; the limit is "
                    + MAX_LENGTH);
        }
        List<String> segments = new ArrayList<>();
        for (String segment : key.split("/", -1)) {
            checkSegment(segment, key);
            segments.add(segment);
        }
        return List.copyOf(segments);
    }

    private static void checkSegment(String segment, String key) {
        if (segment.isEmpty()) {
            throw invalid("has an empty segment", key);
        }
        if (segment.equals(".") || segment.equals("..")) {
            throw invalid("has a '.' or '..' segment", key);
        }
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '='
                    || c == '-';
            if (!ok) {
                throw invalid("has a character outside [a-z0-9._=-] at position " + i, key);
            }
        }
        if (segment.endsWith(".")) {
            throw invalid("has a segment ending with a dot", key);
        }
        if (segment.endsWith(TEMP_SUFFIX)) {
            throw invalid("has a segment ending with the reserved temp suffix " + TEMP_SUFFIX, key);
        }
        int dot = segment.indexOf('.');
        String stem = (dot < 0 ? segment : segment.substring(0, dot)).toUpperCase(Locale.ROOT);
        if (RESERVED.contains(stem)) {
            throw invalid("uses the Windows reserved name " + stem, key);
        }
    }

    private static InvalidArchiveKeyException invalid(String why, String key) {
        String shown = key.length() > 40 ? key.substring(0, 40) + "..." : key;
        return new InvalidArchiveKeyException("Archive key '" + shown + "' " + why);
    }
}

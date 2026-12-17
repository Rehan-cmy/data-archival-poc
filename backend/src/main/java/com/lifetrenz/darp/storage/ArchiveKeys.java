package com.lifetrenz.darp.storage;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Key rules of plan 4.4. Pure functions; no disk access. */
public final class ArchiveKeys {

    /** The whole key, separators included (recorded in PROGRESS.md as an assumption to confirm). */
    public static final int MAX_LENGTH = 120;

    /** Suffix of temp files; no key may end a segment with it, so a temp file can never be a published file. */
    static final String TEMP_SUFFIX = ".darp-tmp";

    /**
     * The only segments that may contain upper case (decision 1 of the T08 decisions; TDD 7.1; plan P-AC-06). They match
     * exactly. Their lower-case spellings are refused, so one object cannot exist under two spellings on a
     * case-insensitive file system.
     */
    public static final Set<String> EXACT_TOKENS = Set.of("_FINALIZED", "site=ALL");

    /** Name of a temp file made by {@link LocalArchiveStorage}. */
    private static final Pattern TEMP_NAME = Pattern.compile("\\.t-[0-9a-z]+" + Pattern.quote(TEMP_SUFFIX));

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

    /**
     * Longest temp file name the storage makes: ".t-", the unsigned decimal digits of a random long (at most 20) and
     * {@link #TEMP_SUFFIX}.
     */
    static final int MAX_TEMP_NAME_LENGTH = 3 + 20 + TEMP_SUFFIX.length();

    /**
     * Validates the key of a temp object (a valid directory followed by a temp file name) and returns its segments.
     *
     * <p>The {@link #MAX_LENGTH} limit belongs to the final key, not to the temp key (the temp name is longer than a
     * short final file name such as {@code x}). A temp key is valid when some valid final key could sit next to it:
     * its directory plus {@code "/x"} fits the limit. So the temp of any valid final key can be reopened and
     * deleted.</p>
     */
    static List<String> tempSegments(String tempKey) {
        if (tempKey == null || tempKey.isEmpty()) {
            throw new InvalidArchiveKeyException("Temp key is empty");
        }
        int slash = tempKey.lastIndexOf('/');
        String directory = slash < 0 ? "" : tempKey.substring(0, slash);
        String name = tempKey.substring(slash + 1);
        int shortestFinalKey = directory.isEmpty() ? 1 : directory.length() + 2; // "<directory>/x"
        if (shortestFinalKey > MAX_LENGTH) {
            throw new InvalidArchiveKeyException("Temp directory is " + directory.length()
                    + " characters; no final key next to it can fit the limit of " + MAX_LENGTH);
        }
        if (name.length() > MAX_TEMP_NAME_LENGTH || !TEMP_NAME.matcher(name).matches()) {
            throw new InvalidArchiveKeyException("Temp key does not end with a temp file name");
        }
        List<String> segments = new ArrayList<>();
        if (!directory.isEmpty()) {
            for (String part : directory.split("/", -1)) {
                checkSegment(part, tempKey);
                segments.add(part);
            }
        }
        segments.add(name);
        return List.copyOf(segments);
    }

    static boolean isTempName(String fileName) {
        return TEMP_NAME.matcher(fileName).matches();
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
        if (EXACT_TOKENS.contains(segment)) {
            return;
        }
        for (String exact : EXACT_TOKENS) {
            if (segment.equalsIgnoreCase(exact)) {
                throw invalid("must spell the token exactly " + exact, key);
            }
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

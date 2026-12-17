package com.lifetrenz.darp.storage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Folder name for a source object in {@code data/{folder}/} (T08 decision 2, changed in the T09 fix round; NEEDS
 * CONFIRMATION FROM THE PLAN AUTHOR). A lower-case name of {@link #MAX_LENGTH} (18) characters or fewer is used as it is.
 * Any other name (capitals, or longer than 18) becomes the start of the lower-cased name, the separator and the first 8
 * hex digits of the SHA-256 of the full real name: the start is cut so the folder is 18 characters at most (9 + 1 + 8 when
 * the name is long). The folder depends on the object name only. The real name and the folder are both kept in the
 * manifest, and {@link #requireDistinct} refuses two objects of one archive that would share a folder.
 */
public final class ObjectFolderName {

    /** Longest folder name. One place to change. */
    public static final int MAX_LENGTH = 18;

    /** Hex digits of the SHA-256 of the real name that follow the start of the name. One place to change. */
    public static final int HASH_LENGTH = 8;

    /** Between the start of the name and the hash. One place to change. */
    public static final String SEPARATOR = "-";

    /** What a name may contain once lower-cased; everything else is refused, also in the part that would be cut off. */
    private static final Pattern ALLOWED = Pattern.compile("[a-z0-9._=-]+");

    private ObjectFolderName() {
    }

    public static String of(String realName) {
        if (realName == null || realName.isEmpty()) {
            throw new InvalidArchiveKeyException("Object name is empty");
        }
        if (realName.indexOf('/') >= 0) {
            throw new InvalidArchiveKeyException("Object name cannot be used as a folder name: it contains '/'");
        }
        String lower = realName.toLowerCase(Locale.ROOT);
        if (!ALLOWED.matcher(lower).matches()) {
            throw new InvalidArchiveKeyException("Object name cannot be used as a folder name: it has a character outside "
                    + "a-z, 0-9 and . _ = -");
        }
        String folder;
        if (lower.equals(realName) && realName.length() <= MAX_LENGTH) {
            folder = realName;
        } else {
            int start = MAX_LENGTH - SEPARATOR.length() - HASH_LENGTH;
            folder = lower.substring(0, Math.min(lower.length(), start)) + SEPARATOR + shortHash(realName);
        }
        try {
            ArchiveKeys.segments(folder);
        } catch (InvalidArchiveKeyException e) {
            throw new InvalidArchiveKeyException("Object name cannot be used as a folder name: " + e.getMessage());
        }
        return folder;
    }

    /**
     * The folder of every object of one execution, in the order given, or a refusal for the whole set: a name that cannot
     * be a folder, or two names with the same folder. T10 calls this in {@code prepare}, before any file is written, and
     * hands each folder to its {@code PartSetWriter}.
     */
    public static Map<String, String> foldersFor(Collection<String> realNames) {
        Map<String, String> folders = new LinkedHashMap<>();
        for (String name : realNames) {
            folders.put(name, of(name));
        }
        requireDistinct(realNames);
        return folders;
    }

    /** Refuses two objects of one archive whose folder names are the same. */
    public static void requireDistinct(Collection<String> realNames) {
        requireDistinct(realNames, ObjectFolderName::of);
    }

    /** As {@link #requireDistinct(Collection)} with the folder rule given (a seam so a clash can be forced in a test). */
    public static void requireDistinct(Collection<String> realNames, UnaryOperator<String> folderOf) {
        Map<String, String> byFolder = new LinkedHashMap<>();
        for (String name : realNames) {
            String folder = folderOf.apply(name);
            String first = byFolder.putIfAbsent(folder, name);
            if (first != null) {
                throw new InvalidArchiveKeyException("Two objects would share the folder name '" + folder + "': '" + first
                        + "' and '" + name + "'");
            }
        }
    }

    private static String shortHash(String realName) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(realName.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, HASH_LENGTH);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

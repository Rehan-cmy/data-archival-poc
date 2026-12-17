package com.lifetrenz.darp.storage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Folder name for a source object in {@code data/{objectName}/} (T08 decision 2; needs confirmation from the plan
 * author). A name that is already lower-case is used as it is. A name with capitals becomes the lower-cased name, a
 * separator and a short hash of the real name, so "Orders" and "orders" never share a folder. The real name is kept
 * in the manifest (T09). A name with characters outside the key alphabet is refused, never changed silently.
 */
public final class ObjectFolderName {

    /** Hex digits of the SHA-256 of the real name that follow the lower-cased name. One place to change. */
    public static final int HASH_LENGTH = 8;

    /** Between the lower-cased name and the hash. One place to change. */
    public static final String SEPARATOR = "-";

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
        String folder = lower.equals(realName) ? realName : lower + SEPARATOR + shortHash(realName);
        try {
            ArchiveKeys.segments(folder);
        } catch (InvalidArchiveKeyException e) {
            throw new InvalidArchiveKeyException("Object name cannot be used as a folder name: " + e.getMessage());
        }
        return folder;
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

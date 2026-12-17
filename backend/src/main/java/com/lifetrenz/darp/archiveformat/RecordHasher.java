package com.lifetrenz.darp.archiveformat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Record hash: SHA-256 (lower-case hex) over the UTF-8 bytes of the canonical line (TDD 7.4; BRD BR-22). */
public final class RecordHasher {

    private RecordHasher() {
    }

    public static String hash(String canonicalLine) {
        if (canonicalLine.indexOf('\n') >= 0 || canonicalLine.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("A canonical line must not contain CR or LF");
        }
        return hash(canonicalLine.getBytes(StandardCharsets.UTF_8));
    }

    /** Hash of canonical line bytes (without the line feed unless {@link CanonicalFormat#HASH_INCLUDES_NEWLINE}). */
    public static String hash(byte[] canonicalLineBytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(canonicalLineBytes);
            if (CanonicalFormat.HASH_INCLUDES_NEWLINE) {
                digest.update((byte) '\n');
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

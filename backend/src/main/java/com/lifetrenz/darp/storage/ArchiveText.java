package com.lifetrenz.darp.storage;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Text rules for every archive text file (JSONL, sidecars, manifest, checksums; plan 4.4): UTF-8, no BOM, LF only.
 * Writers encode through {@link #lines(Iterable)}; tests and verification check bytes with {@link #violations(byte[])}.
 */
public final class ArchiveText {

    private ArchiveText() {
    }

    /** Each line followed by '\n' (never the platform line separator), encoded as UTF-8 without a BOM. */
    public static byte[] lines(Iterable<String> lines) {
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            if (text.length() == 0 && line.startsWith("\uFEFF")) {
                throw new IllegalArgumentException("The first line must not start with a BOM");
            }
            if (line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("A line must not contain CR or LF");
            }
            text.append(line).append('\n');
        }
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(text));
            byte[] out = new byte[encoded.remaining()];
            encoded.get(out);
            return out;
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Text is not encodable as UTF-8 (unpaired surrogate)", e);
        }
    }

    /** Rule violations in the bytes of a text file; empty when the file follows the rules. */
    public static List<String> violations(byte[] content) {
        List<String> found = new ArrayList<>();
        if (content.length >= 3 && (content[0] & 0xFF) == 0xEF && (content[1] & 0xFF) == 0xBB
                && (content[2] & 0xFF) == 0xBF) {
            found.add("starts with a UTF-8 BOM");
        }
        for (int i = 0; i < content.length; i++) {
            if (content[i] == '\r') {
                found.add("contains a carriage return at byte " + i);
                break;
            }
        }
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content));
        } catch (CharacterCodingException e) {
            found.add("is not valid UTF-8");
        }
        if (content.length > 0 && content[content.length - 1] != '\n') {
            found.add("does not end with a line feed");
        }
        return found;
    }

    public static void requireValid(byte[] content) {
        List<String> found = violations(content);
        if (!found.isEmpty()) {
            throw new IllegalArgumentException("Text file breaks the archive text rules: " + String.join("; ", found));
        }
    }
}

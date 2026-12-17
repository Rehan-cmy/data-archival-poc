package com.lifetrenz.darp.archiveformat;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import java.io.IOException;

/** Compact JSON text helpers shared by both codecs: one string escaper, one number rule. */
final class CanonicalJson {

    /** Reads without Jackson's default string-length cap: a 15.9 MB Mongo string or a 10 MB text value must pass. */
    static final JsonFactory FACTORY = JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder()
                    .maxStringLength(Integer.MAX_VALUE).maxNumberLength(10_000).maxNestingDepth(1_000).build())
            .build();

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private CanonicalJson() {
    }

    /** Appends a JSON string: only the quote, the backslash and characters below {@link CanonicalFormat#ESCAPE_BELOW}. */
    static void string(StringBuilder out, CharSequence text, String where) {
        out.append('"');
        int length = text.length();
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            if (c == '"') {
                out.append("\\\"");
            } else if (c == '\\') {
                out.append("\\\\");
            } else if (c < CanonicalFormat.ESCAPE_BELOW) {
                switch (c) {
                    case '\b' -> out.append("\\b");
                    case '\t' -> out.append("\\t");
                    case '\n' -> out.append("\\n");
                    case '\f' -> out.append("\\f");
                    case '\r' -> out.append("\\r");
                    default -> out.append("\\u00").append(HEX[c >> 4]).append(HEX[c & 15]);
                }
            } else if (Character.isHighSurrogate(c)) {
                if (i + 1 < length && Character.isLowSurrogate(text.charAt(i + 1))) {
                    out.append(c).append(text.charAt(++i));
                } else {
                    throw new RecordCodecException("Unpaired surrogate in " + where);
                }
            } else if (Character.isLowSurrogate(c)) {
                throw new RecordCodecException("Unpaired surrogate in " + where);
            } else {
                out.append(c);
            }
        }
        out.append('"');
    }

    /**
     * Copies the JSON value that starts at the parser's current token, compact. Numbers keep the digits they have (never
     * parsed as double); strings are re-escaped by {@link #string}; key order and duplicate keys are kept.
     */
    static void copyValue(JsonParser parser, StringBuilder out, String where) throws IOException {
        JsonToken kind = parser.currentToken();
        switch (kind) {
            case START_OBJECT -> {
                out.append('{');
                boolean first = true;
                while (parser.nextToken() == JsonToken.FIELD_NAME) {
                    if (!first) {
                        out.append(',');
                    }
                    first = false;
                    string(out, parser.currentName(), where);
                    out.append(':');
                    parser.nextToken();
                    copyValue(parser, out, where);
                }
                out.append('}');
            }
            case START_ARRAY -> {
                out.append('[');
                boolean first = true;
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    if (!first) {
                        out.append(',');
                    }
                    first = false;
                    copyValue(parser, out, where);
                }
                out.append(']');
            }
            case VALUE_STRING -> string(out, parser.getText(), where);
            case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> out.append(parser.getText());
            case VALUE_TRUE -> out.append("true");
            case VALUE_FALSE -> out.append("false");
            case VALUE_NULL -> out.append("null");
            default -> throw new RecordCodecException("Unexpected JSON token " + kind + " in " + where);
        }
    }
}

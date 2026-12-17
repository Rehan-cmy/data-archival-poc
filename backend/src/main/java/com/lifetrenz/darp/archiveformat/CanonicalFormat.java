package com.lifetrenz.darp.archiveformat;

/**
 * Every value of the canonical record format that the TDD leaves open, in one place (T08 decision 9).
 *
 * <p><b>TO BE CONFIRMED BEFORE ANY REAL ARCHIVE</b> (needs confirmation from the plan author): changing any value
 * here changes the bytes of canonical lines and therefore every record hash. Archives written with different values
 * cannot be compared by hash.</p>
 */
public final class CanonicalFormat {

    /** Manifest value for the hash rule (TDD 7.6). */
    public static final String HASH_RULE = "SHA-256/canonical-v1";

    /** Manifest value for the PostgreSQL type convention (TDD 7.3). */
    public static final String PG_CONVENTION = "darp-pg-v1";

    /** Non-finite numbers are written as strings (TDD 7.3 names NaN and Infinity; "-Infinity" is an assumption). */
    public static final String NAN = "NaN";
    public static final String POSITIVE_INFINITY = "Infinity";
    public static final String NEGATIVE_INFINITY = "-Infinity";

    /** The record hash covers the canonical line bytes without the line feed (TDD 7.2 and 7.4 are ambiguous). */
    public static final boolean HASH_INCLUDES_NEWLINE = false;

    /** First value of the sidecar line number {@code n} (T09 uses it). */
    public static final int SIDECAR_FIRST_LINE_NUMBER = 1;

    /**
     * Only the quote, the backslash and the characters below this code point are escaped in strings; everything else,
     * including non-ASCII text, U+007F and U+2028, is written as raw UTF-8. Of the escaped ones \b \t \n \f \r use their
     * short form and the rest use a lower-case "u00" escape with two hex digits.
     */
    public static final int ESCAPE_BELOW = 0x20;

    private CanonicalFormat() {
    }

    /** Shortest text that reads back to the same double (Java 21), for example "1.0", "-0.0", "1.0E10". */
    public static String doubleText(double value) {
        return Double.toString(value);
    }

    /** Shortest text that reads back to the same float (Java 21). A float is never widened to a double. */
    public static String floatText(float value) {
        return Float.toString(value);
    }
}

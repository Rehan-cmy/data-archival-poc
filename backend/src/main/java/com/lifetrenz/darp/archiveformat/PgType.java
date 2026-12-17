package com.lifetrenz.darp.archiveformat;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** The PostgreSQL types of convention darp-pg-v1 (TDD 7.3) and how format_type() text maps to them. */
enum PgType {
    SMALLINT("int2"), INTEGER("int4"), BIGINT("int8"), NUMERIC("numeric"), REAL("float4"), DOUBLE("float8"),
    BOOLEAN("bool"), TEXT("text"), TIMESTAMP("timestamp"), TIMESTAMPTZ("timestamptz"), DATE("date"), TIME("time"),
    UUID("uuid"), JSON("json"), JSONB("jsonb"), BYTEA("bytea"), ENUM("text");

    /** Types that may be array elements. The others (temporal, json, enum) are refused as elements: see PgRowCodec. */
    static final Set<PgType> ARRAY_ELEMENTS = Set.of(SMALLINT, INTEGER, BIGINT, NUMERIC, REAL, DOUBLE, BOOLEAN, TEXT,
            UUID);

    private static final Pattern MODIFIER = Pattern.compile("\\(\\s*\\d+\\s*(,\\s*\\d+\\s*)?\\)");

    private static final Map<String, PgType> BY_NAME = Map.ofEntries(
            Map.entry("smallint", SMALLINT), Map.entry("int2", SMALLINT),
            Map.entry("integer", INTEGER), Map.entry("int", INTEGER), Map.entry("int4", INTEGER),
            Map.entry("bigint", BIGINT), Map.entry("int8", BIGINT),
            Map.entry("numeric", NUMERIC), Map.entry("decimal", NUMERIC),
            Map.entry("real", REAL), Map.entry("float4", REAL),
            Map.entry("double precision", DOUBLE), Map.entry("float8", DOUBLE),
            Map.entry("boolean", BOOLEAN), Map.entry("bool", BOOLEAN),
            Map.entry("text", TEXT), Map.entry("character varying", TEXT), Map.entry("varchar", TEXT),
            Map.entry("character", TEXT), Map.entry("char", TEXT), Map.entry("bpchar", TEXT),
            Map.entry("timestamp without time zone", TIMESTAMP), Map.entry("timestamp", TIMESTAMP),
            Map.entry("timestamp with time zone", TIMESTAMPTZ), Map.entry("timestamptz", TIMESTAMPTZ),
            Map.entry("date", DATE),
            Map.entry("time without time zone", TIME), Map.entry("time", TIME),
            Map.entry("uuid", UUID), Map.entry("json", JSON), Map.entry("jsonb", JSONB), Map.entry("bytea", BYTEA));

    final String jdbcName;

    PgType(String jdbcName) {
        this.jdbcName = jdbcName;
    }

    /** Type text without length, precision and the "[]" suffix; empty if it is not an array. */
    static String baseName(String sqlType) {
        String text = MODIFIER.matcher(sqlType.trim().toLowerCase(Locale.ROOT)).replaceAll("").replaceAll("\\s+", " ");
        while (text.endsWith("[]")) {
            text = text.substring(0, text.length() - 2).trim();
        }
        return text;
    }

    static boolean isArray(String sqlType) {
        return sqlType.trim().endsWith("]");
    }

    /** The known type for the text, or null. */
    static PgType lookup(String sqlType) {
        return BY_NAME.get(baseName(sqlType));
    }
}

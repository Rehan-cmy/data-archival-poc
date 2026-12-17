package com.lifetrenz.darp.archiveformat;

/**
 * A column as the catalog stores it: its name and the {@code format_type()} text (for example "numeric(10,2)",
 * "character varying(40)", "integer[]"). {@code enumType} is true only for a user-defined enum, which is written as
 * text (TDD 7.3); any other type the codec does not know is refused.
 */
public record PgColumn(String name, String sqlType, boolean enumType) {

    public PgColumn(String name, String sqlType) {
        this(name, sqlType, false);
    }
}

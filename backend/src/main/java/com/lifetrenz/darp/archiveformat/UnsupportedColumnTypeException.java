package com.lifetrenz.darp.archiveformat;

/** A column has a type the canonical format does not cover. The message names the column and the type. */
public final class UnsupportedColumnTypeException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    private final String column;
    private final String type;

    public UnsupportedColumnTypeException(String column, String type, String detail) {
        super("Unsupported PostgreSQL type '" + type + "' for column '" + column + "'" + (detail.isEmpty() ? "" : ": " + detail));
        this.column = column;
        this.type = type;
    }

    public String column() {
        return column;
    }

    public String type() {
        return type;
    }
}

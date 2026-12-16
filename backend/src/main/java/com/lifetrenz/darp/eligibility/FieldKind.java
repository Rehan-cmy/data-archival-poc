package com.lifetrenz.darp.eligibility;

/** The few kinds of field a rule may use. Everything else is UNSUPPORTED: "when unsure, not eligible". */
public enum FieldKind {
    INTEGER, DECIMAL, STRING, BOOLEAN,
    /** A calendar date (PostgreSQL date). Never shifted by a zone. */
    DATE,
    /** A zone-less timestamp (PostgreSQL timestamp). Its zone is the rule's explicit stored zone. */
    TIMESTAMP,
    /** An instant (PostgreSQL timestamptz, MongoDB Date). */
    INSTANT,
    UNSUPPORTED
}

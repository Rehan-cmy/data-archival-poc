package com.lifetrenz.darp.eligibility;

/** The type a rule declares for its date field; checked against the snapshot at construction. */
public enum DateFieldType {
    DATE(FieldKind.DATE), TIMESTAMP(FieldKind.TIMESTAMP), INSTANT(FieldKind.INSTANT);

    final FieldKind kind;

    DateFieldType(FieldKind kind) {
        this.kind = kind;
    }
}

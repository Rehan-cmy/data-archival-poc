package com.lifetrenz.darp.eligibility;

public enum Operator {
    EQ, NE, IN, NOT_IN, IS_NULL, IS_NOT_NULL, LT, LE, GT, GE;

    /**
     * The operators that a NaN or an infinity could satisfy in a database (PostgreSQL and MongoDB both order or
     * equate them), so the translators exclude those values explicitly. EQ and IN cannot: rule values are finite.
     */
    boolean couldMatchNonFinite() {
        return switch (this) {
            case NE, NOT_IN, LT, LE, GT, GE -> true;
            case EQ, IN, IS_NULL, IS_NOT_NULL -> false;
        };
    }
}

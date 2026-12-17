package com.lifetrenz.darp.archivewriter;

/** One clear refusal for a value that is not there: IllegalArgumentException that names the value, never a NullPointerException. */
final class Missing {

    private Missing() {
    }

    static void check(Object value, String name) {
        if (value == null) {
            throw new IllegalArgumentException("The value '" + name + "' is missing");
        }
    }
}

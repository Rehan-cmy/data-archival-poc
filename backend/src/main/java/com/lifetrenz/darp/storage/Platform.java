package com.lifetrenz.darp.storage;

import java.util.Locale;

/** The one place that asks which operating system we run on (read-only; changes no JVM-global state). */
final class Platform {

    private Platform() {
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }
}

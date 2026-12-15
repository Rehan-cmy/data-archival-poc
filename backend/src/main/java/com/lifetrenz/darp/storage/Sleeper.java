package com.lifetrenz.darp.storage;

/** Pause between retries. A seam so tests do not really wait. */
@FunctionalInterface
interface Sleeper {

    void sleep(long millis) throws InterruptedException;

    static Sleeper real() {
        return Thread::sleep;
    }
}

package com.lifetrenz.darp.storage;

import java.io.IOException;

/** Thrown when a key that is read does not exist. */
public final class ArchiveKeyNotFoundException extends IOException {

    private static final long serialVersionUID = 1L;

    public ArchiveKeyNotFoundException(String key) {
        super("Archive key not found: " + key);
    }
}

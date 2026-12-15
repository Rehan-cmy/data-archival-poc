package com.lifetrenz.darp.storage;

import java.io.IOException;

/** Thrown when a key is published a second time. The first file is left untouched (plan 4.4). */
public final class ArchiveKeyExistsException extends IOException {

    private static final long serialVersionUID = 1L;

    public ArchiveKeyExistsException(String key) {
        super("Archive key already exists: " + key);
    }
}

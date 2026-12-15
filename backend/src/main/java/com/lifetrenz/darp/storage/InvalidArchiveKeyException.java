package com.lifetrenz.darp.storage;

/** Thrown when a key breaks the key rules of plan 4.4 or would resolve outside the archive root. */
public final class InvalidArchiveKeyException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    public InvalidArchiveKeyException(String message) {
        super(message);
    }
}

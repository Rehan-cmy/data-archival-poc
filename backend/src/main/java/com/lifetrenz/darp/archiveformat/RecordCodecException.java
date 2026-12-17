package com.lifetrenz.darp.archiveformat;

/** A value cannot be written or read in the canonical format. The message names the column or field, never a value. */
public final class RecordCodecException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public RecordCodecException(String message) {
        super(message);
    }

    public RecordCodecException(String message, Throwable cause) {
        super(message, cause);
    }
}

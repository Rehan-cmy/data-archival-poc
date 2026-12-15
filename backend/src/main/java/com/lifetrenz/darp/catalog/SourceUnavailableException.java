package com.lifetrenz.darp.catalog;

/** HTTP 502: the source could not be read. The cause is never echoed to the client (it may name hosts or users). */
public class SourceUnavailableException extends RuntimeException {
    public SourceUnavailableException(Throwable cause) {
        super("source database could not be read", cause);
    }
}

package com.lifetrenz.darp.catalog;

/** HTTP 504: a schema read from a source did not finish in time. */
public class SourceTimeoutException extends RuntimeException {
    public SourceTimeoutException() {
        super("reading the source schema did not finish in time");
    }
}

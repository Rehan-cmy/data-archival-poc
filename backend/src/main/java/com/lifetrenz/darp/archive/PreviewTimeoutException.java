package com.lifetrenz.darp.archive;

/** HTTP 504: the source did not answer the preview in time. */
public class PreviewTimeoutException extends RuntimeException {
    public PreviewTimeoutException(int seconds) {
        super("the preview did not finish within " + seconds + " seconds; narrow the rule or try again");
    }
}

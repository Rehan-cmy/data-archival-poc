package com.lifetrenz.darp.org;

/** HTTP 422: the environment is not set up for the request (for example no CORE_ORG connection). */
public class UnprocessableException extends RuntimeException {
    public UnprocessableException(String message) {
        super(message);
    }
}

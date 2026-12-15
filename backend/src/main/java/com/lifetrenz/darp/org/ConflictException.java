package com.lifetrenz.darp.org;

/** HTTP 409: the request conflicts with current state (a sync is already running). */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}

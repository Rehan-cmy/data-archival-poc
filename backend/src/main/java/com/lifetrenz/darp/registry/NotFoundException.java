package com.lifetrenz.darp.registry;

public class NotFoundException extends RuntimeException {

    public NotFoundException(String what, long id) {
        super(what + " " + id + " not found");
    }

    /** For a thing that has no id of its own (for example an object missing in a source). */
    public NotFoundException(String message) {
        super(message);
    }
}

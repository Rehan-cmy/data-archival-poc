package com.lifetrenz.darp.registry;

/** Fatal configuration problem; messages name variables and connections, never values. */
public class ConnectionsConfigException extends RuntimeException {

    public ConnectionsConfigException(String message) {
        super(message);
    }
}

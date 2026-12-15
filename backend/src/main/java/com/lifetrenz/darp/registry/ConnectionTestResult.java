package com.lifetrenz.darp.registry;

/**
 * Outcome of {@code POST /databases/{id}/test}. {@code canWrite} is null when it could not be
 * determined (unreachable, missing password); it is never guessed as false.
 */
public record ConnectionTestResult(boolean reachable, String serverVersion, String replicaSet,
                                   Boolean canWrite, String reason) {

    public static ConnectionTestResult unreachable(String reason) {
        return new ConnectionTestResult(false, null, null, null, reason);
    }
}

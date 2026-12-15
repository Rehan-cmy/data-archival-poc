package com.lifetrenz.darp.registry;

import com.mongodb.MongoSecurityException;
import com.mongodb.MongoTimeoutException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.sql.SQLException;

/** Maps a failure to a short, secret-free reason. Exception messages are never copied. */
public final class FailureReasons {

    private FailureReasons() {
    }

    public static String describe(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof MongoSecurityException) {
                return "authentication failed";
            }
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                String state = sql.getSQLState();
                if (state.startsWith("28")) {
                    return "authentication failed";
                }
                if (state.startsWith("3D") || state.equals("3D000")) {
                    return "database does not exist";
                }
                if (state.startsWith("08")) {
                    return "server not reachable (connection refused or timed out)";
                }
            }
            if (t instanceof ConnectException || t instanceof SocketTimeoutException) {
                return "server not reachable (connection refused or timed out)";
            }
        }
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof MongoTimeoutException) {
                return "server not reachable (timed out selecting a server)";
            }
        }
        return "connection failed (" + error.getClass().getSimpleName() + ")";
    }
}

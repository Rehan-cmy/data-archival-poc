package com.lifetrenz.darp.registry;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The bounds of one read from a source: a server-side timeout for each query, and a way to cancel the running
 * JDBC statement from another thread. One instance per read.
 */
public final class ReadLimit {

    private final int timeoutSeconds;
    private final Set<Statement> statements = ConcurrentHashMap.newKeySet();
    private volatile boolean cancelled;

    /** @param timeoutSeconds per query; 0 means none */
    public ReadLimit(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    public static ReadLimit none() {
        return new ReadLimit(0);
    }

    public int timeoutSeconds() {
        return timeoutSeconds;
    }

    /** Sets the query timeout on the statement and remembers it for {@link #cancel()}. */
    public <S extends Statement> S apply(S statement) throws SQLException {
        statement.setQueryTimeout(timeoutSeconds);
        statements.add(statement);
        check();
        return statement;
    }

    /** @throws CancellationException when the read was cancelled, so no further query starts */
    public void check() {
        if (cancelled) {
            throw new CancellationException("the read was cancelled");
        }
    }

    public void cancel() {
        cancelled = true;
        for (Statement s : statements) {
            try {
                s.cancel();
            } catch (SQLException e) {
                // the socket timeout and the query timeout still end the read
            }
        }
    }
}

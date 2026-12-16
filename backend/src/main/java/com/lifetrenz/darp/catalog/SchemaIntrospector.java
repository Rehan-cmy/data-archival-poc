package com.lifetrenz.darp.catalog;

import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ReadLimit;
import com.lifetrenz.darp.registry.ResolvedConnection;
import java.util.List;
import java.util.Optional;

/**
 * Reads the shape of a source (never its row content). One implementation per database type. Every call is
 * made on the one SOURCE connection the object belongs to; nothing here reads another database.
 */
public interface SchemaIntrospector {

    DatabaseType type();

    /** The schema this introspector reads: the PostgreSQL schema, or "" for MongoDB. Known before any source call. */
    String schemaName();

    /** Every user table (PostgreSQL, one schema) or collection (MongoDB); no system objects. */
    List<AvailableObject> available(ResolvedConnection connection);

    /** Empty when the object does not exist. The name is only ever bound as a parameter. */
    Optional<ObjectSchema> introspect(ResolvedConnection connection, String objectName);

    /**
     * The same read within a limit.
     *
     * @throws SourceTimeoutException when a query passes the limit's timeout
     */
    default Optional<ObjectSchema> introspect(ResolvedConnection connection, String objectName, ReadLimit limit) {
        return introspect(connection, objectName);
    }
}

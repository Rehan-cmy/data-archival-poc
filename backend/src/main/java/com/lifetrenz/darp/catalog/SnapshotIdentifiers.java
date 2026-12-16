package com.lifetrenz.darp.catalog;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The only way later code gets a table or column name for SQL: from a stored PostgreSQL snapshot, always
 * double-quoted. A requested name that is not a column of the snapshot is rejected, so request input can
 * never become an identifier. (Plan 6.1, T05 standard: "identifiers only from snapshots".)
 */
public final class SnapshotIdentifiers {

    private final String schema;
    private final String table;
    private final Set<String> columns = new LinkedHashSet<>();
    private final List<String> primaryKey;

    @SuppressWarnings("unchecked")
    public SnapshotIdentifiers(Map<String, Object> definition) {
        if (!"POSTGRESQL".equals(definition.get("kind"))) {
            throw new IllegalArgumentException("not a PostgreSQL snapshot");
        }
        this.schema = (String) definition.get("schema");
        this.table = (String) definition.get("name");
        for (Map<String, Object> c : (List<Map<String, Object>>) definition.get("columns")) {
            columns.add((String) c.get("name"));
        }
        this.primaryKey = (List<String>) definition.get("primaryKey");
    }

    /** {@code "schema"."table"} from the snapshot. */
    public String table() {
        return quote(schema) + "." + quote(table);
    }

    /** The quoted column, or IllegalArgumentException when the snapshot has no such column. */
    public String column(String requested) {
        if (requested == null || !columns.contains(requested)) {
            throw new IllegalArgumentException("not a column of the registered snapshot");
        }
        return quote(requested);
    }

    /** The quoted single-column primary key. */
    public String key() {
        if (primaryKey.size() != 1) {
            throw new IllegalStateException("snapshot has no single-column primary key");
        }
        return column(primaryKey.get(0));
    }

    /** Whether both describe the same table: schema, name, column set and primary key. */
    public boolean describesSameTable(SnapshotIdentifiers other) {
        return schema.equals(other.schema) && table.equals(other.table) && columns.equals(other.columns)
                && primaryKey.equals(other.primaryKey);
    }

    static String quote(String identifier) {
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }
}

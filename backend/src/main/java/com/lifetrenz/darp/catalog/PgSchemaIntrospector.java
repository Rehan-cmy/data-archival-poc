package com.lifetrenz.darp.catalog;

import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ReadLimit;
import com.lifetrenz.darp.registry.ResolvedConnection;
import com.lifetrenz.darp.registry.SourceConnectionFactory;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * PostgreSQL introspection from the system catalogs over the read-only SOURCE pool. Every statement is fixed
 * text; the schema and object name are bound parameters, never concatenated. Only metadata is read.
 */
@Component("pgSchemaIntrospector")
public class PgSchemaIntrospector implements SchemaIntrospector {

    public static final String DEFAULT_SCHEMA = "public";

    private static final String TABLE_KINDS = " c.relkind IN ('r', 'p')";

    private final SourceConnectionFactory connections;
    private final String schema;

    @Autowired
    public PgSchemaIntrospector(SourceConnectionFactory connections) {
        this(connections, DEFAULT_SCHEMA);
    }

    PgSchemaIntrospector(SourceConnectionFactory connections, String schema) {
        this.connections = connections;
        this.schema = schema;
    }

    @Override
    public DatabaseType type() {
        return DatabaseType.POSTGRESQL;
    }

    @Override
    public String schemaName() {
        return schema;
    }

    @Override
    public List<AvailableObject> available(ResolvedConnection connection) {
        try (Connection c = connections.postgres(connection).getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT c.relname, c.reltuples::bigint
                     FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                     WHERE n.nspname = ? AND """ + TABLE_KINDS + " ORDER BY c.relname")) {
            ps.setString(1, schema);
            List<AvailableObject> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new AvailableObject(schema, rs.getString(1), estimate(rs.getLong(2))));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new SourceUnavailableException(e);
        }
    }

    @Override
    public Optional<ObjectSchema> introspect(ResolvedConnection connection, String objectName) {
        return introspect(connection, objectName, ReadLimit.none());
    }

    @Override
    public Optional<ObjectSchema> introspect(ResolvedConnection connection, String objectName, ReadLimit limit) {
        try (Connection c = connections.postgres(connection).getConnection()) {
            pinSession(c, limit);
            List<Map<String, Object>> columns = columns(c, objectName, limit);
            if (columns.isEmpty()) {
                return Optional.empty();
            }
            List<String> primaryKey = new ArrayList<>();
            List<Map<String, Object>> foreignKeys = new ArrayList<>();
            constraints(c, objectName, primaryKey, foreignKeys, limit);
            Map<String, Object> definition = new LinkedHashMap<>();
            definition.put("kind", "POSTGRESQL");
            definition.put("schema", schema);
            definition.put("name", objectName);
            definition.put("columns", columns);
            definition.put("primaryKey", primaryKey);
            definition.put("foreignKeys", foreignKeys);
            definition.put("indexes", indexes(c, objectName, limit));
            Map<String, Object> stats = new LinkedHashMap<>();
            Long rows = rowEstimate(c, objectName, limit);
            stats.put("rowEstimate", rows);
            return Optional.of(new ObjectSchema(schema, objectName, primaryKey, definition, stats));
        } catch (SQLException e) {
            // 57014 = query_canceled: the query timeout, or a cancel after the deadline
            if (e instanceof SQLTimeoutException || "57014".equals(e.getSQLState())) {
                throw new SourceTimeoutException();
            }
            throw new SourceUnavailableException(e);
        }
    }

    /**
     * The server writes defaults, predicates and type names according to the session, and they are part of the
     * fingerprint. These settings last for one transaction, which the pool rolls back when the connection closes.
     */
    private void pinSession(Connection c, ReadLimit limit) throws SQLException {
        c.setAutoCommit(false);
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT set_config('search_path', quote_ident(?), true), set_config('TimeZone', 'UTC', true),
                  set_config('IntervalStyle', 'postgres', true), set_config('DateStyle', 'ISO, MDY', true),
                  set_config('quote_all_identifiers', 'off', true),
                  set_config('standard_conforming_strings', 'on', true), set_config('bytea_output', 'hex', true),
                  set_config('extra_float_digits', '1', true), set_config('lc_monetary', 'C', true)""")) {
            limit.apply(ps);
            ps.setString(1, schema);
            ps.execute();
        }
    }

    private List<Map<String, Object>> columns(Connection c, String table, ReadLimit limit) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT a.attname::text, format_type(a.atttypid, a.atttypmod), t.typname::text, a.attnotnull,
                  CASE WHEN a.attgenerated = '' THEN pg_get_expr(d.adbin, d.adrelid) END,
                  CASE WHEN a.attgenerated <> '' THEN pg_get_expr(d.adbin, d.adrelid) END
                FROM pg_attribute a
                JOIN pg_class c ON c.oid = a.attrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                JOIN pg_type t ON t.oid = a.atttypid
                LEFT JOIN pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum
                WHERE n.nspname = ? AND c.relname = ? AND """ + TABLE_KINDS + """
                 AND a.attnum > 0 AND NOT a.attisdropped
                ORDER BY a.attnum""")) {
            limit.apply(ps);
            ps.setString(1, schema);
            ps.setString(2, table);
            List<Map<String, Object>> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> col = new LinkedHashMap<>();
                    col.put("name", rs.getString(1));
                    col.put("type", rs.getString(2));
                    col.put("udt", rs.getString(3));
                    col.put("nullable", !rs.getBoolean(4));
                    col.put("default", rs.getString(5));
                    col.put("generated", rs.getString(6));
                    out.add(col);
                }
            }
            return out;
        }
    }

    private void constraints(Connection c, String table, List<String> primaryKey,
                             List<Map<String, Object>> foreignKeys, ReadLimit limit) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT con.conname::text, con.contype::text,
                  (SELECT array_agg(att.attname::text ORDER BY k.ord)
                     FROM unnest(con.conkey) WITH ORDINALITY k(attnum, ord)
                     JOIN pg_attribute att ON att.attrelid = con.conrelid AND att.attnum = k.attnum) AS cols,
                  rn.nspname::text, rc.relname::text,
                  (SELECT array_agg(att.attname::text ORDER BY k.ord)
                     FROM unnest(con.confkey) WITH ORDINALITY k(attnum, ord)
                     JOIN pg_attribute att ON att.attrelid = con.confrelid AND att.attnum = k.attnum) AS refcols
                FROM pg_constraint con
                JOIN pg_class c ON c.oid = con.conrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                LEFT JOIN pg_class rc ON rc.oid = con.confrelid
                LEFT JOIN pg_namespace rn ON rn.oid = rc.relnamespace
                WHERE n.nspname = ? AND c.relname = ? AND con.contype IN ('p', 'f')
                ORDER BY con.conname""")) {
            limit.apply(ps);
            ps.setString(1, schema);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<String> cols = strings(rs.getArray(3));
                    if ("p".equals(rs.getString(2))) {
                        primaryKey.addAll(cols);
                    } else {
                        Map<String, Object> fk = new LinkedHashMap<>();
                        fk.put("name", rs.getString(1));
                        fk.put("columns", cols);
                        fk.put("refSchema", rs.getString(4));
                        fk.put("refTable", rs.getString(5));
                        fk.put("refColumns", strings(rs.getArray(6)));
                        foreignKeys.add(fk);
                    }
                }
            }
        }
    }

    private List<Map<String, Object>> indexes(Connection c, String table, ReadLimit limit) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT indexname::text, indexdef FROM pg_indexes WHERE schemaname = ? AND tablename = ? ORDER BY indexname")) {
            limit.apply(ps);
            ps.setString(1, schema);
            ps.setString(2, table);
            List<Map<String, Object>> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> ix = new LinkedHashMap<>();
                    ix.put("name", rs.getString(1));
                    ix.put("definition", rs.getString(2));
                    out.add(ix);
                }
            }
            return out;
        }
    }

    private Long rowEstimate(Connection c, String table, ReadLimit limit) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT c.reltuples::bigint FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relname = ?""")) {
            limit.apply(ps);
            ps.setString(1, schema);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? estimate(rs.getLong(1)) : null;
            }
        }
    }

    /** reltuples is -1 for a table that was never analysed. */
    private static Long estimate(long reltuples) {
        return reltuples < 0 ? null : reltuples;
    }

    private static List<String> strings(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        return Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
    }
}

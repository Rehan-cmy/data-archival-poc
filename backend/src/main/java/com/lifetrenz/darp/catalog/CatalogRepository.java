package com.lifetrenz.darp.catalog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Metadata-DB access for the catalog tables. All SQL is fixed text with bound parameters. */
@Repository
public class CatalogRepository {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() { };
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() { };

    private static final String OBJECT_SELECT = """
            SELECT o.id, o.database_id, d.environment_id, d.name AS database_name, o.schema_name, o.object_name,
                   o.kind, o.key_column, o.current_version, s.fingerprint, o.created_at, o.updated_at
            FROM data_object o
            JOIN database_conn d ON d.id = o.database_id
            JOIN schema_snapshot s ON s.data_object_id = o.id AND s.version = o.current_version """;

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public CatalogRepository(DataSource dataSource, ObjectMapper json) {
        this.jdbc = JdbcClient.create(dataSource);
        this.json = json;
    }

    public Optional<CatalogViews.ObjectView> object(long id) {
        return jdbc.sql(OBJECT_SELECT + " WHERE o.id = :id").param("id", id).query(this::objectView).optional();
    }

    /** One object by the table's unique key: database, schema and name. */
    public Optional<CatalogViews.ObjectView> objectByName(long databaseId, String schemaName, String objectName) {
        return jdbc.sql(OBJECT_SELECT + " WHERE o.database_id = :d AND o.schema_name = :s AND o.object_name = :n")
                .param("d", databaseId).param("s", schemaName).param("n", objectName)
                .query(this::objectView).optional();
    }

    public List<CatalogViews.ObjectView> objectsOfEnvironment(long environmentId, Long databaseId) {
        return jdbc.sql(OBJECT_SELECT + " WHERE d.environment_id = :e AND (CAST(:d AS bigint) IS NULL OR o.database_id = :d) "
                        + "ORDER BY o.id")
                .param("e", environmentId).param("d", databaseId).query(this::objectView).list();
    }

    /** Schema plus name of an object, the way the unique key identifies it within one database. */
    public record ObjectKey(String schemaName, String objectName) {
    }

    /** Registered objects of one database: (schema, name) to object id. */
    public Map<ObjectKey, Long> registeredNames(long databaseId) {
        Map<ObjectKey, Long> out = new java.util.LinkedHashMap<>();
        jdbc.sql("SELECT schema_name, object_name, id FROM data_object WHERE database_id = :d ORDER BY schema_name, object_name")
                .param("d", databaseId)
                .query((rs, n) -> out.put(new ObjectKey(rs.getString(1), rs.getString(2)), rs.getLong(3))).list();
        return out;
    }

    public long insertObject(long databaseId, String schemaName, String objectName, String kind, String keyColumn) {
        return jdbc.sql("""
                INSERT INTO data_object (database_id, schema_name, object_name, kind, key_column)
                VALUES (:d, :s, :n, :k, :c) RETURNING id""")
                .param("d", databaseId).param("s", schemaName).param("n", objectName).param("k", kind)
                .param("c", keyColumn).query(Long.class).single();
    }

    /** Serialises concurrent refreshes of one object; returns false when the object does not exist. */
    public boolean lockObject(long id) {
        return jdbc.sql("SELECT id FROM data_object WHERE id = :id FOR UPDATE").param("id", id)
                .query(Long.class).optional().isPresent();
    }

    /** Serialises relation rebuilds for one database. */
    public void lockDatabase(long databaseId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(:d)").param("d", databaseId).query().singleValue();
    }

    public void insertSnapshot(long objectId, int version, String fingerprint, Map<String, Object> definition,
                               Map<String, Object> stats) {
        jdbc.sql("""
                INSERT INTO schema_snapshot (data_object_id, version, fingerprint, definition, stats)
                VALUES (:o, :v, :f, CAST(:def AS jsonb), CAST(:st AS jsonb))""")
                .param("o", objectId).param("v", version).param("f", fingerprint)
                .param("def", write(definition)).param("st", write(stats)).update();
    }

    public void updateStats(long objectId, int version, Map<String, Object> stats) {
        jdbc.sql("UPDATE schema_snapshot SET stats = CAST(:st AS jsonb) WHERE data_object_id = :o AND version = :v")
                .param("st", write(stats)).param("o", objectId).param("v", version).update();
    }

    public void setVersion(long objectId, int version, String keyColumn) {
        jdbc.sql("UPDATE data_object SET current_version = :v, key_column = :k, updated_at = now() WHERE id = :id")
                .param("v", version).param("k", keyColumn).param("id", objectId).update();
    }

    public Optional<CatalogViews.SchemaView> snapshot(long objectId, Integer version) {
        return jdbc.sql("""
                SELECT s.data_object_id, s.version, s.fingerprint, s.captured_at, s.definition::text, s.stats::text
                FROM schema_snapshot s JOIN data_object o ON o.id = s.data_object_id
                WHERE s.data_object_id = :o AND s.version = COALESCE(CAST(:v AS integer), o.current_version)""")
                .param("o", objectId).param("v", version)
                .query((rs, n) -> new CatalogViews.SchemaView(rs.getLong(1), rs.getInt(2), rs.getString(3),
                        rs.getObject(4, OffsetDateTime.class).toInstant(), read(rs.getString(5)), read(rs.getString(6))))
                .optional();
    }

    /**
     * Recreates the relations of one database from the current snapshots: a row exists only when the child's
     * foreign key points at a table that is also registered. Idempotent; run at register and at refresh.
     */
    public void rebuildRelations(long databaseId) {
        jdbc.sql("""
                DELETE FROM object_relation WHERE child_object_id IN (SELECT id FROM data_object WHERE database_id = :d)
                   OR parent_object_id IN (SELECT id FROM data_object WHERE database_id = :d)""")
                .param("d", databaseId).update();
        jdbc.sql("""
                INSERT INTO object_relation (parent_object_id, child_object_id, constraint_name, child_columns, parent_columns)
                SELECT p.id, c.id, fk ->> 'name', fk -> 'columns', fk -> 'refColumns'
                FROM data_object c
                JOIN schema_snapshot s ON s.data_object_id = c.id AND s.version = c.current_version
                CROSS JOIN LATERAL jsonb_array_elements(COALESCE(s.definition -> 'foreignKeys', '[]'::jsonb)) fk
                JOIN data_object p ON p.database_id = c.database_id
                                  AND p.schema_name = fk ->> 'refSchema' AND p.object_name = fk ->> 'refTable'
                WHERE c.database_id = :d""").param("d", databaseId).update();
    }

    public List<CatalogViews.RelationView> relationsOf(long objectId) {
        return jdbc.sql("""
                SELECT r.id, r.parent_object_id, p.object_name, r.child_object_id, c.object_name, r.constraint_name,
                       r.child_columns::text, r.parent_columns::text
                FROM object_relation r
                JOIN data_object p ON p.id = r.parent_object_id
                JOIN data_object c ON c.id = r.child_object_id
                WHERE r.parent_object_id = :o OR r.child_object_id = :o
                ORDER BY r.id""").param("o", objectId)
                .query((rs, n) -> new CatalogViews.RelationView(rs.getLong(1), rs.getLong(2), rs.getString(3),
                        rs.getLong(4), rs.getString(5), rs.getString(6), strings(rs.getString(7)), strings(rs.getString(8))))
                .list();
    }

    private CatalogViews.ObjectView objectView(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new CatalogViews.ObjectView(rs.getLong("id"), rs.getLong("database_id"), rs.getLong("environment_id"),
                rs.getString("database_name"), rs.getString("schema_name"), rs.getString("object_name"),
                rs.getString("kind"), rs.getString("key_column"), rs.getInt("current_version"),
                rs.getString("fingerprint"), rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant());
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("not serialisable", e);
        }
    }

    private Map<String, Object> read(String text) {
        try {
            return json.readValue(text, MAP);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("stored JSON is invalid", e);
        }
    }

    private List<String> strings(String text) {
        try {
            return json.readValue(text, STRINGS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("stored JSON is invalid", e);
        }
    }
}

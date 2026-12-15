package com.lifetrenz.darp.registry;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class RegistryRepository {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() { };

    /** A database row together with its environment code. */
    public record DatabaseRow(long id, long environmentId, String environmentCode, String name,
                              DatabaseRole role, DatabaseType type, boolean active, Map<String, Object> options) {
    }

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public RegistryRepository(DataSource dataSource, ObjectMapper json) {
        this.jdbc = JdbcClient.create(dataSource);
        this.json = json;
    }

    public long upsertEnvironment(String code, String name) {
        return jdbc.sql("""
                INSERT INTO environment (code, name, active) VALUES (:code, :name, true)
                ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, active = true, updated_at = now()
                RETURNING id""").param("code", code).param("name", name).query(Long.class).single();
    }

    public void deactivateEnvironmentsExcept(Set<String> codes) {
        for (var row : jdbc.sql("SELECT id, code FROM environment WHERE active").query(
                (rs, n) -> Map.entry(rs.getLong("id"), rs.getString("code"))).list()) {
            if (!codes.contains(row.getValue())) {
                jdbc.sql("UPDATE environment SET active = false, updated_at = now() WHERE id = :id")
                        .param("id", row.getKey()).update();
            }
        }
    }

    public void upsertDatabase(long environmentId, String name, DatabaseRole role, DatabaseType type,
                               Map<String, Object> options) {
        jdbc.sql("""
                INSERT INTO database_conn (environment_id, name, role, type, options, active)
                VALUES (:env, :name, :role, :type, CAST(:options AS jsonb), true)
                ON CONFLICT (environment_id, name) DO UPDATE
                  SET role = EXCLUDED.role, type = EXCLUDED.type, options = EXCLUDED.options,
                      active = true, updated_at = now()""")
                .param("env", environmentId).param("name", name).param("role", role.name())
                .param("type", type.name()).param("options", toJson(options)).update();
    }

    public void deactivateDatabasesExcept(long environmentId, Set<String> names) {
        for (var row : jdbc.sql("SELECT id, name FROM database_conn WHERE environment_id = :e AND active")
                .param("e", environmentId).query((rs, n) -> Map.entry(rs.getLong("id"), rs.getString("name"))).list()) {
            if (!names.contains(row.getValue())) {
                jdbc.sql("UPDATE database_conn SET active = false, updated_at = now() WHERE id = :id")
                        .param("id", row.getKey()).update();
            }
        }
    }

    /** Environments absent from the YAML take their databases with them. */
    public void deactivateDatabasesOfInactiveEnvironments() {
        jdbc.sql("""
                UPDATE database_conn SET active = false, updated_at = now()
                WHERE active AND environment_id IN (SELECT id FROM environment WHERE NOT active)""").update();
    }

    public void upsertStorage(String name, String root) {
        jdbc.sql("""
                INSERT INTO storage_location (name, root, active) VALUES (:name, :root, true)
                ON CONFLICT (name) DO UPDATE SET root = EXCLUDED.root, active = true, updated_at = now()""")
                .param("name", name).param("root", root).update();
    }

    public void deactivateStorageExcept(Set<String> names) {
        Set<String> toDeactivate = new HashSet<>(jdbc.sql("SELECT name FROM storage_location WHERE active")
                .query(String.class).list());
        toDeactivate.removeAll(names);
        for (String name : toDeactivate) {
            jdbc.sql("UPDATE storage_location SET active = false, updated_at = now() WHERE name = :n")
                    .param("n", name).update();
        }
    }

    public List<Views.EnvironmentView> environments() {
        return jdbc.sql("SELECT id, code, name, active FROM environment ORDER BY id")
                .query((rs, n) -> new Views.EnvironmentView(rs.getLong("id"), rs.getString("code"),
                        rs.getString("name"), rs.getBoolean("active"))).list();
    }

    public boolean environmentExists(long id) {
        return jdbc.sql("SELECT count(*) FROM environment WHERE id = :id").param("id", id).query(Long.class).single() > 0;
    }

    public List<DatabaseRow> databasesOf(long environmentId) {
        return databaseRows(" WHERE d.environment_id = :id ORDER BY d.id", environmentId);
    }

    public Optional<DatabaseRow> database(long id) {
        return databaseRows(" WHERE d.id = :id", id).stream().findFirst();
    }

    private List<DatabaseRow> databaseRows(String where, long id) {
        return jdbc.sql("""
                SELECT d.id, d.environment_id, e.code, d.name, d.role, d.type, d.active, d.options::text AS options
                FROM database_conn d JOIN environment e ON e.id = d.environment_id """ + where)
                .param("id", id).query((rs, n) -> new DatabaseRow(rs.getLong("id"), rs.getLong("environment_id"),
                        rs.getString("code"), rs.getString("name"), DatabaseRole.valueOf(rs.getString("role")),
                        DatabaseType.valueOf(rs.getString("type")), rs.getBoolean("active"),
                        fromJson(rs.getString("options")))).list();
    }

    public List<StorageRow> storageLocations() {
        return jdbc.sql("SELECT id, name, root, active FROM storage_location ORDER BY id")
                .query((rs, n) -> new StorageRow(rs.getLong("id"), rs.getString("name"), rs.getString("root"),
                        rs.getBoolean("active"))).list();
    }

    public record StorageRow(long id, String name, String root, boolean active) {
    }

    private String toJson(Map<String, Object> map) {
        try {
            return json.writeValueAsString(map);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise connection options", e);
        }
    }

    private Map<String, Object> fromJson(String text) {
        try {
            return json.readValue(text, MAP);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read connection options", e);
        }
    }
}

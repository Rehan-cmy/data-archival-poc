package com.lifetrenz.darp.archive;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Metadata-DB access for configurations. All SQL is fixed text with bound parameters. */
@Repository
public class ArchiveRepository {

    record ConfigRow(long id, long environmentId, String name, long dataObjectId, ArchiveViews.ScheduleType scheduleType,
                     String scheduleZone, boolean scheduleEnabled, boolean onHold, String holdReason, Instant createdAt,
                     Instant updatedAt) {
    }

    record VersionRow(long id, int version, ArchiveViews.Status status, long storageLocationId,
                      ArchiveViews.RuleSpec rule, int schemaVersion, Instant createdAt, Instant updatedAt,
                      Instant activatedAt, String subFolder) {
    }

    private static final String CONFIG_SELECT = "SELECT id, environment_id, name, data_object_id, schedule_type, "
            + "schedule_zone, schedule_enabled, on_hold, hold_reason, created_at, updated_at FROM archive_config ";

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public ArchiveRepository(DataSource dataSource, ObjectMapper json) {
        this.jdbc = JdbcClient.create(dataSource);
        this.json = json;
    }

    Optional<ConfigRow> config(long id) {
        return jdbc.sql(CONFIG_SELECT + "WHERE id = :id").param("id", id).query(this::configRow).optional();
    }

    /** Locks the configuration row, so lifecycle changes of one configuration happen one at a time. */
    Optional<ConfigRow> lockConfig(long id) {
        return jdbc.sql(CONFIG_SELECT + "WHERE id = :id FOR UPDATE").param("id", id).query(this::configRow).optional();
    }

    List<ConfigRow> configs(Long environmentId) {
        return jdbc.sql(CONFIG_SELECT + "WHERE CAST(:e AS bigint) IS NULL OR environment_id = :e ORDER BY id")
                .param("e", environmentId).query(this::configRow).list();
    }

    long insertConfig(long environmentId, String name, long dataObjectId, ArchiveViews.ScheduleSpec schedule, Instant now) {
        return jdbc.sql("""
                INSERT INTO archive_config (environment_id, name, data_object_id, schedule_type, schedule_zone, created_at, updated_at)
                VALUES (:e, :n, :o, :st, :sz, :t, :t) RETURNING id""")
                .param("e", environmentId).param("n", name).param("o", dataObjectId)
                .param("st", schedule == null ? null : schedule.type().name())
                .param("sz", schedule == null ? null : schedule.zone())
                .param("t", ts(now)).query(Long.class).single();
    }

    void updateConfig(long id, String name, ArchiveViews.ScheduleType type, String zone, boolean enabled,
                      boolean onHold, String holdReason, Instant now) {
        jdbc.sql("""
                UPDATE archive_config SET name = :n, schedule_type = :st, schedule_zone = :sz, schedule_enabled = :en,
                       on_hold = :h, hold_reason = :hr, updated_at = :t WHERE id = :id""")
                .param("n", name).param("st", type == null ? null : type.name()).param("sz", zone)
                .param("en", enabled).param("h", onHold).param("hr", holdReason)
                .param("t", ts(now)).param("id", id).update();
    }

    List<VersionRow> versions(long configId) {
        return jdbc.sql("""
                SELECT id, version, status, storage_location_id, definition::text AS definition, schema_version,
                       created_at, updated_at, activated_at, sub_folder
                FROM archive_config_version WHERE config_id = :c ORDER BY version""")
                .param("c", configId)
                .query((rs, n) -> {
                    OffsetDateTime activated = rs.getObject("activated_at", OffsetDateTime.class);
                    return new VersionRow(rs.getLong("id"), rs.getInt("version"),
                            ArchiveViews.Status.valueOf(rs.getString("status")), rs.getLong("storage_location_id"),
                            read(rs.getString("definition")), rs.getInt("schema_version"),
                            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                            rs.getObject("updated_at", OffsetDateTime.class).toInstant(),
                            activated == null ? null : activated.toInstant(), rs.getString("sub_folder"));
                }).list();
    }

    /** The sub-folder is written here only: a version's sub-folder is fixed when the version is created. */
    void insertDraft(long configId, int version, long storageLocationId, ArchiveViews.RuleSpec rule,
                     int schemaVersion, String subFolder, Instant now) {
        jdbc.sql("""
                INSERT INTO archive_config_version
                       (config_id, version, status, storage_location_id, definition, schema_version, sub_folder,
                        created_at, updated_at)
                VALUES (:c, :v, 'DRAFT', :s, CAST(:d AS jsonb), :sv, :f, :t, :t)""")
                .param("c", configId).param("v", version).param("s", storageLocationId).param("d", write(rule))
                .param("sv", schemaVersion).param("f", subFolder).param("t", ts(now)).update();
    }

    void updateDraft(long versionId, long storageLocationId, ArchiveViews.RuleSpec rule, int schemaVersion, Instant now) {
        jdbc.sql("""
                UPDATE archive_config_version SET storage_location_id = :s, definition = CAST(:d AS jsonb),
                       schema_version = :sv, updated_at = :t WHERE id = :id AND status = 'DRAFT'""")
                .param("s", storageLocationId).param("d", write(rule)).param("sv", schemaVersion)
                .param("t", ts(now)).param("id", versionId).update();
    }

    void activate(long versionId, int schemaVersion, Instant now) {
        jdbc.sql("""
                UPDATE archive_config_version SET status = 'ACTIVE', schema_version = :sv, activated_at = :t,
                       updated_at = :t WHERE id = :id AND status = 'DRAFT'""")
                .param("sv", schemaVersion).param("t", ts(now)).param("id", versionId).update();
    }

    /** Returns the number of versions that were ACTIVE (0 or 1). */
    int deactivate(long configId, Instant now) {
        return jdbc.sql("UPDATE archive_config_version SET status = 'INACTIVE', updated_at = :t "
                        + "WHERE config_id = :c AND status = 'ACTIVE'")
                .param("t", ts(now)).param("c", configId).update();
    }

    private ConfigRow configRow(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        String type = rs.getString("schedule_type");
        return new ConfigRow(rs.getLong("id"), rs.getLong("environment_id"), rs.getString("name"),
                rs.getLong("data_object_id"), type == null ? null : ArchiveViews.ScheduleType.valueOf(type),
                rs.getString("schedule_zone"), rs.getBoolean("schedule_enabled"), rs.getBoolean("on_hold"),
                rs.getString("hold_reason"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant());
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private String write(ArchiveViews.RuleSpec rule) {
        try {
            return json.writeValueAsString(rule);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("rule is not serialisable", e);
        }
    }

    private ArchiveViews.RuleSpec read(String text) {
        try {
            // a stored rule must stay readable (activated versions cannot be rewritten), so unknown fields are ignored
            return json.readerFor(ArchiveViews.RuleSpec.class)
                    .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(text);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("stored rule is invalid", e);
        }
    }
}

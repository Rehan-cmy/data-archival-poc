package com.lifetrenz.darp.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * V4_1 applies over an existing draft (migrated to V4 first), and its checks refuse a hold reason on a
 * configuration that is not on hold and a sub-folder that is not a plain relative path.
 */
@Testcontainers
class ConfigAdditionsMigrationTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    private static Flyway flyway(String target) {
        var config = Flyway.configure().dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword())
                .schemas("darp").locations("classpath:db/migration");
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    @Test
    void v41AppliesOverAnExistingDraftAndItsChecksRefuseBadValues() throws Exception {
        flyway("4").migrate();
        try (Connection c = PG.createConnection(""); Statement s = c.createStatement()) {
            s.execute("SET search_path TO darp");
            // seed the rows without the foreign keys and triggers of the parents: this is a migration test
            s.execute("SET session_replication_role = replica");
            s.execute("INSERT INTO archive_config (environment_id, name, data_object_id, created_at, updated_at)"
                    + " VALUES (1, 'before-v41', 1, now(), now())");
            s.execute("INSERT INTO archive_config_version (config_id, version, status, storage_location_id, definition,"
                    + " schema_version, created_at, updated_at) VALUES (1, 1, 'DRAFT', 1, '{}', 1, now(), now())");
            s.execute("SET session_replication_role = origin");

            flyway(null).migrate();

            try (ResultSet rs = s.executeQuery("SELECT status, sub_folder FROM archive_config_version WHERE config_id = 1")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("status")).isEqualTo("DRAFT");
                assertThat(rs.getString("sub_folder")).isNull();
            }
            assertThatThrownBy(() -> s.execute("UPDATE archive_config SET hold_reason = 'x' WHERE id = 1"))
                    .hasMessageContaining("archive_config_hold_reason_needs_hold");
            for (String bad : List.of("../x", "/a", "A", "a/../b", "a/", "a//b", "a b", "a".repeat(61))) {
                assertThatThrownBy(() -> s.execute("UPDATE archive_config_version SET sub_folder = '" + bad
                        + "' WHERE config_id = 1")).as(bad).hasMessageContaining("archive_config_version_sub_folder_form");
            }
            s.execute("UPDATE archive_config_version SET sub_folder = '" + "a".repeat(60) + "' WHERE config_id = 1");
            s.execute("UPDATE archive_config_version SET sub_folder = 'slices/pg' WHERE config_id = 1");

            s.execute("UPDATE archive_config SET on_hold = true, hold_reason = '" + "x".repeat(200)
                    + "' WHERE id = 1");
            assertThatThrownBy(() -> s.execute("UPDATE archive_config SET hold_reason = '" + "x".repeat(201)
                    + "' WHERE id = 1")).hasMessageContaining("archive_config_hold_reason_length");
        }
    }
}

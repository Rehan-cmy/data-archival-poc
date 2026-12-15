package com.lifetrenz.darp.registry;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The committed config/connections.yml: shape, and read-only pools for every non-target role. */
class RealConfigTest {

    private static ConnectionsConfig load() {
        return ConnectionsLoader.load(Path.of("..", "config", "connections.yml").toAbsolutePath().normalize(),
                name -> Optional.of("x"));
    }

    @Test
    void declaresTheSixLocalConnections() {
        var dbs = load().environments().get(0).databases();
        assertThat(dbs).extracting(ConnectionsConfig.DatabaseEntry::name).containsExactly(
                "core", "ipd-service", "ipd-clinical", "ipd-writer-test", "ipd-restore", "ipd-clinical-restore");
        var writer = load().find("local", "ipd-writer-test").orElseThrow();
        assertThat(writer.role()).isEqualTo(DatabaseRole.SOURCE);
        assertThat(writer.username()).isEqualTo("darp_writer_test");
    }

    @Test
    void everyPostgresConnectionExceptRestoreTargetsGetsAReadOnlyPool() {
        SourceConnectionFactory factory = new SourceConnectionFactory(500);
        try {
            long id = 0;
            for (var d : load().environments().get(0).databases()) {
                if (d.type() != DatabaseType.POSTGRESQL) {
                    continue;
                }
                var c = new ResolvedConnection(++id, d.name(), d.role(), d.type(), d.url(), d.username(), "x", null, null);
                boolean readOnly = ((HikariDataSource) factory.postgres(c)).isReadOnly();
                assertThat(readOnly).as(d.name()).isEqualTo(d.role() != DatabaseRole.RESTORE_TARGET);
            }
        } finally {
            factory.close();
        }
    }
}

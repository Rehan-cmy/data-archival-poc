package com.lifetrenz.darp.registry;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ServerSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** No Docker needed: a closed local port must give reachable=false and canWrite=null (never false). */
class UnreachableConnectionTest {

    private static final String LEAK_PROBE = "pw-" + java.util.UUID.randomUUID();
    private final SourceConnectionFactory factory = new SourceConnectionFactory(500);

    @AfterEach
    void close() {
        factory.close();
    }

    private static int closedPort() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            return s.getLocalPort();
        }
    }

    @Test
    void postgresUnreachableGivesNullCanWriteAndASafeReason() throws Exception {
        ResolvedConnection c = new ResolvedConnection(1, "core", DatabaseRole.CORE_ORG, DatabaseType.POSTGRESQL,
                "jdbc:postgresql://127.0.0.1:" + closedPort() + "/core", "darp_reader", LEAK_PROBE, null, null);
        ConnectionTestResult r = new PgConnectionTester(factory).test(c);
        assertThat(r.reachable()).isFalse();
        assertThat(r.canWrite()).isNull();
        assertThat(r.reason()).isNotBlank().doesNotContain(LEAK_PROBE).doesNotContain("darp_reader");
    }

    @Test
    void mongoUnreachableGivesNullCanWriteAndASafeReason() throws Exception {
        ResolvedConnection c = new ResolvedConnection(2, "clin", DatabaseRole.SOURCE, DatabaseType.MONGODB, null, null, null,
                "mongodb://darp_reader:" + LEAK_PROBE + "@127.0.0.1:" + closedPort() + "/?authSource=admin", "D");
        ConnectionTestResult r = new MongoConnectionTester(factory).test(c);
        assertThat(r.reachable()).isFalse();
        assertThat(r.canWrite()).isNull();
        assertThat(r.reason()).isNotBlank().doesNotContain(LEAK_PROBE).doesNotContain("darp_reader");
    }

    @Test
    void resolvedConnectionNeverPrintsSecrets() {
        ResolvedConnection c = new ResolvedConnection(3, "x", DatabaseRole.SOURCE, DatabaseType.POSTGRESQL,
                "jdbc:postgresql://h/d", "u", LEAK_PROBE, "mongodb://u:" + LEAK_PROBE + "@h", "D");
        assertThat(c.toString()).doesNotContain(LEAK_PROBE);
    }
}

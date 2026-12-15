package com.lifetrenz.darp.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.lifetrenz.darp.registry.DatabaseRole;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ResolvedConnection;
import com.lifetrenz.darp.registry.SourceConnectionFactory;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Which real PostgreSQL changes move the fingerprint and which must not. Every test runs the real introspector
 * against a real server (no fakes): it fingerprints a table, changes the table with DDL or DML, and fingerprints
 * it again. Each table is used by one test only. Tables hold synthetic values only.
 */
@Testcontainers(disabledWithoutDocker = true)
class PgFingerprintSensitivityTest {

    private static final String PW = UUID.randomUUID().toString();

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("ipd").withUsername("tester").withPassword(PW);

    static SourceConnectionFactory factory;
    static PgSchemaIntrospector introspector;
    static ResolvedConnection conn;
    static String url;

    @BeforeAll
    static void setUp() {
        url = PG.getJdbcUrl().replace("localhost", "127.0.0.1");
        factory = new SourceConnectionFactory(3000);
        introspector = new PgSchemaIntrospector(factory);
        conn = new ResolvedConnection(1, "ipd-service", DatabaseRole.SOURCE, DatabaseType.POSTGRESQL, url, "tester", PW,
                null, null);
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static void ddl(String... statements) throws SQLException {
        try (Connection c = DriverManager.getConnection(url, "tester", PW); Statement st = c.createStatement()) {
            for (String s : statements) {
                st.execute(s);
            }
        }
    }

    private static String fingerprint(String table) {
        return CanonicalJson.fingerprint(introspector.introspect(conn, table).orElseThrow().definition());
    }

    /** Fingerprint before and after; the first is also checked to be repeatable so a difference is the change. */
    private static String[] beforeAndAfter(String table, String... changes) throws SQLException {
        String before = fingerprint(table);
        assertThat(fingerprint(table)).as("unchanged table gives the same fingerprint").isEqualTo(before);
        ddl(changes);
        return new String[] {before, fingerprint(table)};
    }

    @Test
    void nullabilityChangeChangesTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_null (id bigint PRIMARY KEY, v integer)");

        String[] fp = beforeAndAfter("t_null", "ALTER TABLE t_null ALTER COLUMN v SET NOT NULL");

        assertThat(fp[1]).isNotEqualTo(fp[0]);
    }

    @Test
    void primaryKeyChangeChangesTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_pk (a bigint, b bigint NOT NULL, CONSTRAINT t_pk_pkey PRIMARY KEY (a))");

        String[] fp = beforeAndAfter("t_pk",
                "ALTER TABLE t_pk DROP CONSTRAINT t_pk_pkey",
                "ALTER TABLE t_pk ADD CONSTRAINT t_pk_pkey PRIMARY KEY (b)");

        assertThat(fp[1]).isNotEqualTo(fp[0]);
    }

    @Test
    void foreignKeyChangeChangesTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_fk_parent (id bigint PRIMARY KEY)",
                "CREATE TABLE t_fk (id bigint PRIMARY KEY, parent_id bigint)");

        String[] fp = beforeAndAfter("t_fk",
                "ALTER TABLE t_fk ADD CONSTRAINT t_fk_parent_fk FOREIGN KEY (parent_id) REFERENCES t_fk_parent (id)");

        assertThat(fp[1]).isNotEqualTo(fp[0]);
    }

    @Test
    void indexChangeChangesTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_ix (id bigint PRIMARY KEY, v integer)");

        String[] fp = beforeAndAfter("t_ix", "CREATE INDEX t_ix_v ON t_ix (v)");

        assertThat(fp[1]).isNotEqualTo(fp[0]);
    }

    @Test
    void columnTypeChangeChangesTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_type (id bigint PRIMARY KEY, v integer)");

        String[] fp = beforeAndAfter("t_type", "ALTER TABLE t_type ALTER COLUMN v TYPE bigint");

        assertThat(fp[1]).isNotEqualTo(fp[0]);
    }

    @Test
    void columnDefaultChangeDoesNotChangeTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_default (id bigint PRIMARY KEY, v integer, w text)");
        String before = fingerprint("t_default");

        ddl("ALTER TABLE t_default ALTER COLUMN v SET DEFAULT 7",
                "ALTER TABLE t_default ALTER COLUMN w SET DEFAULT 'x'");
        assertThat(fingerprint("t_default")).as("default added").isEqualTo(before);

        ddl("ALTER TABLE t_default ALTER COLUMN v SET DEFAULT 8", "ALTER TABLE t_default ALTER COLUMN w DROP DEFAULT");
        assertThat(fingerprint("t_default")).as("default changed or dropped").isEqualTo(before);
    }

    @Test
    void reAnalyzeAndRowChangesDoNotChangeTheFingerprintButMoveTheEstimate() throws SQLException {
        ddl("CREATE TABLE t_rows (id bigint PRIMARY KEY, v integer)");
        String before = fingerprint("t_rows");
        Object estimateBefore = introspector.introspect(conn, "t_rows").orElseThrow().stats().get("rowEstimate");

        ddl("INSERT INTO t_rows SELECT g, g FROM generate_series(1, 1000) g", "ANALYZE t_rows");

        Object estimateAfter = introspector.introspect(conn, "t_rows").orElseThrow().stats().get("rowEstimate");
        assertThat(estimateAfter).as("the estimate really moved, so the test can tell").isNotEqualTo(estimateBefore);
        assertThat(fingerprint("t_rows")).isEqualTo(before);
    }
}

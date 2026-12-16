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
import java.util.TimeZone;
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
    void addingChangingAndDroppingAColumnDefaultEachChangeTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_default (id bigint PRIMARY KEY, v integer)");

        String[] added = beforeAndAfter("t_default", "ALTER TABLE t_default ALTER COLUMN v SET DEFAULT 7");
        String[] changed = beforeAndAfter("t_default", "ALTER TABLE t_default ALTER COLUMN v SET DEFAULT 8");
        String[] dropped = beforeAndAfter("t_default", "ALTER TABLE t_default ALTER COLUMN v DROP DEFAULT");

        assertThat(added[1]).as("default added").isNotEqualTo(added[0]);
        assertThat(changed[1]).as("default changed").isNotEqualTo(changed[0]);
        assertThat(dropped[1]).as("default dropped").isNotEqualTo(dropped[0]);
        assertThat(dropped[1]).as("back to no default").isEqualTo(added[0]);
    }

    @Test
    void aChangedGeneratedExpressionChangesTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_gen (id bigint PRIMARY KEY, v integer, g integer GENERATED ALWAYS AS (v * 2) STORED)");

        String[] fp = beforeAndAfter("t_gen", "ALTER TABLE t_gen DROP COLUMN g",
                "ALTER TABLE t_gen ADD COLUMN g integer GENERATED ALWAYS AS (v * 3) STORED");

        assertThat(fp[1]).isNotEqualTo(fp[0]);
    }

    @Test
    void aChangedIndexPredicateChangesTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_partial (id bigint PRIMARY KEY, v integer)",
                "CREATE INDEX t_partial_v ON t_partial (v) WHERE v > 1");

        String[] fp = beforeAndAfter("t_partial", "DROP INDEX t_partial_v",
                "CREATE INDEX t_partial_v ON t_partial (v) WHERE v > 2");

        assertThat(fp[1]).isNotEqualTo(fp[0]);
    }

    /** The server writes defaults and predicates according to the session; the fingerprint must not depend on it. */
    @Test
    void theSessionSearchPathAndTimeZoneDoNotChangeTheFingerprint() throws SQLException {
        ddl("CREATE TYPE mood AS ENUM ('ok')",
                "CREATE TABLE t_session (id bigserial PRIMARY KEY, m mood DEFAULT 'ok', "
                        + "at timestamptz DEFAULT '2020-01-01 00:00:00+00', span interval DEFAULT '1 day 2 hours')",
                "CREATE INDEX t_session_at ON t_session (id) WHERE at > '2020-01-01 00:00:00+00'");

        TimeZone original = TimeZone.getDefault();
        try {
            // the driver sends the JVM zone when it opens a connection; a new connection id opens a new pool.
            // Both zones are set here, so they differ on every machine.
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
            ResolvedConnection baseline = new ResolvedConnection(8, "ipd-service", DatabaseRole.SOURCE,
                    DatabaseType.POSTGRESQL, url, "tester", PW, null, null);
            String expected = CanonicalJson.fingerprint(introspector.introspect(baseline, "t_session").orElseThrow()
                    .definition());

            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"));
            ResolvedConnection elsewhere = new ResolvedConnection(9, "ipd-service", DatabaseRole.SOURCE,
                    DatabaseType.POSTGRESQL, url + (url.contains("?") ? "&" : "?")
                    + "options=-c%20search_path%3Dpg_catalog%20-c%20IntervalStyle%3Diso_8601", "tester", PW, null, null);

            assertThat(CanonicalJson.fingerprint(introspector.introspect(elsewhere, "t_session").orElseThrow()
                    .definition())).isEqualTo(expected);
        } finally {
            TimeZone.setDefault(original);
        }
    }

    /** The fingerprint through a session that starts with {@code setting} must equal the usual one. */
    private static void assertSameUnder(String table, String setting) {
        String expected = fingerprint(table);
        ResolvedConnection other = new ResolvedConnection(10, "ipd-service", DatabaseRole.SOURCE,
                DatabaseType.POSTGRESQL, url + (url.contains("?") ? "&" : "?") + "options=-c%20"
                + setting.replace("=", "%3D"), "tester", PW, null, null);

        assertThat(CanonicalJson.fingerprint(introspector.introspect(other, table).orElseThrow().definition()))
                .as(setting).isEqualTo(expected);
    }

    @Test
    void quoteAllIdentifiersDoesNotChangeTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_quote (id bigint PRIMARY KEY, v text DEFAULT 'a')");

        assertSameUnder("t_quote", "quote_all_identifiers=on");
    }

    @Test
    void standardConformingStringsDoesNotChangeTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_strings (id bigint PRIMARY KEY, v text DEFAULT E'a\\\\b')",
                "CREATE INDEX t_strings_v ON t_strings (id) WHERE v <> E'c\\\\d'");

        assertSameUnder("t_strings", "standard_conforming_strings=off");
    }

    @Test
    void byteaOutputDoesNotChangeTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_bytea (id bigint PRIMARY KEY, v bytea DEFAULT decode('4142', 'hex'), "
                + "w bytea DEFAULT '\\x4142'::bytea)");

        assertSameUnder("t_bytea", "bytea_output=escape");
    }

    @Test
    void extraFloatDigitsDoesNotChangeTheFingerprint() throws SQLException {
        ddl("CREATE TABLE t_float (id bigint PRIMARY KEY, v float8 DEFAULT '0.30000000000000004'::float8)");

        assertSameUnder("t_float", "extra_float_digits=-15");
    }

    @Test
    void reAnalyzeAndRowChangesDoNotChangeTheFingerprintButMoveTheEstimate() throws SQLException {
        ddl("CREATE TABLE t_rows (id bigint PRIMARY KEY, v integer DEFAULT 7)");
        String before = fingerprint("t_rows");
        Object estimateBefore = introspector.introspect(conn, "t_rows").orElseThrow().stats().get("rowEstimate");

        ddl("INSERT INTO t_rows SELECT g, g FROM generate_series(1, 1000) g", "ANALYZE t_rows");

        Object estimateAfter = introspector.introspect(conn, "t_rows").orElseThrow().stats().get("rowEstimate");
        assertThat(estimateAfter).as("the estimate really moved, so the test can tell").isNotEqualTo(estimateBefore);
        assertThat(fingerprint("t_rows")).isEqualTo(before);
    }
}

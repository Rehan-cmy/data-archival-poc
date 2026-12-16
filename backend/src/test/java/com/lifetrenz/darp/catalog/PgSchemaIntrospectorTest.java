package com.lifetrenz.darp.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.lifetrenz.darp.registry.DatabaseRole;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ResolvedConnection;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The real PostgreSQL introspector against a throw-away server (the one real-but-safe test of the seam). */
@Testcontainers(disabledWithoutDocker = true)
class PgSchemaIntrospectorTest {

    private static final String PW = UUID.randomUUID().toString();

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("ipd").withUsername("tester").withPassword(PW);

    static com.lifetrenz.darp.registry.SourceConnectionFactory factory;
    static PgSchemaIntrospector introspector;
    static ResolvedConnection conn;

    @BeforeAll
    static void setUp() throws Exception {
        String url = PG.getJdbcUrl().replace("localhost", "127.0.0.1");
        try (Connection c = DriverManager.getConnection(url, "tester", PW); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE public.activity_audit (id bigint PRIMARY KEY, activity_type varchar(20) NOT NULL, "
                    + "amount numeric(12,2), created timestamp without time zone, junk int)");
            st.execute("ALTER TABLE public.activity_audit DROP COLUMN junk");
            st.execute("CREATE INDEX ix_audit_type ON public.activity_audit (activity_type, created)");
            st.execute("CREATE TABLE public.activity_audit_change (id bigint PRIMARY KEY, "
                    + "audit_id bigint NOT NULL, CONSTRAINT fk_change_audit FOREIGN KEY (audit_id) REFERENCES public.activity_audit (id))");
            st.execute("CREATE TABLE public.two_keys (a bigint, b bigint, PRIMARY KEY (a, b))");
            st.execute("CREATE TABLE public.no_key (a bigint)");
            st.execute("CREATE VIEW public.a_view AS SELECT id FROM public.activity_audit");
            st.execute("CREATE SCHEMA other");
            st.execute("CREATE TABLE other.elsewhere (id bigint PRIMARY KEY)");
            st.execute("INSERT INTO public.activity_audit VALUES (1, 'X', 1.50, now())");
        }
        factory = new com.lifetrenz.darp.registry.SourceConnectionFactory(3000);
        introspector = new PgSchemaIntrospector(factory);
        conn = new ResolvedConnection(1, "ipd-service", DatabaseRole.SOURCE, DatabaseType.POSTGRESQL, url, "tester", PW, null, null);
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    @Test
    void availableListsUserTablesOfThePublicSchemaOnly() {
        List<String> names = introspector.available(conn).stream().map(AvailableObject::name).toList();

        assertThat(names).containsExactly("activity_audit", "activity_audit_change", "no_key", "two_keys");
    }

    @Test
    void columnTypesAreRecordedExactlyInOrderAndDroppedColumnsAreGone() {
        ObjectSchema s = introspector.introspect(conn, "activity_audit").orElseThrow();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cols = (List<Map<String, Object>>) s.definition().get("columns");
        assertThat(cols).extracting(c -> c.get("name")).containsExactly("id", "activity_type", "amount", "created");
        assertThat(cols).extracting(c -> c.get("type")).containsExactly(
                "bigint", "character varying(20)", "numeric(12,2)", "timestamp without time zone");
        assertThat(cols).extracting(c -> c.get("udt")).containsExactly("int8", "varchar", "numeric", "timestamp");
        assertThat(cols).extracting(c -> c.get("nullable")).containsExactly(false, false, true, true);
        assertThat(s.primaryKey()).containsExactly("id");
        assertThat(s.schemaName()).isEqualTo("public");
    }

    @Test
    void everyColumnCarriesItsDefaultAndItsGeneratedExpressionUnderSeparateKeys() throws Exception {
        try (Connection c = DriverManager.getConnection(PG.getJdbcUrl().replace("localhost", "127.0.0.1"), "tester", PW);
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE other.defaults (id bigint PRIMARY KEY, plain integer, fixed integer DEFAULT 7, "
                    + "doubled integer GENERATED ALWAYS AS (plain * 2) STORED)");
        }
        ObjectSchema s = new PgSchemaIntrospector(factory, "other").introspect(conn, "defaults").orElseThrow();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cols = (List<Map<String, Object>>) s.definition().get("columns");
        assertThat(cols).extracting(c -> c.get("name")).containsExactly("id", "plain", "fixed", "doubled");
        assertThat(cols).allSatisfy(c -> assertThat(c).containsKeys("default", "generated"));
        assertThat(cols).extracting(c -> c.get("default")).containsExactly(null, null, "7", null);
        assertThat(cols).extracting(c -> c.get("generated")).containsExactly(null, null, null, "(plain * 2)");
    }

    @Test
    void foreignKeysAndIndexesComeFromTheCatalogs() {
        ObjectSchema child = introspector.introspect(conn, "activity_audit_change").orElseThrow();
        ObjectSchema parent = introspector.introspect(conn, "activity_audit").orElseThrow();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fks = (List<Map<String, Object>>) child.definition().get("foreignKeys");
        assertThat(fks).hasSize(1);
        assertThat(fks.get(0)).containsEntry("name", "fk_change_audit").containsEntry("refSchema", "public")
                .containsEntry("refTable", "activity_audit").containsEntry("columns", List.of("audit_id"))
                .containsEntry("refColumns", List.of("id"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ix = (List<Map<String, Object>>) parent.definition().get("indexes");
        assertThat(ix).extracting(i -> i.get("name")).containsExactly("activity_audit_pkey", "ix_audit_type");
        assertThat((String) ix.get(1).get("definition")).contains("(activity_type, created)");
    }

    @Test
    void compositeAndMissingKeysAreReportedAsTheyAre() {
        assertThat(introspector.introspect(conn, "two_keys").orElseThrow().primaryKey()).containsExactly("a", "b");
        assertThat(introspector.introspect(conn, "no_key").orElseThrow().primaryKey()).isEmpty();
    }

    @Test
    void unknownViewAndOtherSchemaObjectsAreNotFound() {
        assertThat(introspector.introspect(conn, "a_view")).isEmpty();
        assertThat(introspector.introspect(conn, "elsewhere")).isEmpty();
        assertThat(introspector.introspect(conn, "nope")).isEmpty();
    }

    @Test
    void aHostileNameIsOnlyEverABoundParameter() {
        assertThat(introspector.introspect(conn, "activity_audit'; DROP TABLE public.activity_audit; --")).isEmpty();
        assertThat(introspector.introspect(conn, "activity_audit\" CASCADE")).isEmpty();
        assertThat(introspector.introspect(conn, "activity_audit")).isPresent();
    }

    @Test
    void theFingerprintIsStableAcrossRepeatedIntrospectionAndIgnoresRowEstimates() throws Exception {
        String before = CanonicalJson.fingerprint(introspector.introspect(conn, "activity_audit").orElseThrow().definition());
        try (Connection c = DriverManager.getConnection(PG.getJdbcUrl().replace("localhost", "127.0.0.1"), "tester", PW);
             Statement st = c.createStatement()) {
            st.execute("INSERT INTO public.activity_audit SELECT g, 'Y', 1, now() FROM generate_series(2, 500) g");
            st.execute("ANALYZE public.activity_audit");
        }
        ObjectSchema after = introspector.introspect(conn, "activity_audit").orElseThrow();

        assertThat(CanonicalJson.fingerprint(after.definition())).isEqualTo(before);
        assertThat(after.stats().get("rowEstimate")).isNotNull();
    }

    @Test
    void theSchemaNameIsAConfigurationValueNotAConstantInTheQueries() {
        PgSchemaIntrospector other = new PgSchemaIntrospector(factory, "other");

        assertThat(other.available(conn)).extracting(AvailableObject::name).contains("elsewhere")
                .doesNotContain("activity_audit");
        assertThat(other.introspect(conn, "elsewhere").orElseThrow().schemaName()).isEqualTo("other");
    }
}

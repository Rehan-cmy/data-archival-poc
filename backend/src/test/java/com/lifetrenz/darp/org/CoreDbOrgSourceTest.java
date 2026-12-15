package com.lifetrenz.darp.org;

import static org.assertj.core.api.Assertions.assertThat;

import com.lifetrenz.darp.registry.DatabaseRole;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ResolvedConnection;
import com.lifetrenz.darp.registry.SourceConnectionFactory;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The one real integration test on the core-DB seam. Skipped, and reported as skipped, without Docker. */
@Testcontainers(disabledWithoutDocker = true)
class CoreDbOrgSourceTest {

    private static final String PW = UUID.randomUUID().toString();

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("core").withUsername("reader").withPassword(PW);

    static SourceConnectionFactory factory;
    static OrgSnapshot snapshot;

    @BeforeAll
    static void seedAndRead() throws Exception {
        String url = PG.getJdbcUrl().replace("localhost", "127.0.0.1");
        try (Connection c = DriverManager.getConnection(url, "reader", PW); Statement st = c.createStatement()) {
            // DDL and seed follow plan 5.2 (the plan gives names and nullability, not types).
            st.execute("CREATE TABLE customer (id bigint PRIMARY KEY, name text, active boolean)");
            st.execute("CREATE TABLE customer_business (id bigint PRIMARY KEY, name text, identifier text, active boolean, customer_id bigint, customer_name text)");
            st.execute("CREATE TABLE system_master (id bigint PRIMARY KEY, name_en text, identifier_code text, type_identifier text, active boolean)");
            st.execute("CREATE TABLE customer_business_site (id bigint PRIMARY KEY, name text, aliasname text, active boolean, customer_business_id bigint, customer_business_name text, region_id bigint, region text, time_zone text, is_lab boolean, is_external_clinic boolean)");
            st.execute("INSERT INTO customer VALUES (1,'C1',true),(2,'C2',true)");
            st.execute("INSERT INTO customer_business VALUES (11,'B11','BUS-11',true,1,'C1'),(21,'B21','BUS-21',true,2,'C2')");
            st.execute("INSERT INTO system_master VALUES (501,'Region North','RG-N','REGN',true),(502,'Region South','RG-S','REGN',true),(901,'Not a region','CT-1','CITY',true)");
            st.execute("INSERT INTO customer_business_site VALUES "
                    + "(111,'S111','a',true,11,'B11',501,'STALE TEXT','Asia/Dubai',false,false),"
                    + "(112,'S112','a',true,11,'B11',NULL,NULL,'Asia/Dubai',false,false),"
                    + "(113,'S113','a',true,11,'B11',502,'Region South',NULL,false,false),"
                    + "(211,'S211','a',true,21,'B21',501,'Region North','Asia/Dubai',true,true)");
        }
        factory = new SourceConnectionFactory(3000);
        ResolvedConnection core = new ResolvedConnection(1, "core", DatabaseRole.CORE_ORG, DatabaseType.POSTGRESQL,
                url, "reader", PW, null, null);
        snapshot = new CoreDbOrgSource(factory).read(core);
    }

    @AfterAll
    static void close() {
        factory.close();
    }

    @Test
    void nonRegnSystemMasterRowIsIgnored() {
        assertThat(snapshot.regions()).extracting(OrgRows.RegionRow::id).containsExactlyInAnyOrder(501L, 502L);
    }

    @Test
    void readsAllFourTablesWithoutReshapingValues() {
        assertThat(snapshot.customers()).hasSize(2);
        assertThat(snapshot.businesses()).extracting(OrgRows.BusinessRow::customerId).containsExactlyInAnyOrder(1L, 2L);
        assertThat(snapshot.sites()).hasSize(4);
        var s112 = snapshot.sites().stream().filter(s -> s.id() == 112).findFirst().orElseThrow();
        var s113 = snapshot.sites().stream().filter(s -> s.id() == 113).findFirst().orElseThrow();
        var s111 = snapshot.sites().stream().filter(s -> s.id() == 111).findFirst().orElseThrow();
        assertThat(s112.regionId()).isNull();
        assertThat(s113.timeZone()).isNull();
        assertThat(s111.timeZone()).isEqualTo("Asia/Dubai");
        assertThat(snapshot.sites().stream().filter(s -> s.id() == 211).findFirst().orElseThrow().isLab()).isTrue();
        assertThat(snapshot.regions().stream().filter(r -> r.id() == 501).findFirst().orElseThrow().name()).isEqualTo("Region North");
    }

    @Test
    void theCoreConnectionStaysReadOnly() throws Exception {
        ResolvedConnection core = new ResolvedConnection(2, "core", DatabaseRole.CORE_ORG, DatabaseType.POSTGRESQL,
                PG.getJdbcUrl().replace("localhost", "127.0.0.1"), "reader", PW, null, null);
        try (Connection c = factory.postgres(core).getConnection(); Statement st = c.createStatement()) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> st.execute("DELETE FROM customer"))
                    .hasMessageContaining("read-only");
        }
    }
}

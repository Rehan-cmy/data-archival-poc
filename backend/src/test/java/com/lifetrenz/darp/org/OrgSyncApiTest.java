package com.lifetrenz.darp.org;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lifetrenz.darp.registry.EnvSource;
import com.lifetrenz.darp.registry.ResolvedConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Org sync through the REST API with the real metadata database (Testcontainers) and a fake OrgSource.
 * The real core-DB reader is covered by CoreDbOrgSourceTest. Skipped, and reported as skipped, without Docker.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OrgSyncApiTest {

    // Throw-away values for throw-away containers, generated per run.
    private static final String META_PW = UUID.randomUUID().toString();
    private static final String CORE_PW = UUID.randomUUID().toString();
    static final Map<String, String> ENV = new ConcurrentHashMap<>();
    private static final Path BASE;

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("darp").withUsername("darp").withPassword(META_PW);

    static {
        try {
            BASE = Files.createTempDirectory("darp-org-it");
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        ENV.put("T_META_PW", META_PW);
        ENV.put("T_CORE_PW", CORE_PW);
        Files.createDirectories(BASE.resolve("config"));
        Files.writeString(BASE.resolve("config/connections.yml"), """
                storage:
                  - { name: local-default, root: ./data/archive }
                environments:
                  - code: local
                    name: Local
                    databases:
                      - { name: core, role: CORE_ORG, type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:1/core", username: reader, password: "${T_CORE_PW}" }
                  - code: nocore
                    name: No core
                    databases:
                      - { name: src, role: SOURCE, type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:1/x", username: reader, password: "${T_CORE_PW}" }
                  - code: twocore
                    name: Two core
                    databases:
                      - { name: core-a, role: CORE_ORG, type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:1/a", username: reader, password: "${T_CORE_PW}" }
                      - { name: core-b, role: CORE_ORG, type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:1/b", username: reader, password: "${T_CORE_PW}" }
                """);
        registry.add("darp.base-dir", () -> BASE.toString().replace('\\', '/'));
        registry.add("darp.meta.url", () -> PG.getJdbcUrl().replace("localhost", "127.0.0.1"));
        registry.add("darp.meta.username", () -> "darp");
        registry.add("darp.meta.password-env", () -> "T_META_PW");
    }

    /** Test double for the core-DB port: returns a prepared snapshot, can fail, and can block to hold a sync open. */
    static class FakeOrgSource implements OrgSource {
        volatile OrgSnapshot snapshot;
        volatile RuntimeException failure;
        volatile CountDownLatch entered;
        volatile CountDownLatch release;

        void reset() {
            snapshot = null;
            failure = null;
            entered = null;
            release = null;
        }

        @Override
        public OrgSnapshot read(ResolvedConnection core) {
            if (entered != null) {
                entered.countDown();
            }
            if (release != null) {
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (failure != null) {
                throw failure;
            }
            return snapshot;
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        EnvSource testEnvSource() {
            return name -> Optional.ofNullable(ENV.get(name));
        }

        @Bean
        @Primary
        FakeOrgSource fakeOrgSource() {
            return new FakeOrgSource();
        }
    }

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FakeOrgSource fake;
    @Autowired
    private OrgSyncRecovery recovery;

    @BeforeEach
    void clean() {
        fake.reset();
        jdbc.execute("TRUNCATE org_site, org_business, org_customer, org_region, org_sync_run");
        ENV.put("T_CORE_PW", CORE_PW);
    }

    // ---- fixtures: the plan 5.2 seed as the source would return it

    static OrgRows.CustomerRow c(long id) {
        return new OrgRows.CustomerRow(id, "Customer " + id, true);
    }

    static OrgRows.BusinessRow b(long id, long customerId) {
        return new OrgRows.BusinessRow(id, "Business " + id, "BUS-" + id, true, customerId);
    }

    static OrgRows.RegionRow r(long id, String name, boolean active) {
        return new OrgRows.RegionRow(id, name, "RG-" + id, active);
    }

    static OrgRows.SiteRow s(long id, long businessId, Long regionId, String tz) {
        return new OrgRows.SiteRow(id, "Site " + id, "S" + id, true, businessId, regionId, tz, false, false);
    }

    static OrgSnapshot seed() {
        return new OrgSnapshot(
                List.of(c(1), c(2)),
                List.of(b(11, 1), b(21, 2)),
                List.of(r(501, "Region North", true), r(502, "Region South", true)),
                List.of(s(111, 11, 501L, "Asia/Dubai"), s(112, 11, null, "Asia/Dubai"), s(113, 11, 502L, null),
                        s(211, 21, 501L, "Asia/Dubai")));
    }

    static OrgSnapshot without(OrgSnapshot base, long siteId) {
        List<OrgRows.SiteRow> sites = new ArrayList<>(base.sites());
        sites.removeIf(x -> x.id() == siteId);
        return new OrgSnapshot(base.customers(), base.businesses(), base.regions(), sites);
    }

    // ---- helpers

    private long env(String code) throws Exception {
        for (JsonNode e : json.readTree(rest.getForEntity("/api/v1/environments", String.class).getBody())) {
            if (e.get("code").asText().equals(code)) {
                return e.get("id").asLong();
            }
        }
        throw new AssertionError("no environment " + code);
    }

    private ResponseEntity<String> post(long envId) {
        return rest.exchange("/api/v1/environments/" + envId + "/org-sync", HttpMethod.POST, HttpEntity.EMPTY, String.class);
    }

    private JsonNode sync(long envId) throws Exception {
        ResponseEntity<String> r = post(envId);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        return json.readTree(r.getBody());
    }

    private JsonNode tree(long envId) throws Exception {
        return json.readTree(rest.getForEntity("/api/v1/environments/" + envId + "/org-tree", String.class).getBody());
    }

    private static JsonNode site(JsonNode tree, long id) {
        for (JsonNode c : tree.get("customers")) {
            for (JsonNode b : c.get("businesses")) {
                for (JsonNode s : b.get("sites")) {
                    if (s.get("id").asLong() == id) {
                        return s;
                    }
                }
            }
        }
        throw new AssertionError("site " + id + " not in tree");
    }

    private static List<String> tags(JsonNode node) {
        List<String> out = new ArrayList<>();
        node.get("tags").forEach(t -> out.add(t.asText()));
        return out;
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    // ---- tests

    @Test
    void firstSyncMatchesPAc03AndSecondSyncChangesNothing() throws Exception {
        fake.snapshot = seed();
        long local = env("local");

        JsonNode first = sync(local);
        assertThat(first.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(first.get("counts").get("customers").get("inserted").asInt()).isEqualTo(2);
        assertThat(first.get("counts").get("businesses").get("inserted").asInt()).isEqualTo(2);
        assertThat(first.get("counts").get("regions").get("inserted").asInt()).isEqualTo(2);
        assertThat(first.get("counts").get("sites").get("inserted").asInt()).isEqualTo(4);
        assertThat(first.get("totalChanges").asInt()).isEqualTo(10);

        JsonNode tree = tree(local);
        assertThat(tree.get("customers")).hasSize(2);
        assertThat(tags(site(tree, 112))).containsExactly("NO_REGION");
        assertThat(tags(site(tree, 113))).containsExactly("NO_TIME_ZONE");
        assertThat(tags(site(tree, 111))).isEmpty();
        assertThat(site(tree, 111).get("regionName").asText()).isEqualTo("Region North");
        assertThat(site(tree, 111).get("timeZone").asText()).isEqualTo("Asia/Dubai");

        JsonNode second = sync(local);
        assertThat(second.get("totalChanges").asInt()).isZero();
        assertThat(second.get("counts").get("sites").get("unchanged").asInt()).isEqualTo(4);
        assertThat(second.get("id").asLong()).isNotEqualTo(first.get("id").asLong());
    }

    @Test
    void aRowMissingFromTheSourceBecomesInactiveIsKeptAndReactivatesWhenItReturns() throws Exception {
        long local = env("local");
        fake.snapshot = seed();
        sync(local);

        fake.snapshot = without(seed(), 111);
        JsonNode gone = sync(local);
        assertThat(gone.get("counts").get("sites").get("deactivated").asInt()).isEqualTo(1);
        assertThat(count("org_site")).isEqualTo(4);
        assertThat(tags(site(tree(local), 111))).contains("INACTIVE");
        assertThat(site(tree(local), 111).get("active").asBoolean()).isFalse();
        assertThat(sync(local).get("totalChanges").asInt()).isZero();

        fake.snapshot = seed();
        JsonNode back = sync(local);
        assertThat(back.get("counts").get("sites").get("reactivated").asInt()).isEqualTo(1);
        assertThat(site(tree(local), 111).get("active").asBoolean()).isTrue();
    }

    @Test
    void deactivatingABusinessDoesNotCascadeToItsSites() throws Exception {
        long local = env("local");
        fake.snapshot = seed();
        sync(local);

        OrgSnapshot base = seed();
        fake.snapshot = new OrgSnapshot(base.customers(), List.of(b(21, 2)), base.regions(), base.sites());
        JsonNode run = sync(local);
        assertThat(run.get("counts").get("businesses").get("deactivated").asInt()).isEqualTo(1);
        assertThat(run.get("counts").get("sites").get("deactivated").asInt()).isZero();
        assertThat(run.get("orphans").asInt()).isEqualTo(3); // sites 111-113 now point at a business absent from the source
        JsonNode tree = tree(local);
        assertThat(site(tree, 111).get("active").asBoolean()).isTrue();
        assertThat(tags(tree.get("customers").get(0).get("businesses").get(0))).containsExactly("INACTIVE");
    }

    @Test
    void aRegionResolvesOnlyWhenItIsARealActiveRegnRowAndTheMasterNameWins() throws Exception {
        long local = env("local");
        OrgSnapshot base = seed();
        fake.snapshot = new OrgSnapshot(base.customers(), base.businesses(),
                List.of(r(501, "Region North", true), r(502, "Region South", false)),
                List.of(s(111, 11, 501L, "Asia/Dubai"), s(112, 11, 999L, "Asia/Dubai"), s(113, 11, 502L, "Asia/Dubai")));
        sync(local);
        JsonNode tree = tree(local);
        assertThat(tags(site(tree, 111))).isEmpty();
        assertThat(tags(site(tree, 112))).containsExactly("NO_REGION"); // region_id points at no row
        assertThat(tags(site(tree, 113))).containsExactly("NO_REGION"); // region row exists but is inactive
        assertThat(site(tree, 113).get("regionName").isNull()).isTrue();

        fake.snapshot = new OrgSnapshot(base.customers(), base.businesses(),
                List.of(r(501, "Region North RENAMED", true), r(502, "Region South", false)), fake.snapshot.sites());
        JsonNode run = sync(local);
        assertThat(run.get("counts").get("regions").get("updated").asInt()).isEqualTo(1);
        assertThat(run.get("counts").get("sites").get("unchanged").asInt()).isEqualTo(3);
        assertThat(site(tree(local), 111).get("regionName").asText()).isEqualTo("Region North RENAMED");
    }

    @Test
    void timeZoneIsStoredExactlyAsReadAndBlankCountsAsMissing() throws Exception {
        long local = env("local");
        OrgSnapshot base = seed();
        fake.snapshot = new OrgSnapshot(base.customers(), base.businesses(), base.regions(),
                List.of(s(111, 11, 501L, " Asia/Dubai "), s(112, 11, 501L, "   "), s(113, 11, 501L, "Not/AZone")));
        sync(local);
        JsonNode tree = tree(local);
        assertThat(site(tree, 111).get("timeZone").asText()).isEqualTo(" Asia/Dubai ");
        assertThat(tags(site(tree, 111))).isEmpty();
        assertThat(site(tree, 112).get("timeZone").asText()).isEqualTo("   ");
        assertThat(tags(site(tree, 112))).containsExactly("NO_TIME_ZONE");
        assertThat(tags(site(tree, 113))).isEmpty(); // not validated, not shifted
        assertThat(jdbc.queryForObject("SELECT time_zone FROM org_site WHERE id = 111", String.class)).isEqualTo(" Asia/Dubai ");
    }

    @Test
    void orphansAreStoredCountedAndLeftOutOfTheTree() throws Exception {
        long local = env("local");
        OrgSnapshot base = seed();
        List<OrgRows.BusinessRow> businesses = new ArrayList<>(base.businesses());
        businesses.add(b(31, 777));
        List<OrgRows.SiteRow> sites = new ArrayList<>(base.sites());
        sites.add(s(311, 888, null, "Asia/Dubai"));
        fake.snapshot = new OrgSnapshot(base.customers(), businesses, base.regions(), sites);
        JsonNode run = sync(local);
        assertThat(run.get("orphans").asInt()).isEqualTo(2);
        assertThat(count("org_business")).isEqualTo(3);
        assertThat(tree(local).toString()).doesNotContain("\"id\":31,").doesNotContain("\"id\":311,");
    }

    @Test
    void aFailedSyncIsAllOrNothingAndRecordedAsFailedWithTheErrorText() throws Exception {
        long local = env("local");
        fake.snapshot = seed();
        sync(local);

        // Customer 1 is renamed first, then a site is inserted whose time zone PostgreSQL cannot store (NUL).
        OrgSnapshot base = seed();
        List<OrgRows.SiteRow> sites = new ArrayList<>(base.sites());
        sites.add(s(900, 11, null, "bad\u0000zone"));
        fake.snapshot = new OrgSnapshot(List.of(new OrgRows.CustomerRow(1, "RENAMED", true), c(2)), base.businesses(), base.regions(), sites);
        ResponseEntity<String> failed = post(local);

        assertThat(failed.getStatusCode().value()).isEqualTo(502);
        JsonNode problem = json.readTree(failed.getBody());
        assertThat(problem.get("detail").asText()).contains("metadata database failed");
        long runId = problem.get("runId").asLong();
        assertThat(jdbc.queryForObject("SELECT status FROM org_sync_run WHERE id = " + runId, String.class)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT error FROM org_sync_run WHERE id = " + runId, String.class)).contains("metadata database failed");
        assertThat(jdbc.queryForObject("SELECT name FROM org_customer WHERE id = 1", String.class)).isEqualTo("Customer 1");
        assertThat(count("org_site")).isEqualTo(4);

        fake.snapshot = seed();
        assertThat(sync(local).get("totalChanges").asInt()).isZero(); // the failed run left nothing behind
    }

    @Test
    void aCoreDatabaseFailureIsRecordedWithASafeReason() throws Exception {
        long local = env("local");
        fake.failure = new IllegalStateException("Reading the core database failed", new SQLException("secret detail", "28P01"));
        ResponseEntity<String> failed = post(local);
        assertThat(failed.getStatusCode().value()).isEqualTo(502);
        assertThat(failed.getBody()).contains("reading the core database failed: authentication failed").doesNotContain("secret detail");
        assertThat(count("org_customer")).isZero();
    }

    @Test
    void aMissingPasswordVariableFailsTheRunNamingOnlyTheVariable() throws Exception {
        long local = env("local");
        fake.snapshot = seed();
        String removed = ENV.remove("T_CORE_PW");
        ResponseEntity<String> failed = post(local);
        assertThat(failed.getStatusCode().value()).isEqualTo(502);
        assertThat(failed.getBody()).contains("T_CORE_PW is not set").doesNotContain(removed);
        assertThat(count("org_customer")).isZero();
    }

    @Test
    void aSecondSyncWhileOneIsRunningGets409WithAClearMessage() throws Exception {
        long local = env("local");
        fake.snapshot = seed();
        fake.entered = new CountDownLatch(1);
        fake.release = new CountDownLatch(1);

        CompletableFuture<ResponseEntity<String>> first = CompletableFuture.supplyAsync(() -> post(local));
        assertThat(fake.entered.await(20, TimeUnit.SECONDS)).isTrue();

        ResponseEntity<String> second = post(local);
        assertThat(second.getStatusCode().value()).isEqualTo(409);
        assertThat(second.getBody()).contains("already running").contains("Wait for it to finish");

        fake.release.countDown();
        assertThat(first.get(30, TimeUnit.SECONDS).getStatusCode().value()).isEqualTo(200);
        assertThat(count("org_sync_run")).isEqualTo(1);
        assertThat(sync(local).get("status").asText()).isEqualTo("SUCCEEDED"); // free again
    }

    @Test
    void aRunLeftRunningByACrashIsMarkedFailedAtStartupSoItDoesNotBlockTheEnvironment() throws Exception {
        long local = env("local");
        fake.snapshot = seed();
        jdbc.update("INSERT INTO org_sync_run (environment_id, status, started_at) VALUES (?, 'RUNNING', now())", local);
        assertThat(post(local).getStatusCode().value()).isEqualTo(409);

        assertThat(recovery.abandonRunning()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT error FROM org_sync_run WHERE status = 'FAILED'", String.class)).contains("abandoned");
        assertThat(post(local).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void errorsAreProblemDetails() throws Exception {
        assertThat(post(999999).getStatusCode().value()).isEqualTo(404);
        assertThat(rest.getForEntity("/api/v1/environments/999999/org-tree", String.class).getStatusCode().value()).isEqualTo(404);
        assertThat(rest.getForEntity("/api/v1/environments/999999/org-sync-runs", String.class).getStatusCode().value()).isEqualTo(404);

        ResponseEntity<String> none = post(env("nocore"));
        assertThat(none.getStatusCode().value()).isEqualTo(422);
        assertThat(none.getBody()).contains("no active CORE_ORG connection");
        ResponseEntity<String> two = post(env("twocore"));
        assertThat(two.getStatusCode().value()).isEqualTo(422);
        assertThat(two.getBody()).contains("exactly one is required");
        assertThat(count("org_sync_run")).isZero(); // a refused request records no run
    }

    @Test
    void runsAreListedNewestFirstWithALimitAndAnUnsyncedTreeIsEmpty() throws Exception {
        long local = env("local");
        JsonNode empty = tree(local);
        assertThat(empty.get("customers")).isEmpty();
        assertThat(empty.get("lastSuccessfulSyncAt").isNull()).isTrue();

        fake.snapshot = seed();
        long id1 = sync(local).get("id").asLong();
        long id2 = sync(local).get("id").asLong();
        long id3 = sync(local).get("id").asLong();
        JsonNode runs = json.readTree(rest.getForEntity("/api/v1/environments/" + local + "/org-sync-runs?limit=2", String.class).getBody());
        assertThat(runs).hasSize(2);
        assertThat(runs.get(0).get("id").asLong()).isEqualTo(id3);
        assertThat(runs.get(1).get("id").asLong()).isEqualTo(id2);
        assertThat(id1).isLessThan(id2);
        assertThat(tree(local).get("lastSuccessfulSyncAt").isNull()).isFalse();
    }
}

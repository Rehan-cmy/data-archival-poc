package com.lifetrenz.darp.archive;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lifetrenz.darp.registry.DotEnvReader;
import com.lifetrenz.darp.registry.EnvSource;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * P-AC-04 and P-AC-05 (plan 7) through the REST API: the real application with real introspectors, connection
 * testers and org sync against the running compose fixtures, and a throwaway metadata database. Sources are only
 * read. Expected values come from separate hand-written SQL / countDocuments. No row content is printed. These
 * tests FAIL (never skip) without Docker or the fixtures: run {@code scripts/up.sh} first.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ArchivePreviewFixtureTest {

    private static final String META_PW = UUID.randomUUID().toString();
    static final Map<String, String> ENV = new ConcurrentHashMap<>();
    private static final Path BASE;

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("darp").withUsername("darp").withPassword(META_PW);

    static {
        try {
            BASE = Files.createTempDirectory("darp-preview-it");
            ENV.putAll(DotEnvReader.read(Path.of("..", ".env").toAbsolutePath().normalize()));
            ENV.put("T_META_PW", META_PW);
            Files.createDirectories(BASE.resolve("config"));
            Files.copy(Path.of("..", "config", "connections.yml"), BASE.resolve("config/connections.yml"));
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("darp.base-dir", () -> BASE.toString().replace('\\', '/'));
        registry.add("darp.meta.url", () -> PG.getJdbcUrl().replace("localhost", "127.0.0.1"));
        registry.add("darp.meta.username", () -> "darp");
        registry.add("darp.meta.password-env", () -> "T_META_PW");
    }

    @TestConfiguration
    static class Env {
        @Bean
        @Primary
        EnvSource testEnvSource() {
            return name -> Optional.ofNullable(ENV.get(name));
        }
    }

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private ObjectMapper json;

    // ---- API helpers

    private JsonNode call(HttpMethod method, String path, Object body, int expected) throws Exception {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> r = rest.exchange(path, method,
                new HttpEntity<>(body == null ? null : json.writeValueAsString(body), h), String.class);
        assertThat(r.getStatusCode().value()).as(method + " " + path + ": " + r.getBody()).isEqualTo(expected);
        return json.readTree(r.getBody());
    }

    private long idByName(String path, String field, String value) throws Exception {
        for (JsonNode n : call(HttpMethod.GET, path, null, 200)) {
            if (n.get(field).asText().equals(value)) {
                return n.get("id").asLong();
            }
        }
        throw new AssertionError("no " + value + " at " + path);
    }

    private long environment() throws Exception {
        long env = idByName("/api/v1/environments", "code", "local");
        call(HttpMethod.POST, "/api/v1/environments/" + env + "/org-sync", null, 200);
        return env;
    }

    private long register(long env, String database, String object) throws Exception {
        long db = idByName("/api/v1/environments/" + env + "/databases", "name", database);
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> r = rest.exchange("/api/v1/environments/" + env + "/data-objects", HttpMethod.POST,
                new HttpEntity<>(json.writeValueAsString(Map.of("databaseId", db, "objectName", object)), h), String.class);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(r.getBody()).isTrue();
        return json.readTree(r.getBody()).get("id").asLong();
    }

    private Map<String, Object> configBody(long env, long object, Map<String, Object> rule) throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>(rule);
        body.put("environmentId", env);
        body.put("name", "it-" + UUID.randomUUID());
        body.put("dataObjectId", object);
        body.put("storageLocationId", idByName("/api/v1/storage-locations", "name", "local-default"));
        return body;
    }

    private long createConfig(long env, long object, Map<String, Object> rule) throws Exception {
        return call(HttpMethod.POST, "/api/v1/archive-configs", configBody(env, object, rule), 201).get("id").asLong();
    }

    private static Map<String, Object> auditRule(Map<String, Object> scope) {
        return Map.of("scope", scope,
                "ownership", Map.of("customerField", "customer_id", "businessField", "customer_business_id", "siteField", "site_id"),
                // UTC is how the fixture seed writes the column; unconfirmed for the real service
                "dateField", Map.of("name", "activity_timestamp", "type", "TIMESTAMP", "storedZone", "UTC"),
                "retention", Map.of("amount", 180, "unit", "DAYS"),
                "cutoffZone", "UTC");
    }

    private JsonNode preview(long config) throws Exception {
        return call(HttpMethod.POST, "/api/v1/archive-configs/" + config + "/preview", null, 200);
    }

    private JsonNode activate(long config, int expected) throws Exception {
        JsonNode draft = call(HttpMethod.GET, "/api/v1/archive-configs/" + config, null, 200).get("versions").get(0);
        return call(HttpMethod.POST, "/api/v1/archive-configs/" + config + "/activate",
                Map.of("version", draft.get("version").asInt(), "updatedAt", draft.get("updatedAt").asText()), expected);
    }

    // ---- independent oracles

    private static Connection source() throws Exception {
        return DriverManager.getConnection("jdbc:postgresql://127.0.0.1:55433/ipd", "darp_reader",
                ENV.get("LOCAL_SOURCE_PG_PASSWORD"));
    }

    // ---- the card's first test

    @Test
    void p_ac_04_businessElevenPreviewCountsEqualIndependentSql() throws Exception {
        long env = environment();
        long config = createConfig(env, register(env, "ipd-service", "activity_audit"),
                auditRule(Map.of("businessId", 11, "customerId", 1)));

        JsonNode p = preview(config);

        String old = "activity_timestamp < date_trunc('day', now() at time zone 'utc') - interval '180 days'";
        try (Connection c = source(); Statement s = c.createStatement()) {
            long eligible;
            try (ResultSet rs = s.executeQuery("select count(*), min(activity_timestamp), max(activity_timestamp)"
                    + " from activity_audit where " + old + " and customer_business_id = 11 and customer_id = 1")) {
                rs.next();
                eligible = rs.getLong(1);
                assertThat(p.get("eligible").asLong()).isEqualTo(eligible);
                assertThat(Instant.parse(p.get("oldest").asText()))
                        .isEqualTo(rs.getObject(2, LocalDateTime.class).toInstant(ZoneOffset.UTC));
                assertThat(Instant.parse(p.get("newest").asText()))
                        .isEqualTo(rs.getObject(3, LocalDateTime.class).toInstant(ZoneOffset.UTC));
            }
            assertThat(eligible).isPositive();
            // unresolved: each owner is missing or matches, and at least one is missing (customer 1, business 11)
            long unresolved;
            try (ResultSet rs = s.executeQuery("select count(*) from activity_audit where " + old
                    + " and (customer_business_id is null or customer_business_id = 11)"
                    + " and (customer_id is null or customer_id = 1)"
                    + " and (customer_business_id is null or customer_id is null)")) {
                rs.next();
                unresolved = rs.getLong(1);
                assertThat(unresolved).isPositive();
                assertThat(p.get("unresolvedScope").asLong()).isEqualTo(unresolved);
            }
            try (ResultSet rs = s.executeQuery("select to_char(activity_timestamp, 'YYYY-MM'), count(*) from activity_audit"
                    + " where " + old + " and customer_business_id = 11 and customer_id = 1 group by 1 order by 1")) {
                int i = 0;
                for (; rs.next(); i++) {
                    assertThat(p.get("histogramByMonth").get(i).get("month").asText()).isEqualTo(rs.getString(1));
                    assertThat(p.get("histogramByMonth").get(i).get("count").asLong()).isEqualTo(rs.getLong(2));
                }
                assertThat(p.get("histogramByMonth")).hasSize(i);
            }
            long oldEligible;
            long oldUnresolved;
            try (ResultSet rs = s.executeQuery("select count(*) from activity_audit where " + old
                    + " and customer_business_id = 11")) {
                rs.next();
                oldEligible = rs.getLong(1);
            }
            try (ResultSet rs = s.executeQuery("select count(*) from activity_audit where " + old
                    + " and customer_business_id is null")) {
                rs.next();
                oldUnresolved = rs.getLong(1);
            }
            System.out.println("T07b P-AC-04: before the customer rule eligible=" + oldEligible + " unresolved="
                    + oldUnresolved + "; with customer 1 eligible=" + eligible + " unresolved=" + unresolved
                    + " (counts only)");
        }
        assertThat(p.get("estimatedBytes").asLong()).isPositive();
        assertThat(p.get("predicateText").asText()).contains("activity_timestamp <").contains("customer_business_id = 11");
    }

    @Test
    void aCustomerOtherThanTheBusinessesIsRefusedOnCreate() throws Exception {
        long env = environment();
        long object = register(env, "ipd-service", "activity_audit");
        JsonNode refused = call(HttpMethod.POST, "/api/v1/archive-configs",
                configBody(env, object, auditRule(Map.of("businessId", 11, "customerId", 2))), 422);
        assertThat(refused.get("detail").asText()).isEqualTo("business 11 does not belong to customer 2");
    }

    @Test
    void aScopeOfCustomerTwoOnItsOwnBusinessPreviewsAsCustomerTwo() throws Exception {
        long env = environment();
        long config = createConfig(env, register(env, "ipd-service", "activity_audit"),
                auditRule(Map.of("businessId", 21, "customerId", 2)));

        JsonNode p = preview(config);

        String old = "activity_timestamp < date_trunc('day', now() at time zone 'utc') - interval '180 days'";
        try (Connection c = source(); Statement s = c.createStatement()) {
            long forCustomerTwo;
            try (ResultSet rs = s.executeQuery("select count(*) from activity_audit where " + old
                    + " and customer_business_id = 21 and customer_id = 2")) {
                rs.next();
                forCustomerTwo = rs.getLong(1);
            }
            assertThat(forCustomerTwo).isPositive();
            assertThat(p.get("eligible").asLong()).isEqualTo(forCustomerTwo);
        }
    }

    @Test
    void p_ac_05_mongoBusinessElevenSiteOneElevenPreviewCountsEqualCountDocuments() throws Exception {
        long env = environment();
        long config = createConfig(env, register(env, "ipd-clinical", "api_audit_log"), Map.of(
                "scope", Map.of("businessId", 11, "siteId", 111, "customerId", 1),
                "ownership", Map.of("customerField", "customerId", "businessField", "customerBusinessId", "siteField", "siteId"),
                "dateField", Map.of("name", "timestamp", "type", "INSTANT"),
                "retention", Map.of("amount", 180, "unit", "DAYS"),
                "cutoffZone", "UTC"));

        JsonNode p = preview(config);

        Date cutoff = Date.from(LocalDate.now(ZoneOffset.UTC).minusDays(180).atStartOfDay().toInstant(ZoneOffset.UTC));
        Document old = new Document("timestamp", new Document("$lt", cutoff));
        Document noSite = new Document("siteId", null);
        Document noBusiness = new Document("customerBusinessId", null);
        try (MongoClient mongo = MongoClients.create("mongodb://darp_reader:" + ENV.get("LOCAL_MONGO_PASSWORD")
                + "@127.0.0.1:57017/?replicaSet=rs0&authSource=admin")) {
            var logs = mongo.getDatabase("LTHS-IPD-CLINICAL").getCollection("api_audit_log");
            // Int32 (BSON type 16) and Int64 (18) business ids are counted apart: both must be in the preview
            Document oneSite = new Document("siteId", 111);
            Document oneCustomer = new Document("customerId", 1);
            Document int32 = new Document("customerBusinessId", new Document("$type", 16));
            Document int64 = new Document("customerBusinessId", new Document("$type", 18));
            // before the customer rule: business 11 and site 111, whatever the customer
            long oldEligible = logs.countDocuments(and(old, int32, new Document("customerBusinessId", 11), oneSite))
                    + logs.countDocuments(and(old, int64, new Document("customerBusinessId", 11), oneSite));
            long oldUnresolved = logs.countDocuments(and(old, new Document("customerBusinessId", 11), noSite))
                    + logs.countDocuments(and(old, noBusiness, new Document("$or", List.of(oneSite, noSite))));
            // with customer 1: eligible needs all three owners to match; unresolved is every record where each owner
            // is missing or matches and one is missing, so it is the matchable records less the eligible ones
            long int32Count = logs.countDocuments(and(old, int32, new Document("customerBusinessId", 11), oneSite, oneCustomer));
            long int64Count = logs.countDocuments(and(old, int64, new Document("customerBusinessId", 11), oneSite, oneCustomer));
            long matchable = logs.countDocuments(and(old,
                    new Document("customerId", new Document("$in", Arrays.asList(1, null))),
                    new Document("customerBusinessId", new Document("$in", Arrays.asList(11, null))),
                    new Document("siteId", new Document("$in", Arrays.asList(111, null)))));
            long unresolved = matchable - int32Count - int64Count;
            assertThat(int32Count).isPositive();
            assertThat(int64Count).isPositive();
            assertThat(unresolved).isPositive();
            assertThat(p.get("eligible").asLong()).isEqualTo(int32Count + int64Count);
            assertThat(p.get("unresolvedScope").asLong()).isEqualTo(unresolved);
            long histogram = 0;
            for (JsonNode month : p.get("histogramByMonth")) {
                histogram += month.get("count").asLong();
            }
            assertThat(histogram).isEqualTo(int32Count + int64Count);
            System.out.println("T07b P-AC-05: before the customer rule eligible=" + oldEligible + " unresolved="
                    + oldUnresolved + "; with customer 1 eligible=" + (int32Count + int64Count) + " (int32="
                    + int32Count + ", int64=" + int64Count + ") unresolved=" + unresolved + " (counts only)");
        }
        assertThat(p.get("estimatedBytes").asLong()).isPositive();
    }

    private static Document and(Document... parts) {
        return new Document("$and", List.of(parts));
    }

    @Test
    void anExtremeWindowLowerBoundIsRefusedNamingTheField() throws Exception {
        long env = environment();
        long pg = register(env, "ipd-service", "activity_audit");
        Map<String, Object> body = new java.util.LinkedHashMap<>(auditRule(Map.of("businessId", 11)));
        body.put("environmentId", env);
        body.put("name", "it-" + UUID.randomUUID());
        body.put("dataObjectId", pg);
        body.put("storageLocationId", idByName("/api/v1/storage-locations", "name", "local-default"));
        body.put("windowLowerBound", "-1000000000-01-01T00:00:00Z");

        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> created = rest.exchange("/api/v1/archive-configs", HttpMethod.POST,
                new HttpEntity<>(json.writeValueAsString(body), h), String.class);
        if (created.getStatusCode().value() == 201) {
            // accepted: show what the preview then does with it
            long id = json.readTree(created.getBody()).get("id").asLong();
            preview(id);
        }
        assertThat(created.getStatusCode().value()).as(created.getBody()).isEqualTo(422);
        assertThat(json.readTree(created.getBody()).get("detail").asText()).contains("windowLowerBound");
    }

    @Test
    void anExtremeDateInAConditionIsRefusedNamingTheField() throws Exception {
        long env = environment();
        Map<String, Object> pgRule = auditRule(Map.of("businessId", 11));
        Map<String, Object> mongoRule = Map.of("scope", Map.of("businessId", 11),
                "ownership", Map.of("businessField", "customerBusinessId"),
                "dateField", Map.of("name", "timestamp", "type", "INSTANT"),
                "retention", Map.of("amount", 180, "unit", "DAYS"), "cutoffZone", "UTC");
        long pg = register(env, "ipd-service", "activity_audit");
        long mongo = register(env, "ipd-clinical", "api_audit_log");

        var outcomes = new java.util.ArrayList<String>();
        outcomes.add(withCondition(env, pg, pgRule, "activity_timestamp", "LT", "+999999999-01-01T00:00:00"));
        outcomes.add(withCondition(env, pg, pgRule, "activity_timestamp", "GT", "-999999999-01-01T00:00:00"));
        outcomes.add(withCondition(env, mongo, mongoRule, "timestamp", "LT", "+1000000000-12-31T23:59:59Z"));
        outcomes.add(withCondition(env, mongo, mongoRule, "timestamp", "GT", "-1000000000-01-01T00:00:00Z"));

        assertThat(outcomes).containsOnly("422 naming the field");
    }

    /** "422 naming the field", or what happened instead: the status of the save and of the preview after it. */
    private String withCondition(long env, long object, Map<String, Object> rule, String field, String operator,
                                 String value) throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>(rule);
        body.put("environmentId", env);
        body.put("name", "it-" + UUID.randomUUID());
        body.put("dataObjectId", object);
        body.put("storageLocationId", idByName("/api/v1/storage-locations", "name", "local-default"));
        body.put("conditions", List.of(Map.of("field", field, "operator", operator, "values", List.of(value))));
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> saved = rest.exchange("/api/v1/archive-configs", HttpMethod.POST,
                new HttpEntity<>(json.writeValueAsString(body), h), String.class);
        if (saved.getStatusCode().value() == 201) {
            long id = json.readTree(saved.getBody()).get("id").asLong();
            ResponseEntity<String> preview = rest.exchange("/api/v1/archive-configs/" + id + "/preview",
                    HttpMethod.POST, new HttpEntity<>(null, h), String.class);
            return field + " " + value + ": saved 201, preview " + preview.getStatusCode().value();
        }
        boolean named = saved.getStatusCode().value() == 422
                && json.readTree(saved.getBody()).get("detail").asText().contains("'" + field + "'");
        return named ? "422 naming the field" : field + " " + value + ": " + saved.getStatusCode().value();
    }

    // ---- activation against the real accounts, org data and schemas

    @Test
    void aReadOnlySourceActivatesAndTheWritableTestAccountIsRefused() throws Exception {
        long env = environment();
        Map<String, Object> rule = auditRule(Map.of("businessId", 11, "siteId", 111, "customerId", 1));

        long readOnly = createConfig(env, register(env, "ipd-service", "activity_audit"), rule);
        JsonNode active = activate(readOnly, 200);
        assertThat(active.get("versions").get(0).get("status").asText()).isEqualTo("ACTIVE");

        long writable = createConfig(env, register(env, "ipd-writer-test", "activity_audit"), rule);
        JsonNode refused = activate(writable, 422);
        assertThat(refused.get("detail").asText()).contains("can write");
    }

    @Test
    void theFixtureCollectionActivatesWithItsLiveSchema() throws Exception {
        long env = environment();
        long config = createConfig(env, register(env, "ipd-clinical", "api_audit_log"), Map.of(
                "scope", Map.of("businessId", 11),
                "ownership", Map.of("businessField", "customerBusinessId"),
                "dateField", Map.of("name", "timestamp", "type", "INSTANT"),
                "retention", Map.of("amount", 6, "unit", "MONTHS"),
                "cutoffZone", "Europe/London"));

        JsonNode active = activate(config, 200);

        assertThat(active.get("versions").get(0).get("status").asText()).isEqualTo("ACTIVE");
    }
}

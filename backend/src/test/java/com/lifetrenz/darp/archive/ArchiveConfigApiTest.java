package com.lifetrenz.darp.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lifetrenz.darp.catalog.AvailableObject;
import com.lifetrenz.darp.catalog.ObjectSchema;
import com.lifetrenz.darp.catalog.SchemaIntrospector;
import com.lifetrenz.darp.eligibility.ResolvedRule;
import com.lifetrenz.darp.registry.ConnectionTestResult;
import com.lifetrenz.darp.registry.ConnectionTester;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.EnvSource;
import com.lifetrenz.darp.registry.ReadLimit;
import com.lifetrenz.darp.registry.ResolvedConnection;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Configuration lifecycle, refusals and the immutability trigger through the REST API with the real metadata
 * database. The source seams (introspectors, connection testers, preview reader) are fakes.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.main.allow-bean-definition-overriding=true", "darp.preview.timeout-seconds=1",
                "darp.activation.timeout-seconds=2"})
class ArchiveConfigApiTest {

    private static final String PW = UUID.randomUUID().toString();
    private static final Path BASE;

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("darp").withUsername("darp").withPassword(PW);

    static {
        try {
            BASE = Files.createTempDirectory("darp-config-it");
            Files.createDirectories(BASE.resolve("config"));
            Files.writeString(BASE.resolve("config/connections.yml"), """
                    storage:
                      - { name: local-default, root: ./data/archive }
                    environments:
                      - code: local
                        name: Local
                        databases:
                          - { name: ipd-service, role: SOURCE, type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:1/ipd", username: reader, password: "${T_PW}" }
                          - { name: ipd-clinical, role: SOURCE, type: MONGODB, uri: "mongodb://reader:${T_PW}@127.0.0.1:1/", database: clinical }
                    """);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("darp.base-dir", () -> BASE.toString().replace('\\', '/'));
        registry.add("darp.meta.url", () -> PG.getJdbcUrl().replace("localhost", "127.0.0.1"));
        registry.add("darp.meta.username", () -> "darp");
        registry.add("darp.meta.password-env", () -> "T_PW");
    }

    static volatile Map<String, Object> liveDefinition;
    static volatile Boolean canWrite;
    static volatile boolean slowPreview;
    static volatile ResolvedRule previewed;
    static volatile Boolean mongoCanWrite;
    static volatile boolean missingObject;
    static volatile boolean extraMongoPath;
    static volatile boolean slowIntrospection;
    /** When set, the introspector signals {@code introspecting} and waits here. */
    static volatile CountDownLatch introspectionGate;
    static volatile CountDownLatch introspecting;

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        EnvSource testEnvSource() {
            return name -> Optional.of(PW);
        }

        @Bean("pgSchemaIntrospector")
        SchemaIntrospector introspector() {
            return new SchemaIntrospector() {
                public DatabaseType type() {
                    return DatabaseType.POSTGRESQL;
                }

                public String schemaName() {
                    return "public";
                }

                public List<AvailableObject> available(ResolvedConnection c) {
                    return List.of();
                }

                public Optional<ObjectSchema> introspect(ResolvedConnection c, String name) {
                    if (slowIntrospection) {
                        pause(new CountDownLatch(1));
                    }
                    if (introspectionGate != null) {
                        introspecting.countDown();
                        pause(introspectionGate);
                    }
                    if (missingObject) {
                        return Optional.empty();
                    }
                    return Optional.of(new ObjectSchema("public", name, List.of("id"), liveDefinition, Map.of()));
                }
            };
        }

        private static void pause(CountDownLatch latch) {
            try {
                latch.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        @Bean("mongoSchemaIntrospector")
        SchemaIntrospector mongoIntrospector() {
            return new SchemaIntrospector() {
                public DatabaseType type() {
                    return DatabaseType.MONGODB;
                }

                public String schemaName() {
                    return "";
                }

                public List<AvailableObject> available(ResolvedConnection c) {
                    return List.of();
                }

                public Optional<ObjectSchema> introspect(ResolvedConnection c, String name) {
                    List<Map<String, Object>> paths = new ArrayList<>(List.of(
                            Map.of("path", "businessId", "types", List.of("int")),
                            Map.of("path", "at", "types", List.of("date"))));
                    if (extraMongoPath) {
                        paths.add(Map.of("path", "added", "types", List.of("string")));
                    }
                    Map<String, Object> definition = Map.of("kind", "MONGODB", "database", "clinical", "name", name,
                            "paths", paths, "indexes", List.of());
                    return Optional.of(new ObjectSchema("", name, List.of("_id"), definition, Map.of()));
                }
            };
        }

        @Bean("mongoConnectionTester")
        ConnectionTester mongoTester() {
            return new ConnectionTester() {
                public DatabaseType type() {
                    return DatabaseType.MONGODB;
                }

                public ConnectionTestResult test(ResolvedConnection c) {
                    return new ConnectionTestResult(true, "7", "rs0", mongoCanWrite, null);
                }
            };
        }

        @Bean("pgConnectionTester")
        ConnectionTester tester() {
            return new ConnectionTester() {
                public DatabaseType type() {
                    return DatabaseType.POSTGRESQL;
                }

                public ConnectionTestResult test(ResolvedConnection c) {
                    return new ConnectionTestResult(canWrite != null, "16", null, canWrite, null);
                }
            };
        }

        @Bean("pgPreviewReader")
        PreviewReader reader() {
            return new PreviewReader() {
                public DatabaseType type() {
                    return DatabaseType.POSTGRESQL;
                }

                public Data read(ResolvedConnection c, ResolvedRule rule, ReadLimit limit) {
                    previewed = rule;
                    if (slowPreview) {
                        try {
                            Thread.sleep(30_000);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return new Data(List.of(), 0, null);
                }
            };
        }
    }

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;

    private long env;
    private long object;
    private long storage;

    private static Map<String, Object> column(String name, String udt) {
        return Map.of("name", name, "type", udt, "udt", udt, "nullable", true);
    }

    private static Map<String, Object> definition(String... extra) {
        List<Map<String, Object>> columns = new ArrayList<>(List.of(column("id", "int8"), column("customer_id", "int8"),
                column("business_id", "int8"), column("site_id", "int8"), column("created", "timestamp"),
                column("last_modified_date", "timestamp"), column("amount", "numeric"), column("born", "date")));
        for (String name : extra) {
            columns.add(column(name, "text"));
        }
        return Map.of("kind", "POSTGRESQL", "schema", "public", "name", "audit", "columns", columns,
                "primaryKey", List.of("id"), "foreignKeys", List.of(), "indexes", List.of());
    }

    @BeforeEach
    void seed() throws Exception {
        liveDefinition = definition();
        canWrite = false;
        slowPreview = false;
        previewed = null;
        mongoCanWrite = false;
        missingObject = false;
        extraMongoPath = false;
        slowIntrospection = false;
        introspectionGate = null;
        introspecting = new CountDownLatch(1);
        // the version table refuses TRUNCATE: triggers off for this clean-up only
        jdbc.execute("SET session_replication_role = replica; "
                + "TRUNCATE archive_config_version, archive_config, object_relation, schema_snapshot, data_object, "
                + "org_customer, org_business, org_region, org_site; SET session_replication_role = origin");
        env = call(HttpMethod.GET, "/api/v1/environments", null, 200).get(0).get("id").asLong();
        object = register("ipd-service", "audit");
        storage = call(HttpMethod.GET, "/api/v1/storage-locations", null, 200).get(0).get("id").asLong();
        customer(1, true);
        customer(2, true);
        business(11, 1, true);
        business(12, 1, false);
        business(21, 2, true);
        site(111, 11, true);
        site(113, 11, false);
        site(211, 21, true);
    }

    private long register(String databaseName, String objectName) throws Exception {
        for (JsonNode d : call(HttpMethod.GET, "/api/v1/environments/" + env + "/databases", null, 200)) {
            if (d.get("name").asText().equals(databaseName)) {
                return call(HttpMethod.POST, "/api/v1/environments/" + env + "/data-objects",
                        Map.of("databaseId", d.get("id").asLong(), "objectName", objectName), 201).get("id").asLong();
            }
        }
        throw new AssertionError("no database " + databaseName);
    }

    private void customer(long id, boolean active) {
        jdbc.update("INSERT INTO org_customer (environment_id, id, name, active, first_seen_at, updated_at) "
                + "VALUES (?, ?, 'c', ?, now(), now())", env, id, active);
    }

    private void business(long id, long customer, boolean active) {
        jdbc.update("INSERT INTO org_business (environment_id, id, name, active, customer_id, first_seen_at, updated_at) "
                + "VALUES (?, ?, 'b', ?, ?, now(), now())", env, id, active, customer);
    }

    private void site(long id, long business, boolean active) {
        jdbc.update("INSERT INTO org_site (environment_id, id, name, active, business_id, is_lab, is_external_clinic, "
                + "first_seen_at, updated_at) VALUES (?, ?, 's', ?, ?, false, false, now(), now())", env, id, active, business);
    }

    // ---- helpers

    private ResponseEntity<String> send(HttpMethod method, String path, Object body) throws Exception {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        String text = body == null || body instanceof String ? (String) body : json.writeValueAsString(body);
        return rest.exchange(path, method, new HttpEntity<>(text, h), String.class);
    }

    private JsonNode call(HttpMethod method, String path, Object body, int expected) throws Exception {
        ResponseEntity<String> r = send(method, path, body);
        assertThat(r.getStatusCode().value()).as(method + " " + path + ": " + r.getBody()).isEqualTo(expected);
        return json.readTree(r.getBody());
    }

    private Map<String, Object> request() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("environmentId", env);
        m.put("name", "audit 180");
        m.put("dataObjectId", object);
        m.put("storageLocationId", storage);
        m.put("scope", Map.of("businessId", 11));
        m.put("ownership", Map.of("customerField", "customer_id", "businessField", "business_id", "siteField", "site_id"));
        m.put("dateField", Map.of("name", "created", "type", "TIMESTAMP", "storedZone", "Asia/Dubai"));
        m.put("retention", Map.of("amount", 180, "unit", "DAYS"));
        m.put("cutoffZone", "UTC");
        return m;
    }

    private Map<String, Object> with(String key, Object value) {
        Map<String, Object> m = request();
        m.put(key, value);
        return m;
    }

    private long create(Map<String, Object> body) throws Exception {
        return call(HttpMethod.POST, "/api/v1/archive-configs", body, 201).get("id").asLong();
    }

    private String path(long id, String suffix) {
        return "/api/v1/archive-configs/" + id + suffix;
    }

    /** The version and updatedAt of the latest version, as a client that has just read the configuration. */
    private Map<String, Object> seen(long id) throws Exception {
        JsonNode versions = call(HttpMethod.GET, path(id, ""), null, 200).get("versions");
        JsonNode latest = versions.get(versions.size() - 1);
        return Map.of("version", latest.get("version").asInt(), "updatedAt", latest.get("updatedAt").asText());
    }

    /** The scope of the latest version's rule, as the API returns it. */
    private JsonNode draftScope(long id) throws Exception {
        JsonNode versions = call(HttpMethod.GET, path(id, ""), null, 200).get("versions");
        return versions.get(versions.size() - 1).get("rule").get("scope");
    }

    private JsonNode activate(long id, int expected) throws Exception {
        return call(HttpMethod.POST, path(id, "/activate"), seen(id), expected);
    }

    private String refusal(Map<String, Object> body) throws Exception {
        return call(HttpMethod.POST, "/api/v1/archive-configs", body, 422).get("detail").asText();
    }

    private String activationRefusal(Map<String, Object> scope) throws Exception {
        Map<String, Object> body = with("scope", scope);
        body.put("name", "c-" + UUID.randomUUID());
        return activate(create(body), 422).get("detail").asText();
    }

    // ---- lifecycle and the trigger

    @Test
    void draftActivateNewVersionAndDeactivate() throws Exception {
        long id = create(request());
        JsonNode v1 = call(HttpMethod.GET, path(id, ""), null, 200).get("versions").get(0);
        assertThat(v1.get("status").asText()).isEqualTo("DRAFT");
        assertThat(v1.get("rule").get("dateField").get("storedZone").asText()).isEqualTo("Asia/Dubai");
        call(HttpMethod.POST, path(id, "/versions"), null, 409);

        assertThat(activate(id, 200).get("versions").get(0).get("status").asText()).isEqualTo("ACTIVE");
        activate(id, 409);
        call(HttpMethod.PUT, path(id, ""), request(), 409);

        JsonNode copied = call(HttpMethod.POST, path(id, "/versions"), null, 201).get("versions");
        assertThat(copied).hasSize(2);
        assertThat(copied.get(1).get("status").asText()).isEqualTo("DRAFT");
        assertThat(copied.get(1).get("rule")).isEqualTo(copied.get(0).get("rule"));

        Map<String, Object> changed = with("dateField", Map.of("name", "created", "type", "TIMESTAMP", "storedZone", "UTC"));
        JsonNode updated = call(HttpMethod.PUT, path(id, ""), changed, 200).get("versions");
        assertThat(updated.get(0).get("rule").get("dateField").get("storedZone").asText())
                .as("the activated version keeps its stored zone").isEqualTo("Asia/Dubai");

        JsonNode second = activate(id, 200).get("versions");
        assertThat(second.get(0).get("status").asText()).isEqualTo("INACTIVE");
        assertThat(second.get(1).get("status").asText()).isEqualTo("ACTIVE");

        JsonNode off = call(HttpMethod.POST, path(id, "/deactivate"), null, 200).get("versions");
        assertThat(off.get(1).get("status").asText()).isEqualTo("INACTIVE");
        call(HttpMethod.POST, path(id, "/deactivate"), null, 409);
    }

    @Test
    void theDatabaseRefusesEveryEditOfAnActivatedVersion() throws Exception {
        long id = create(request());
        activate(id, 200);
        String where = " WHERE config_id = " + id;

        for (String sql : List.of(
                "UPDATE archive_config_version SET definition = '{}'" + where,
                "UPDATE archive_config_version SET schema_version = 9" + where,
                "UPDATE archive_config_version SET sub_folder = 'elsewhere'" + where,
                "UPDATE archive_config_version SET definition = jsonb_set(definition, '{scope,customerId}', '2')" + where,
                "UPDATE archive_config_version SET status = 'DRAFT'" + where,
                "UPDATE archive_config_version SET status = 'INACTIVE', definition = '{}'" + where,
                "DELETE FROM archive_config_version" + where)) {
            assertThatThrownBy(() -> jdbc.update(sql)).as(sql).hasMessageContaining("cannot be changed");
        }
        assertThatThrownBy(() -> jdbc.update("UPDATE archive_config SET data_object_id = data_object_id + 1 WHERE id = " + id))
                .hasMessageContaining("cannot be changed");

        assertThatThrownBy(() -> jdbc.update("UPDATE archive_config SET environment_id = environment_id + 1 "
                + "WHERE id = " + id)).hasMessageContaining("cannot be changed");

        call(HttpMethod.POST, path(id, "/deactivate"), null, 200);
        assertThatThrownBy(() -> jdbc.update("UPDATE archive_config_version SET status = 'ACTIVE'" + where))
                .hasMessageContaining("cannot be changed");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM archive_config_version" + where))
                .hasMessageContaining("cannot be changed");
    }

    @Test
    void theDatabaseRefusesTruncateAndTheDirectInsertOfAnActivatedVersion() throws Exception {
        long id = create(request());

        for (String sql : List.of("TRUNCATE archive_config_version", "TRUNCATE archive_config CASCADE")) {
            assertThatThrownBy(() -> jdbc.execute(sql)).as(sql).hasMessageContaining("cannot be truncated");
        }
        for (String status : List.of("ACTIVE", "INACTIVE")) {
            String sql = INSERT_DRAFT.formatted(2, id).replace("'DRAFT'", "'" + status + "'");
            assertThatThrownBy(() -> jdbc.update(sql)).as(status).hasMessageContaining("must be inserted as a draft");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM archive_config_version", Integer.class)).isEqualTo(1);
    }

    @Test
    void scheduleAndHoldStayChangeableOnAnActiveConfiguration() throws Exception {
        long id = create(request());
        activate(id, 200);

        call(HttpMethod.PUT, path(id, "/schedule"), Map.of("enabled", true), 422);
        JsonNode s = call(HttpMethod.PUT, path(id, "/schedule"),
                Map.of("enabled", true, "type", "DAILY", "zone", "Europe/London"), 200).get("schedule");
        assertThat(s.get("enabled").asBoolean()).isTrue();
        assertThat(s.get("type").asText()).isEqualTo("DAILY");
        assertThat(s.get("zone").asText()).isEqualTo("Europe/London");
        assertThat(call(HttpMethod.PUT, path(id, "/hold"), Map.of("onHold", true), 200).get("onHold").asBoolean()).isTrue();
        assertThat(call(HttpMethod.PUT, path(id, "/schedule"), Map.of("enabled", false), 200)
                .get("schedule").get("type").asText()).isEqualTo("DAILY");
    }

    // ---- activation refusals

    @Test
    void activationNeedsAProvenReadOnlySource() throws Exception {
        long id = create(request());
        canWrite = null;
        assertThat(activate(id, 422).get("detail").asText()).contains("cannot prove");
        canWrite = true;
        assertThat(activate(id, 422).get("detail").asText()).contains("can write");
        assertThat(call(HttpMethod.GET, path(id, ""), null, 200).get("versions").get(0).get("status").asText())
                .isEqualTo("DRAFT");
    }

    @Test
    void activationChecksTheSyncedOrganisation() throws Exception {
        assertThat(refusal(with("scope", Map.of("businessId", 99)))).contains("business 99 is not in the synced");
        assertThat(activationRefusal(Map.of("businessId", 12))).contains("business 12 is inactive");
        assertThat(activationRefusal(Map.of("businessId", 11, "siteId", 999))).contains("site 999 is not in the synced");
        assertThat(activationRefusal(Map.of("businessId", 11, "siteId", 113))).contains("site 113 is inactive");
        assertThat(activationRefusal(Map.of("businessId", 11, "siteId", 211))).contains("does not belong to business 11");
        assertThat(refusal(with("scope", Map.of("businessId", 11, "customerId", 9))))
                .contains("business 11 does not belong to customer 9");
        assertThat(refusal(with("scope", Map.of("businessId", 11, "customerId", 2))))
                .contains("business 11 does not belong to customer 2");
    }

    @Test
    void aBusinessWithoutACustomerIsRefusedOnCreate() throws Exception {
        business(31, 1, true);
        jdbc.update("UPDATE org_business SET customer_id = NULL WHERE id = 31");
        assertThat(refusal(with("scope", Map.of("businessId", 31))))
                .isEqualTo("the customer of business 31 is not known in the synced organisation data (run org sync, then save again)");
    }

    @Test
    void aPutWhoseBusinessHasNoCustomerIsRefused() throws Exception {
        long id = create(request());
        jdbc.update("UPDATE org_business SET customer_id = NULL WHERE id = 11");
        assertThat(call(HttpMethod.PUT, path(id, ""), request(), 422).get("detail").asText())
                .isEqualTo("the customer of business 11 is not known in the synced organisation data (run org sync, then save again)");
    }

    @Test
    void aPutFillsTheCustomerFromTheBusinessAndRefusesAMismatch() throws Exception {
        long id = create(request());
        call(HttpMethod.PUT, path(id, ""), with("scope", Map.of("businessId", 21)), 200);
        assertThat(draftScope(id).get("customerId").asLong()).isEqualTo(2);

        Map<String, Object> mismatch = with("scope", Map.of("businessId", 21, "customerId", 1));
        assertThat(call(HttpMethod.PUT, path(id, ""), mismatch, 422).get("detail").asText())
                .isEqualTo("business 21 does not belong to customer 1");
        assertThat(draftScope(id).get("customerId").asLong()).isEqualTo(2);
    }

    @Test
    void aCustomerChangedInTheOrgAfterCreateIsRefusedAtActivation() throws Exception {
        long id = create(request());
        jdbc.update("UPDATE org_business SET customer_id = 2 WHERE id = 11");
        assertThat(activate(id, 422).get("detail").asText()).isEqualTo("business 11 does not belong to customer 1");
    }

    @Test
    void anInactiveCustomerIsRefusedAtActivation() throws Exception {
        long id = create(request());
        jdbc.update("UPDATE org_customer SET active = false WHERE id = 1");
        assertThat(activate(id, 422).get("detail").asText()).isEqualTo("customer 1 is inactive");
    }

    @Test
    void aDraftSavedWithoutACustomerPreviewsWithTheBusinessCustomerAndAMismatchIsRefused() throws Exception {
        long id = create(request());
        jdbc.update("UPDATE archive_config_version SET definition = definition #- '{scope,customerId}' WHERE config_id = ?", id);
        call(HttpMethod.POST, path(id, "/preview"), null, 200);
        assertThat(previewed.rule().definition().scope().customerId()).isEqualTo(1L);

        jdbc.update("UPDATE archive_config_version SET definition = jsonb_set(definition, '{scope,customerId}', '2') "
                + "WHERE config_id = ?", id);
        assertThat(call(HttpMethod.POST, path(id, "/preview"), null, 422).get("detail").asText())
                .isEqualTo("business 11 does not belong to customer 2");
    }

    @Test
    void theCustomerOfTheBusinessIsFilledInWhenItIsOmitted() throws Exception {
        long id = create(request());
        JsonNode scope = call(HttpMethod.GET, path(id, ""), null, 200).get("versions").get(0).get("rule").get("scope");
        assertThat(scope.hasNonNull("customerId")).as("customerId of rule.scope when the request omits it").isTrue();
        assertThat(scope.get("customerId").asLong()).isEqualTo(1);

        Map<String, Object> twentyOne = with("scope", Map.of("businessId", 21));
        twentyOne.put("name", "audit 21");
        long other = create(twentyOne);
        JsonNode otherScope = call(HttpMethod.GET, path(other, ""), null, 200).get("versions").get(0).get("rule").get("scope");
        assertThat(otherScope.get("customerId").asLong()).isEqualTo(2);
    }

    @Test
    void activationNeedsTheCustomerOfTheBusinessToBeKnown() throws Exception {
        business(31, 1, true);
        Map<String, Object> body = with("scope", Map.of("businessId", 31));
        body.put("name", "c-" + UUID.randomUUID());
        long id = create(body);
        // a draft stored without a customer (saved before the customer rule): the draft is still a DRAFT
        jdbc.update("UPDATE archive_config_version SET definition = definition #- '{scope,customerId}' WHERE config_id = ?", id);
        assertThat(activate(id, 422).get("detail").asText())
                .isEqualTo("the customer of business 31 is not known in the synced organisation data (run org sync, then save again)");
    }

    @Test
    void theSubFolderIsWrittenWhenTheVersionIsCreatedAndCannotChangeOnTheDraft() throws Exception {
        String name = "c-" + UUID.randomUUID();
        Map<String, Object> body = with("subFolder", "slices/pg");
        body.put("name", name);
        long id = create(body);
        assertThat(call(HttpMethod.GET, path(id, ""), null, 200).get("versions").get(0).get("subFolder").asText())
                .isEqualTo("slices/pg");

        Map<String, Object> same = with("subFolder", "slices/pg");
        same.put("name", name);
        call(HttpMethod.PUT, path(id, ""), same, 200);
        Map<String, Object> other = with("subFolder", "elsewhere");
        other.put("name", name);
        assertThat(call(HttpMethod.PUT, path(id, ""), other, 422).get("detail").asText()).contains("sub-folder");
        call(HttpMethod.POST, "/api/v1/archive-configs", with("subFolder", "../x"), 422);

        activate(id, 200);
        call(HttpMethod.POST, path(id, "/versions"), null, 201);
        assertThat(call(HttpMethod.GET, path(id, ""), null, 200).get("versions").get(1).get("subFolder").asText())
                .isEqualTo("slices/pg");
    }

    @Test
    void theCustomerOfAnActivatedConfigurationCannotBeChanged() throws Exception {
        long id = create(request());
        activate(id, 200);
        call(HttpMethod.POST, path(id, "/versions"), null, 201);
        Map<String, Object> otherCustomer = request();
        otherCustomer.put("scope", Map.of("businessId", 11, "customerId", 2));
        assertThat(call(HttpMethod.PUT, path(id, ""), otherCustomer, 422).get("detail").asText())
                .isEqualTo("business 11 does not belong to customer 2");
        assertThat(draftScope(id).get("customerId").asLong()).isEqualTo(1);
    }

    @Test
    void aRepeatedHoldKeepsItsReasonUnlessANewOneIsGiven() throws Exception {
        long id = create(request());
        call(HttpMethod.PUT, path(id, "/hold"), Map.of("onHold", true, "reason", "legal hold"), 200);
        assertThat(call(HttpMethod.PUT, path(id, "/hold"), Map.of("onHold", true), 200).get("holdReason").asText())
                .isEqualTo("legal hold");
        assertThat(call(HttpMethod.PUT, path(id, "/hold"), Map.of("onHold", true, "reason", "  audit  "), 200)
                .get("holdReason").asText()).isEqualTo("audit");
        call(HttpMethod.PUT, path(id, "/hold"), Map.of("onHold", false), 200);
        assertThat(call(HttpMethod.PUT, path(id, "/hold"), Map.of("onHold", true), 200).hasNonNull("holdReason"))
                .isFalse();
    }

    @Test
    void aHoldReasonIsAtMost200CharactersAfterTrimming() throws Exception {
        long id = create(request());
        call(HttpMethod.PUT, path(id, "/hold"), Map.of("onHold", true, "reason", "x".repeat(201)), 422);
        assertThat(call(HttpMethod.PUT, path(id, "/hold"), Map.of("onHold", true, "reason", " " + "x".repeat(200) + " "), 200)
                .get("holdReason").asText()).hasSize(200);
    }

    @Test
    void theHoldReasonIsShownWhileOnHoldAndClearedOnRelease() throws Exception {
        long id = create(request());
        JsonNode held = call(HttpMethod.PUT, path(id, "/hold"), Map.of("onHold", true, "reason", "legal hold"), 200);
        assertThat(held.get("holdReason").asText()).isEqualTo("legal hold");
        JsonNode released = call(HttpMethod.PUT, path(id, "/hold"), Map.of("onHold", false), 200);
        assertThat(released.hasNonNull("holdReason")).isFalse();
    }

    @Test
    void activationNeedsTheLiveSchemaToMatchTheCatalog() throws Exception {
        long id = create(request());
        liveDefinition = definition("added_column");

        assertThat(activate(id, 409).get("detail").asText()).contains("refresh the data object");
    }

    // ---- validation

    @Test
    void invalidRulesAreRefusedWithTheReason() throws Exception {
        assertThat(refusal(with("scope", Map.of("siteId", 111)))).contains("scope.businessId");
        assertThat(refusal(with("cutoffZone", null))).contains("cut-off zone is required");
        assertThat(refusal(with("cutoffZone", "+05:30"))).contains("region time zone id");
        assertThat(refusal(with("dateField", Map.of("name", "created", "type", "TIMESTAMP"))))
                .contains("stored zone must be given");
        assertThat(refusal(with("windowLowerBound", "2999-01-01T00:00:00Z"))).contains("before the cut-off");
        assertThat(refusal(with("conditions", List.of(Map.of("field", "nope", "operator", "IS_NULL")))))
                .contains("'nope' is not a usable field");
        assertThat(refusal(with("storageLocationId", 999))).contains("storage location");
        assertThat(refusal(with("retention", Map.of("amount", 5000, "unit", "YEARS")))).contains("supported dates");
        assertThat(refusal(with("schedule", Map.of("type", "DAILY")))).contains("type and a zone");
        call(HttpMethod.POST, "/api/v1/archive-configs", with("conditons", List.of()), 400);
        call(HttpMethod.POST, "/api/v1/archive-configs", with("scope", Map.of("businessId", 11.5)), 400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM archive_config", Integer.class)).isZero();

        create(request());
        call(HttpMethod.POST, "/api/v1/archive-configs", request(), 409);
    }

    private static Map<String, Object> condition(String field, String value) {
        return Map.of("field", field, "operator", "LT", "values", List.of(value));
    }

    @Test
    void conditionDatesAreAcceptedOnlyFromYearOneToYear9999() throws Exception {
        for (var rejected : List.of(condition("born", "0000-12-31"), condition("born", "+10000-01-01"),
                condition("created", "0000-12-31T23:59:59"), condition("created", "+10000-01-01T00:00:00"))) {
            assertThat(refusal(with("conditions", List.of(rejected)))).as(rejected.toString())
                    .contains("condition on '" + rejected.get("field") + "'").contains("years 1 and 9999");
        }
        int i = 0;
        for (var accepted : List.of(condition("born", "0001-01-01"), condition("born", "9999-12-31"),
                condition("created", "0001-01-01T00:00:00"), condition("created", "9999-12-31T23:59:59"))) {
            Map<String, Object> body = with("conditions", List.of(accepted));
            body.put("name", "boundary-" + i++);
            create(body);
        }
    }

    @Test
    void aDecimalConditionValueKeepsEveryDigit() throws Exception {
        String exact = "12345678901234567.89";
        String body = json.writeValueAsString(with("conditions", List.of()))
                .replace("\"conditions\":[]", "\"conditions\":[{\"field\":\"amount\",\"operator\":\"GT\",\"values\":[" + exact + "]}]");
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/archive-configs", body);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(201);
        long id = json.readTree(r.getBody()).get("id").asLong();

        assertThat(send(HttpMethod.GET, path(id, ""), null).getBody()).contains(exact);
        call(HttpMethod.POST, path(id, "/preview"), null, 200);
        assertThat(previewed.rule().definition().conditions().get(0).values().get(0)).isEqualTo(new BigDecimal(exact));
    }

    // ---- warnings and the preview's failure modes

    @Test
    void warnsAboutAMutableDateFieldAndAShortRetention() throws Exception {
        long plain = create(request());
        assertThat(call(HttpMethod.GET, path(plain, ""), null, 200).get("versions").get(0).get("warnings")).isEmpty();

        Map<String, Object> body = with("name", "short");
        body.put("dateField", Map.of("name", "last_modified_date", "type", "TIMESTAMP", "storedZone", "UTC"));
        body.put("retention", Map.of("amount", 29, "unit", "DAYS"));
        JsonNode p = call(HttpMethod.POST, path(create(body), "/preview"), null, 200);
        assertThat(p.get("warnings")).extracting(JsonNode::asText).hasSize(2)
                .anyMatch(w -> w.contains("last_modified_date")).anyMatch(w -> w.contains("30 days"));

        Map<String, Object> thirty = with("name", "thirty");
        thirty.put("retention", Map.of("amount", 30, "unit", "DAYS"));
        assertThat(call(HttpMethod.POST, path(create(thirty), "/preview"), null, 200).get("warnings")).isEmpty();
    }

    @Test
    void previewOfNothingHasNoDatesAndNoBytesAndUsesTheCutoff() throws Exception {
        JsonNode p = call(HttpMethod.POST, path(create(request()), "/preview"), null, 200);

        assertThat(p.get("eligible").asLong()).isZero();
        assertThat(p.get("oldest").isNull()).isTrue();
        assertThat(p.get("countsParentOnly").asBoolean()).isTrue();
        assertThat(p.get("estimatedBytes").isNull()).isTrue();
        assertThat(previewed.rule().definition().dateField().storedZone()).isEqualTo(java.time.ZoneId.of("Asia/Dubai"));
        assertThat(p.get("predicateText").asText())
                .startsWith("created < " + LocalDate.now(ZoneOffset.UTC).minusDays(180) + "T00:00 UTC");
    }

    @Test
    void aPreviewThatDoesNotAnswerIsA504WithAClearMessage() throws Exception {
        long id = create(request());
        slowPreview = true;

        long start = System.nanoTime();
        JsonNode problem = call(HttpMethod.POST, path(id, "/preview"), null, 504);

        assertThat(problem.get("detail").asText()).contains("did not finish within 1 seconds");
        assertThat(System.nanoTime() - start).isLessThan(20_000_000_000L);
    }

    // ---- requests that run at the same time

    @FunctionalInterface
    private interface Request {
        ResponseEntity<String> send() throws Exception;
    }

    /**
     * Runs both requests while the version table refuses writes (reads still work), so each gets as far as it can
     * before either of them commits; then lets them go. Returns the two statuses, sorted.
     */
    private List<Integer> atTheSameTime(Request first, Request second) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(2);
             Connection blocker = jdbc.getDataSource().getConnection()) {
            blocker.setAutoCommit(false);
            Future<ResponseEntity<String>> a;
            Future<ResponseEntity<String>> b;
            try (Statement s = blocker.createStatement()) {
                s.execute("LOCK TABLE archive_config_version IN SHARE MODE");
                a = pool.submit(first::send);
                b = pool.submit(second::send);
                awaitBlockedSessions(2);
            } finally {
                blocker.rollback();
            }
            return Stream.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS))
                    .map(r -> r.getStatusCode().value()).sorted().toList();
        }
    }

    private void awaitBlockedSessions(int count) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            if (jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                    + "AND wait_event_type = 'Lock'", Integer.class) >= count) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the requests did not reach the database together");
    }

    @Test
    void ofTwoSimultaneousActivationsExactlyOneSucceeds() throws Exception {
        long id = create(request());
        Map<String, Object> seen = seen(id);
        Request activation = () -> send(HttpMethod.POST, path(id, "/activate"), seen);

        assertThat(atTheSameTime(activation, activation)).containsExactly(200, 409);
    }

    @Test
    void ofTwoSimultaneousNewDraftsExactlyOneSucceeds() throws Exception {
        long id = create(request());
        activate(id, 200);
        Request newDraft = () -> send(HttpMethod.POST, path(id, "/versions"), null);

        assertThat(atTheSameTime(newDraft, newDraft)).containsExactly(201, 409);
        assertThat(call(HttpMethod.GET, path(id, ""), null, 200).get("versions")).hasSize(2);
    }

    private static final String INSERT_DRAFT = "INSERT INTO archive_config_version (config_id, version, status, "
            + "storage_location_id, definition, schema_version, created_at, updated_at) "
            + "SELECT config_id, %d, 'DRAFT', storage_location_id, definition, schema_version, now(), now() "
            + "FROM archive_config_version WHERE config_id = %d AND version = 1";

    /** The row lock keeps API requests from reaching this index, so two transactions write to the table itself. */
    @Test
    void theDatabaseAllowsOneDraftEvenForTwoSimultaneousWriters() throws Exception {
        long id = create(request());
        activate(id, 200);

        try (ExecutorService pool = Executors.newSingleThreadExecutor();
             Connection first = jdbc.getDataSource().getConnection();
             Connection second = jdbc.getDataSource().getConnection()) {
            first.setAutoCommit(false);
            try (Statement a = first.createStatement(); Statement b = second.createStatement()) {
                a.executeUpdate(INSERT_DRAFT.formatted(2, id));
                Future<Integer> other = pool.submit(() -> b.executeUpdate(INSERT_DRAFT.formatted(3, id)));
                // the second writer either waits for the first (index) or has already finished (no index)
                for (int i = 0; i < 100 && !other.isDone(); i++) {
                    if (jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'",
                            Integer.class) > 0) {
                        break;
                    }
                    Thread.sleep(50);
                }
                first.commit();

                assertThatThrownBy(() -> other.get(30, TimeUnit.SECONDS))
                        .hasMessageContaining("archive_config_one_draft");
            }
        }
    }

    @Test
    void theDatabaseAllowsOneActiveVersion() throws Exception {
        long id = create(request());
        activate(id, 200);
        call(HttpMethod.POST, path(id, "/versions"), null, 201);

        assertThatThrownBy(() -> jdbc.update("UPDATE archive_config_version SET status = 'ACTIVE' "
                + "WHERE config_id = " + id + " AND version = 2")).hasMessageContaining("archive_config_one_active");
    }

    // ---- the draft the caller saw

    @Test
    void activatingADraftThatChangedSinceItWasReadIsAConflict() throws Exception {
        long id = create(request());
        Map<String, Object> old = seen(id);
        call(HttpMethod.PUT, path(id, ""), with("retention", Map.of("amount", 90, "unit", "DAYS")), 200);

        assertThat(call(HttpMethod.POST, path(id, "/activate"), old, 409).get("detail").asText())
                .contains("draft changed");
        call(HttpMethod.POST, path(id, "/activate"), Map.of("version", 1), 422);
        activate(id, 200);
    }

    @Test
    void aDraftEditedWhileItIsBeingActivatedIsNotActivated() throws Exception {
        long id = create(request());
        Map<String, Object> seen = seen(id);
        introspectionGate = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<ResponseEntity<String>> activation = pool.submit(
                    () -> send(HttpMethod.POST, path(id, "/activate"), seen));
            assertThat(introspecting.await(10, TimeUnit.SECONDS)).isTrue();
            call(HttpMethod.PUT, path(id, ""), with("retention", Map.of("amount", 90, "unit", "DAYS")), 200);
            introspectionGate.countDown();

            assertThat(activation.get(30, TimeUnit.SECONDS).getStatusCode().value()).isEqualTo(409);
        }
        assertThat(call(HttpMethod.GET, path(id, ""), null, 200).get("versions").get(0).get("status").asText())
                .isEqualTo("DRAFT");
    }

    // ---- more refusals

    @Test
    void activationRefusesAMissingObjectAndAnInactiveStorageLocation() throws Exception {
        long id = create(request());
        missingObject = true;
        assertThat(activate(id, 409).get("detail").asText()).contains("no longer exists");
        missingObject = false;

        jdbc.update("UPDATE storage_location SET active = false WHERE id = ?", storage);
        try {
            assertThat(activate(id, 422).get("detail").asText()).contains("active storage location");
        } finally {
            jdbc.update("UPDATE storage_location SET active = true WHERE id = ?", storage);
        }
    }

    @Test
    void aMongoSourceMustBeProvenReadOnlyAndMatchItsCatalogSchema() throws Exception {
        object = register("ipd-clinical", "logs");
        Map<String, Object> body = request();
        body.put("ownership", Map.of("businessField", "businessId"));
        body.put("dateField", Map.of("name", "at", "type", "INSTANT"));
        long id = create(body);

        mongoCanWrite = null;
        assertThat(activate(id, 422).get("detail").asText()).contains("cannot prove");
        mongoCanWrite = true;
        assertThat(activate(id, 422).get("detail").asText()).contains("can write");
        mongoCanWrite = false;
        extraMongoPath = true;
        assertThat(activate(id, 409).get("detail").asText()).contains("refresh the data object");
        extraMongoPath = false;
        activate(id, 200);
    }

    /** A snapshot stored before T05b has no "default" or "generated" keys, but the live definition has them. */
    @SuppressWarnings("unchecked")
    @Test
    void aVersionOneSnapshotWithoutDefaultsMustBeRefreshedBeforeActivation() throws Exception {
        long id = create(request());
        assertThat(jdbc.queryForObject("SELECT definition::text FROM schema_snapshot WHERE data_object_id = ? "
                + "AND version = 1", String.class, object)).doesNotContain("\"default\"", "\"generated\"");
        Map<String, Object> now = new LinkedHashMap<>(liveDefinition);
        now.put("columns", ((List<Map<String, Object>>) now.get("columns")).stream().map(c -> {
            Map<String, Object> column = new LinkedHashMap<>(c);
            column.put("default", null);
            column.put("generated", null);
            return column;
        }).toList());
        liveDefinition = now;

        assertThat(activate(id, 409).get("detail").asText()).contains("refresh the data object first");

        call(HttpMethod.POST, "/api/v1/data-objects/" + object + "/schema-refresh", null, 200);
        activate(id, 200);
        assertThat(jdbc.queryForObject("SELECT schema_version FROM archive_config_version WHERE config_id = ?",
                Integer.class, id)).isEqualTo(2);
    }

    @Test
    void anActivatedVersionIsPreviewedAgainstItsOwnSnapshot() throws Exception {
        long id = create(request());
        activate(id, 200);
        liveDefinition = definition("added_column");
        call(HttpMethod.POST, "/api/v1/data-objects/" + object + "/schema-refresh", null, 200);

        call(HttpMethod.POST, path(id, "/preview"), null, 200);

        assertThat(previewed.rule().shape().field("added_column")).isEmpty();
    }

    @Test
    void anActivationWhoseSchemaReadDoesNotAnswerIsA504() throws Exception {
        long id = create(request());
        slowIntrospection = true;

        assertThat(activate(id, 504).get("detail").asText()).contains("source schema did not finish");
    }

    @Test
    void aStoredRuleWithAnUnknownFieldIsStillRead() throws Exception {
        long id = create(request());
        jdbc.update("UPDATE archive_config_version SET definition = jsonb_set(jsonb_set(definition, "
                + "'{addedLater}', 'true'), '{scope,addedLater}', '1') WHERE config_id = ?", id);

        JsonNode rule = call(HttpMethod.GET, path(id, ""), null, 200).get("versions").get(0).get("rule");

        assertThat(rule.get("scope").get("businessId").asLong()).isEqualTo(11);
        activate(id, 200);
        call(HttpMethod.POST, path(id, "/preview"), null, 200);
    }

    @Test
    void theOpenApiDocumentListsTheEndpoints() throws Exception {
        JsonNode paths = call(HttpMethod.GET, "/v3/api-docs", null, 200).get("paths");

        for (String p : List.of("", "/{id}", "/{id}/versions", "/{id}/activate", "/{id}/deactivate", "/{id}/schedule",
                "/{id}/hold", "/{id}/preview")) {
            assertThat(paths.has("/api/v1/archive-configs" + p)).as(p).isTrue();
        }
    }
}

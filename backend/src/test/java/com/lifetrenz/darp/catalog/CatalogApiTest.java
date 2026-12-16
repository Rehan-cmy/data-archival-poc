package com.lifetrenz.darp.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.EnvSource;
import com.lifetrenz.darp.registry.ResolvedConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
 * Catalog through the REST API with the real metadata database (Testcontainers) and fake SchemaIntrospectors.
 * The real introspectors are covered by PgSchemaIntrospectorTest and MongoSchemaIntrospectorTest.
 * Skipped, and reported as skipped, without Docker.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.main.allow-bean-definition-overriding=true")
class CatalogApiTest {

    private static final String META_PW = UUID.randomUUID().toString();
    private static final String SRC_PW = UUID.randomUUID().toString();
    static final Map<String, String> ENV = new ConcurrentHashMap<>();
    private static final Path BASE;

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("darp").withUsername("darp").withPassword(META_PW);

    static {
        try {
            BASE = Files.createTempDirectory("darp-catalog-it");
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        ENV.put("T_META_PW", META_PW);
        ENV.put("T_SRC_PW", SRC_PW);
        Files.createDirectories(BASE.resolve("config"));
        Files.writeString(BASE.resolve("config/connections.yml"), """
                storage:
                  - { name: local-default, root: ./data/archive }
                environments:
                  - code: local
                    name: Local
                    databases:
                      - { name: core, role: CORE_ORG, type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:1/core", username: reader, password: "${T_SRC_PW}" }
                      - { name: ipd-service, role: SOURCE, type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:1/ipd", username: reader, password: "${T_SRC_PW}" }
                      - { name: ipd-clinical, role: SOURCE, type: MONGODB, uri: "mongodb://reader:${T_SRC_PW}@127.0.0.1:1/?replicaSet=rs0", database: CLINICAL }
                      - { name: ipd-restore, role: RESTORE_TARGET, type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:1/restore", username: restorer, password: "${T_SRC_PW}" }
                  - code: other
                    name: Other
                    databases:
                      - { name: other-src, role: SOURCE, type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:1/o", username: reader, password: "${T_SRC_PW}" }
                """);
        registry.add("darp.base-dir", () -> BASE.toString().replace('\\', '/'));
        registry.add("darp.meta.url", () -> PG.getJdbcUrl().replace("localhost", "127.0.0.1"));
        registry.add("darp.meta.username", () -> "darp");
        registry.add("darp.meta.password-env", () -> "T_META_PW");
    }

    /** Scriptable stand-in for the real introspectors (the seam). Records which objects were introspected. */
    static class FakeIntrospector implements SchemaIntrospector {
        final DatabaseType type;
        final Map<String, ObjectSchema> objects = new LinkedHashMap<>();
        final List<String> introspected = new ArrayList<>();
        volatile RuntimeException failure;

        FakeIntrospector(DatabaseType type) {
            this.type = type;
        }

        @Override
        public DatabaseType type() {
            return type;
        }

        @Override
        public String schemaName() {
            return type == DatabaseType.POSTGRESQL ? "public" : "";
        }

        @Override
        public List<AvailableObject> available(ResolvedConnection connection) {
            fail();
            return objects.values().stream().map(o -> new AvailableObject(o.schemaName(), o.name(), 1000L)).toList();
        }

        @Override
        public Optional<ObjectSchema> introspect(ResolvedConnection connection, String objectName) {
            fail();
            introspected.add(objectName);
            return Optional.ofNullable(objects.get(objectName));
        }

        private void fail() {
            if (failure != null) {
                throw failure;
            }
        }
    }

    static final FakeIntrospector PG_FAKE = new FakeIntrospector(DatabaseType.POSTGRESQL);
    static final FakeIntrospector MONGO_FAKE = new FakeIntrospector(DatabaseType.MONGODB);

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        EnvSource testEnvSource() {
            return name -> Optional.ofNullable(ENV.get(name));
        }

        @Bean("pgSchemaIntrospector")
        SchemaIntrospector pgSchemaIntrospector() {
            return PG_FAKE;
        }

        @Bean("mongoSchemaIntrospector")
        SchemaIntrospector mongoSchemaIntrospector() {
            return MONGO_FAKE;
        }
    }

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        // CASCADE reaches archive_config_version, whose trigger refuses TRUNCATE: triggers off for this clean-up only
        jdbc.execute("SET session_replication_role = replica; "
                + "TRUNCATE object_relation, schema_snapshot, data_object CASCADE; SET session_replication_role = origin");
        PG_FAKE.objects.clear();
        PG_FAKE.introspected.clear();
        PG_FAKE.failure = null;
        MONGO_FAKE.objects.clear();
        MONGO_FAKE.introspected.clear();
        MONGO_FAKE.failure = null;
        ENV.put("T_SRC_PW", SRC_PW);
    }

    // ---- fixtures: definitions shaped like the real introspection output

    static Map<String, Object> col(String name, String type, String udt, boolean nullable) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("type", type);
        m.put("udt", udt);
        m.put("nullable", nullable);
        return m;
    }

    static Map<String, Object> fk(String name, String column, String refTable, String refColumn) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("columns", List.of(column));
        m.put("refSchema", "public");
        m.put("refTable", refTable);
        m.put("refColumns", List.of(refColumn));
        return m;
    }

    static ObjectSchema pgTable(String name, List<String> pk, List<Map<String, Object>> columns,
                                List<Map<String, Object>> fks) {
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("kind", "POSTGRESQL");
        def.put("schema", "public");
        def.put("name", name);
        def.put("columns", columns);
        def.put("primaryKey", pk);
        def.put("foreignKeys", fks);
        def.put("indexes", List.of());
        return new ObjectSchema("public", name, pk, def, Map.of("rowEstimate", 1000));
    }

    static ObjectSchema audit() {
        return pgTable("activity_audit", List.of("id"),
                List.of(col("id", "bigint", "int8", false), col("business_id", "bigint", "int8", true)), List.of());
    }

    static ObjectSchema auditChange() {
        return pgTable("activity_audit_change", List.of("id"),
                List.of(col("id", "bigint", "int8", false), col("audit_id", "bigint", "int8", false)),
                List.of(fk("fk_change_audit", "audit_id", "activity_audit", "id")));
    }

    // ---- helpers

    private JsonNode get(String path) throws Exception {
        return json.readTree(rest.getForEntity(path, String.class).getBody());
    }

    private long envId(String code) throws Exception {
        for (JsonNode e : get("/api/v1/environments")) {
            if (e.get("code").asText().equals(code)) {
                return e.get("id").asLong();
            }
        }
        throw new AssertionError("no environment " + code);
    }

    private long dbId(String env, String name) throws Exception {
        for (JsonNode d : get("/api/v1/environments/" + envId(env) + "/databases")) {
            if (d.get("name").asText().equals(name)) {
                return d.get("id").asLong();
            }
        }
        throw new AssertionError("no database " + name);
    }

    private ResponseEntity<String> register(String env, String db, String object) throws Exception {
        return post("/api/v1/environments/" + envId(env) + "/data-objects",
                "{\"databaseId\":" + dbId(env, db) + ",\"objectName\":\"" + object + "\"}");
    }

    private ResponseEntity<String> post(String path, String body) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, h), String.class);
    }

    private JsonNode registered(String object) throws Exception {
        ResponseEntity<String> r = register("local", "ipd-service", object);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(r.getBody()).isTrue();
        return json.readTree(r.getBody());
    }

    private JsonNode refresh(long objectId) throws Exception {
        ResponseEntity<String> r = post("/api/v1/data-objects/" + objectId + "/schema-refresh", null);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(r.getBody()).isTrue();
        return json.readTree(r.getBody());
    }

    // ---- the card's first test

    @Test
    void refreshWithoutChangeKeepsTheFingerprintAndVersionOne() throws Exception {
        PG_FAKE.objects.put("activity_audit", audit());
        JsonNode created = registered("activity_audit");
        assertThat(created.get("currentVersion").asInt()).isEqualTo(1);
        String fingerprint = created.get("fingerprint").asText();
        assertThat(fingerprint).matches("[0-9a-f]{64}");

        JsonNode again = refresh(created.get("id").asLong());

        assertThat(again.get("changed").asBoolean()).isFalse();
        assertThat(again.get("object").get("currentVersion").asInt()).isEqualTo(1);
        assertThat(again.get("object").get("fingerprint").asText()).isEqualTo(fingerprint);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM schema_snapshot", Integer.class)).isEqualTo(1);
    }

    @Test
    void registeringTwiceReturnsTheExistingObjectAndNeverAddsAVersion() throws Exception {
        PG_FAKE.objects.put("activity_audit", audit());
        ResponseEntity<String> first = register("local", "ipd-service", "activity_audit");
        ResponseEntity<String> second = register("local", "ipd-service", "activity_audit");

        assertThat(first.getStatusCode().value()).isEqualTo(201);
        assertThat(second.getStatusCode().value()).isEqualTo(200);
        assertThat(json.readTree(second.getBody())).isEqualTo(json.readTree(first.getBody()));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM data_object", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM schema_snapshot", Integer.class)).isEqualTo(1);
        assertThat(PG_FAKE.introspected).as("second call does not touch the source").hasSize(1);
    }

    @Test
    void relationExistsOnlyWhenBothEndsAreRegisteredWhicheverOrder() throws Exception {
        PG_FAKE.objects.put("activity_audit", audit());
        PG_FAKE.objects.put("activity_audit_change", auditChange());

        long child = registered("activity_audit_change").get("id").asLong();
        assertThat(get("/api/v1/data-objects/" + child).get("relations")).as("parent not registered yet").isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM object_relation", Integer.class)).isZero();
        // the FK stays in the snapshot even though no relation row exists
        assertThat(get("/api/v1/data-objects/" + child + "/schema").get("definition").get("foreignKeys")).hasSize(1);

        long parent = registered("activity_audit").get("id").asLong();
        JsonNode relations = get("/api/v1/data-objects/" + parent).get("relations");
        assertThat(relations).hasSize(1);
        assertThat(relations.get(0).get("parentName").asText()).isEqualTo("activity_audit");
        assertThat(relations.get(0).get("childName").asText()).isEqualTo("activity_audit_change");
        assertThat(relations.get(0).get("childColumns").get(0).asText()).isEqualTo("audit_id");
        assertThat(relations.get(0).get("parentColumns").get(0).asText()).isEqualTo("id");
        assertThat(get("/api/v1/data-objects/" + child).get("relations")).hasSize(1);
    }

    @Test
    void relationsAreRecheckedAtRefreshAndRegistrationOfTheParentNeverRefusesTheChild() throws Exception {
        PG_FAKE.objects.put("activity_audit", audit());
        PG_FAKE.objects.put("activity_audit_change", auditChange());
        registered("activity_audit");
        long child = registered("activity_audit_change").get("id").asLong();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM object_relation", Integer.class)).isEqualTo(1);

        // the FK is dropped in the source: the next refresh makes a new version and removes the relation
        PG_FAKE.objects.put("activity_audit_change", pgTable("activity_audit_change", List.of("id"),
                List.of(col("id", "bigint", "int8", false), col("audit_id", "bigint", "int8", false)), List.of()));
        JsonNode r = refresh(child);

        assertThat(r.get("changed").asBoolean()).isTrue();
        assertThat(r.get("object").get("currentVersion").asInt()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM object_relation", Integer.class)).isZero();
    }

    @Test
    void aChangedColumnTypeMakesVersionTwoAndKeepsVersionOneReadable() throws Exception {
        PG_FAKE.objects.put("activity_audit", audit());
        JsonNode created = registered("activity_audit");
        long id = created.get("id").asLong();

        PG_FAKE.objects.put("activity_audit", pgTable("activity_audit", List.of("id"),
                List.of(col("id", "bigint", "int8", false), col("business_id", "integer", "int4", true)), List.of()));
        JsonNode r = refresh(id);

        assertThat(r.get("changed").asBoolean()).isTrue();
        assertThat(r.get("previousVersion").asInt()).isEqualTo(1);
        assertThat(r.get("object").get("currentVersion").asInt()).isEqualTo(2);
        assertThat(r.get("object").get("fingerprint").asText()).isNotEqualTo(created.get("fingerprint").asText());
        JsonNode v1 = get("/api/v1/data-objects/" + id + "/schema?version=1");
        assertThat(v1.get("fingerprint").asText()).isEqualTo(created.get("fingerprint").asText());
        assertThat(v1.get("definition").get("columns").get(1).get("type").asText()).isEqualTo("bigint");
        assertThat(get("/api/v1/data-objects/" + id + "/schema").get("version").asInt()).isEqualTo(2);
        assertThat(rest.getForEntity("/api/v1/data-objects/" + id + "/schema?version=9", String.class)
                .getStatusCode().value()).isEqualTo(404);
    }

    // ---- column defaults (T05b)

    static Map<String, Object> withDefault(Map<String, Object> column, String defaultValue, String generated) {
        column.put("default", defaultValue);
        column.put("generated", generated);
        return column;
    }

    static ObjectSchema auditWithDefault(String defaultValue) {
        return pgTable("activity_audit", List.of("id"), List.of(
                withDefault(col("id", "bigint", "int8", false), null, null),
                withDefault(col("business_id", "bigint", "int8", true), defaultValue, null)), List.of());
    }

    @Test
    void aChangedColumnDefaultMakesVersionTwo() throws Exception {
        PG_FAKE.objects.put("activity_audit", auditWithDefault("1"));
        long id = registered("activity_audit").get("id").asLong();
        PG_FAKE.objects.put("activity_audit", auditWithDefault("2"));

        JsonNode r = refresh(id);

        assertThat(r.get("changed").asBoolean()).isTrue();
        assertThat(r.get("object").get("currentVersion").asInt()).isEqualTo(2);
    }

    /** A snapshot stored before defaults were recorded has no such keys: one refresh adds them, no later one does. */
    @Test
    void anObjectRegisteredWithoutDefaultsGoesToVersionTwoOnceAndStaysThere() throws Exception {
        PG_FAKE.objects.put("activity_audit", audit());
        long id = registered("activity_audit").get("id").asLong();
        PG_FAKE.objects.put("activity_audit", auditWithDefault(null));

        JsonNode first = refresh(id);
        JsonNode second = refresh(id);
        JsonNode third = refresh(id);

        assertThat(first.get("changed").asBoolean()).isTrue();
        assertThat(first.get("object").get("currentVersion").asInt()).isEqualTo(2);
        assertThat(second.get("changed").asBoolean()).isFalse();
        assertThat(third.get("changed").asBoolean()).isFalse();
        assertThat(third.get("object").get("currentVersion").asInt()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM schema_snapshot", Integer.class)).isEqualTo(2);
    }

    // ---- what /schema may show (T05b): the stored definition is complete, the response is not

    private static Map<String, Object> index(String name, String definition) {
        return Map.of("name", name, "definition", definition);
    }

    private long registerPgWithIndexes(String defaultValue, List<Map<String, Object>> indexes) throws Exception {
        ObjectSchema table = pgTable("activity_audit", List.of("id"), List.of(
                withDefault(col("id", "bigint", "int8", false), defaultValue, null),
                withDefault(col("total", "bigint", "int8", true), null, "(id * 4111)")), List.of());
        table.definition().put("indexes", indexes);
        PG_FAKE.objects.put("activity_audit", table);
        return registered("activity_audit").get("id").asLong();
    }

    @Test
    void theSchemaResponseHasNoColumnDefaultOrGeneratedExpressionButTheStoredDefinitionKeepsThem() throws Exception {
        long id = registerPgWithIndexes("'SECRET-DEFAULT'::text", List.of());

        for (String query : List.of("", "?version=1")) {
            JsonNode columns = get("/api/v1/data-objects/" + id + "/schema" + query).get("definition").get("columns");

            assertThat(columns).hasSize(2);
            assertThat(columns.get(0).has("default")).as("default " + query).isFalse();
            assertThat(columns.get(1).has("generated")).as("generated " + query).isFalse();
            assertThat(columns.get(0).get("type").asText()).isEqualTo("bigint");
        }
        assertThat(jdbc.queryForObject("SELECT definition::text FROM schema_snapshot", String.class))
                .contains("SECRET-DEFAULT", "(id * 4111)");
    }

    @Test
    void theSchemaResponseCutsTheIndexPredicateAndSaysTheIndexIsPartial() throws Exception {
        String on = " ON public.activity_audit USING btree ";
        long id = registerPgWithIndexes(null, List.of(
                index("plain", "CREATE INDEX plain" + on + "(id)"),
                index("literal", "CREATE UNIQUE INDEX literal" + on + "(id) WHERE (note = 'SECRET it''s'::text)"),
                index("quoted", "CREATE INDEX \"a WHERE b\"" + on + "(\"c WHERE d\", lower(' WHERE '::text)) WITH (note=' WHERE ')"),
                index("both", "CREATE INDEX both" + on + "(\"c WHERE d\") WHERE (id > 4111)"),
                index("broken", "CREATE INDEX broken" + on + "(id, 'SECRET WHERE ")));

        for (String query : List.of("", "?version=1")) {
            JsonNode ix = get("/api/v1/data-objects/" + id + "/schema" + query).get("definition").get("indexes");

            assertThat(ix).extracting(i -> i.get("partial").asBoolean()).containsExactly(false, true, false, true, false);
            assertThat(ix).allSatisfy(i -> assertThat(i.has("definition")).as("index text is never returned").isFalse());
            assertThat(ix.get(1).get("unique").asBoolean()).isTrue();
            assertThat(ix.get(1).get("method").asText()).isEqualTo("btree");
            assertThat(ix.get(2).get("columns")).extracting(JsonNode::asText)
                    .containsExactly("\"c WHERE d\"", "(expression)");
            assertThat(ix.get(3).get("columns")).extracting(JsonNode::asText).containsExactly("\"c WHERE d\"");
            assertThat(ix.get(4).has("columns")).as("text that cannot be read gives no columns").isFalse();
            assertThat(ix.toString()).doesNotContain("SECRET", "4111");
        }
        assertThat(jdbc.queryForObject("SELECT definition::text FROM schema_snapshot", String.class)).contains("4111");
    }

    @Test
    void theSchemaResponseReplacesTheMongoPartialFilterWithAFlag() throws Exception {
        Map<String, Object> partial = new LinkedHashMap<>();
        partial.put("name", "patient_1");
        partial.put("partialFilter", "{\"patientName\": \"SECRET\"}");
        Map<String, Object> full = new LinkedHashMap<>();
        full.put("name", "_id_");
        full.put("partialFilter", null);
        MONGO_FAKE.objects.put("api_audit_log", new ObjectSchema("", "api_audit_log", List.of("_id"),
                Map.of("kind", "MONGODB", "name", "api_audit_log", "paths", List.of(), "indexes", List.of(partial, full)),
                Map.of()));
        register("local", "ipd-clinical", "api_audit_log");
        long id = get("/api/v1/environments/" + envId("local") + "/data-objects").get(0).get("id").asLong();

        for (String query : List.of("", "?version=1")) {
            JsonNode ix = get("/api/v1/data-objects/" + id + "/schema" + query).get("definition").get("indexes");

            assertThat(ix).extracting(i -> i.get("partial").asBoolean()).containsExactly(true, false);
            assertThat(ix).allSatisfy(i -> assertThat(i.has("partialFilter")).isFalse());
            assertThat(ix.toString()).doesNotContain("SECRET");
        }
    }

    @Test
    void theSchemaResponseReturnsOnlyListedKeys() throws Exception {
        Map<String, Object> column = withDefault(col("id", "bigint", "int8", false), null, null);
        column.put("comment", "SECRET-COLUMN");
        ObjectSchema table = pgTable("activity_audit", List.of("id"), List.of(column), List.of());
        table.definition().put("check", "SECRET-TOP");
        table.definition().put("indexes", List.of(Map.of("name", "ix", "definition",
                "CREATE INDEX ix ON public.activity_audit USING btree (id)", "comment", "SECRET-INDEX")));
        table.definition().put("foreignKeys", List.of(Map.of("name", "fk", "columns", List.of("id"),
                "refSchema", "public", "refTable", "other", "refColumns", List.of("id"), "comment", "SECRET-FK")));
        PG_FAKE.objects.put("activity_audit", new ObjectSchema(table.schemaName(), table.name(), table.primaryKey(),
                table.definition(), Map.of("rowEstimate", 5, "mostCommonValues", "SECRET-STATS")));
        long id = registered("activity_audit").get("id").asLong();

        JsonNode response = get("/api/v1/data-objects/" + id + "/schema");

        assertThat(response.toString()).doesNotContain("SECRET");
        assertThat(response.get("definition").get("columns").get(0).get("name").asText()).isEqualTo("id");
        assertThat(response.get("definition").get("foreignKeys").get(0).get("refTable").asText()).isEqualTo("other");
        assertThat(response.get("stats").get("rowEstimate").asInt()).isEqualTo(5);
    }

    @Test
    void statisticsAloneNeverChangeTheFingerprint() throws Exception {
        PG_FAKE.objects.put("activity_audit", audit());
        long id = registered("activity_audit").get("id").asLong();
        ObjectSchema a = audit();
        PG_FAKE.objects.put("activity_audit", new ObjectSchema(a.schemaName(), a.name(), a.primaryKey(),
                a.definition(), Map.of("rowEstimate", 999999)));

        JsonNode r = refresh(id);

        assertThat(r.get("changed").asBoolean()).isFalse();
        assertThat(get("/api/v1/data-objects/" + id + "/schema").get("stats").get("rowEstimate").asInt()).isEqualTo(999999);
    }

    @Test
    void compositeOrMissingPrimaryKeyIsRejectedAndNothingIsStored() throws Exception {
        PG_FAKE.objects.put("two_keys", pgTable("two_keys", List.of("a", "b"),
                List.of(col("a", "bigint", "int8", false), col("b", "bigint", "int8", false)), List.of()));
        PG_FAKE.objects.put("no_key", pgTable("no_key", List.of(), List.of(col("a", "bigint", "int8", true)), List.of()));

        ResponseEntity<String> composite = register("local", "ipd-service", "two_keys");
        ResponseEntity<String> none = register("local", "ipd-service", "no_key");

        assertThat(composite.getStatusCode().value()).isEqualTo(422);
        assertThat(composite.getBody()).contains("composite");
        assertThat(none.getStatusCode().value()).isEqualTo(422);
        assertThat(none.getBody()).contains("no primary key");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM data_object", Integer.class)).isZero();
    }

    @Test
    void mongoCollectionRegistersWithIdAsKeyAndNothingIsRejectedForId() throws Exception {
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("kind", "MONGODB");
        def.put("database", "CLINICAL");
        def.put("name", "api_audit_log");
        def.put("paths", List.of(Map.of("path", "_id", "types", List.of("objectId", "string")),
                Map.of("path", "customerBusinessId", "types", List.of("int", "long"))));
        def.put("indexes", List.of());
        MONGO_FAKE.objects.put("api_audit_log", new ObjectSchema("", "api_audit_log", List.of("_id"), def,
                Map.of("sampledDocuments", 500)));

        ResponseEntity<String> r = register("local", "ipd-clinical", "api_audit_log");

        assertThat(r.getStatusCode().value()).isEqualTo(201);
        JsonNode o = json.readTree(r.getBody());
        assertThat(o.get("keyColumn").asText()).isEqualTo("_id");
        assertThat(o.get("kind").asText()).isEqualTo("MONGODB_COLLECTION");
        JsonNode idTypes = get("/api/v1/data-objects/" + o.get("id").asLong() + "/schema")
                .get("definition").get("paths").get(0).get("types");
        assertThat(idTypes).extracting(JsonNode::asText).containsExactly("objectId", "string");
    }

    @Test
    void availableObjectsShowEveryObjectAndWhichAreRegistered() throws Exception {
        PG_FAKE.objects.put("activity_audit", audit());
        PG_FAKE.objects.put("discount_transaction", pgTable("discount_transaction", List.of("id"),
                List.of(col("id", "bigint", "int8", false)), List.of()));
        registered("activity_audit");

        JsonNode list = get("/api/v1/environments/" + envId("local") + "/available-objects?databaseId=" + dbId("local", "ipd-service"));

        assertThat(list).hasSize(2);
        assertThat(list.get(0).get("name").asText()).isEqualTo("activity_audit");
        assertThat(list.get(0).get("registered").asBoolean()).isTrue();
        assertThat(list.get(1).get("name").asText()).isEqualTo("discount_transaction");
        assertThat(list.get(1).get("registered").asBoolean()).isFalse();
    }

    @Test
    void objectsAreIdentifiedByDatabaseSchemaAndNameLikeTheUniqueKey() throws Exception {
        PG_FAKE.objects.put("activity_audit", audit());
        long publicId = registered("activity_audit").get("id").asLong();
        long databaseId = dbId("local", "ipd-service");
        // the same table name in another schema of the same database: allowed by UNIQUE (database_id, schema_name, object_name)
        long otherId = jdbc.queryForObject("""
                INSERT INTO data_object (database_id, schema_name, object_name, kind, key_column)
                VALUES (?, 'other', 'activity_audit', 'POSTGRESQL_TABLE', 'id') RETURNING id""", Long.class, databaseId);
        jdbc.update("INSERT INTO schema_snapshot (data_object_id, version, fingerprint, definition) VALUES (?, 1, ?, '{}'::jsonb)",
                otherId, "a".repeat(64));

        ResponseEntity<String> again = register("local", "ipd-service", "activity_audit");
        JsonNode list = get("/api/v1/environments/" + envId("local") + "/available-objects?databaseId=" + databaseId);

        assertThat(again.getStatusCode().value()).as(again.getBody()).isEqualTo(200);
        assertThat(json.readTree(again.getBody()).get("id").asLong()).isEqualTo(publicId);
        assertThat(list).hasSize(1);
        assertThat(list.get(0).get("registered").asBoolean()).isTrue();
        assertThat(list.get(0).get("objectId").asLong()).isEqualTo(publicId);
    }

    @Test
    void onlyAnActiveSourceOfThatEnvironmentCanBeIntrospected() throws Exception {
        PG_FAKE.objects.put("activity_audit", audit());
        long local = envId("local");
        String body = "{\"databaseId\":%d,\"objectName\":\"activity_audit\"}";

        assertThat(post("/api/v1/environments/" + local + "/data-objects", body.formatted(dbId("local", "ipd-restore")))
                .getStatusCode().value()).as("restore target").isEqualTo(422);
        assertThat(post("/api/v1/environments/" + local + "/data-objects", body.formatted(dbId("local", "core")))
                .getStatusCode().value()).as("core org").isEqualTo(422);
        assertThat(post("/api/v1/environments/" + local + "/data-objects", body.formatted(dbId("other", "other-src")))
                .getStatusCode().value()).as("other environment").isEqualTo(404);
        assertThat(post("/api/v1/environments/" + local + "/data-objects", "{\"databaseId\":" + dbId("local", "ipd-service") + "}")
                .getStatusCode().value()).as("missing name").isEqualTo(422);
        assertThat(register("local", "ipd-service", "does_not_exist").getStatusCode().value()).isEqualTo(404);
        assertThat(PG_FAKE.introspected).as("rejected requests never reach a source").containsExactly("does_not_exist");
    }

    @Test
    void unreadableSourceIsA502ThatDoesNotEchoTheCause() throws Exception {
        PG_FAKE.failure = new SourceUnavailableException(new RuntimeException("jdbc:postgresql://secret-host/ipd"));

        ResponseEntity<String> r = register("local", "ipd-service", "activity_audit");

        assertThat(r.getStatusCode().value()).isEqualTo(502);
        assertThat(r.getBody()).doesNotContain("secret-host");
    }

    @Test
    void missingEnvironmentVariableIsA422NamingOnlyTheVariable() throws Exception {
        ENV.remove("T_SRC_PW");

        ResponseEntity<String> r = register("local", "ipd-service", "activity_audit");

        assertThat(r.getStatusCode().value()).isEqualTo(422);
        assertThat(r.getBody()).contains("T_SRC_PW").doesNotContain(SRC_PW);
    }

    @Test
    void refreshOfAnObjectThatVanishedIs409AndKeepsTheStoredVersion() throws Exception {
        PG_FAKE.objects.put("activity_audit", audit());
        long id = registered("activity_audit").get("id").asLong();
        PG_FAKE.objects.clear();

        ResponseEntity<String> r = post("/api/v1/data-objects/" + id + "/schema-refresh", null);

        assertThat(r.getStatusCode().value()).isEqualTo(409);
        assertThat(get("/api/v1/data-objects/" + id).get("object").get("currentVersion").asInt()).isEqualTo(1);
        assertThat(rest.postForEntity("/api/v1/data-objects/9999/schema-refresh", null, String.class)
                .getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void listFiltersByDatabaseWithinTheEnvironment() throws Exception {
        PG_FAKE.objects.put("activity_audit", audit());
        MONGO_FAKE.objects.put("api_audit_log", new ObjectSchema("", "api_audit_log", List.of("_id"),
                Map.of("kind", "MONGODB", "name", "api_audit_log", "paths", List.of(), "indexes", List.of()), Map.of()));
        registered("activity_audit");
        register("local", "ipd-clinical", "api_audit_log");
        long env = envId("local");

        assertThat(get("/api/v1/environments/" + env + "/data-objects")).hasSize(2);
        assertThat(get("/api/v1/environments/" + env + "/data-objects?databaseId=" + dbId("local", "ipd-clinical")))
                .hasSize(1);
    }
}

package com.lifetrenz.darp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lifetrenz.darp.registry.ConnectionsConfig;
import com.lifetrenz.darp.registry.DarpProperties;
import com.lifetrenz.darp.registry.EnvSource;
import com.lifetrenz.darp.registry.RegistryRepository;
import com.lifetrenz.darp.registry.RegistrySynchronizer;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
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
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Boots the real Spring context (real auto-configuration, Flyway, JDBC) against throw-away
 * PostgreSQL and MongoDB containers, and exercises the registry API over HTTP. Skipped, and
 * reported as skipped, when no Docker daemon is available.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RegistryIntegrationTest {

    private static final String DB = "ipd";
    private static final String MONGO_DB = "LTHS_TEST";
    // Throw-away passwords for throw-away containers; generated per run, never written anywhere.
    private static final String ADMIN_PW = UUID.randomUUID().toString();
    private static final String RO_PW = UUID.randomUUID().toString();
    private static final String MONGO_ROOT_PW = UUID.randomUUID().toString();
    private static final String MONGO_RO_PW = UUID.randomUUID().toString();
    private static final String MONGO_RW_PW = UUID.randomUUID().toString();
    static final Map<String, String> ENV = new ConcurrentHashMap<>();
    private static final Path BASE;

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName(DB).withUsername("darp").withPassword(ADMIN_PW);

    @Container
    static final GenericContainer<?> MONGO = new GenericContainer<>("mongo:7")
            .withEnv("MONGO_INITDB_ROOT_USERNAME", "root").withEnv("MONGO_INITDB_ROOT_PASSWORD", MONGO_ROOT_PW)
            .withExposedPorts(27017)
            .waitingFor(org.testcontainers.containers.wait.strategy.Wait.forLogMessage(".*Waiting for connections.*\\n", 2));

    static {
        try {
            BASE = Files.createTempDirectory("darp-it");
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        try (Connection c = DriverManager.getConnection(PG.getJdbcUrl().replace("localhost", "127.0.0.1"), "darp", ADMIN_PW); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE public.audit (id bigint PRIMARY KEY)");
            st.execute("CREATE ROLE reader LOGIN PASSWORD '" + RO_PW + "'");
            st.execute("GRANT CONNECT ON DATABASE " + DB + " TO reader");
            st.execute("GRANT USAGE ON SCHEMA public TO reader");
            st.execute("GRANT SELECT ON public.audit TO reader");
        }
        String mongoHost = "127.0.0.1:" + MONGO.getMappedPort(27017);
        try (MongoClient root = MongoClients.create("mongodb://root:" + MONGO_ROOT_PW + "@" + mongoHost + "/?authSource=admin")) {
            root.getDatabase("admin").runCommand(new Document("createUser", "mro").append("pwd", MONGO_RO_PW)
                    .append("roles", List.of(new Document("role", "read").append("db", MONGO_DB))));
            root.getDatabase("admin").runCommand(new Document("createUser", "mrw").append("pwd", MONGO_RW_PW)
                    .append("roles", List.of(new Document("role", "readWrite").append("db", MONGO_DB))));
        }
        ENV.put("T_META_PW", ADMIN_PW);
        ENV.put("T_RO_PW", RO_PW);
        ENV.put("T_ADMIN_PW", ADMIN_PW);
        ENV.put("T_MRO_PW", MONGO_RO_PW);
        ENV.put("T_MRW_PW", MONGO_RW_PW);
        ENV.put("T_GONE_PW", "x-" + UUID.randomUUID());
        String jdbc = PG.getJdbcUrl().replace("localhost", "127.0.0.1");
        Files.createDirectories(BASE.resolve("config"));
        Files.writeString(BASE.resolve("config/connections.yml"), """
                storage:
                  - { name: local-default, root: ./data/archive }
                environments:
                  - code: local
                    name: Local fixtures
                    databases:
                      - { name: pg-reader, role: SOURCE, type: POSTGRESQL, url: "%1$s", username: reader, password: "${T_RO_PW}" }
                      - { name: pg-admin, role: RESTORE_TARGET, type: POSTGRESQL, url: "%1$s", username: darp, password: "${T_ADMIN_PW}" }
                      - { name: mongo-ro, role: SOURCE, type: MONGODB, uri: "mongodb://mro:${T_MRO_PW}@%2$s/?authSource=admin", database: %3$s }
                      - { name: mongo-rw, role: RESTORE_TARGET, type: MONGODB, uri: "mongodb://mrw:${T_MRW_PW}@%2$s/?authSource=admin", database: %3$s }
                      - { name: pg-writer-test, role: SOURCE, type: POSTGRESQL, url: "%1$s", username: darp, password: "${T_ADMIN_PW}" }
                      - { name: pg-gone, role: SOURCE, type: POSTGRESQL, url: "%1$s", username: reader, password: "${T_GONE_PW}" }
                """.formatted(jdbc, mongoHost, MONGO_DB));
        registry.add("darp.base-dir", () -> BASE.toString().replace('\\', '/'));
        registry.add("darp.meta.url", () -> PG.getJdbcUrl().replace("localhost", "127.0.0.1"));
        registry.add("darp.meta.username", () -> "darp");
        registry.add("darp.meta.password-env", () -> "T_META_PW");
        registry.add("darp.connection-timeout-ms", () -> "3000");
    }

    @TestConfiguration
    static class TestEnv {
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
    @Autowired
    private com.lifetrenz.darp.registry.SourceConnectionFactory factory;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private RegistryRepository repository;
    @Autowired
    private TransactionTemplate tx;
    @Autowired
    private DarpProperties props;

    private JsonNode get(String path) throws Exception {
        return json.readTree(rest.getForEntity(path, String.class).getBody());
    }

    private long databaseId(String name) throws Exception {
        long envId = get("/api/v1/environments").get(0).get("id").asLong();
        for (JsonNode d : get("/api/v1/environments/" + envId + "/databases")) {
            if (d.get("name").asText().equals(name)) {
                return d.get("id").asLong();
            }
        }
        throw new AssertionError("no database " + name);
    }

    private JsonNode test(String name) throws Exception {
        ResponseEntity<String> r = rest.postForEntity("/api/v1/databases/" + databaseId(name) + "/test", null, String.class);
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        return json.readTree(r.getBody());
    }

    @Autowired
    private org.springframework.context.ApplicationContext context;

    @Test
    void noDefaultMongoClientIsCreated() {
        // Spring's default client would connect to localhost:27017, i.e. to whatever Mongo the developer runs.
        assertThat(context.getBeanNamesForType(com.mongodb.client.MongoClient.class)).isEmpty();
    }

    @Test
    void healthIsUpWithTheMetadataDatabase() {
        ResponseEntity<String> response = rest.getForEntity("/actuator/health", String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    @Test
    void flywayCreatedTheRegistryAndBatchTables() {
        Integer darp = jdbc.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_schema = 'darp' "
                + "AND table_name IN ('environment', 'database_conn', 'storage_location')", Integer.class);
        Integer batch = jdbc.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_schema = 'batch' "
                + "AND table_name LIKE 'batch_%'", Integer.class);
        assertThat(darp).isEqualTo(3);
        assertThat(batch).isEqualTo(6);
    }

    @Test
    void registryEndpointsListWhatTheYamlDeclaredWithoutSecrets() throws Exception {
        JsonNode envs = get("/api/v1/environments");
        assertThat(envs).hasSize(1);
        assertThat(envs.get(0).get("code").asText()).isEqualTo("local");
        long envId = envs.get(0).get("id").asLong();
        String body = rest.getForEntity("/api/v1/environments/" + envId + "/databases", String.class).getBody();
        assertThat(body).doesNotContain(ADMIN_PW).doesNotContain(RO_PW).doesNotContain(MONGO_RO_PW)
                .doesNotContain("password").doesNotContain("mro:").doesNotContain("${");
        JsonNode mongo = null;
        for (JsonNode d : json.readTree(body)) {
            if (d.get("name").asText().equals("mongo-ro")) {
                mongo = d;
            }
        }
        assertThat(mongo).isNotNull();
        assertThat(mongo.get("options").get("uri").asText()).contains("***@");
        assertThat(mongo.get("role").asText()).isEqualTo("SOURCE");
        JsonNode storage = get("/api/v1/storage-locations");
        assertThat(storage.get(0).get("name").asText()).isEqualTo("local-default");
        assertThat(Files.isDirectory(Path.of(storage.get(0).get("absolutePath").asText()))).isTrue();
    }

    @Test
    void postgresTestDetectsReadOnlyAndWritableAccounts() throws Exception {
        JsonNode reader = test("pg-reader");
        assertThat(reader.get("reachable").asBoolean()).isTrue();
        assertThat(reader.get("serverVersion").asText()).startsWith("16");
        assertThat(reader.get("canWrite").asBoolean()).isFalse();
        assertThat(reader.get("replicaSet").isNull()).isTrue();
        assertThat(test("pg-admin").get("canWrite").asBoolean()).isTrue();
    }

    @Test
    void aWritableAccountUsedAsASourceIsDetectedButItsPoolStaysReadOnly() throws Exception {
        assertThat(test("pg-writer-test").get("canWrite").asBoolean()).isTrue();
        var conn = new com.lifetrenz.darp.registry.ResolvedConnection(databaseId("pg-writer-test"),
                "pg-writer-test", com.lifetrenz.darp.registry.DatabaseRole.SOURCE,
                com.lifetrenz.darp.registry.DatabaseType.POSTGRESQL, PG.getJdbcUrl().replace("localhost", "127.0.0.1"),
                "darp", ADMIN_PW, null, null);
        try (Connection c = factory.postgres(conn).getConnection(); Statement st = c.createStatement()) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> st.execute("INSERT INTO public.audit (id) VALUES (1)"))
                    .hasMessageContaining("read-only transaction");
        }
    }

    @Test
    void mongoTestDetectsReadOnlyAndWritableUsers() throws Exception {
        JsonNode ro = test("mongo-ro");
        assertThat(ro.get("reachable").asBoolean()).isTrue();
        assertThat(ro.get("serverVersion").asText()).startsWith("7");
        assertThat(ro.get("canWrite").asBoolean()).isFalse();
        assertThat(test("mongo-rw").get("canWrite").asBoolean()).isTrue();
    }

    @Test
    void missingPasswordAtRunTimeGivesReachableFalseAndNullCanWrite() throws Exception {
        long id = databaseId("pg-gone");
        String removed = ENV.remove("T_GONE_PW");
        try {
            JsonNode r = json.readTree(rest.postForEntity("/api/v1/databases/" + id + "/test", null, String.class).getBody());
            assertThat(r.get("reachable").asBoolean()).isFalse();
            assertThat(r.get("canWrite").isNull()).isTrue();
            assertThat(r.get("reason").asText()).contains("T_GONE_PW").doesNotContain(removed);
        } finally {
            ENV.put("T_GONE_PW", removed);
        }
    }

    @Test
    void wrongPasswordIsReportedWithoutLeakingIt() throws Exception {
        long id = databaseId("pg-gone");
        String original = ENV.put("T_GONE_PW", "wrong-" + UUID.randomUUID());
        try {
            JsonNode r = json.readTree(rest.postForEntity("/api/v1/databases/" + id + "/test", null, String.class).getBody());
            assertThat(r.get("reachable").asBoolean()).isFalse();
            assertThat(r.get("canWrite").isNull()).isTrue();
            assertThat(r.get("reason").asText()).isEqualTo("authentication failed");
        } finally {
            ENV.put("T_GONE_PW", original);
        }
    }

    @Test
    void unknownDatabaseIsAProblemDetails404() {
        ResponseEntity<String> r = rest.exchange("/api/v1/databases/999999/test", HttpMethod.POST, HttpEntity.EMPTY, String.class);
        assertThat(r.getStatusCode().value()).isEqualTo(404);
        assertThat(r.getBody()).contains("\"status\":404").contains("\"title\":\"Not Found\"");
    }

    @Test
    void removingAnEntryFromYamlDeactivatesItAndASecondSyncChangesNothing() throws Exception {
        ConnectionsConfig full = com.lifetrenz.darp.registry.ConnectionsLoader.load(
                BASE.resolve("config/connections.yml"), n -> Optional.ofNullable(ENV.get(n)));
        var withoutGone = new ConnectionsConfig(full.storage(), List.of(new ConnectionsConfig.EnvironmentEntry("local", "Local fixtures",
                full.environments().get(0).databases().stream().filter(d -> !d.name().equals("pg-gone")).toList())));
        try {
            new RegistrySynchronizer(withoutGone, repository, tx, props).afterSingletonsInstantiated();
            long envId = get("/api/v1/environments").get(0).get("id").asLong();
            boolean goneActive = true;
            int rowsBefore = repository.databasesOf(envId).size();
            for (JsonNode d : get("/api/v1/environments/" + envId + "/databases")) {
                if (d.get("name").asText().equals("pg-gone")) {
                    goneActive = d.get("active").asBoolean();
                }
            }
            assertThat(goneActive).isFalse();
            new RegistrySynchronizer(withoutGone, repository, tx, props).afterSingletonsInstantiated();
            assertThat(repository.databasesOf(envId)).hasSize(rowsBefore);
        } finally {
            new RegistrySynchronizer(full, repository, tx, props).afterSingletonsInstantiated();
        }
    }
}

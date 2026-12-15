package com.lifetrenz.darp.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.lifetrenz.darp.registry.DatabaseRole;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ResolvedConnection;
import com.lifetrenz.darp.registry.SourceConnectionFactory;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The real MongoDB introspector against a throw-away server. Documents hold synthetic values only. */
@Testcontainers(disabledWithoutDocker = true)
class MongoSchemaIntrospectorTest {

    private static final String PW = UUID.randomUUID().toString();
    private static final String DB = "CLINICAL";

    @Container
    static final GenericContainer<?> MONGO = new GenericContainer<>("mongo:7")
            .withEnv("MONGO_INITDB_ROOT_USERNAME", "root").withEnv("MONGO_INITDB_ROOT_PASSWORD", PW)
            .withExposedPorts(27017).waitingFor(Wait.forLogMessage(".*Waiting for connections.*\\n", 2));

    static SourceConnectionFactory factory;
    static MongoSchemaIntrospector introspector;
    static ResolvedConnection conn;
    static String uri;

    @BeforeAll
    static void setUp() {
        uri = "mongodb://root:" + PW + "@127.0.0.1:" + MONGO.getMappedPort(27017) + "/?authSource=admin";
        try (MongoClient c = MongoClients.create(uri)) {
            MongoCollection<Document> log = c.getDatabase(DB).getCollection("api_audit_log");
            List<Document> docs = new ArrayList<>();
            // _id 1: Int32 business id; _id 2: Int64; _id 3 has no siteId and a nested object plus an array
            docs.add(new Document("_id", 1).append("customerBusinessId", 11).append("siteId", 111L).append("action", "A"));
            docs.add(new Document("_id", 2).append("customerBusinessId", 11L).append("siteId", 111L).append("action", "B"));
            docs.add(new Document("_id", 3).append("customerBusinessId", 11).append("meta", new Document("ip", "x").append("n", new Decimal128(java.math.BigDecimal.ONE)))
                    .append("tags", List.of("a", 5, new Document("k", "v"))));
            log.insertMany(docs);
            log.createIndex(Indexes.ascending("customerBusinessId", "siteId"), new IndexOptions().name("ix_biz_site"));
            // 600 documents so the sample limit matters; only the very last one has the field "late"
            MongoCollection<Document> big = c.getDatabase(DB).getCollection("big");
            List<Document> many = new ArrayList<>();
            for (int i = 1; i <= 600; i++) {
                Document d = new Document("_id", i).append("v", i);
                if (i == 600) {
                    d.append("late", true);
                }
                many.add(d);
            }
            big.insertMany(many);
            c.getDatabase(DB).createView("a_view", "big", List.of());
        }
        factory = new SourceConnectionFactory(3000);
        introspector = new MongoSchemaIntrospector(factory);
        conn = new ResolvedConnection(2, "ipd-clinical", DatabaseRole.SOURCE, DatabaseType.MONGODB, null, null, null, uri, DB);
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<String>> typesByPath(ObjectSchema s) {
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        for (Map<String, Object> p : (List<Map<String, Object>>) s.definition().get("paths")) {
            out.put((String) p.get("path"), (List<String>) p.get("types"));
        }
        return out;
    }

    @Test
    void availableListsCollectionsNotViewsOrSystemCollections() {
        assertThat(introspector.available(conn)).extracting(AvailableObject::name).containsExactly("api_audit_log", "big");
    }

    @Test
    void bsonTypesAreKeptExactlyIncludingInt32AndInt64() {
        ObjectSchema s = introspector.introspect(conn, "api_audit_log").orElseThrow();
        Map<String, List<String>> types = typesByPath(s);

        assertThat(types.get("customerBusinessId")).containsExactly("int", "long");
        assertThat(types.get("siteId")).containsExactly("long");
        assertThat(types.get("_id")).containsExactly("int");
        assertThat(types.get("meta")).containsExactly("object");
        assertThat(types.get("meta.n")).containsExactly("decimal");
        assertThat(types.get("tags")).containsExactly("array");
        assertThat(types.get("tags[]")).containsExactly("int", "object", "string");
        assertThat(types.get("tags[].k")).containsExactly("string");
        assertThat(s.primaryKey()).containsExactly("_id");
    }

    @Test
    void presenceIsStoredInStatsAndIsNotPartOfTheFingerprintedDefinition() {
        ObjectSchema s = introspector.introspect(conn, "api_audit_log").orElseThrow();

        @SuppressWarnings("unchecked")
        Map<String, Object> presence = (Map<String, Object>) s.stats().get("presencePercent");
        assertThat(((Number) presence.get("siteId")).doubleValue()).isEqualTo(66.7);
        assertThat(((Number) presence.get("customerBusinessId")).doubleValue()).isEqualTo(100.0);
        assertThat(s.stats()).containsEntry("sampledDocuments", 3).containsEntry("sampleLimit", 500);
        assertThat(CanonicalJson.of(s.definition())).doesNotContain("presence").doesNotContain("66.7");
    }

    @Test
    void indexesAreFingerprintedByNameAndKeyOrder() {
        ObjectSchema s = introspector.introspect(conn, "api_audit_log").orElseThrow();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ix = (List<Map<String, Object>>) s.definition().get("indexes");
        assertThat(ix).extracting(i -> i.get("name")).containsExactly("_id_", "ix_biz_site");
        assertThat(CanonicalJson.of(ix.get(1))).contains("\"field\":\"customerBusinessId\"").contains("\"field\":\"siteId\"");
    }

    @Test
    void theFirstFiveHundredDocumentsInIdOrderAreReadSoALatePathIsNotSeen() {
        ObjectSchema s = introspector.introspect(conn, "big").orElseThrow();

        assertThat(typesByPath(s)).containsOnlyKeys("_id", "v");
        assertThat(s.stats()).containsEntry("sampledDocuments", 500).containsEntry("sampleOrder", "_id ascending");
    }

    @Test
    void theResultIsStableBecauseTheSampleIsNotRandom() {
        String first = CanonicalJson.fingerprint(introspector.introspect(conn, "big").orElseThrow().definition());
        for (int i = 0; i < 5; i++) {
            assertThat(CanonicalJson.fingerprint(introspector.introspect(conn, "big").orElseThrow().definition()))
                    .isEqualTo(first);
        }
    }

    @Test
    void viewsSystemCollectionsAndUnknownNamesAreNotFound() {
        assertThat(introspector.introspect(conn, "a_view")).isEmpty();
        assertThat(introspector.introspect(conn, "system.views")).isEmpty();
        assertThat(introspector.introspect(conn, "nope")).isEmpty();
    }
}

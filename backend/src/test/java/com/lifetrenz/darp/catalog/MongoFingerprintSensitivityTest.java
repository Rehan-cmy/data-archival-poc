package com.lifetrenz.darp.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.lifetrenz.darp.registry.DatabaseRole;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ResolvedConnection;
import com.lifetrenz.darp.registry.SourceConnectionFactory;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Updates;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Which real MongoDB changes move the fingerprint and which must not, using the real introspector against a real
 * server (no fakes). Each collection is used by one test only. Documents hold synthetic values only.
 */
@Testcontainers(disabledWithoutDocker = true)
class MongoFingerprintSensitivityTest {

    private static final String PW = UUID.randomUUID().toString();
    private static final String DB = "CLINICAL";

    @Container
    static final GenericContainer<?> MONGO = new GenericContainer<>("mongo:7")
            .withEnv("MONGO_INITDB_ROOT_USERNAME", "root").withEnv("MONGO_INITDB_ROOT_PASSWORD", PW)
            .withExposedPorts(27017).waitingFor(Wait.forLogMessage(".*Waiting for connections.*\\n", 2));

    static SourceConnectionFactory factory;
    static MongoSchemaIntrospector introspector;
    static ResolvedConnection conn;
    static MongoClient admin;

    @BeforeAll
    static void setUp() {
        String uri = "mongodb://root:" + PW + "@127.0.0.1:" + MONGO.getMappedPort(27017) + "/?authSource=admin";
        admin = MongoClients.create(uri);
        factory = new SourceConnectionFactory(3000);
        introspector = new MongoSchemaIntrospector(factory);
        conn = new ResolvedConnection(2, "ipd-clinical", DatabaseRole.SOURCE, DatabaseType.MONGODB, null, null, null,
                uri, DB);
    }

    @AfterAll
    static void tearDown() {
        factory.close();
        admin.close();
    }

    private static MongoCollection<Document> collection(String name) {
        return admin.getDatabase(DB).getCollection(name);
    }

    private static ObjectSchema introspect(String name) {
        return introspector.introspect(conn, name).orElseThrow();
    }

    private static String fingerprint(String name) {
        return CanonicalJson.fingerprint(introspect(name).definition());
    }

    @Test
    void aChangedBsonTypeOnAPathChangesTheFingerprint() {
        MongoCollection<Document> c = collection("c_type");
        c.insertMany(List.of(new Document("_id", 1).append("v", 10), new Document("_id", 2).append("v", 20)));
        String before = fingerprint("c_type");
        assertThat(fingerprint("c_type")).as("unchanged collection gives the same fingerprint").isEqualTo(before);

        c.updateOne(Filters.eq("_id", 2), Updates.set("v", 20L));

        assertThat(fingerprint("c_type")).isNotEqualTo(before);
    }

    @Test
    void aNewPathChangesTheFingerprint() {
        MongoCollection<Document> c = collection("c_path");
        c.insertMany(List.of(new Document("_id", 1).append("v", 10), new Document("_id", 2).append("v", 20)));
        String before = fingerprint("c_path");
        assertThat(fingerprint("c_path")).as("unchanged collection gives the same fingerprint").isEqualTo(before);

        c.updateOne(Filters.eq("_id", 2), Updates.set("extra", "x"));

        assertThat(fingerprint("c_path")).isNotEqualTo(before);
    }

    @Test
    void aNewNestedPathChangesTheFingerprint() {
        MongoCollection<Document> c = collection("c_nested");
        c.insertOne(new Document("_id", 1).append("meta", new Document("ip", "x")));
        String before = fingerprint("c_nested");

        c.updateOne(Filters.eq("_id", 1), Updates.set("meta.port", 80));

        assertThat(fingerprint("c_nested")).isNotEqualTo(before);
    }

    @Test
    void aChangedPartialFilterChangesTheFingerprint() {
        MongoCollection<Document> c = collection("c_partial");
        c.insertOne(new Document("_id", 1).append("v", 10));
        c.createIndex(Indexes.ascending("v"), new IndexOptions().name("v_1").partialFilterExpression(Filters.gt("v", 1)));
        String before = fingerprint("c_partial");

        c.dropIndex("v_1");
        c.createIndex(Indexes.ascending("v"), new IndexOptions().name("v_1").partialFilterExpression(Filters.gt("v", 2)));

        assertThat(fingerprint("c_partial")).isNotEqualTo(before);
    }

    @Test
    void presencePercentageChangesButTheFingerprintDoesNot() {
        MongoCollection<Document> c = collection("c_presence");
        c.insertMany(List.of(new Document("_id", 1).append("a", 1).append("b", 1),
                new Document("_id", 2).append("a", 1).append("b", 2)));
        ObjectSchema before = introspect("c_presence");

        // b is now present in 2 of 5 sampled documents instead of 2 of 2; the set of paths and types is the same
        c.insertMany(List.of(new Document("_id", 3).append("a", 1), new Document("_id", 4).append("a", 1),
                new Document("_id", 5).append("a", 1)));
        ObjectSchema after = introspect("c_presence");

        assertThat(after.stats().get("presencePercent")).as("presence really moved, so the test can tell")
                .isNotEqualTo(before.stats().get("presencePercent"));
        assertThat(CanonicalJson.fingerprint(after.definition()))
                .isEqualTo(CanonicalJson.fingerprint(before.definition()));
    }
}

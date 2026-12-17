package com.lifetrenz.darp.archiveformat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mongodb.MongoException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import java.util.UUID;
import org.bson.BsonDocument;
import org.bson.BsonInt32;
import org.bson.BsonObjectId;
import org.bson.BsonString;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T08 review item 1 against a real MongoDB 7 (throw-away container): does the server store a nested field whose name
 * is an Extended JSON wrapper name? If it does, the codec must refuse the document it reads back; DBRef documents
 * must be stored and written as before.
 */
@Testcontainers(disabledWithoutDocker = true)
class MongoDocCodecWrapperNamesServerTest {

    private static final String PW = UUID.randomUUID().toString();

    @Container
    static final GenericContainer<?> MONGO = new GenericContainer<>("mongo:7")
            .withEnv("MONGO_INITDB_ROOT_USERNAME", "root").withEnv("MONGO_INITDB_ROOT_PASSWORD", PW)
            .withExposedPorts(27017).waitingFor(Wait.forLogMessage(".*Waiting for connections.*\\n", 2));

    private static MongoClient client;
    private static final MongoDocCodec CODEC = new MongoDocCodec();

    @BeforeAll
    static void connect() {
        client = MongoClients.create("mongodb://root:" + PW + "@127.0.0.1:" + MONGO.getMappedPort(27017)
                + "/?authSource=admin");
    }

    @AfterAll
    static void close() {
        client.close();
    }

    private static MongoCollection<BsonDocument> collection(String name) {
        return client.getDatabase("wrappers").getCollection(name, BsonDocument.class);
    }

    @Test
    void aWrapperNamedFieldThatTheServerStoresIsRefusedWhenItIsEncoded() {
        MongoCollection<BsonDocument> coll = collection("wrapper_names");
        BsonDocument doc = new BsonDocument("_id", new BsonInt32(1))
                .append("a", new BsonDocument("$numberInt", new BsonString("5")));
        boolean stored;
        try {
            coll.insertOne(doc);
            stored = true;
        } catch (MongoException e) {
            stored = false;
            System.out.println("T08-WRAPPER-NAMES: the server refused to store the document, code " + e.getCode());
        }
        System.out.println("T08-WRAPPER-NAMES: server stores a nested $numberInt field: " + stored);

        if (stored) {
            BsonDocument fromServer = coll.find().first();
            assertThat(fromServer).isEqualTo(doc);
            assertThatThrownBy(() -> CODEC.encode(fromServer)).isInstanceOf(RecordCodecException.class)
                    .hasMessageContaining("Extended JSON").hasMessageNotContaining("$numberInt");
        }
    }

    @Test
    void dbRefDocumentsAreStoredAndRoundTripUnchanged() {
        MongoCollection<BsonDocument> src = collection("dbref_src");
        MongoCollection<BsonDocument> dst = collection("dbref_dst");
        BsonDocument doc = new BsonDocument("_id", new BsonInt32(1)).append("owner",
                new BsonDocument("$ref", new BsonString("customers"))
                        .append("$id", new BsonObjectId(new ObjectId("507f1f77bcf86cd799439011")))
                        .append("$db", new BsonString("other")));
        src.insertOne(doc);

        BsonDocument fromServer = src.find().first();
        String line = CODEC.encode(fromServer);
        BsonDocument decoded = CODEC.decode(line);
        dst.insertOne(decoded);

        assertThat(decoded).isEqualTo(fromServer);
        assertThat(CODEC.encode(dst.find().first())).isEqualTo(line);
    }
}

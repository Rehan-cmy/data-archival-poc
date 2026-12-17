package com.lifetrenz.darp.archiveformat;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.BsonArray;
import org.bson.BsonBinary;
import org.bson.BsonBoolean;
import org.bson.BsonDateTime;
import org.bson.BsonDecimal128;
import org.bson.BsonDocument;
import org.bson.BsonDouble;
import org.bson.BsonInt32;
import org.bson.BsonInt64;
import org.bson.BsonJavaScript;
import org.bson.BsonMaxKey;
import org.bson.BsonMinKey;
import org.bson.BsonNull;
import org.bson.BsonObjectId;
import org.bson.BsonRegularExpression;
import org.bson.BsonString;
import org.bson.BsonSymbol;
import org.bson.BsonTimestamp;
import org.bson.BsonValue;
import org.bson.Document;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Codec fidelity matrix for MongoDB (05-testing-strategy 2.1): a document stored by MongoDB, read as BsonDocument,
 * written as a canonical line, decoded, stored in a second collection, read back, written again; lines and hashes
 * equal. Synthetic values only, in a throw-away server.
 */
@Testcontainers(disabledWithoutDocker = true)
class MongoDocCodecMatrixTest {

    private static final String PW = UUID.randomUUID().toString();

    @Container
    static final GenericContainer<?> MONGO = new GenericContainer<>("mongo:7")
            .withEnv("MONGO_INITDB_ROOT_USERNAME", "root").withEnv("MONGO_INITDB_ROOT_PASSWORD", PW)
            .withExposedPorts(27017).waitingFor(Wait.forLogMessage(".*Waiting for connections.*\\n", 2));

    private static MongoClient client;
    private static final AtomicInteger COLLECTIONS = new AtomicInteger();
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

    private static BsonDocument doc(String id, String field, BsonValue value) {
        return new BsonDocument("_id", new BsonString(id)).append(field, value);
    }

    /** Stores the document, reads it back, runs the round trip and returns the canonical line. */
    private static String roundTrip(BsonDocument document) {
        int n = COLLECTIONS.incrementAndGet();
        MongoCollection<BsonDocument> src = client.getDatabase("matrix").getCollection("src_" + n, BsonDocument.class);
        MongoCollection<BsonDocument> dst = client.getDatabase("matrix").getCollection("dst_" + n, BsonDocument.class);
        src.insertOne(document);
        BsonDocument fromServer = src.find().first();
        String line = CODEC.encode(fromServer);
        assertThat(line).doesNotContain("\n").doesNotContain("\r");

        BsonDocument decoded = CODEC.decode(line);
        assertThat(decoded).as("decode(encode(doc)) equals the document read from the server").isEqualTo(fromServer);
        assertThat(CODEC.encode(decoded)).as("encode(decode(line))").isEqualTo(line);
        dst.insertOne(decoded);
        String second = CODEC.encode(dst.find().first());
        assertThat(second).as("line after store and read back").isEqualTo(line);
        assertThat(RecordHasher.hash(second)).isEqualTo(RecordHasher.hash(line));
        return line;
    }

    private static String expect(String id, String field, String valueJson) {
        return "{\"_id\":\"" + id + "\",\"" + field + "\":" + valueJson + "}";
    }

    // ---- types ---------------------------------------------------------------------------------------------------

    @Test
    void objectIdAndDatesIncludingBeforeTheEpoch() {
        ObjectId oid = new ObjectId("507f1f77bcf86cd799439011");

        assertThat(roundTrip(doc("a", "o", new BsonObjectId(oid))))
                .isEqualTo(expect("a", "o", "{\"$oid\":\"507f1f77bcf86cd799439011\"}"));
        assertThat(roundTrip(doc("b", "d", new BsonDateTime(-86_400_000L))))
                .isEqualTo(expect("b", "d", "{\"$date\":{\"$numberLong\":\"-86400000\"}}"));
        assertThat(roundTrip(doc("c", "d", new BsonDateTime(Long.MIN_VALUE / 1000))))
                .contains("$numberLong");
        assertThat(roundTrip(doc("d", "d", new BsonDateTime(253402300799999L))))
                .isEqualTo(expect("d", "d", "{\"$date\":{\"$numberLong\":\"253402300799999\"}}"));
    }

    @Test
    void int32AndInt64OfTheSameValueStayDifferent() {
        String i32 = roundTrip(doc("a", "n", new BsonInt32(5)));
        String i64 = roundTrip(doc("a", "n", new BsonInt64(5)));

        assertThat(i32).isEqualTo(expect("a", "n", "{\"$numberInt\":\"5\"}"));
        assertThat(i64).isEqualTo(expect("a", "n", "{\"$numberLong\":\"5\"}"));
        assertThat(RecordHasher.hash(i32)).isNotEqualTo(RecordHasher.hash(i64));
        assertThat(roundTrip(doc("b", "n", new BsonInt32(Integer.MIN_VALUE)))).contains("-2147483648");
        assertThat(roundTrip(doc("c", "n", new BsonInt64(Long.MAX_VALUE)))).contains("9223372036854775807");
        assertThat(roundTrip(doc("d", "n", new BsonInt64(9007199254740993L)))).contains("9007199254740993");
    }

    @Test
    void doublesIncludingNegativeZeroSubnormalsAndNonFinite() {
        assertThat(roundTrip(doc("a", "x", new BsonDouble(1.5)))).isEqualTo(expect("a", "x", "{\"$numberDouble\":\"1.5\"}"));
        assertThat(roundTrip(doc("b", "x", new BsonDouble(1.0)))).isEqualTo(expect("b", "x", "{\"$numberDouble\":\"1.0\"}"));
        assertThat(roundTrip(doc("c", "x", new BsonDouble(-0.0)))).isEqualTo(expect("c", "x", "{\"$numberDouble\":\"-0.0\"}"));
        assertThat(roundTrip(doc("d", "x", new BsonDouble(Double.MIN_VALUE)))).contains("\"4.9E-324\"");
        assertThat(roundTrip(doc("e", "x", new BsonDouble(Double.NaN)))).contains("\"NaN\"");
        assertThat(roundTrip(doc("f", "x", new BsonDouble(Double.POSITIVE_INFINITY)))).contains("\"Infinity\"");
        assertThat(roundTrip(doc("g", "x", new BsonDouble(Double.NEGATIVE_INFINITY)))).contains("\"-Infinity\"");
        assertThat(roundTrip(doc("h", "x", new BsonDouble(1e23)))).contains("\"1.0E23\"");
    }

    @Test
    void decimal128KeepsTrailingZerosAndSpecials() {
        assertThat(roundTrip(doc("a", "m", new BsonDecimal128(new Decimal128(new BigDecimal("1.50"))))))
                .isEqualTo(expect("a", "m", "{\"$numberDecimal\":\"1.50\"}"));
        assertThat(roundTrip(doc("b", "m", new BsonDecimal128(Decimal128.parse("12345678901234567890123456789012.34")))))
                .contains("12345678901234567890123456789012.34");
        assertThat(roundTrip(doc("c", "m", new BsonDecimal128(Decimal128.NaN)))).contains("\"NaN\"");
        assertThat(roundTrip(doc("d", "m", new BsonDecimal128(Decimal128.NEGATIVE_INFINITY)))).contains("\"-Infinity\"");
    }

    @Test
    void binarySubtypesAreKeptWithLowerCaseHexSubtype() {
        assertThat(roundTrip(doc("a", "b", new BsonBinary((byte) 0, new byte[] {0, 1, 2}))))
                .isEqualTo(expect("a", "b", "{\"$binary\":{\"base64\":\"AAEC\",\"subType\":\"00\"}}"));
        assertThat(roundTrip(doc("b", "b", new BsonBinary(UUID.fromString("123e4567-e89b-12d3-a456-426614174000")))))
                .contains("\"subType\":\"04\"");
        assertThat(roundTrip(doc("c", "b", new BsonBinary((byte) 0x80, new byte[] {(byte) 255}))))
                .contains("\"subType\":\"80\"");
        assertThat(roundTrip(doc("d", "b", new BsonBinary((byte) 5, new byte[0])))).contains("\"base64\":\"\"");
        byte[] all = new byte[256];
        for (int i = 0; i < 256; i++) {
            all[i] = (byte) i;
        }
        assertThat(roundTrip(doc("e", "b", new BsonBinary((byte) 0, all)))).contains(java.util.Base64.getEncoder().encodeToString(all));
    }

    @Test
    void otherTypesTheDriverCanStore() {
        assertThat(roundTrip(doc("a", "t", new BsonTimestamp(4_294_967_295L << 32 | 7))))
                .isEqualTo(expect("a", "t", "{\"$timestamp\":{\"t\":4294967295,\"i\":7}}"));
        assertThat(roundTrip(doc("b", "r", new BsonRegularExpression("a.b\"\\", "i"))))
                .isEqualTo(expect("b", "r", "{\"$regularExpression\":{\"pattern\":\"a.b\\\"\\\\\",\"options\":\"i\"}}"));
        assertThat(roundTrip(doc("c", "k", new BsonMinKey()))).isEqualTo(expect("c", "k", "{\"$minKey\":1}"));
        assertThat(roundTrip(doc("d", "k", new BsonMaxKey()))).isEqualTo(expect("d", "k", "{\"$maxKey\":1}"));
        assertThat(roundTrip(doc("e", "j", new BsonJavaScript("function(){ return 1; }"))))
                .isEqualTo(expect("e", "j", "{\"$code\":\"function(){ return 1; }\"}"));
        assertThat(roundTrip(doc("f", "s", new BsonSymbol("sym")))).isEqualTo(expect("f", "s", "{\"$symbol\":\"sym\"}"));
        assertThat(roundTrip(doc("g", "b", BsonBoolean.TRUE))).isEqualTo(expect("g", "b", "true"));
    }

    // ---- structure -----------------------------------------------------------------------------------------------

    @Test
    void fieldOrderIsKeptAsStored() {
        BsonDocument d = new BsonDocument("_id", new BsonInt32(1)).append("z", new BsonInt32(1)).append("a", new BsonInt32(2))
                .append("m", new BsonDocument("y", new BsonInt32(1)).append("b", new BsonInt32(2)));

        assertThat(roundTrip(d)).isEqualTo("{\"_id\":{\"$numberInt\":\"1\"},\"z\":{\"$numberInt\":\"1\"},"
                + "\"a\":{\"$numberInt\":\"2\"},\"m\":{\"y\":{\"$numberInt\":\"1\"},\"b\":{\"$numberInt\":\"2\"}}}");
    }

    @Test
    void missingAndNullFieldsStayDifferent() {
        String withNull = roundTrip(new BsonDocument("_id", new BsonString("a")).append("f", new BsonNull()));
        String missing = roundTrip(new BsonDocument("_id", new BsonString("a")));

        assertThat(withNull).isEqualTo("{\"_id\":\"a\",\"f\":null}");
        assertThat(missing).isEqualTo("{\"_id\":\"a\"}");
        assertThat(RecordHasher.hash(withNull)).isNotEqualTo(RecordHasher.hash(missing));
    }

    @Test
    void nestedArraysOfDocumentsEmptyContainersAndNulls() {
        BsonDocument d = new BsonDocument("_id", new BsonString("a"))
                .append("rows", new BsonArray(List.of(
                        new BsonDocument("k", new BsonString("v")).append("tags", new BsonArray(List.of(new BsonInt32(1), new BsonNull()))),
                        new BsonArray(List.of(new BsonArray(), new BsonDocument())),
                        new BsonString("x"))));

        assertThat(roundTrip(d)).isEqualTo("{\"_id\":\"a\",\"rows\":[{\"k\":\"v\",\"tags\":[{\"$numberInt\":\"1\"},null]},"
                + "[[],{}],\"x\"]}");
    }

    // ---- strings (decision 5: never change spaces inside strings) --------------------------------------------------

    @Test
    void stringsKeepEverySpaceAndUseTheSameEscapingAsPostgres() {
        String text = "  lead  two  spaces\ttab\nnl \"q\" \\ \u0001 \u007f مرحبا नमस्ते 😀 trail  ";

        assertThat(roundTrip(doc("a", "s", new BsonString(text))))
                .isEqualTo(expect("a", "s", "\"  lead  two  spaces\\ttab\\nnl \\\"q\\\" \\\\ \\u0001 \u007f مرحبا "
                        + "नमस्ते 😀 trail  \""));
        assertThat(roundTrip(doc("b", "s", new BsonString("")))).isEqualTo(expect("b", "s", "\"\""));
    }

    @Test
    void fieldNamesWithSpacesAndSpecialCharactersAreKept() {
        BsonDocument d = new BsonDocument("_id", new BsonString("a")).append("my field", new BsonInt32(1))
                .append("q\"uote", new BsonInt32(2));

        assertThat(roundTrip(d)).isEqualTo("{\"_id\":\"a\",\"my field\":{\"$numberInt\":\"1\"},"
                + "\"q\\\"uote\":{\"$numberInt\":\"2\"}}");
    }

    // ---- large documents -------------------------------------------------------------------------------------------

    @Test
    void aOneMegabyteDocumentRoundTrips() {
        String line = roundTrip(doc("big", "s", new BsonString("ab c ".repeat(200_000))));

        assertThat(line.length()).isGreaterThan(1_000_000);
    }

    @Test
    void aDocumentOfAbout15Point9MegabytesRoundTripsAndIsNotSplit() {
        BsonDocument d = doc("huge", "s", new BsonString("0123456789".repeat(1_590_000)));

        String line = roundTrip(d);

        assertThat(line.length()).isGreaterThan(15_900_000);
        assertThat(line).startsWith("{\"_id\":\"huge\",\"s\":\"0123456789").doesNotContain("\n");
    }

    // ---- driver convenience and cross-check ---------------------------------------------------------------------------

    @Test
    void aDriverDocumentGivesTheSameLineAsTheBsonDocument() {
        Document document = new Document("_id", 1).append("n", 5L).append("d", 1.5).append("s", "x y")
                .append("list", List.of(1, "a", new Document("k", true)));

        String fromDocument = CODEC.encode(document);

        assertThat(fromDocument).isEqualTo("{\"_id\":{\"$numberInt\":\"1\"},\"n\":{\"$numberLong\":\"5\"},"
                + "\"d\":{\"$numberDouble\":\"1.5\"},\"s\":\"x y\",\"list\":[{\"$numberInt\":\"1\"},\"a\",{\"k\":true}]}");
    }

    @Test
    void theLineEqualsTheDriversCanonicalExtendedJsonWithItsSpacesRemovedForAsciiDocuments() {
        BsonDocument d = new BsonDocument("_id", new BsonObjectId(new ObjectId("507f1f77bcf86cd799439011")))
                .append("i", new BsonInt32(3)).append("l", new BsonInt64(4)).append("d", new BsonDouble(2.5))
                .append("dec", new BsonDecimal128(Decimal128.parse("1.50"))).append("when", new BsonDateTime(1_700_000_000_123L))
                .append("bin", new BsonBinary((byte) 0, new byte[] {1, 2, 3})).append("s", new BsonString("a  b \"c\" \\ \t"))
                .append("n", new BsonNull()).append("t", BsonBoolean.TRUE)
                .append("arr", new BsonArray(List.of(new BsonInt32(1), new BsonDocument("k", new BsonString("v")))))
                .append("re", new BsonRegularExpression("p", "i")).append("ts", new BsonTimestamp(1, 2));

        String driver = d.toJson(JsonWriterSettings.builder().outputMode(JsonMode.EXTENDED).build());

        assertThat(CODEC.encode(d)).isEqualTo(removeSpacesOutsideStrings(driver));
    }

    /** Removes whitespace outside string literals; string contents are copied unchanged. */
    private static String removeSpacesOutsideStrings(String json) {
        StringBuilder out = new StringBuilder();
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (c == '"') {
                inString = true;
                out.append(c);
            } else if (!Character.isWhitespace(c)) {
                out.append(c);
            }
        }
        return out.toString();
    }

    @Test
    void aWholeCollectionKeepsOneLinePerDocumentInIdOrder() {
        MongoCollection<BsonDocument> coll = client.getDatabase("matrix").getCollection("many", BsonDocument.class);
        List<BsonDocument> docs = new ArrayList<>();
        for (int i = 1; i <= 50; i++) {
            docs.add(new BsonDocument("_id", new BsonInt32(i)).append("note", new BsonString("row " + i + "\nsecond line")));
        }
        coll.insertMany(docs);

        List<String> lines = new ArrayList<>();
        for (BsonDocument d : coll.find().sort(new BsonDocument("_id", new BsonInt32(1)))) {
            lines.add(CODEC.encode(d));
        }

        assertThat(lines).hasSize(50).allSatisfy(l -> assertThat(l).doesNotContain("\n"));
        assertThat(lines.get(0)).isEqualTo("{\"_id\":{\"$numberInt\":\"1\"},\"note\":\"row 1\\nsecond line\"}");
    }
}

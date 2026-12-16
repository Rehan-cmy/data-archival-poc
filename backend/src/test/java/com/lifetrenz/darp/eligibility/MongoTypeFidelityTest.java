package com.lifetrenz.darp.eligibility;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Documents of the "wrong" BSON type, on a throw-away MongoDB 7: the filter and the in-memory predicate agree. */
@Testcontainers
class MongoTypeFidelityTest {

    @Container
    static final GenericContainer<?> MONGO = new GenericContainer<>("mongo:7").withExposedPorts(27017)
            .waitingFor(Wait.forLogMessage(".*Waiting for connections.*\\n", 1));

    static MongoClient client;
    static MongoCollection<Document> coll;
    static final Date OLD = Date.from(Instant.parse("2025-01-01T00:00:00Z"));
    static final ObjectShape SHAPE = ObjectShape.fromSnapshot(Map.of("kind", "MONGODB", "database", "d", "name", "c",
            "paths", List.of(Map.of("path", "timestamp", "types", List.of("date")),
                    Map.of("path", "biz", "types", List.of("int", "long")), Map.of("path", "site", "types", List.of("int")),
                    Map.of("path", "module", "types", List.of("string")), Map.of("path", "n", "types", List.of("int", "long")))));

    @BeforeAll
    static void connect() {
        client = MongoClients.create("mongodb://127.0.0.1:" + MONGO.getMappedPort(27017));
        coll = client.getDatabase("p").getCollection("c");
    }

    @AfterAll
    static void close() {
        client.close();
    }

    private static ResolvedRule resolve(Scope scope, List<Condition> conditions) {
        var rule = EligibilityRule.create(SHAPE, new RuleDefinition(new Ownership(null, "biz", "site"), scope,
                new DateField("timestamp", DateFieldType.INSTANT, null), new Retention(180, Retention.Unit.DAYS),
                ZoneOffset.UTC, null, conditions));
        return rule.resolve(new CutoffCalculator(Clock.fixed(Instant.parse("2026-06-18T10:00:00Z"), ZoneOffset.UTC)));
    }

    @Test
    void int32AndInt64BothMatchAndNumericStringsNeverDo() {
        coll.deleteMany(new Document());
        List<Document> docs = List.of(
                new Document("_id", 1).append("timestamp", OLD).append("biz", 11).append("site", 111),
                new Document("_id", 2).append("timestamp", OLD).append("biz", 11L).append("site", 111),
                new Document("_id", 3).append("timestamp", OLD).append("biz", "11").append("site", 111),
                new Document("_id", 4).append("timestamp", OLD).append("biz", 11.0).append("site", 111),
                new Document("_id", 5).append("timestamp", OLD).append("biz", 11L),
                new Document("_id", 6).append("timestamp", OLD).append("biz", 11).append("site", (Object) null),
                new Document("_id", 7).append("timestamp", "2025-01-01").append("biz", 11).append("site", 111),
                new Document("_id", 8).append("timestamp", OLD).append("biz", 21).append("site", 111));
        coll.insertMany(docs);
        ResolvedRule r = resolve(new Scope(null, 11L, 111L), List.of());
        var translator = new MongoFilterTranslator();
        // 1 (Int32) and 2 (Int64) match; 3 is a string; 4 is a double 11.0 which equals 11 numerically in all three
        // evaluators (it is outside the snapshot's types, so it is pinned here); 7's date is a string.
        assertThat(ids(translator.eligible(r))).containsExactly(1L, 2L, 4L);
        assertThat(ids(translator.unresolved(r))).containsExactly(5L, 6L);
        assertThat(expected(docs, r, Verdict.ELIGIBLE)).containsExactly(1L, 2L, 4L);
        assertThat(expected(docs, r, Verdict.UNRESOLVED)).containsExactly(5L, 6L);
    }

    @Test
    void neNotInAndComparisonsOnMissingOrWrongTypedValuesNeverMatch() {
        coll.deleteMany(new Document());
        List<Document> docs = List.of(
                new Document("_id", 1).append("timestamp", OLD).append("module", "ipd").append("n", 5),
                new Document("_id", 2).append("timestamp", OLD).append("module", "lab").append("n", 9L),
                new Document("_id", 3).append("timestamp", OLD),
                new Document("_id", 4).append("timestamp", OLD).append("module", (Object) null).append("n", (Object) null),
                new Document("_id", 5).append("timestamp", OLD).append("module", 7).append("n", "9"),
                new Document("_id", 6).append("timestamp", OLD).append("module", "lab").append("n", new Decimal128(java.math.BigDecimal.valueOf(10))));
        coll.insertMany(docs);
        for (Condition c : List.of(Condition.of("module", Operator.NE, "ipd"), Condition.of("module", Operator.NOT_IN, "ipd", "x"),
                Condition.of("n", Operator.NE, 5), Condition.of("n", Operator.NOT_IN, 5L), Condition.of("n", Operator.LT, 10),
                Condition.of("n", Operator.GE, 9), Condition.of("module", Operator.EQ, "lab"), Condition.of("n", Operator.IN, 5, 9),
                Condition.of("module", Operator.IS_NULL), Condition.of("n", Operator.IS_NOT_NULL))) {
            ResolvedRule r = resolve(new Scope(null, null, null), List.of(c));
            assertThat(ids(new MongoFilterTranslator().eligible(r))).as(c.field() + " " + c.operator())
                    .isEqualTo(expected(docs, r, Verdict.ELIGIBLE));
        }
        // spot checks written by hand: a missing, null or wrong-typed value is in no NE / NOT_IN result
        ResolvedRule ne = resolve(new Scope(null, null, null), List.of(Condition.of("module", Operator.NE, "ipd")));
        assertThat(ids(new MongoFilterTranslator().eligible(ne))).containsExactly(2L, 6L);
    }

    @Test
    void anArrayInAnyTouchedFieldMakesADocumentIneligibleNeverUnresolved() {
        coll.deleteMany(new Document());
        List<Document> docs = List.of(
                new Document("_id", 1).append("timestamp", OLD).append("biz", 11).append("site", 111).append("n", 5),
                // owner fields as arrays that contain the scope value
                new Document("_id", 2).append("timestamp", OLD).append("biz", List.of(11)).append("site", 111).append("n", 5),
                new Document("_id", 3).append("timestamp", OLD).append("biz", 11).append("site", List.of(111, 112)).append("n", 5),
                // date field as an array holding an old date
                new Document("_id", 4).append("timestamp", List.of(OLD)).append("biz", 11).append("site", 111).append("n", 5),
                // condition field as arrays
                new Document("_id", 5).append("timestamp", OLD).append("biz", 11).append("site", 111).append("n", List.of(5)),
                new Document("_id", 6).append("timestamp", OLD).append("biz", 11).append("site", 111).append("n", List.of()),
                new Document("_id", 7).append("timestamp", OLD).append("biz", 11).append("site", 111)
                        .append("n", java.util.Arrays.asList((Object) null)),
                // would be "unresolved" (a null element, or another owner missing) if the array were looked through
                new Document("_id", 8).append("timestamp", OLD).append("biz", 11).append("site", java.util.Arrays.asList((Object) null)),
                new Document("_id", 9).append("timestamp", OLD).append("biz", List.of(11)),
                // the one unresolved document
                new Document("_id", 10).append("timestamp", OLD).append("biz", 11).append("n", 5));
        coll.insertMany(docs);
        var translator = new MongoFilterTranslator();
        for (Condition c : List.of(Condition.of("n", Operator.EQ, 5), Condition.of("n", Operator.IN, 5),
                Condition.of("n", Operator.NE, 9), Condition.of("n", Operator.NOT_IN, 9), Condition.of("n", Operator.LE, 5),
                Condition.of("n", Operator.IS_NOT_NULL))) {
            ResolvedRule r = resolve(new Scope(null, 11L, 111L), List.of(c));
            assertThat(ids(translator.eligible(r))).as("eligible " + c.operator()).containsExactly(1L);
            assertThat(ids(translator.unresolved(r))).as("unresolved " + c.operator()).containsExactly(10L);
            assertThat(expected(docs, r, Verdict.ELIGIBLE)).as("memory eligible " + c.operator()).containsExactly(1L);
            assertThat(expected(docs, r, Verdict.UNRESOLVED)).as("memory unresolved " + c.operator()).containsExactly(10L);
        }
        ResolvedRule isNull = resolve(new Scope(null, 11L, 111L), List.of(Condition.of("n", Operator.IS_NULL)));
        assertThat(ids(translator.eligible(isNull))).isEmpty();
        assertThat(expected(docs, isNull, Verdict.ELIGIBLE)).isEmpty();
    }

    private static TreeSet<Long> ids(Document filter) {
        TreeSet<Long> out = new TreeSet<>();
        coll.find(filter).forEach(d -> out.add(((Number) d.get("_id")).longValue()));
        return out;
    }

    private static TreeSet<Long> expected(List<Document> docs, ResolvedRule r, Verdict want) {
        RecordPredicate p = RecordPredicate.of(r);
        TreeSet<Long> out = new TreeSet<>();
        for (Document d : docs) {
            Map<String, Object> rec = new HashMap<>(d);
            if (p.classify(rec) == want) {
                out.add(((Number) d.get("_id")).longValue());
            }
        }
        return out;
    }
}

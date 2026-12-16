package com.lifetrenz.darp.eligibility;

import static com.lifetrenz.darp.eligibility.BoundaryTest.OWN;
import static com.lifetrenz.darp.eligibility.BoundaryTest.UTC;
import static org.assertj.core.api.Assertions.assertThat;

import com.lifetrenz.darp.catalog.SnapshotIdentifiers;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * NaN, +Infinity and -Infinity never match a comparison, NE or NOT_IN in any engine; PostgreSQL's infinite dates and
 * timestamps are never eligible and never unresolved. All expected ids are written out by hand.
 */
@Testcontainers
class NonFiniteValuesTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");
    @Container
    static final GenericContainer<?> MONGO = new GenericContainer<>("mongo:7").withExposedPorts(27017)
            .waitingFor(Wait.forLogMessage(".*Waiting for connections.*\\n", 1));

    static Connection pg;
    static MongoClient client;
    static MongoCollection<Document> coll;

    static final ObjectShape PG_SHAPE = ObjectShape.fromSnapshot(BoundaryTest.pgSnapshot());
    static final ObjectShape MONGO_SHAPE = ObjectShape.fromSnapshot(Map.of("kind", "MONGODB", "database", "d", "name", "c",
            "paths", List.of(Map.of("path", "tstz", "types", List.of("date")), Map.of("path", "biz", "types", List.of("int", "long")),
                    Map.of("path", "n", "types", List.of("int", "long")), Map.of("path", "amt", "types", List.of("decimal")))));

    static final Instant OLD = Instant.parse("2025-01-01T00:00:00Z");

    /** Every comparison, NE and NOT_IN, with the finite value 5 as the other side. 1 matches exactly the first four. */
    static final List<Operator> MATCH_ONE = List.of(Operator.NE, Operator.NOT_IN, Operator.LT, Operator.LE);
    static final List<Operator> MATCH_NONE = List.of(Operator.GT, Operator.GE, Operator.EQ, Operator.IN);

    @BeforeAll
    static void connect() throws Exception {
        pg = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        client = MongoClients.create("mongodb://127.0.0.1:" + MONGO.getMappedPort(27017));
        coll = client.getDatabase("p").getCollection("c");
        try (Statement st = pg.createStatement()) {
            st.execute("create table t (id bigint primary key, ts timestamp, tstz timestamptz, d date, cust bigint,"
                    + " biz bigint, site bigint, s text, b boolean, n bigint, amt numeric)");
            // 1..4: numbers. 11..16: infinite dates. 17, 18: infinite dates with a missing owner. 19: finite, no owner.
            st.execute("insert into t (id, ts, tstz, d, biz, amt) values"
                    + " (1, '2025-01-01', '2025-01-01Z', '2025-01-01', 11, 1),"
                    + " (2, '2025-01-01', '2025-01-01Z', '2025-01-01', 11, 'NaN'),"
                    + " (3, '2025-01-01', '2025-01-01Z', '2025-01-01', 11, 'Infinity'),"
                    + " (4, '2025-01-01', '2025-01-01Z', '2025-01-01', 11, '-Infinity'),"
                    + " (11, 'infinity', '2025-01-01Z', '2025-01-01', 11, 1),"
                    + " (12, '-infinity', '2025-01-01Z', '2025-01-01', 11, 1),"
                    + " (13, '2025-01-01', 'infinity', '2025-01-01', 11, 1),"
                    + " (14, '2025-01-01', '-infinity', '2025-01-01', 11, 1),"
                    + " (15, '2025-01-01', '2025-01-01Z', 'infinity', 11, 1),"
                    + " (16, '2025-01-01', '2025-01-01Z', '-infinity', 11, 1),"
                    + " (17, '-infinity', '-infinity', '-infinity', null, 1),"
                    + " (18, 'infinity', 'infinity', 'infinity', null, 1),"
                    + " (19, '2025-01-01', '2025-01-01Z', '2025-01-01', null, 1)");
        }
    }

    @AfterAll
    static void close() throws Exception {
        client.close();
        pg.close();
    }

    private static ResolvedRule resolve(ObjectShape shape, DateField dateField, List<Condition> conditions) {
        return EligibilityRule.create(shape, new RuleDefinition(new Ownership(null, "biz", null), new Scope(null, 11L, null),
                dateField, new Retention(180, Retention.Unit.DAYS), UTC, null, conditions))
                .resolve(new CutoffCalculator(Clock.fixed(Instant.parse("2026-06-18T10:00:00Z"), UTC)));
    }

    private static final DateField TSTZ = new DateField("tstz", DateFieldType.INSTANT, null);
    private static final DateField TS = new DateField("ts", DateFieldType.TIMESTAMP, UTC);
    private static final DateField D = new DateField("d", DateFieldType.DATE, null);

    private static Condition against(String field, Operator op, Object value) {
        return Condition.of(field, op, value);
    }

    private static TreeSet<Long> pgIds(SqlPredicate p) throws Exception {
        TreeSet<Long> out = new TreeSet<>();
        try (PreparedStatement ps = pg.prepareStatement("select id from t where " + p.sql())) {
            for (int i = 0; i < p.params().size(); i++) {
                ps.setObject(i + 1, p.params().get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        return out;
    }

    private static PgPredicateTranslator translator() {
        return new PgPredicateTranslator(new SnapshotIdentifiers(BoundaryTest.pgSnapshot()));
    }

    @Test
    void postgresNumericNanAndInfinityNeverMatch() throws Exception {
        for (Operator op : MATCH_ONE) {
            ResolvedRule r = resolve(PG_SHAPE, TSTZ, List.of(against("amt", op, new BigDecimal("5"))));
            // 1 and the rows whose only oddity is in ts or d (the rule does not touch them)
            assertThat(pgIds(translator().eligible(r))).as(op.name()).containsExactly(1L, 11L, 12L, 15L, 16L);
            assertThat(pgIds(translator().unresolved(r))).as(op.name()).containsExactly(19L);
        }
        for (Operator op : MATCH_NONE) {
            ResolvedRule r = resolve(PG_SHAPE, TSTZ, List.of(against("amt", op, new BigDecimal("5"))));
            assertThat(pgIds(translator().eligible(r))).as(op.name()).isEmpty();
        }
    }

    @Test
    void postgresInfiniteDateFieldsAreNeverEligibleNorUnresolved() throws Exception {
        assertThat(pgIds(translator().eligible(resolve(PG_SHAPE, TSTZ, List.of()))))
                .containsExactly(1L, 2L, 3L, 4L, 11L, 12L, 15L, 16L);
        assertThat(pgIds(translator().eligible(resolve(PG_SHAPE, TS, List.of()))))
                .containsExactly(1L, 2L, 3L, 4L, 13L, 14L, 15L, 16L);
        assertThat(pgIds(translator().eligible(resolve(PG_SHAPE, D, List.of()))))
                .containsExactly(1L, 2L, 3L, 4L, 11L, 12L, 13L, 14L);
        for (DateField f : List.of(TSTZ, TS, D)) {
            assertThat(pgIds(translator().unresolved(resolve(PG_SHAPE, f, List.of())))).as(f.name()).containsExactly(19L);
        }
    }

    @Test
    void postgresInfiniteDatesInAConditionFieldAreExcludedToo() throws Exception {
        for (Condition c : List.of(against("d", Operator.NE, LocalDate.parse("2000-01-01")),
                against("d", Operator.GT, LocalDate.parse("2000-01-01")), against("d", Operator.LT, LocalDate.parse("2030-01-01")),
                Condition.of("d", Operator.IS_NOT_NULL))) {
            assertThat(pgIds(translator().eligible(resolve(PG_SHAPE, TSTZ, List.of(c))))).as(c.operator().name())
                    .containsExactly(1L, 2L, 3L, 4L, 11L, 12L);
        }
    }

    @Test
    void memoryNeverMatchesNonFiniteNumbers() {
        for (Object odd : List.of(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Float.NaN,
                Decimal128.NaN, Decimal128.NEGATIVE_NaN, Decimal128.POSITIVE_INFINITY, Decimal128.NEGATIVE_INFINITY)) {
            for (Operator op : List.of(Operator.NE, Operator.NOT_IN, Operator.LT, Operator.LE, Operator.GT, Operator.GE,
                    Operator.EQ, Operator.IN)) {
                var p = RecordPredicate.of(resolve(PG_SHAPE, TSTZ, List.of(against("amt", op, new BigDecimal("5")))));
                assertThat(p.classify(Map.of("tstz", OLD, "biz", 11L, "amt", odd))).as(odd + " " + op)
                        .isEqualTo(Verdict.NOT_ELIGIBLE);
            }
        }
    }

    @Test
    void memoryTreatsPostgresInfiniteDatesAsNeverEligible() {
        Map<DateField, List<Object>> infinite = Map.of(
                TSTZ, List.of(OffsetDateTime.MAX, OffsetDateTime.MIN, Instant.MAX, Instant.MIN,
                        new Date(9223372036825200000L), new Date(-9223372036832400000L)),
                TS, List.of(LocalDateTime.MAX, LocalDateTime.MIN),
                D, List.of(LocalDate.MAX, LocalDate.MIN));
        infinite.forEach((field, values) -> {
            var p = RecordPredicate.of(resolve(PG_SHAPE, field, List.of()));
            for (Object v : values) {
                assertThat(p.classify(Map.of(field.name(), v, "biz", 11L))).as("%s %s", field.name(), v).isEqualTo(Verdict.NOT_ELIGIBLE);
                assertThat(p.classify(Map.of(field.name(), v))).as("no owner: %s %s", field.name(), v).isEqualTo(Verdict.NOT_ELIGIBLE);
            }
        });
        // and in a condition field, whatever the operator
        var condition = RecordPredicate.of(resolve(PG_SHAPE, TSTZ, List.of(Condition.of("d", Operator.IS_NOT_NULL))));
        assertThat(condition.classify(Map.of("tstz", OLD, "biz", 11L, "d", LocalDate.MAX))).isEqualTo(Verdict.NOT_ELIGIBLE);
    }

    @Test
    void mongoNeverMatchesNonFiniteNumbers() {
        coll.deleteMany(new Document());
        Object[] odd = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Decimal128.NaN, Decimal128.NEGATIVE_NaN,
                Decimal128.POSITIVE_INFINITY, Decimal128.NEGATIVE_INFINITY};
        coll.insertOne(document(1L, new Decimal128(1), 1));
        for (int i = 0; i < odd.length; i++) {
            coll.insertOne(document(100L + i, odd[i], 1));
            coll.insertOne(document(200L + i, new Decimal128(1), odd[i]));
        }
        // field n is checked with amt finite (ids 200..), field amt with n finite (ids 100..)
        TreeSet<Long> finiteAmt = new TreeSet<>(List.of(1L, 200L, 201L, 202L, 203L, 204L, 205L, 206L));
        TreeSet<Long> finiteN = new TreeSet<>(List.of(1L, 100L, 101L, 102L, 103L, 104L, 105L, 106L));
        for (Operator op : MATCH_ONE) {
            assertThat(mongoIds(against("amt", op, new BigDecimal("5")))).as("amt " + op).isEqualTo(finiteAmt);
            assertThat(mongoIds(against("n", op, 5L))).as("n " + op).isEqualTo(finiteN);
        }
        for (Operator op : MATCH_NONE) {
            assertThat(mongoIds(against("amt", op, new BigDecimal("5")))).as("amt " + op).isEmpty();
            assertThat(mongoIds(against("n", op, 5L))).as("n " + op).isEmpty();
        }
    }

    @Test
    void decimal128NegativeZeroIsZeroInMemoryAndInMongo() {
        BigDecimal zero = BigDecimal.ZERO;
        Decimal128 minusZero = Decimal128.NEGATIVE_ZERO;
        // in memory alone, written out by hand: -0 equals 0, is not below it, and is above -1
        Map<Operator, Verdict> expected = Map.of(Operator.EQ, Verdict.ELIGIBLE, Operator.IN, Verdict.ELIGIBLE,
                Operator.LE, Verdict.ELIGIBLE, Operator.GE, Verdict.ELIGIBLE, Operator.NE, Verdict.NOT_ELIGIBLE,
                Operator.NOT_IN, Verdict.NOT_ELIGIBLE, Operator.LT, Verdict.NOT_ELIGIBLE, Operator.GT, Verdict.NOT_ELIGIBLE);
        for (Object value : List.of(minusZero, Decimal128.parse("-0.00"), Decimal128.parse("-0E+3"))) {
            expected.forEach((op, verdict) -> {
                var p = RecordPredicate.of(resolve(PG_SHAPE, TSTZ, List.of(against("amt", op, zero))));
                assertThat(p.classify(Map.of("tstz", OLD, "biz", 11L, "amt", value))).as(value + " " + op).isEqualTo(verdict);
            });
        }
        // the same on stored documents: MongoDB and the in-memory predicate (mongoIds compares them)
        coll.deleteMany(new Document());
        coll.insertMany(List.of(document(1L, minusZero, minusZero), document(2L, Decimal128.parse("-0.00"), -0.0),
                document(3L, new Decimal128(0), 0), document(4L, new Decimal128(1), 1)));
        assertThat(mongoIds(against("amt", Operator.EQ, zero))).containsExactly(1L, 2L, 3L);
        assertThat(mongoIds(against("amt", Operator.NE, zero))).containsExactly(4L);
        assertThat(mongoIds(against("amt", Operator.LT, zero))).isEmpty();
        assertThat(mongoIds(against("n", Operator.EQ, 0L))).containsExactly(1L, 2L, 3L);
        assertThat(mongoIds(against("n", Operator.NOT_IN, 0L))).containsExactly(4L);
    }

    private static Document document(long id, Object amt, Object n) {
        return new Document("_id", id).append("tstz", Date.from(OLD)).append("biz", 11).append("amt", amt).append("n", n);
    }

    private static TreeSet<Long> mongoIds(Condition c) {
        ResolvedRule r = resolve(MONGO_SHAPE, TSTZ, List.of(c));
        TreeSet<Long> found = new TreeSet<>();
        coll.find(new MongoFilterTranslator().eligible(r)).forEach(d -> found.add(((Number) d.get("_id")).longValue()));
        // the in-memory predicate on the same stored documents must give the same ids
        TreeSet<Long> memory = new TreeSet<>();
        for (Document d : coll.find()) {
            if (RecordPredicate.of(r).isEligible(new HashMap<>(d))) {
                memory.add(((Number) d.get("_id")).longValue());
            }
        }
        assertThat(memory).as("memory " + c.field() + " " + c.operator()).isEqualTo(found);
        return found;
    }
}

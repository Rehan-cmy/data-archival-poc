package com.lifetrenz.darp.eligibility;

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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeSet;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.ShrinkingMode;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeContainer;
import net.jqwik.api.statistics.Statistics;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * The same random rule and the same random records go to three evaluators: the in-memory {@link RecordPredicate},
 * the SQL translation (PostgreSQL 16) and the MongoDB translation (MongoDB 7). The eligible id set and the
 * unresolved id set must be equal in all of them. The MongoDB documents are then partly "poisoned" (arrays,
 * strings in number fields, numbers in string fields, sub-documents), which PostgreSQL cannot hold; MongoDB and
 * the in-memory predicate must still agree on them. Each case also recomputes its cut-off with plain java.time.
 * One shared generator; the seed and the try count are fixed in the annotations and written to the test output.
 * Coverage checks fail the run if a field and operator pair, or a cut-off on a DST change day, never occurs.
 * Every value is synthetic.
 * <p>
 * Without Docker this fails loudly: a skipped property test would look like a pass.
 */
class EligibilityAgreementPropertyTest {

    static final String SEED = "20260618";
    static final int TRIES_ALL_ENGINES = 600;
    static final int TRIES_POSTGRES_ONLY = 600;

    static final ZoneId[] ZONES = {ZoneOffset.UTC, ZoneId.of("Europe/London"), ZoneId.of("America/New_York"),
            ZoneId.of("Asia/Dubai"), ZoneId.of("Asia/Kolkata")};
    static final long[] NUMBERS = {1, 2, 5, 11, 21, 111, 112, 211, 3_000_000_000L};
    static final String[] STRINGS = {"a", "b", "", "O'Brien", "éè", "😀", "11"};
    static final String[] DECIMALS = {"0", "1.5", "2", "2.00", "-0.001", "11", "3000000000.25"};
    static final ZoneId[] DST_ZONES = {ZoneId.of("Europe/London"), ZoneId.of("America/New_York")};
    static final List<Operator> EQUALITY = List.of(Operator.EQ, Operator.NE, Operator.IN, Operator.NOT_IN,
            Operator.IS_NULL, Operator.IS_NOT_NULL);
    static final List<Operator> ALL = List.of(Operator.values());
    static final List<String> INSTANT_FIELDS = List.of("s", "b", "n", "amt", "tstz");
    static final List<String> ZONE_LESS_FIELDS = List.of("s", "b", "n", "amt", "tstz", "ts", "d");

    static final double[] NON_FINITE = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};
    /** What a generated instant holds for PostgreSQL's 'infinity' and '-infinity'. */
    static final Instant PG_INFINITY = OffsetDateTime.MAX.toInstant();
    static final Instant PG_MINUS_INFINITY = OffsetDateTime.MIN.toInstant();

    static PostgreSQLContainer<?> postgres;
    static GenericContainer<?> mongo;
    static Connection pg;
    static MongoClient mongoClient;
    static MongoCollection<Document> collection;

    static final ObjectShape PG_SHAPE = ObjectShape.fromSnapshot(BoundaryTest.pgSnapshot());
    static final ObjectShape MONGO_SHAPE = ObjectShape.fromSnapshot(Map.of("kind", "MONGODB", "database", "d", "name", "t",
            "paths", List.of(Map.of("path", "tstz", "types", List.of("date")),
                    Map.of("path", "cust", "types", List.of("int", "long")),
                    Map.of("path", "biz", "types", List.of("int", "long")),
                    Map.of("path", "site", "types", List.of("int", "long")),
                    Map.of("path", "n", "types", List.of("int", "long")),
                    Map.of("path", "s", "types", List.of("string")),
                    Map.of("path", "b", "types", List.of("bool")),
                    Map.of("path", "amt", "types", List.of("decimal", "int")))));

    @BeforeContainer
    static void start() throws Exception {
        if (!DockerClientFactory.instance().isDockerAvailable()) {
            throw new IllegalStateException("Docker is required: the property tests must not be skipped silently");
        }
        postgres = new PostgreSQLContainer<>("postgres:16");
        postgres.start();
        pg = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        try (Statement st = pg.createStatement()) {
            st.execute("create table t (id bigint primary key, ts timestamp, tstz timestamptz, d date, cust bigint,"
                    + " biz bigint, site bigint, s text, b boolean, n bigint, amt numeric)");
        }
        mongo = new GenericContainer<>("mongo:7").withExposedPorts(27017)
                .waitingFor(Wait.forLogMessage(".*Waiting for connections.*\\n", 1));
        mongo.start();
        mongoClient = MongoClients.create("mongodb://127.0.0.1:" + mongo.getMappedPort(27017));
        collection = mongoClient.getDatabase("p").getCollection("t");
    }

    @AfterContainer
    static void stop() throws Exception {
        if (mongoClient != null) {
            mongoClient.close();
        }
        if (pg != null) {
            pg.close();
        }
        if (mongo != null) {
            mongo.stop();
        }
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Provide
    Arbitrary<Long> caseSeeds() {
        return Arbitraries.longs();
    }

    @Property(tries = TRIES_ALL_ENGINES, seed = SEED, shrinking = ShrinkingMode.OFF)
    void sqlMemoryAndMongoAgreeOnAnInstantDateField(@ForAll("caseSeeds") long caseSeed) throws Exception {
        Case c = Case.generate(new SplittableRandom(caseSeed), DateFieldType.INSTANT, PG_SHAPE, INSTANT_FIELDS);
        assertCutoffMatchesPlainJavaTime(c, caseSeed);
        Map<String, TreeSet<Long>> expected = c.expected();
        collect(expected);
        cover(c, INSTANT_FIELDS);

        assertThat(runPg(c)).as("PostgreSQL, case seed %d", caseSeed).isEqualTo(expected);

        // The same rule over the MongoDB shape (same field names), the same records as documents.
        // MongoDB has no infinite date, so it gets the records without one.
        Case m = c.withoutInfiniteInstants().on(MONGO_SHAPE);
        assertThat(runMongo(m, m.documents(false))).as("MongoDB, case seed %d", caseSeed)
                .isEqualTo(c.withoutInfiniteInstants().expected());
        // Documents of shapes PostgreSQL cannot hold: MongoDB against the in-memory predicate on the document itself.
        List<Document> poisoned = m.documents(true);
        assertThat(runMongo(m, poisoned)).as("MongoDB poisoned, case seed %d", caseSeed).isEqualTo(m.expected(poisoned));
    }

    @Property(tries = TRIES_POSTGRES_ONLY, seed = SEED, shrinking = ShrinkingMode.OFF)
    void sqlAndMemoryAgreeOnZoneLessTimestampAndDateFields(@ForAll("caseSeeds") long caseSeed) throws Exception {
        SplittableRandom r = new SplittableRandom(caseSeed);
        DateFieldType type = r.nextBoolean() ? DateFieldType.TIMESTAMP : DateFieldType.DATE;
        Case c = Case.generate(r, type, PG_SHAPE, ZONE_LESS_FIELDS);
        assertCutoffMatchesPlainJavaTime(c, caseSeed);
        collect(c.expected());
        cover(c, ZONE_LESS_FIELDS);
        assertThat(runPg(c)).as("PostgreSQL %s, case seed %d", type, caseSeed).isEqualTo(c.expected());
    }

    /** The cut-off worked out again without CutoffCalculator. */
    static void assertCutoffMatchesPlainJavaTime(Case c, long caseSeed) {
        Retention retention = c.resolved.rule().definition().retention();
        ZoneId zone = c.resolved.rule().definition().cutoffZone();
        LocalDate today = c.now.atZone(zone).toLocalDate();
        LocalDate day = switch (retention.unit()) {
            case DAYS -> today.minusDays(retention.amount());
            case MONTHS -> today.minusMonths(retention.amount());
            case YEARS -> today.minusYears(retention.amount());
        };
        assertThat(c.resolved.cutoff()).as("cut-off, case seed %d: %s before %s", caseSeed, retention, today)
                .isEqualTo(day.atStartOfDay(zone));
    }

    static List<Operator> operators(String field) {
        return field.equals("s") || field.equals("b") ? EQUALITY : ALL;
    }

    static void cover(Case c, List<String> fields) {
        for (Condition condition : c.resolved.rule().definition().conditions()) {
            Statistics.label("condition").collect(condition.field() + " " + condition.operator());
        }
        for (Map<String, Object> rec : c.records) {
            if (rec.get("amt") instanceof Double) {
                Statistics.label("special value").collect("non-finite number");
            }
            if (PG_INFINITY.equals(rec.get("tstz")) || PG_MINUS_INFINITY.equals(rec.get("tstz"))
                    || LocalDate.MAX.equals(rec.get("d")) || LocalDateTime.MIN.equals(rec.get("ts"))) {
                Statistics.label("special value").collect("infinite date");
            }
        }
        Statistics.label("special value").coverage(coverage -> {
            coverage.check("non-finite number").count(n -> n > 0);
            coverage.check("infinite date").count(n -> n > 0);
        });
        Statistics.label("condition").coverage(coverage -> fields.forEach(
                field -> operators(field).forEach(op -> coverage.check(field + " " + op).count(n -> n > 0))));
        ZonedDateTime cutoff = c.resolved.cutoff();
        ZonedDateTime next = cutoff.toLocalDate().plusDays(1).atStartOfDay(cutoff.getZone());
        boolean changeDay = !cutoff.getOffset().equals(next.getOffset());
        Statistics.label("cut-off day").collect(changeDay ? "dst-change" : "ordinary");
        Statistics.label("cut-off day").coverage(coverage -> coverage.check("dst-change").count(n -> n > 0));
    }

    /** Shows in the report how many cases have something eligible / unresolved (a property that never matches proves nothing). */
    static void collect(Map<String, TreeSet<Long>> expected) {
        Statistics.label("eligible").collect(expected.get("eligible").isEmpty() ? "none" : "some");
        Statistics.label("unresolved").collect(expected.get("unresolved").isEmpty() ? "none" : "some");
    }

    // ---------- running a case ----------

    static Map<String, TreeSet<Long>> runPg(Case c) throws Exception {
        try (Statement st = pg.createStatement()) {
            st.execute("truncate t");
        }
        try (PreparedStatement ins = pg.prepareStatement("insert into t (id, ts, tstz, d, cust, biz, site, s, b, n, amt)"
                + " values (?,?,?,?,?,?,?,?,?,?,?)")) {
            for (Map<String, Object> rec : c.records) {
                ins.setLong(1, (Long) rec.get("id"));
                ins.setObject(2, rec.get("ts"));
                Instant tstz = (Instant) rec.get("tstz");
                OffsetDateTime stored = tstz == null ? null : tstz.equals(PG_INFINITY) ? OffsetDateTime.MAX
                        : tstz.equals(PG_MINUS_INFINITY) ? OffsetDateTime.MIN : OffsetDateTime.ofInstant(tstz, ZoneOffset.UTC);
                ins.setObject(3, stored, java.sql.Types.TIMESTAMP_WITH_TIMEZONE);
                ins.setObject(4, rec.get("d"));
                ins.setObject(5, rec.get("cust"));
                ins.setObject(6, rec.get("biz"));
                ins.setObject(7, rec.get("site"));
                ins.setObject(8, rec.get("s"));
                ins.setObject(9, rec.get("b"));
                ins.setObject(10, rec.get("n"));
                ins.setObject(11, rec.get("amt"));
                ins.addBatch();
            }
            ins.executeBatch();
        }
        var translator = new PgPredicateTranslator(new SnapshotIdentifiers(PG_SHAPE.definition()));
        Map<String, TreeSet<Long>> out = new HashMap<>();
        out.put("eligible", ids(translator.eligible(c.resolved)));
        out.put("unresolved", ids(translator.unresolved(c.resolved)));
        return out;
    }

    static TreeSet<Long> ids(SqlPredicate p) throws Exception {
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

    static Map<String, TreeSet<Long>> runMongo(Case c, List<Document> docs) {
        collection.deleteMany(new Document());
        collection.insertMany(docs);
        var translator = new MongoFilterTranslator();
        Map<String, TreeSet<Long>> out = new HashMap<>();
        out.put("eligible", ids(translator.eligible(c.resolved)));
        out.put("unresolved", ids(translator.unresolved(c.resolved)));
        return out;
    }

    /** A null value is stored as an explicit null or left out, at random: both mean "missing". */
    static void put(Document d, SplittableRandom r, String field, Object value) {
        if (value != null) {
            d.append(field, value);
        } else if (r.nextBoolean()) {
            d.append(field, null);
        }
    }

    /** A value MongoDB can hold and a PostgreSQL column cannot, built around the real one where it has one. */
    static Object poison(SplittableRandom r, Object value) {
        return switch (r.nextInt(10)) {
            case 8 -> Double.valueOf(NON_FINITE[r.nextInt(NON_FINITE.length)]);
            case 9 -> new Decimal128[] {Decimal128.NaN, Decimal128.POSITIVE_INFINITY, Decimal128.NEGATIVE_INFINITY}[r.nextInt(3)];
            case 0, 1 -> java.util.Arrays.asList(value);
            case 2 -> java.util.Arrays.asList(value, null);
            case 3 -> List.of();
            case 4 -> value instanceof String ? (Object) 11 : String.valueOf(value);
            case 5 -> value instanceof Integer || value instanceof Long ? (Object) ((Number) value).doubleValue() : "11";
            case 6 -> new Document("v", value);
            default -> value instanceof Date date ? date.toInstant().toString() : (Object) true;
        };
    }

    static TreeSet<Long> ids(Document filter) {
        TreeSet<Long> out = new TreeSet<>();
        for (Document d : collection.find(filter)) {
            out.add(((Number) d.get("_id")).longValue());
        }
        return out;
    }

    // ---------- the shared generator ----------

    static final class Case {
        final ResolvedRule resolved;
        final List<Map<String, Object>> records;
        final long layoutSeed;
        final Instant now;

        Case(ResolvedRule resolved, List<Map<String, Object>> records, long layoutSeed, Instant now) {
            this.resolved = resolved;
            this.records = records;
            this.layoutSeed = layoutSeed;
            this.now = now;
        }

        /** The same rule and records over another shape. */
        Case on(ObjectShape shape) {
            var rule = EligibilityRule.create(shape, resolved.rule().definition());
            return new Case(new ResolvedRule(rule, resolved.cutoff()), records, layoutSeed, now);
        }

        Case withoutInfiniteInstants() {
            var finite = records.stream().filter(rec -> !PG_INFINITY.equals(rec.get("tstz"))
                    && !PG_MINUS_INFINITY.equals(rec.get("tstz"))).toList();
            return new Case(resolved, finite, layoutSeed, now);
        }

        /** What the in-memory predicate says about the generated records. */
        Map<String, TreeSet<Long>> expected() {
            return classify(records, "id");
        }

        /** What it says about documents as they are stored. */
        Map<String, TreeSet<Long>> expected(List<Document> docs) {
            return classify(docs, "_id");
        }

        private Map<String, TreeSet<Long>> classify(List<? extends Map<String, Object>> rows, String idField) {
            RecordPredicate p = RecordPredicate.of(resolved);
            Map<String, TreeSet<Long>> out = new HashMap<>();
            out.put("eligible", new TreeSet<>());
            out.put("unresolved", new TreeSet<>());
            for (Map<String, Object> row : rows) {
                switch (p.classify(row)) {
                    case ELIGIBLE -> out.get("eligible").add((Long) row.get(idField));
                    case UNRESOLVED -> out.get("unresolved").add((Long) row.get(idField));
                    default -> {
                    }
                }
            }
            return out;
        }

        /** The records as MongoDB documents; {@code poisoned} replaces some fields with values of another shape. */
        List<Document> documents(boolean poisoned) {
            List<Document> docs = new ArrayList<>();
            SplittableRandom r = new SplittableRandom(layoutSeed);
            for (Map<String, Object> rec : records) {
                Document d = new Document("_id", rec.get("id"));
                Instant tstz = (Instant) rec.get("tstz");
                put(d, r, "tstz", tstz == null ? null : Date.from(tstz));
                for (String f : List.of("cust", "biz", "site", "n")) {
                    Long v = (Long) rec.get(f);
                    // Int32 when it fits, and a random half of those as Int64: both forms exist in real data
                    put(d, r, f, v == null ? null : (v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE && r.nextBoolean() ? (Object) v.intValue() : v));
                }
                put(d, r, "s", rec.get("s"));
                put(d, r, "b", rec.get("b"));
                // Decimal128, Int32 for a whole number written as one, or a double / Decimal128 NaN or infinity
                Object stored = null;
                if (rec.get("amt") instanceof Double odd) {
                    stored = r.nextBoolean() ? (Object) odd : Decimal128.parse(String.valueOf(odd));
                } else if (rec.get("amt") instanceof BigDecimal amt) {
                    stored = amt.scale() == 0 && amt.abs().longValue() < 1000 && r.nextBoolean()
                            ? (Object) Integer.valueOf(amt.intValueExact()) : new Decimal128(amt);
                }
                put(d, r, "amt", stored);
                if (poisoned && r.nextInt(2) == 0) {
                    String[] fields = {"tstz", "cust", "biz", "site", "s", "b", "n", "amt"};
                    for (int i = 1 + r.nextInt(2); i > 0; i--) {
                        String f = fields[r.nextInt(fields.length)];
                        d.put(f, poison(r, d.get(f)));
                    }
                }
                docs.add(d);
            }
            return docs;
        }

        static Case generate(SplittableRandom r, DateFieldType type, ObjectShape shape, List<String> conditionFields) {
            Retention retention = switch (r.nextInt(3)) {
                case 0 -> new Retention(1 + r.nextInt(400), Retention.Unit.DAYS);
                case 1 -> new Retention(1 + r.nextInt(24), Retention.Unit.MONTHS);
                default -> new Retention(1 + r.nextInt(3), Retention.Unit.YEARS);
            };
            ZoneId zone;
            Instant now;
            if (r.nextInt(10) < 4) {
                // aim the CUT-OFF date at (or next to) a DST change, then work forward to "today"
                zone = DST_ZONES[r.nextInt(DST_ZONES.length)];
                var transition = zone.getRules().nextTransition(Instant.parse("2025-01-01T00:00:00Z"));
                for (int skip = r.nextInt(4); skip > 0; skip--) {
                    transition = zone.getRules().nextTransition(transition.getInstant());
                }
                LocalDate cutoffDay = transition.getDateTimeBefore().toLocalDate()
                        .plusDays(r.nextInt(4) == 0 ? r.nextInt(3) - 1 : 0);
                LocalDate today = switch (retention.unit()) {
                    case DAYS -> cutoffDay.plusDays(retention.amount());
                    case MONTHS -> cutoffDay.plusMonths(retention.amount());
                    case YEARS -> cutoffDay.plusYears(retention.amount());
                };
                now = today.atTime(3 + r.nextInt(20), r.nextInt(60)).atZone(zone).toInstant();
            } else {
                zone = ZONES[r.nextInt(ZONES.length)];
                now = randomNow(r);
            }
            ZoneId storedZone = ZONES[r.nextInt(ZONES.length)];
            CutoffCalculator calculator = new CutoffCalculator(Clock.fixed(now, ZoneOffset.UTC));
            Instant cutoff = calculator.cutoff(retention, zone).toInstant();
            Instant lower = r.nextInt(10) < 4 ? null : cutoff.minus(1 + r.nextInt(400 * 24), ChronoUnit.HOURS)
                    .plusMillis(r.nextInt(1000));
            String dateName = switch (type) {
                case INSTANT -> "tstz";
                case TIMESTAMP -> "ts";
                case DATE -> "d";
            };
            DateField dateField = new DateField(dateName, type, type == DateFieldType.TIMESTAMP ? storedZone : null);
            Scope scope = new Scope(r.nextInt(3) == 0 ? pick(r, NUMBERS) : null, r.nextInt(3) < 2 ? pick(r, NUMBERS) : null,
                    r.nextInt(3) == 0 ? pick(r, NUMBERS) : null);
            // the few dates of this case: conditions compare with them and records hold them, so EQ and IN can match
            List<Instant> pool = List.of(cutoff, cutoff.minusMillis(1), cutoff.minus(1 + r.nextInt(500), ChronoUnit.DAYS),
                    cutoff.plus(1 + r.nextInt(30), ChronoUnit.DAYS));
            List<Condition> conditions = new ArrayList<>();
            for (int i = r.nextInt(4); i > 0; i--) {
                conditions.add(randomCondition(r, conditionFields.get(r.nextInt(conditionFields.size())), pool));
            }
            var def = new RuleDefinition(new Ownership("cust", "biz", "site"), scope, dateField, retention, zone, lower, conditions);
            ResolvedRule resolved = EligibilityRule.create(shape, def).resolve(calculator);

            List<Map<String, Object>> records = new ArrayList<>();
            for (long id = 1; id <= 40; id++) {
                records.add(randomRecord(r, id, resolved, scope, pool));
            }
            return new Case(resolved, records, r.nextLong(), now);
        }

        static Instant randomNow(SplittableRandom r) {
            LocalDate day = LocalDate.of(2026, 1, 1).plusDays(r.nextInt(365));
            if (r.nextInt(4) == 0) {
                day = day.withDayOfMonth(day.lengthOfMonth());
            }
            return day.atStartOfDay().toInstant(ZoneOffset.UTC).plusSeconds(r.nextInt(86400));
        }

        static Condition randomCondition(SplittableRandom r, String field, List<Instant> pool) {
            List<Operator> ops = operators(field);
            Operator op = ops.get(r.nextInt(ops.size()));
            if (op == Operator.IS_NULL || op == Operator.IS_NOT_NULL) {
                return Condition.of(field, op);
            }
            int count = op == Operator.IN || op == Operator.NOT_IN ? 1 + r.nextInt(3) : 1;
            List<Object> values = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                Object value = switch (field) {
                    case "s" -> STRINGS[r.nextInt(STRINGS.length)];
                    case "b" -> Boolean.valueOf(r.nextBoolean());
                    case "n" -> Long.valueOf(pick(r, NUMBERS));
                    case "amt" -> new BigDecimal(DECIMALS[r.nextInt(DECIMALS.length)]);
                    default -> dateOf(field, pool.get(r.nextInt(pool.size())));
                };
                values.add(value);
            }
            return new Condition(field, op, values);
        }

        /** A pool instant in the type of the field: ts, tstz or d (read in UTC). */
        static Object dateOf(String field, Instant instant) {
            Instant millis = instant.truncatedTo(ChronoUnit.MILLIS);
            if (field.equals("ts")) {
                return LocalDateTime.ofInstant(millis, ZoneOffset.UTC);
            }
            if (field.equals("d")) {
                return LocalDate.ofInstant(millis, ZoneOffset.UTC);
            }
            return millis;
        }

        static long pick(SplittableRandom r, long[] pool) {
            return pool[r.nextInt(pool.length)];
        }

        static Map<String, Object> randomRecord(SplittableRandom r, long id, ResolvedRule resolved, Scope scope,
                                                List<Instant> pool) {
            Map<String, Object> rec = new HashMap<>();
            rec.put("id", id);
            DateField f = resolved.rule().definition().dateField();
            Object upper = resolved.upper();
            Object lower = resolved.lower();
            for (String name : List.of("ts", "tstz", "d")) {
                if (name.equals(f.name())) {
                    if (r.nextInt(20) != 0) {
                        rec.put(name, r.nextInt(5) == 0 ? dateOf(name, pool.get(r.nextInt(pool.size())))
                                : dateValue(r, f.type(), r.nextInt(4) == 0 && lower != null ? lower : upper));
                    }
                } else if (r.nextInt(7) != 0) {
                    rec.put(name, dateOf(name, pool.get(r.nextInt(pool.size()))));
                }
            }
            rec.put("cust", ownerValue(r, scope.customerId()));
            rec.put("biz", ownerValue(r, scope.businessId()));
            rec.put("site", ownerValue(r, scope.siteId()));
            rec.put("s", r.nextInt(6) == 0 ? null : STRINGS[r.nextInt(STRINGS.length)]);
            rec.put("b", r.nextInt(6) == 0 ? null : r.nextBoolean());
            rec.put("n", r.nextInt(6) == 0 ? null : Long.valueOf(pick(r, NUMBERS)));
            rec.put("amt", r.nextInt(6) == 0 ? null : r.nextInt(8) == 0 ? (Object) Double.valueOf(NON_FINITE[r.nextInt(3)])
                    : new BigDecimal(DECIMALS[r.nextInt(DECIMALS.length)]));
            // PostgreSQL's infinities, sometimes, in any of the three date columns
            for (String name : List.of("ts", "tstz", "d")) {
                if (r.nextInt(20) == 0) {
                    boolean plus = r.nextBoolean();
                    rec.put(name, switch (name) {
                        case "ts" -> plus ? LocalDateTime.MAX : LocalDateTime.MIN;
                        case "d" -> plus ? LocalDate.MAX : LocalDate.MIN;
                        default -> plus ? PG_INFINITY : PG_MINUS_INFINITY;
                    });
                }
            }
            return rec;
        }

        /** Mostly the constrained value (so records can match), sometimes another value or null. */
        static Long ownerValue(SplittableRandom r, Long wanted) {
            int k = r.nextInt(10);
            if (k < 2) {
                return null;
            }
            return wanted != null && k < 7 ? wanted : (Long) pick(r, NUMBERS);
        }

        /** A value at, just around, or far from the bound, in the field's own type. */
        static Object dateValue(SplittableRandom r, DateFieldType type, Object bound) {
            int mode = r.nextInt(8);
            long smallDelta = switch (mode) {
                case 0 -> 0;
                case 1 -> 1;
                case 2 -> -1;
                case 3 -> 1000;
                case 4 -> -1000;
                default -> (r.nextLong(2 * 400L * 24 * 3600) - 400L * 24 * 3600) * 1000;
            };
            return switch (type) {
                case INSTANT -> ((Instant) bound).plusMillis(smallDelta);
                case TIMESTAMP -> ((LocalDateTime) bound).plus(mode <= 2 ? smallDelta : smallDelta * 1000, ChronoUnit.MICROS)
                        .truncatedTo(ChronoUnit.MICROS);
                case DATE -> ((LocalDate) bound).plusDays(mode == 0 ? 0 : mode == 1 ? 1 : mode == 2 ? -1 : smallDelta / 86_400_000L);
            };
        }
    }
}

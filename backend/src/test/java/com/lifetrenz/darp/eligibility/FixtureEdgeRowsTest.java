package com.lifetrenz.darp.eligibility;

import static org.assertj.core.api.Assertions.assertThat;

import com.lifetrenz.darp.catalog.MongoSchemaIntrospector;
import com.lifetrenz.darp.catalog.PgSchemaIntrospector;
import com.lifetrenz.darp.catalog.SnapshotIdentifiers;
import com.lifetrenz.darp.registry.DatabaseRole;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.DotEnvReader;
import com.lifetrenz.darp.registry.ResolvedConnection;
import com.lifetrenz.darp.registry.SourceConnectionFactory;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.Date;
import java.util.function.Function;
import javax.sql.DataSource;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The fixed edge rows of the running compose fixtures (plan 5.3 / 5.4), read through the read-only
 * {@code darp_reader} account. Expected counts come from separate hand-written queries, and no row content is
 * printed. These tests FAIL (never skip) when the fixtures are not up: run {@code scripts/up.sh} first.
 */
class FixtureEdgeRowsTest {

    static SourceConnectionFactory factory;
    static ResolvedConnection pgConn;
    static ResolvedConnection mongoConn;
    static ObjectShape auditShape;
    static ObjectShape mongoShape;
    static Map<String, Object> mongoDefinition;
    static DataSource pg;
    static MongoClient mongo;

    @BeforeAll
    static void connect() {
        Map<String, String> env = DotEnvReader.read(Path.of("..", ".env").toAbsolutePath().normalize());
        String pgPw = env.get("LOCAL_SOURCE_PG_PASSWORD");
        String mongoPw = env.get("LOCAL_MONGO_PASSWORD");
        assertThat(pgPw).as("LOCAL_SOURCE_PG_PASSWORD in .env").isNotBlank();
        assertThat(mongoPw).as("LOCAL_MONGO_PASSWORD in .env").isNotBlank();
        factory = new SourceConnectionFactory(3000);
        pgConn = new ResolvedConnection(1, "ipd-service", DatabaseRole.SOURCE, DatabaseType.POSTGRESQL,
                "jdbc:postgresql://127.0.0.1:55433/ipd", "darp_reader", pgPw, null, null);
        mongoConn = new ResolvedConnection(2, "ipd-clinical", DatabaseRole.SOURCE, DatabaseType.MONGODB, null, null, null,
                "mongodb://darp_reader:" + mongoPw + "@127.0.0.1:57017/?replicaSet=rs0&authSource=admin", "LTHS-IPD-CLINICAL");
        try {
            pg = factory.postgres(pgConn);
            auditShape = ObjectShape.fromSnapshot(new PgSchemaIntrospector(factory).introspect(pgConn, "activity_audit")
                    .orElseThrow().definition());
            mongo = factory.mongo(mongoConn);
            mongoDefinition = new MongoSchemaIntrospector(factory).introspect(mongoConn, "api_audit_log")
                    .orElseThrow().definition();
            mongoShape = ObjectShape.fromSnapshot(mongoDefinition);
        } catch (Exception e) {
            throw new AssertionError("The compose fixtures are not reachable (" + e.getClass().getSimpleName()
                    + "): start them with scripts/up.sh; this test is never skipped", e);
        }
    }

    @AfterAll
    static void close() {
        if (factory != null) {
            factory.close();
        }
    }

    // ---------- PostgreSQL: activity_audit ----------

    private static EligibilityRule auditRule(Scope scope, Retention retention) {
        return EligibilityRule.create(auditShape, new RuleDefinition(
                new Ownership("customer_id", "customer_business_id", "site_id"), scope,
                new DateField("activity_timestamp", DateFieldType.TIMESTAMP, ZoneOffset.UTC), retention, ZoneOffset.UTC,
                null, List.of()));
    }

    private static long scalar(String sql, Object... params) throws Exception {
        try (Connection c = pg.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static TreeSet<Long> auditIds(SqlPredicate p, String extra) throws Exception {
        var ids = new SnapshotIdentifiers(auditShape.definition());
        TreeSet<Long> out = new TreeSet<>();
        try (Connection c = pg.getConnection();
             PreparedStatement ps = c.prepareStatement("select id from " + ids.table() + " where " + extra + " and (" + p.sql() + ")")) {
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

    private static ResolvedRule at(EligibilityRule rule, Instant now) {
        return rule.resolve(new CutoffCalculator(Clock.fixed(now, ZoneOffset.UTC)));
    }

    @Test
    void p_ac_04_businessElevenEligibleAndUnresolvedCountsEqualIndependentSql() throws Exception {
        Instant now = Instant.ofEpochMilli(scalar("select (extract(epoch from now()) * 1000)::bigint"));
        var translator = new PgPredicateTranslator(new SnapshotIdentifiers(auditShape.definition()));
        ResolvedRule r = at(auditRule(new Scope(null, 11L, 111L), new Retention(180, Retention.Unit.DAYS)), now);

        // hand-written: the stored timestamps are UTC (seed), cut-off = start of the UTC day 180 days ago
        String independent = "customer_business_id = 11 and activity_timestamp"
                + " < date_trunc('day', now() at time zone 'utc') - interval '180 days'";
        long eligible = scalar("select count(*) from activity_audit where " + independent + " and site_id = 111");
        // unresolved = would be eligible if the missing owner were known: business 11 with no site, or no business
        // (the seed leaves 1% without customer and business) with site 111 or no site
        String old = "activity_timestamp < date_trunc('day', now() at time zone 'utc') - interval '180 days'";
        long unresolved = scalar("select count(*) from activity_audit where " + old
                + " and customer_business_id = 11 and site_id is null")
                + scalar("select count(*) from activity_audit where " + old
                + " and customer_business_id is null and (site_id = 111 or site_id is null)");
        assertThat(eligible).isPositive();
        assertThat(unresolved).isPositive();

        assertThat((long) auditIds(translator.eligible(r), "true").size()).isEqualTo(eligible);
        assertThat((long) auditIds(translator.unresolved(r), "true").size()).isEqualTo(unresolved);
        System.out.println("T06 fixture PG: eligible=" + eligible + " unresolved=" + unresolved + " (counts only)");
    }

    @Test
    void theExactMidnightEdgeRowIsExcludedAtTheCutoffAndIncludedOneDayLater() throws Exception {
        // id 200000 is the edge row at exactly midnight UTC, 180 days before the seed day (plan 5.3)
        LocalDateTime edge;
        try (Connection c = pg.getConnection(); PreparedStatement ps = c.prepareStatement(
                "select activity_timestamp from activity_audit where id = 200000"); ResultSet rs = ps.executeQuery()) {
            rs.next();
            edge = rs.getObject(1, LocalDateTime.class);
        }
        assertThat(edge.toLocalTime()).isEqualTo(java.time.LocalTime.MIDNIGHT);
        var translator = new PgPredicateTranslator(new SnapshotIdentifiers(auditShape.definition()));
        EligibilityRule rule = auditRule(new Scope(null, null, null), new Retention(180, Retention.Unit.DAYS));
        // now = edge day + 180 days: the cut-off is exactly the edge row's timestamp
        Instant now = edge.toLocalDate().plusDays(180).atTime(3, 0).toInstant(ZoneOffset.UTC);
        assertThat(auditIds(translator.eligible(at(rule, now)), "id = 200000")).isEmpty();
        assertThat(auditIds(translator.eligible(at(rule, now.plusSeconds(86400))), "id = 200000")).containsExactly(200000L);
        assertThat(auditIds(translator.eligible(at(rule, now.minusSeconds(86400))), "id = 200000")).isEmpty();
    }

    @Test
    void microsecondEdgeRowsKeepTheirPrecisionAtTheBoundary() throws Exception {
        // ids 199988..199994 are 100 days before the seed second, with microseconds (plan 5.3)
        LocalDateTime first;
        try (Connection c = pg.getConnection(); PreparedStatement ps = c.prepareStatement(
                "select min(activity_timestamp) from activity_audit where id between 199988 and 199994");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            first = rs.getObject(1, LocalDateTime.class);
        }
        assertThat(first.getNano() % 1_000_000).as("sub-millisecond part kept").isNotZero();
        var translator = new PgPredicateTranslator(new SnapshotIdentifiers(auditShape.definition()));
        EligibilityRule rule = auditRule(new Scope(null, null, null), new Retention(100, Retention.Unit.DAYS));
        LocalDate day = first.toLocalDate();
        // cut-off = midnight of the rows' own day: all seven are after it; one day on, all seven are before it
        Instant sameDay = day.plusDays(100).atTime(5, 0).toInstant(ZoneOffset.UTC);
        assertThat(auditIds(translator.eligible(at(rule, sameDay)), "id between 199988 and 199994")).isEmpty();
        assertThat(auditIds(translator.eligible(at(rule, sameDay.plusSeconds(86400))), "id between 199988 and 199994"))
                .hasSize(7);
    }

    // ---------- MongoDB: api_audit_log ----------

    private static MongoCollection<Document> logs() {
        return mongo.getDatabase("LTHS-IPD-CLINICAL").getCollection("api_audit_log");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRuleOnCustomerBusinessIdSampledAsIntAndLongIsAcceptedNotRejectedAsMixed() {
        // the catalog definition exactly as the real introspector builds it from the fixture collection
        Map<String, Object> path = ((List<Map<String, Object>>) mongoDefinition.get("paths")).stream()
                .filter(p -> "customerBusinessId".equals(p.get("path"))).findFirst().orElseThrow();
        assertThat((List<String>) path.get("types")).containsExactly("int", "long");

        EligibilityRule rule = EligibilityRule.create(mongoShape, new RuleDefinition(
                new Ownership("customerId", "customerBusinessId", "siteId"), new Scope(null, 11L, null),
                new DateField("timestamp", DateFieldType.INSTANT, null), new Retention(180, Retention.Unit.DAYS),
                ZoneOffset.UTC, null, List.of(Condition.of("customerBusinessId", Operator.IN, 11L, 21L))));

        var field = rule.shape().field("customerBusinessId").orElseThrow();
        assertThat(field.kind()).isEqualTo(FieldKind.INTEGER);
        assertThat(field.hasInt32()).isTrue();
        assertThat(field.hasInt64()).isTrue();
        Document filter = new MongoFilterTranslator().eligible(at(rule, Instant.now()));
        assertThat(logs().countDocuments(filter)).isPositive();
    }

    @Test
    void p_ac_05_mongoBusinessElevenSiteOneElevenCountsAndMissingSiteIdIsUnresolved() {
        EligibilityRule rule = EligibilityRule.create(mongoShape, new RuleDefinition(
                new Ownership("customerId", "customerBusinessId", "siteId"), new Scope(null, 11L, 111L),
                new DateField("timestamp", DateFieldType.INSTANT, null), new Retention(180, Retention.Unit.DAYS),
                ZoneOffset.UTC, null, List.of()));
        Instant now = Instant.now();
        ResolvedRule r = at(rule, now);
        Date cutoff = java.util.Date.from(LocalDate.ofInstant(now, ZoneOffset.UTC).minusDays(180).atStartOfDay()
                .toInstant(ZoneOffset.UTC));
        Function<Document, Long> count = f -> logs().countDocuments(f);

        // hand-written filters, by BSON type, so Int32 and Int64 business ids are counted separately
        Document old = new Document("timestamp", new Document("$lt", cutoff));
        long viaTypes = count.apply(new Document("$and", List.of(old, new Document("customerBusinessId", 11), new Document("siteId", 111))));
        long onlyInt32 = count.apply(new Document("$and", List.of(old, new Document("customerBusinessId", new Document("$type", 16)),
                new Document("customerBusinessId", 11), new Document("siteId", 111))));
        long onlyInt64 = count.apply(new Document("$and", List.of(old, new Document("customerBusinessId", new Document("$type", 18)),
                new Document("customerBusinessId", 11), new Document("siteId", 111))));
        assertThat(onlyInt32).as("fixture has Int32 business ids").isPositive();
        assertThat(onlyInt64).as("fixture has Int64 business ids").isPositive();
        assertThat(onlyInt32 + onlyInt64).isEqualTo(viaTypes);

        Document noSite = new Document("$or", List.of(new Document("siteId", new Document("$exists", false)), new Document("siteId", null)));
        Document noBusiness = new Document("$or", List.of(new Document("customerBusinessId", new Document("$exists", false)),
                new Document("customerBusinessId", null)));
        // business 11 with no site, or no business (1% of the seed) with site 111 or no site
        long missingSite = count.apply(new Document("$and", List.of(old, new Document("customerBusinessId", 11), noSite)))
                + count.apply(new Document("$and", List.of(old, noBusiness,
                        new Document("$or", List.of(new Document("siteId", 111), noSite)))));
        assertThat(missingSite).isPositive();

        var translator = new MongoFilterTranslator();
        assertThat(count.apply(translator.eligible(r))).isEqualTo(viaTypes);
        assertThat(count.apply(translator.unresolved(r))).isEqualTo(missingSite);
        System.out.println("T06 fixture Mongo: eligible=" + viaTypes + " (int32=" + onlyInt32 + ", int64=" + onlyInt64
                + ") unresolved=" + missingSite + " (counts only)");
    }
}

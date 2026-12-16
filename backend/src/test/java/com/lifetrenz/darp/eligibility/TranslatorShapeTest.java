package com.lifetrenz.darp.eligibility;

import static com.lifetrenz.darp.eligibility.BoundaryTest.OWN;
import static com.lifetrenz.darp.eligibility.BoundaryTest.UTC;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lifetrenz.darp.catalog.SnapshotIdentifiers;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.junit.jupiter.api.Test;

/** What the translators emit, on worked examples (no database). */
class TranslatorShapeTest {

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-06-18T10:00:00Z"), UTC);
    static final ObjectShape PG = ObjectShape.fromSnapshot(BoundaryTest.pgSnapshot());

    static ResolvedRule resolved(Scope scope, List<Condition> conditions) {
        return EligibilityRule.create(PG, new RuleDefinition(OWN, scope, new DateField("tstz", DateFieldType.INSTANT, null),
                new Retention(180, Retention.Unit.DAYS), UTC, null, conditions)).resolve(new CutoffCalculator(CLOCK));
    }

    @Test
    void sqlHasQuotedSnapshotIdentifiersAndOnlyPlaceholdersForValues() {
        var t = new PgPredicateTranslator(new SnapshotIdentifiers(BoundaryTest.pgSnapshot()));
        SqlPredicate p = t.eligible(resolved(new Scope(null, 11L, 111L),
                List.of(Condition.of("s", Operator.NOT_IN, "a'; DROP TABLE t;--", "b"), Condition.of("n", Operator.IS_NULL))));
        assertThat(p.sql()).isEqualTo("\"tstz\" < ? AND isfinite(\"tstz\") AND \"s\" NOT IN (?, ?) AND \"n\" IS NULL AND \"biz\" = ? AND \"site\" = ?");
        assertThat(p.params()).containsExactly(OffsetDateTime.parse("2025-12-20T00:00:00Z"), "a'; DROP TABLE t;--", "b", 11L, 111L);
        assertThat(p.sql()).doesNotContain("DROP").doesNotContain("11");
    }

    @Test
    void unresolvedSqlAcceptsNullOwnersAndRequiresAtLeastOne() {
        var t = new PgPredicateTranslator(new SnapshotIdentifiers(BoundaryTest.pgSnapshot()));
        SqlPredicate p = t.unresolved(resolved(new Scope(null, 11L, 111L), List.of()));
        assertThat(p.sql()).isEqualTo("\"tstz\" < ? AND isfinite(\"tstz\") AND (\"biz\" IS NULL OR \"biz\" = ?) AND (\"site\" IS NULL OR \"site\" = ?)"
                + " AND (\"biz\" IS NULL OR \"site\" IS NULL)");
        assertThat(t.unresolved(resolved(new Scope(null, null, null), List.of())).sql()).isEqualTo("FALSE");
    }

    @Test
    void aColumnNotInTheSnapshotCannotBecomeAnIdentifier() {
        var rule = resolved(new Scope(null, 11L, null), List.of());
        var other = new SnapshotIdentifiers(Map.of("kind", "POSTGRESQL", "schema", "public", "name", "x",
                "primaryKey", List.of("id"), "columns", List.of(BoundaryTest.col("id", "bigint", "int8"))));
        assertThatThrownBy(() -> new PgPredicateTranslator(other).eligible(rule)).isInstanceOf(IllegalArgumentException.class);
        var def = new RuleDefinition(OWN, null, new DateField("tstz\" ; --", DateFieldType.INSTANT, null),
                new Retention(1, Retention.Unit.DAYS), UTC, null, null);
        assertThatThrownBy(() -> EligibilityRule.create(PG, def)).isInstanceOf(InvalidRuleException.class);
    }

    @Test
    void aTranslatorCannotBeUsedWithAnotherTablesIdentifiers() {
        var rule = resolved(new Scope(null, 11L, null), List.of());
        // same column names, another table; and the same table name with another column set
        for (Map<String, Object> other : List.of(withName("other_table", BoundaryTest.pgSnapshot().get("columns")),
                withName("t", List.of(BoundaryTest.col("id", "bigint", "int8"), BoundaryTest.col("tstz", "timestamptz", "timestamptz"),
                        BoundaryTest.col("biz", "bigint", "int8"))))) {
            var translator = new PgPredicateTranslator(new SnapshotIdentifiers(other));
            assertThatThrownBy(() -> translator.eligible(rule)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("another");
            assertThatThrownBy(() -> translator.unresolved(rule)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    private static Map<String, Object> withName(String name, Object columns) {
        return Map.of("kind", "POSTGRESQL", "schema", "public", "name", name, "primaryKey", List.of("id"), "columns", columns);
    }

    @Test
    void mongoMatchesInt32AndInt64ForAnIntegerOwner() {
        ObjectShape m = ObjectShape.fromSnapshot(RuleValidationTest.mongoSnapshot());
        var rule = EligibilityRule.create(m, new RuleDefinition(new Ownership(null, "customerBusinessId", "siteId"),
                new Scope(null, 11L, 111L), new DateField("timestamp", DateFieldType.INSTANT, null),
                new Retention(180, Retention.Unit.DAYS), UTC, null, List.of())).resolve(new CutoffCalculator(CLOCK));
        Document f = new MongoFilterTranslator().eligible(rule);
        List<Document> parts = f.getList("$and", Document.class);
        List<Object> business = in(parts, "customerBusinessId");
        assertThat(business).containsExactly(11, 11L);
        assertThat(business.get(0)).isInstanceOf(Integer.class);
        assertThat(business.get(1)).isInstanceOf(Long.class);
        // siteId was only ever seen as Int32 in the snapshot
        assertThat(in(parts, "siteId")).containsExactly(111);
    }

    private static List<Object> in(List<Document> parts, String field) {
        return parts.stream().map(p -> p.get(field)).filter(v -> v instanceof Document d && d.containsKey("$in"))
                .map(v -> ((Document) v).getList("$in", Object.class)).findFirst().orElseThrow();
    }

    @Test
    void textMatchesTheTranslatorsInputs() {
        assertThat(PredicateText.render(resolved(new Scope(1L, 11L, 111L), List.of())))
                .isEqualTo("tstz < 2025-12-20T00:00 Z AND cust = 1 AND biz = 11 AND site = 111");
    }
}

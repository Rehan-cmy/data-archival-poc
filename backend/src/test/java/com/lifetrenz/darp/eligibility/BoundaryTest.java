package com.lifetrenz.darp.eligibility;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Worked examples at the seam {@link RecordPredicate}; the expected values are written out by hand. */
class BoundaryTest {

    static final ZoneId UTC = ZoneOffset.UTC;

    /** A PostgreSQL snapshot definition in the shape PgSchemaIntrospector stores. */
    static Map<String, Object> pgSnapshot() {
        return Map.of("kind", "POSTGRESQL", "schema", "public", "name", "t",
                "primaryKey", List.of("id"),
                "columns", List.of(col("id", "bigint", "int8"), col("ts", "timestamp without time zone", "timestamp"),
                        col("tstz", "timestamp with time zone", "timestamptz"), col("d", "date", "date"),
                        col("cust", "bigint", "int8"), col("biz", "bigint", "int8"), col("site", "bigint", "int8"),
                        col("s", "text", "text"), col("b", "boolean", "bool"), col("n", "bigint", "int8"),
                        col("amt", "numeric", "numeric")));
    }

    static Map<String, Object> col(String name, String type, String udt) {
        return Map.of("name", name, "type", type, "udt", udt, "nullable", true);
    }

    static final Ownership OWN = new Ownership("cust", "biz", "site");

    static EligibilityRule rule(Retention retention, ZoneId zone, DateField dateField, Scope scope, Instant lowerBound,
                                List<Condition> conditions) {
        return EligibilityRule.create(ObjectShape.fromSnapshot(pgSnapshot()),
                new RuleDefinition(OWN, scope, dateField, retention, zone, lowerBound, conditions));
    }

    @Test
    void aRowExactlyAtTheCutoffIsExcluded() {
        // now = 2026-06-18T10:00Z, 180 days back = 2025-12-20, cut-off = 2025-12-20T00:00Z
        Clock clock = Clock.fixed(Instant.parse("2026-06-18T10:00:00Z"), UTC);
        EligibilityRule rule = rule(new Retention(180, Retention.Unit.DAYS), UTC,
                new DateField("tstz", DateFieldType.INSTANT, null), new Scope(null, null, null), null, List.of());
        RecordPredicate p = RecordPredicate.of(rule.resolve(new CutoffCalculator(clock)));

        assertThat(p.classify(Map.of("tstz", Instant.parse("2025-12-20T00:00:00Z")))).isEqualTo(Verdict.NOT_ELIGIBLE);
        assertThat(p.classify(Map.of("tstz", Instant.parse("2025-12-19T23:59:59.999Z")))).isEqualTo(Verdict.ELIGIBLE);
        assertThat(LocalDate.of(2025, 12, 20)).isEqualTo(LocalDate.parse("2026-06-18").minusDays(180));
    }
}

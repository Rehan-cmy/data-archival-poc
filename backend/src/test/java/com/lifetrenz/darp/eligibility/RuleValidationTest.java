package com.lifetrenz.darp.eligibility;

import static com.lifetrenz.darp.eligibility.BoundaryTest.OWN;
import static com.lifetrenz.darp.eligibility.BoundaryTest.UTC;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Type validation against the snapshot: one error listing every problem, never a value. */
class RuleValidationTest {

    static final ObjectShape PG = ObjectShape.fromSnapshot(BoundaryTest.pgSnapshot());

    static Map<String, Object> mongoSnapshot() {
        return Map.of("kind", "MONGODB", "database", "d", "name", "c", "paths", List.of(
                Map.of("path", "_id", "types", List.of("objectId")),
                Map.of("path", "timestamp", "types", List.of("date")),
                Map.of("path", "customerBusinessId", "types", List.of("int", "long")),
                Map.of("path", "siteId", "types", List.of("int", "null")),
                Map.of("path", "module", "types", List.of("string")),
                Map.of("path", "mixed", "types", List.of("string", "int")),
                Map.of("path", "meta.ip", "types", List.of("string")),
                Map.of("path", "tags[]", "types", List.of("string"))));
    }

    @Test
    void everyProblemIsListedInOneError() {
        var def = new RuleDefinition(new Ownership("cust", null, "nope"), new Scope(1L, 11L, 111L),
                new DateField("s", DateFieldType.INSTANT, UTC), new Retention(0, Retention.Unit.DAYS), null,
                Instant.parse("2025-01-01T00:00:00.0000005Z"),
                List.of(Condition.of("missing", Operator.EQ, 1), Condition.of("s", Operator.LT, "x"),
                        Condition.of("n", Operator.IN), Condition.of("b", Operator.EQ, "true"),
                        Condition.of("n", Operator.IS_NULL, 1), Condition.of("s", Operator.EQ, "a", "b")));
        assertThatThrownBy(() -> EligibilityRule.create(PG, def)).isInstanceOf(InvalidRuleException.class)
                .satisfies(e -> {
                    List<String> problems = ((InvalidRuleException) e).problems();
                    assertThat(problems.size()).isGreaterThanOrEqualTo(10);
                    assertThat(String.join("|", problems)).contains("retention", "cut-off zone", "millisecond",
                            "date field 's'", "business is constrained", "'nope'",
                            "'missing'", "numbers and dates only", "at least one value", "takes no value", "exactly one value");
                });
    }

    @Test
    void anEmptyInOrNotInListIsRejectedAtConstruction() {
        for (Operator op : List.of(Operator.IN, Operator.NOT_IN)) {
            var def = new RuleDefinition(OWN, null, new DateField("tstz", DateFieldType.INSTANT, null),
                    new Retention(1, Retention.Unit.DAYS), UTC, null, List.of(Condition.of("n", op)));
            assertThatThrownBy(() -> EligibilityRule.create(PG, def)).as(op.name())
                    .isInstanceOf(InvalidRuleException.class).hasMessageContaining("needs at least one value");
        }
    }

    @Test
    void aNullConditionIsOneOfTheListedProblemsNotANullPointerException() {
        var def = new RuleDefinition(OWN, null, new DateField("tstz", DateFieldType.INSTANT, null),
                new Retention(0, Retention.Unit.DAYS), UTC, null,
                java.util.Arrays.asList(null, Condition.of("missing", Operator.EQ, 1)));
        assertThatThrownBy(() -> EligibilityRule.create(PG, def)).isInstanceOf(InvalidRuleException.class)
                .hasMessageContaining("a condition needs a field and an operator")
                .hasMessageContaining("retention").hasMessageContaining("'missing'");
    }

    @Test
    void errorsNameFieldsAndTypesButNeverValues() {
        var def = new RuleDefinition(OWN, new Scope(null, 987654321L, null), new DateField("tstz", DateFieldType.INSTANT, null),
                new Retention(1, Retention.Unit.DAYS), UTC, null, List.of(Condition.of("s", Operator.EQ, 424242)));
        assertThatThrownBy(() -> EligibilityRule.create(PG, def)).hasMessageContaining("'s'")
                .hasMessageNotContaining("424242").hasMessageNotContaining("987654321");
    }

    @Test
    void aZoneLessTimestampNeedsItsStoredZoneAndOthersMustNotHaveOne() {
        var ts = new RuleDefinition(OWN, null, new DateField("ts", DateFieldType.TIMESTAMP, null), new Retention(1, Retention.Unit.DAYS), UTC, null, null);
        assertThatThrownBy(() -> EligibilityRule.create(PG, ts)).hasMessageContaining("stored zone must be given");
        var tz = new RuleDefinition(OWN, null, new DateField("tstz", DateFieldType.INSTANT, UTC), new Retention(1, Retention.Unit.DAYS), UTC, null, null);
        assertThatThrownBy(() -> EligibilityRule.create(PG, tz)).hasMessageContaining("no stored zone applies");
    }

    @Test
    void mongoShapeComesFromTheSnapshotsBsonTypes() {
        ObjectShape m = ObjectShape.fromSnapshot(mongoSnapshot());
        assertThat(m.field("customerBusinessId")).hasValueSatisfying(f -> {
            assertThat(f.kind()).isEqualTo(FieldKind.INTEGER);
            assertThat(f.hasInt32()).isTrue();
            assertThat(f.hasInt64()).isTrue();
        });
        assertThat(m.field("siteId").orElseThrow().hasInt64()).isFalse();
        assertThat(m.field("timestamp").orElseThrow().kind()).isEqualTo(FieldKind.INSTANT);
        assertThat(m.field("mixed").orElseThrow().kind()).isEqualTo(FieldKind.UNSUPPORTED);
        assertThat(m.field("_id").orElseThrow().kind()).isEqualTo(FieldKind.UNSUPPORTED);
        assertThat(m.field("meta.ip")).isEmpty();
        assertThat(m.field("tags[]")).isEmpty();
        var def = new RuleDefinition(new Ownership(null, "module", null), new Scope(null, 11L, null),
                new DateField("timestamp", DateFieldType.INSTANT, null), new Retention(1, Retention.Unit.DAYS), UTC, null,
                List.of(Condition.of("mixed", Operator.EQ, "x")));
        assertThatThrownBy(() -> EligibilityRule.create(m, def)).hasMessageContaining("must be an integer field")
                .hasMessageContaining("'mixed'");
    }
}

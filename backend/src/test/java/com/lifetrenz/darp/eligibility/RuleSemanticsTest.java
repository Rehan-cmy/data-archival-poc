package com.lifetrenz.darp.eligibility;

import static com.lifetrenz.darp.eligibility.BoundaryTest.OWN;
import static com.lifetrenz.darp.eligibility.BoundaryTest.UTC;
import static com.lifetrenz.darp.eligibility.BoundaryTest.rule;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The in-memory reference on worked examples: window, owner fields, unresolved, conditions. */
class RuleSemanticsTest {

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-06-18T10:00:00Z"), UTC);
    static final Retention DAYS_180 = new Retention(180, Retention.Unit.DAYS); // cut-off 2025-12-20T00:00Z
    static final DateField TSTZ = new DateField("tstz", DateFieldType.INSTANT, null);

    static RecordPredicate predicate(Scope scope, Instant lowerBound, List<Condition> conditions) {
        return RecordPredicate.of(rule(DAYS_180, UTC, TSTZ, scope, lowerBound, conditions).resolve(new CutoffCalculator(CLOCK)));
    }

    static Map<String, Object> rec(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static final Instant OLD = Instant.parse("2025-01-01T00:00:00Z");

    @Test
    void theLowerBoundIsIncluded() {
        var p = predicate(new Scope(null, null, null), Instant.parse("2025-01-01T00:00:00Z"), List.of());
        assertThat(p.classify(rec("tstz", OLD))).isEqualTo(Verdict.ELIGIBLE);
        assertThat(p.classify(rec("tstz", OLD.minusMillis(1)))).isEqualTo(Verdict.NOT_ELIGIBLE);
    }

    @Test
    void aMissingConstrainedOwnerFieldIsUnresolvedNotIneligible() {
        var p = predicate(new Scope(null, 11L, 111L), null, List.of());
        assertThat(p.classify(rec("tstz", OLD, "biz", 11L, "site", 111L))).isEqualTo(Verdict.ELIGIBLE);
        assertThat(p.classify(rec("tstz", OLD, "biz", 11L))).isEqualTo(Verdict.UNRESOLVED);
        assertThat(p.classify(rec("tstz", OLD, "biz", 11L, "site", null))).isEqualTo(Verdict.UNRESOLVED);
        // a definite mismatch wins over a missing field
        assertThat(p.classify(rec("tstz", OLD, "biz", 21L))).isEqualTo(Verdict.NOT_ELIGIBLE);
        assertThat(p.classify(rec("tstz", OLD, "biz", 11L, "site", 112L))).isEqualTo(Verdict.NOT_ELIGIBLE);
        // too young stays ineligible even when the owner is missing
        assertThat(p.classify(rec("tstz", Instant.parse("2026-01-01T00:00:00Z"), "biz", 11L))).isEqualTo(Verdict.NOT_ELIGIBLE);
        // a null scope value means not constrained: customer is never looked at
        assertThat(p.classify(rec("tstz", OLD, "biz", 11L, "site", 111L, "cust", 999L))).isEqualTo(Verdict.ELIGIBLE);
    }

    @Test
    void int32Int64AndNumericStringsAreHandledAsNumbersOnly() {
        var p = predicate(new Scope(null, 11L, null), null, List.of());
        assertThat(p.classify(rec("tstz", OLD, "biz", 11))).isEqualTo(Verdict.ELIGIBLE);
        assertThat(p.classify(rec("tstz", OLD, "biz", 11L))).isEqualTo(Verdict.ELIGIBLE);
        assertThat(p.classify(rec("tstz", OLD, "biz", "11"))).isEqualTo(Verdict.NOT_ELIGIBLE);
    }

    @Test
    void neNotInAndComparisonsNeverMatchMissing() {
        for (Condition c : List.of(Condition.of("n", Operator.NE, 5L), Condition.of("n", Operator.NOT_IN, 5L, 6L),
                Condition.of("n", Operator.LT, 5L), Condition.of("n", Operator.GE, 5L), Condition.of("n", Operator.EQ, 5L),
                Condition.of("n", Operator.IN, 5L))) {
            var p = predicate(new Scope(null, null, null), null, List.of(c));
            assertThat(p.isEligible(rec("tstz", OLD))).as(c.operator().name()).isFalse();
            assertThat(p.isEligible(rec("tstz", OLD, "n", null))).as(c.operator().name()).isFalse();
        }
        var isNull = predicate(new Scope(null, null, null), null, List.of(Condition.of("n", Operator.IS_NULL)));
        assertThat(isNull.isEligible(rec("tstz", OLD))).isTrue();
        assertThat(isNull.isEligible(rec("tstz", OLD, "n", 1L))).isFalse();
        var notNull = predicate(new Scope(null, null, null), null, List.of(Condition.of("n", Operator.IS_NOT_NULL)));
        assertThat(notNull.isEligible(rec("tstz", OLD, "n", 1L))).isTrue();
        assertThat(notNull.isEligible(rec("tstz", OLD))).isFalse();
    }

    @Test
    void conditionsOnPresentValues() {
        var p = predicate(new Scope(null, null, null), null, List.of(Condition.of("s", Operator.NOT_IN, "A", "B"),
                Condition.of("n", Operator.GT, 5)));
        assertThat(p.isEligible(rec("tstz", OLD, "s", "C", "n", 6L))).isTrue();
        assertThat(p.isEligible(rec("tstz", OLD, "s", "A", "n", 6L))).isFalse();
        assertThat(p.isEligible(rec("tstz", OLD, "s", "C", "n", 5L))).isFalse();
        assertThat(p.isEligible(rec("tstz", OLD, "s", "", "n", 6L))).as("empty string is a value, not null").isTrue();
    }

    @Test
    void aDateOnlyFieldIsComparedAsACalendarDateNeverShifted() {
        // cut-off date in Asia/Dubai: 2026-06-18 minus 180 days = 2025-12-20
        var date = EligibilityRule.create(com.lifetrenz.darp.eligibility.ObjectShape.fromSnapshot(BoundaryTest.pgSnapshot()),
                new RuleDefinition(OWN, new Scope(null, null, null), new DateField("d", DateFieldType.DATE, null), DAYS_180,
                        ZoneId.of("Asia/Dubai"), null, List.of()));
        var p = RecordPredicate.of(date.resolve(new CutoffCalculator(CLOCK)));
        assertThat(p.isEligible(rec("d", LocalDate.parse("2025-12-19")))).isTrue();
        assertThat(p.isEligible(rec("d", LocalDate.parse("2025-12-20")))).isFalse();
    }

    @Test
    void aZoneLessTimestampIsReadInItsStoredZone() {
        // cut-off = 2025-12-20T00:00 in Asia/Dubai = 2025-12-19T20:00Z. Stored as UTC the cut-off reads 2025-12-19T20:00.
        var ts = EligibilityRule.create(com.lifetrenz.darp.eligibility.ObjectShape.fromSnapshot(BoundaryTest.pgSnapshot()),
                new RuleDefinition(OWN, new Scope(null, null, null), new DateField("ts", DateFieldType.TIMESTAMP, UTC),
                        DAYS_180, ZoneId.of("Asia/Dubai"), null, List.of()));
        var p = RecordPredicate.of(ts.resolve(new CutoffCalculator(CLOCK)));
        assertThat(p.isEligible(rec("ts", LocalDateTime.parse("2025-12-19T19:59:59.999999")))).isTrue();
        assertThat(p.isEligible(rec("ts", LocalDateTime.parse("2025-12-19T20:00:00")))).isFalse();
    }

    /**
     * America/New_York repeats 01:00-02:00 on 2026-11-01 (05:00Z-07:00Z). A stored local time in that hour has two
     * readings; a record is eligible only if BOTH are inside the window.
     */
    @Test
    void aStoredTimeInTheRepeatedHourIsEligibleOnlyIfBothReadingsAre() {
        // cut-off 2026-11-01T00:00-05:30 = 05:30Z = 01:30 local, first pass
        var first = repeatedHour("-05:30", null);
        assertThat(first.isEligible(rec("ts", LocalDateTime.parse("2026-11-01T00:59:59.999")))).isTrue();
        assertThat(first.isEligible(rec("ts", LocalDateTime.parse("2026-11-01T01:00:00")))).isFalse();
        assertThat(first.isEligible(rec("ts", LocalDateTime.parse("2026-11-01T01:15:00")))).isFalse();
        // cut-off 06:30Z = 01:30 local, second pass: 01:15 is before it in both readings
        var second = repeatedHour("-06:30", null);
        assertThat(second.isEligible(rec("ts", LocalDateTime.parse("2026-11-01T01:15:00")))).isTrue();
        assertThat(second.isEligible(rec("ts", LocalDateTime.parse("2026-11-01T01:30:00")))).isFalse();
        // lower bound 06:30Z (second pass): 01:45 could be 05:45Z, before the bound
        var lowerSecond = repeatedHour("Z", Instant.parse("2026-11-01T06:30:00Z"));
        assertThat(lowerSecond.isEligible(rec("ts", LocalDateTime.parse("2026-11-01T01:45:00")))).isFalse();
        assertThat(lowerSecond.isEligible(rec("ts", LocalDateTime.parse("2026-11-01T02:00:00")))).isTrue();
        // lower bound 05:30Z (first pass): both readings of 01:45 are after it
        var lowerFirst = repeatedHour("Z", Instant.parse("2026-11-01T05:30:00Z"));
        assertThat(lowerFirst.isEligible(rec("ts", LocalDateTime.parse("2026-11-01T01:45:00")))).isTrue();
        assertThat(lowerFirst.isEligible(rec("ts", LocalDateTime.parse("2026-11-01T01:29:00")))).isFalse();
    }

    /** now = 2026-11-02T12:00Z (or 2026-11-10 with a lower bound), one day of retention. */
    private static RecordPredicate repeatedHour(String cutoffOffset, Instant lowerBound) {
        var rule = EligibilityRule.create(ObjectShape.fromSnapshot(BoundaryTest.pgSnapshot()), new RuleDefinition(OWN,
                null, new DateField("ts", DateFieldType.TIMESTAMP, ZoneId.of("America/New_York")),
                new Retention(1, Retention.Unit.DAYS), ZoneId.of(cutoffOffset), lowerBound, List.of()));
        Instant now = Instant.parse(lowerBound == null ? "2026-11-02T12:00:00Z" : "2026-11-10T12:00:00Z");
        return RecordPredicate.of(rule.resolve(new CutoffCalculator(Clock.fixed(now, UTC))));
    }

    @Test
    void predicateTextIsDeterministicAndHoldsRuleValuesOnly() {
        var rule = rule(DAYS_180, ZoneId.of("Asia/Kolkata"), TSTZ, new Scope(null, 11L, null), null,
                List.of(Condition.of("s", Operator.IN, "b", "a"), Condition.of("n", Operator.IS_NOT_NULL)));
        var reordered = rule(DAYS_180, ZoneId.of("Asia/Kolkata"), TSTZ, new Scope(null, 11L, null), null,
                List.of(Condition.of("n", Operator.IS_NOT_NULL), Condition.of("s", Operator.IN, "a", "b")));
        String text = PredicateText.render(rule.resolve(new CutoffCalculator(CLOCK)));
        assertThat(text).isEqualTo("tstz < 2025-12-20T00:00 Asia/Kolkata AND biz = 11 AND n IS NOT NULL AND s IN ('a', 'b')");
        assertThat(PredicateText.render(reordered.resolve(new CutoffCalculator(CLOCK)))).isEqualTo(text);
    }
}

package com.lifetrenz.darp.eligibility;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** Worked examples for the cut-off arithmetic, written out by hand. */
class CutoffCalculatorTest {

    private static CutoffCalculator at(String instant) {
        return new CutoffCalculator(Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    @Test
    void thirtyFirstOfMarchMinusOneMonthIsTheLastDayOfFebruary() {
        ZoneId utc = ZoneOffset.UTC;
        assertThat(at("2026-03-31T10:00:00Z").cutoff(new Retention(1, Retention.Unit.MONTHS), utc).toLocalDate())
                .hasToString("2026-02-28");
        assertThat(at("2024-03-31T10:00:00Z").cutoff(new Retention(1, Retention.Unit.MONTHS), utc).toLocalDate())
                .hasToString("2024-02-29");
        assertThat(at("2024-02-29T10:00:00Z").cutoff(new Retention(1, Retention.Unit.YEARS), utc).toLocalDate())
                .hasToString("2023-02-28");
    }

    @Test
    void theCutoffIsTheStartOfTheLocalDayInTheRulesZoneNotTheMachinesZone() {
        // 2026-06-18T20:00Z is already 2026-06-19 01:30 in Kolkata (+05:30): today there is the 19th.
        var cutoff = at("2026-06-18T20:00:00Z").cutoff(new Retention(10, Retention.Unit.DAYS), ZoneId.of("Asia/Kolkata"));
        assertThat(cutoff.toLocalDate()).hasToString("2026-06-09");
        assertThat(cutoff.toInstant()).isEqualTo(Instant.parse("2026-06-08T18:30:00Z"));
    }

    @Test
    void daysAreCalendarDaysAcrossDstNotTwentyFourHourBlocks() {
        // Europe/London springs forward on 2026-03-29 (23-hour day). 2 days before 2026-03-30 is 2026-03-28 00:00 GMT.
        var london = at("2026-03-30T12:00:00Z").cutoff(new Retention(2, Retention.Unit.DAYS), ZoneId.of("Europe/London"));
        assertThat(london.toInstant()).isEqualTo(Instant.parse("2026-03-28T00:00:00Z"));
        // A start of day after the change: 2026-03-30 00:00 BST (+01:00) = 2026-03-29T23:00Z.
        var after = at("2026-03-31T12:00:00Z").cutoff(new Retention(1, Retention.Unit.DAYS), ZoneId.of("Europe/London"));
        assertThat(after.toInstant()).isEqualTo(Instant.parse("2026-03-29T23:00:00Z"));
        // The change day itself starts at 00:00 GMT.
        var changeDay = at("2026-03-30T12:00:00Z").cutoff(new Retention(1, Retention.Unit.DAYS), ZoneId.of("Europe/London"));
        assertThat(changeDay.toInstant()).isEqualTo(Instant.parse("2026-03-29T00:00:00Z"));
        // America/New_York falls back on 2026-11-01 (25-hour day): midnight there is 04:00Z before, 05:00Z after.
        var ny = at("2026-11-02T12:00:00Z").cutoff(new Retention(1, Retention.Unit.DAYS), ZoneId.of("America/New_York"));
        assertThat(ny.toInstant()).isEqualTo(Instant.parse("2026-11-01T04:00:00Z"));
        var ny2 = at("2026-11-02T12:00:00Z").cutoff(new Retention(2, Retention.Unit.DAYS), ZoneId.of("America/New_York"));
        assertThat(ny2.toInstant()).isEqualTo(Instant.parse("2026-10-31T04:00:00Z"));
    }

    @Test
    void aZoneWithoutDstKeepsAFixedOffset() {
        var dubai = at("2026-06-18T10:00:00Z").cutoff(new Retention(180, Retention.Unit.DAYS), ZoneId.of("Asia/Dubai"));
        assertThat(dubai.toInstant()).isEqualTo(Instant.parse("2025-12-19T20:00:00Z"));
    }
}

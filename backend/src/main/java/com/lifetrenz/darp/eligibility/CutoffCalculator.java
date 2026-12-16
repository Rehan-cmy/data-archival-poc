package com.lifetrenz.darp.eligibility;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * The cut-off: today's date in the rule's zone, minus the retention in calendar days / months / years
 * (a month step clamps to the last day of a shorter month), at the start of that local day.
 * "Now" always comes from the injected clock; the machine's zone is never used.
 */
public final class CutoffCalculator {
    private final Clock clock;

    public CutoffCalculator(Clock clock) {
        this.clock = clock;
    }

    public ZonedDateTime cutoff(Retention retention, ZoneId zone) {
        LocalDate today = LocalDate.now(clock.withZone(zone));
        LocalDate date = switch (retention.unit()) {
            case DAYS -> today.minusDays(retention.amount());
            case MONTHS -> today.minusMonths(retention.amount());
            case YEARS -> today.minusYears(retention.amount());
        };
        return startOfDay(date, zone);
    }

    /** The first instant of a local date in a zone (a DST gap at midnight starts at the first valid time). */
    public static ZonedDateTime startOfDay(LocalDate date, ZoneId zone) {
        return date.atStartOfDay(zone);
    }
}

package com.lifetrenz.darp.eligibility;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;

/**
 * A rule with its cut-off fixed. The bounds are expressed in the date field's own type, so all three
 * evaluators compare like with like: a record is in the window when {@code lower <= value < upper}.
 * <ul>
 *   <li>DATE: LocalDate; upper is the cut-off's local date, lower is the lower bound's date in the cut-off zone.</li>
 *   <li>TIMESTAMP (zone-less): LocalDateTime in the stored zone: the instants rewritten as local times there.</li>
 *   <li>INSTANT: Instant.</li>
 * </ul>
 * <p>
 * Repeated DST hour (TIMESTAMP only): when the clocks of the stored zone fall back, a stored local time in the
 * repeated hour has two readings and the column does not say which was meant. Such a record is in the window only
 * if BOTH readings are. So a cut-off in the first pass moves back to the start of the repeated hour, and a lower
 * bound in the second pass moves forward to its end. This affects the window bounds only; conditions on a
 * timestamp field compare local times, with no zone involved.
 */
public final class ResolvedRule {
    private final EligibilityRule rule;
    private final ZonedDateTime cutoff;

    ResolvedRule(EligibilityRule rule, ZonedDateTime cutoff) {
        this.rule = rule;
        this.cutoff = cutoff;
    }

    public EligibilityRule rule() {
        return rule;
    }

    public ZonedDateTime cutoff() {
        return cutoff;
    }

    /** Exclusive upper bound (the cut-off). */
    public Object upper() {
        return convert(cutoff.toInstant(), true);
    }

    /** Inclusive lower bound, or null. */
    public Object lower() {
        var lb = rule.definition().windowLowerBound();
        return lb == null ? null : convert(lb, false);
    }

    private Object convert(java.time.Instant instant, boolean upperBound) {
        DateField f = rule.definition().dateField();
        return switch (f.type()) {
            case INSTANT -> instant;
            case TIMESTAMP -> localBound(instant, f.storedZone(), upperBound);
            case DATE -> LocalDate.ofInstant(instant, rule.definition().cutoffZone());
        };
    }

    /** The bound as a local time of the stored zone, choosing the side that makes fewer records eligible. */
    private static LocalDateTime localBound(java.time.Instant instant, java.time.ZoneId zone, boolean upperBound) {
        LocalDateTime local = LocalDateTime.ofInstant(instant, zone);
        var overlap = zone.getRules().getTransition(local);
        if (overlap != null && overlap.isOverlap()) {
            boolean firstPass = instant.isBefore(overlap.getInstant());
            if (upperBound && firstPass) {
                return overlap.getDateTimeAfter(); // the first local time of the repeated hour
            }
            if (!upperBound && !firstPass) {
                return overlap.getDateTimeBefore(); // the first local time after the repeated hour
            }
        }
        return local;
    }
}

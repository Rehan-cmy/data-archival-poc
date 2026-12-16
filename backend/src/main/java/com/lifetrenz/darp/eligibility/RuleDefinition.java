package com.lifetrenz.darp.eligibility;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

/**
 * The raw parts of a rule. {@code windowLowerBound} (nullable, millisecond precision) is an absolute instant;
 * a record before it is not eligible. Use {@link CutoffCalculator#startOfDay} for "a date" in a zone.
 */
public record RuleDefinition(Ownership ownership, Scope scope, DateField dateField, Retention retention,
                             ZoneId cutoffZone, Instant windowLowerBound, List<Condition> conditions) {
}

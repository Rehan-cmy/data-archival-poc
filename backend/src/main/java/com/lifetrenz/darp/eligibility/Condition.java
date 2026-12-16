package com.lifetrenz.darp.eligibility;

import java.util.List;

/**
 * One extra condition on a field. NE, NOT_IN and the comparisons never match a null or missing value.
 * Values: Integer/Long (INTEGER), BigDecimal/Integer/Long (DECIMAL), String, Boolean, LocalDate, LocalDateTime
 * (TIMESTAMP) or Instant (INSTANT).
 */
public record Condition(String field, Operator operator, List<Object> values) {
    public Condition {
        values = values == null ? List.of() : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(values));
    }

    public static Condition of(String field, Operator operator, Object... values) {
        return new Condition(field, operator, java.util.Arrays.asList(values));
    }
}

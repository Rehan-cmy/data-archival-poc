package com.lifetrenz.darp.eligibility;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A deterministic, readable statement of a rule, e.g.
 * {@code activity_timestamp < 2026-06-18T00:00 Asia/Kolkata AND business_id = 11}.
 * The date test comes first, then the lower bound, the owner fields (customer, business, site), then the
 * conditions sorted as text. It holds rule values only, never record values.
 */
public final class PredicateText {
    private PredicateText() {
    }

    public static String render(ResolvedRule r) {
        RuleDefinition d = r.rule().definition();
        List<String> parts = new ArrayList<>();
        String date = d.dateField().name();
        parts.add(date + " < " + r.cutoff().toLocalDateTime() + " " + d.cutoffZone().getId());
        if (d.windowLowerBound() != null) {
            parts.add(date + " >= " + d.windowLowerBound());
        }
        for (var s : RecordPredicate.of(r).scopes()) {
            parts.add(s.field() + " = " + s.value());
        }
        List<String> conditions = new ArrayList<>();
        for (Condition c : d.conditions()) {
            conditions.add(condition(c));
        }
        Collections.sort(conditions);
        parts.addAll(conditions);
        return String.join(" AND ", parts);
    }

    private static String condition(Condition c) {
        return switch (c.operator()) {
            case IS_NULL -> c.field() + " IS NULL";
            case IS_NOT_NULL -> c.field() + " IS NOT NULL";
            case IN, NOT_IN -> {
                List<String> values = new ArrayList<>(c.values().stream().map(PredicateText::value).toList());
                Collections.sort(values);
                yield c.field() + (c.operator() == Operator.IN ? " IN (" : " NOT IN (") + String.join(", ", values) + ")";
            }
            default -> c.field() + " " + symbol(c.operator()) + " " + value(c.values().get(0));
        };
    }

    private static String symbol(Operator o) {
        return switch (o) {
            case EQ -> "=";
            case NE -> "<>";
            case LT -> "<";
            case LE -> "<=";
            case GT -> ">";
            case GE -> ">=";
            default -> throw new IllegalArgumentException();
        };
    }

    private static String value(Object v) {
        if (v instanceof String s) {
            return "'" + s.replace("'", "''") + "'";
        }
        if (v instanceof Instant i) {
            return i.toString();
        }
        return String.valueOf(v);
    }
}

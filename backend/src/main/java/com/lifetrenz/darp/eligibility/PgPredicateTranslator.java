package com.lifetrenz.darp.eligibility;

import com.lifetrenz.darp.catalog.SnapshotIdentifiers;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * The rule as a parameterised PostgreSQL WHERE fragment. Table and column names come only from the stored
 * snapshot (through {@link SnapshotIdentifiers}), always quoted; every value is a {@code ?} parameter.
 * SQL's three-valued logic gives the required behaviour: NE, NOT_IN and comparisons never match NULL.
 */
public final class PgPredicateTranslator {
    private final SnapshotIdentifiers ids;

    public PgPredicateTranslator(SnapshotIdentifiers ids) {
        this.ids = ids;
    }

    /** Eligible: in the window, the extra conditions hold, every constrained owner field equals the scope. */
    public SqlPredicate eligible(ResolvedRule r) {
        requireOwnTable(r);
        Parts p = base(r);
        for (var s : RecordPredicate.of(r).scopes()) {
            p.add(ids.column(s.field()) + " = ?", s.value());
        }
        return p.build();
    }

    /**
     * Unresolved: in the window and the conditions hold, every constrained owner field is null or equals the
     * scope, and at least one constrained owner field is null. FALSE when the rule constrains no owner.
     */
    public SqlPredicate unresolved(ResolvedRule r) {
        requireOwnTable(r);
        var scopes = RecordPredicate.of(r).scopes();
        if (scopes.isEmpty()) {
            return new SqlPredicate("FALSE", List.of());
        }
        Parts p = base(r);
        List<String> nulls = new ArrayList<>();
        for (var s : scopes) {
            String col = ids.column(s.field());
            p.add("(" + col + " IS NULL OR " + col + " = ?)", s.value());
            nulls.add(col + " IS NULL");
        }
        p.add("(" + String.join(" OR ", nulls) + ")");
        return p.build();
    }

    /** A rule validated against one table must never be written out with another table's names. */
    private void requireOwnTable(ResolvedRule r) {
        if (!ids.describesSameTable(new SnapshotIdentifiers(r.rule().shape().definition()))) {
            throw new IllegalArgumentException("these identifiers are of another table than the rule's snapshot");
        }
    }

    private Parts base(ResolvedRule r) {
        RuleDefinition d = r.rule().definition();
        Parts p = new Parts();
        String dateCol = ids.column(d.dateField().name());
        p.add(dateCol + " < ?", param(r.upper()));
        // PostgreSQL's 'infinity' / '-infinity' are never eligible and never unresolved
        p.add("isfinite(" + dateCol + ")");
        if (r.lower() != null) {
            p.add(dateCol + " >= ?", param(r.lower()));
        }
        var finiteDates = new java.util.LinkedHashSet<String>();
        for (Condition c : d.conditions()) {
            FieldKind kind = r.rule().shape().field(c.field()).orElseThrow().kind();
            condition(p, kind, c);
            if (kind == FieldKind.DATE || kind == FieldKind.TIMESTAMP || kind == FieldKind.INSTANT) {
                finiteDates.add(c.field());
            } else if (kind == FieldKind.DECIMAL && c.operator().couldMatchNonFinite()) {
                // numeric orders NaN above every number; a fixed literal list, no rule value in it
                p.add(ids.column(c.field()) + " NOT IN ('NaN', 'Infinity', '-Infinity')");
            }
        }
        for (String field : finiteDates) {
            if (!field.equals(d.dateField().name())) {
                String col = ids.column(field);
                p.add("(" + col + " IS NULL OR isfinite(" + col + "))");
            }
        }
        return p;
    }

    private void condition(Parts p, FieldKind kind, Condition c) {
        String col = ids.column(c.field());
        switch (c.operator()) {
            case IS_NULL -> p.add(col + " IS NULL");
            case IS_NOT_NULL -> p.add(col + " IS NOT NULL");
            case EQ -> p.add(col + " = ?", param(kind, c.values().get(0)));
            case NE -> p.add(col + " <> ?", param(kind, c.values().get(0)));
            case LT -> p.add(col + " < ?", param(kind, c.values().get(0)));
            case LE -> p.add(col + " <= ?", param(kind, c.values().get(0)));
            case GT -> p.add(col + " > ?", param(kind, c.values().get(0)));
            case GE -> p.add(col + " >= ?", param(kind, c.values().get(0)));
            case IN, NOT_IN -> {
                String marks = String.join(", ", java.util.Collections.nCopies(c.values().size(), "?"));
                p.add(col + (c.operator() == Operator.IN ? " IN (" : " NOT IN (") + marks + ")",
                        c.values().stream().map(v -> param(kind, v)).toArray());
            }
        }
    }

    private static Object param(Object bound) {
        return bound instanceof Instant i ? OffsetDateTime.ofInstant(i, ZoneOffset.UTC) : bound;
    }

    private static Object param(FieldKind kind, Object v) {
        return switch (kind) {
            case INTEGER -> ((Number) v).longValue();
            case DECIMAL -> v instanceof BigDecimal b ? b : BigDecimal.valueOf(((Number) v).longValue());
            case INSTANT -> param((Instant) v);
            default -> v;
        };
    }

    private static final class Parts {
        private final List<String> clauses = new ArrayList<>();
        private final List<Object> params = new ArrayList<>();

        void add(String clause, Object... values) {
            clauses.add(clause);
            params.addAll(List.of(values));
        }

        SqlPredicate build() {
            return new SqlPredicate(String.join(" AND ", clauses), List.copyOf(params));
        }
    }
}

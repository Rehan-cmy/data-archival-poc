package com.lifetrenz.darp.eligibility;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.bson.types.Decimal128;

/**
 * The rule evaluated in memory on one record (field name to value; null or absent is "missing").
 * It is the reference the SQL and MongoDB translations are tested against: a value of the wrong type
 * never matches (a numeric string is not a number), and NE, NOT_IN and the comparisons never match missing.
 * Values are Number, String, Boolean, LocalDate, LocalDateTime, Instant (also OffsetDateTime or Date for an instant).
 */
public final class RecordPredicate {
    private final ResolvedRule resolved;
    private final RuleDefinition def;
    private final ObjectShape shape;

    private RecordPredicate(ResolvedRule resolved) {
        this.resolved = resolved;
        this.def = resolved.rule().definition();
        this.shape = resolved.rule().shape();
    }

    public static RecordPredicate of(ResolvedRule resolved) {
        return new RecordPredicate(resolved);
    }

    public boolean isEligible(Map<String, ?> record) {
        return classify(record) == Verdict.ELIGIBLE;
    }

    public Verdict classify(Map<String, ?> record) {
        // an array in any field the rule touches: never eligible, never unresolved (MongoDB would match its elements)
        if (touchedFields().stream().anyMatch(f -> isArray(record.get(f)))) {
            return Verdict.NOT_ELIGIBLE;
        }
        // PostgreSQL only: 'infinity' / '-infinity' in any date field the rule touches is never eligible or unresolved
        if (shape.store() == ObjectShape.Store.POSTGRESQL
                && touchedFields().stream().anyMatch(f -> isInfiniteDate(record.get(f)))) {
            return Verdict.NOT_ELIGIBLE;
        }
        if (!inWindow(record) || !def.conditions().stream().allMatch(c -> holds(c, record))) {
            return Verdict.NOT_ELIGIBLE;
        }
        boolean missing = false;
        for (var s : scopes()) {
            Object v = record.get(s.field);
            if (v == null) {
                missing = true;
            } else {
                BigDecimal n = number(v);
                if (n == null || n.compareTo(BigDecimal.valueOf(s.value)) != 0) {
                    return Verdict.NOT_ELIGIBLE;
                }
            }
        }
        return missing ? Verdict.UNRESOLVED : Verdict.ELIGIBLE;
    }

    /** Every field the rule reads: the date field, the condition fields and the constrained owner fields. */
    java.util.Set<String> touchedFields() {
        var out = new java.util.LinkedHashSet<String>();
        out.add(def.dateField().name());
        def.conditions().forEach(c -> out.add(c.field()));
        scopes().forEach(s -> out.add(s.field()));
        return out;
    }

    private static boolean isArray(Object v) {
        return v instanceof java.util.Collection<?> || v != null && v.getClass().isArray();
    }

    /** A finite Decimal128 as a BigDecimal. BigDecimal has no negative zero and the driver throws for one: it is zero. */
    private static BigDecimal finiteValue(Decimal128 d) {
        try {
            return d.bigDecimalValue();
        } catch (ArithmeticException negativeZero) {
            return BigDecimal.ZERO;
        }
    }

    /** Beyond the years PostgreSQL can store, which is where its drivers put 'infinity' and '-infinity'. */
    private static final int FIRST_YEAR = -5_000;
    private static final int LAST_YEAR = 5_874_897;

    private static boolean isInfiniteDate(Object v) {
        if (v instanceof LocalDate d) {
            return d.getYear() < FIRST_YEAR || d.getYear() > LAST_YEAR;
        }
        if (v instanceof LocalDateTime t) {
            return isInfiniteDate(t.toLocalDate());
        }
        if (v instanceof OffsetDateTime o) {
            return isInfiniteDate(o.toLocalDate());
        }
        Instant i = v instanceof Instant instant ? instant : v instanceof Date date ? Instant.ofEpochMilli(date.getTime()) : null;
        // by epoch second: Instant.MAX is beyond what LocalDate can express
        return i != null && (i.getEpochSecond() < LocalDate.of(FIRST_YEAR, 1, 1).toEpochDay() * 86_400
                || i.getEpochSecond() >= LocalDate.of(LAST_YEAR + 1, 1, 1).toEpochDay() * 86_400);
    }

    record ScopeCheck(String field, long value) {
    }

    /** The constrained owner fields in a fixed order: customer, business, site. */
    List<ScopeCheck> scopes() {
        var out = new java.util.ArrayList<ScopeCheck>();
        if (def.scope().customerId() != null) {
            out.add(new ScopeCheck(def.ownership().customerField(), def.scope().customerId()));
        }
        if (def.scope().businessId() != null) {
            out.add(new ScopeCheck(def.ownership().businessField(), def.scope().businessId()));
        }
        if (def.scope().siteId() != null) {
            out.add(new ScopeCheck(def.ownership().siteField(), def.scope().siteId()));
        }
        return out;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private boolean inWindow(Map<String, ?> record) {
        DateField f = def.dateField();
        Comparable v = coerce(f.type().kind, record.get(f.name()));
        if (v == null) {
            return false;
        }
        Comparable upper = (Comparable) resolved.upper();
        Comparable lower = (Comparable) resolved.lower();
        return v.compareTo(upper) < 0 && (lower == null || v.compareTo(lower) >= 0);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private boolean holds(Condition c, Map<String, ?> record) {
        Object raw = record.get(c.field());
        switch (c.operator()) {
            case IS_NULL -> {
                return raw == null;
            }
            case IS_NOT_NULL -> {
                return raw != null;
            }
            default -> {
            }
        }
        FieldKind kind = shape.field(c.field()).orElseThrow().kind();
        Comparable v = coerce(kind, raw);
        if (v == null) {
            return false;
        }
        switch (c.operator()) {
            case IN, NOT_IN -> {
                boolean found = c.values().stream().anyMatch(x -> v.compareTo(coerce(kind, x)) == 0);
                return c.operator() == Operator.IN ? found : !found;
            }
            default -> {
                int cmp = v.compareTo(coerce(kind, c.values().get(0)));
                return switch (c.operator()) {
                    case EQ -> cmp == 0;
                    case NE -> cmp != 0;
                    case LT -> cmp < 0;
                    case LE -> cmp <= 0;
                    case GT -> cmp > 0;
                    case GE -> cmp >= 0;
                    default -> throw new IllegalStateException();
                };
            }
        }
    }

    /** The value in the comparable type of its kind, or null when missing or of another type. */
    @SuppressWarnings("rawtypes")
    private static Comparable coerce(FieldKind kind, Object v) {
        if (v == null) {
            return null;
        }
        return switch (kind) {
            case INTEGER, DECIMAL -> number(v);
            case STRING -> v instanceof String s ? s : null;
            case BOOLEAN -> v instanceof Boolean b ? b : null;
            case DATE -> v instanceof LocalDate d ? d : null;
            case TIMESTAMP -> v instanceof LocalDateTime t ? t : null;
            case INSTANT -> v instanceof Instant i ? i : v instanceof Date d ? d.toInstant()
                    : v instanceof OffsetDateTime o ? o.toInstant() : null;
            case UNSUPPORTED -> null;
        };
    }

    private static BigDecimal number(Object v) {
        if (v instanceof BigDecimal b) {
            return b;
        }
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) {
            return BigDecimal.valueOf(((Number) v).longValue());
        }
        if (v instanceof BigInteger b) {
            return new BigDecimal(b);
        }
        if (v instanceof Decimal128 d) {
            return d.isFinite() ? finiteValue(d) : null;
        }
        if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            return Double.isFinite(d) ? new BigDecimal(d) : null;
        }
        return null;
    }
}

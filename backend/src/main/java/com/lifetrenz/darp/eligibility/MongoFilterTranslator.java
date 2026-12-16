package com.lifetrenz.darp.eligibility;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import org.bson.Document;
import org.bson.types.Decimal128;

/**
 * The rule as a MongoDB filter. An INTEGER field is matched with {@code $in [Int32, Int64]} (the types the
 * snapshot saw), so an old Int32 and a new Int64 of the same number both match. NE and NOT_IN carry a
 * {@code $type} guard so a missing value or a value of another type never matches, as in the other engines.
 * MongoDB matches a condition against the elements of an array, so every field the rule touches is also
 * required not to be an array.
 */
public final class MongoFilterTranslator {

    /** NaN and the infinities, as doubles and as Decimal128: excluded from every comparison, NE and NOT_IN. */
    private static final List<Object> NON_FINITE = List.of(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            Decimal128.NaN, Decimal128.NEGATIVE_NaN, Decimal128.POSITIVE_INFINITY, Decimal128.NEGATIVE_INFINITY);

    public Document eligible(ResolvedRule r) {
        List<Document> parts = base(r);
        for (var s : RecordPredicate.of(r).scopes()) {
            parts.add(integerIn(r, s.field(), s.value()));
        }
        return new Document("$and", parts);
    }

    /** Matches nothing when the rule constrains no owner field. */
    public Document unresolved(ResolvedRule r) {
        var scopes = RecordPredicate.of(r).scopes();
        if (scopes.isEmpty()) {
            return new Document("$nor", List.of(new Document()));
        }
        List<Document> parts = base(r);
        List<Document> nulls = new ArrayList<>();
        for (var s : scopes) {
            parts.add(new Document("$or", List.of(new Document(s.field(), null), integerIn(r, s.field(), s.value()))));
            nulls.add(new Document(s.field(), null));
        }
        parts.add(new Document("$or", nulls));
        return new Document("$and", parts);
    }

    private List<Document> base(ResolvedRule r) {
        RuleDefinition d = r.rule().definition();
        List<Document> parts = new ArrayList<>();
        for (String field : RecordPredicate.of(r).touchedFields()) {
            parts.add(new Document(field, new Document("$not", new Document("$type", "array"))));
        }
        Document range = new Document("$lt", date(r.upper()));
        if (r.lower() != null) {
            range.append("$gte", date(r.lower()));
        }
        parts.add(new Document(d.dateField().name(), range));
        for (Condition c : d.conditions()) {
            parts.add(condition(r, c));
            FieldKind kind = r.rule().shape().field(c.field()).orElseThrow().kind();
            if ((kind == FieldKind.INTEGER || kind == FieldKind.DECIMAL) && c.operator().couldMatchNonFinite()) {
                parts.add(new Document(c.field(), new Document("$nin", NON_FINITE)));
            }
        }
        return parts;
    }

    private Document condition(ResolvedRule r, Condition c) {
        ObjectShape.Field f = r.rule().shape().field(c.field()).orElseThrow();
        String name = c.field();
        return switch (c.operator()) {
            case IS_NULL -> new Document(name, null);
            case IS_NOT_NULL -> new Document(name, new Document("$ne", null));
            case EQ, IN -> new Document(name, new Document("$in", candidates(f, c.values())));
            case NE, NOT_IN -> new Document("$and", List.of(new Document(name, new Document("$type", guard(f.kind()))),
                    new Document(name, new Document("$nin", candidates(f, c.values())))));
            case LT -> new Document(name, new Document("$lt", one(f, c.values().get(0))));
            case LE -> new Document(name, new Document("$lte", one(f, c.values().get(0))));
            case GT -> new Document(name, new Document("$gt", one(f, c.values().get(0))));
            case GE -> new Document(name, new Document("$gte", one(f, c.values().get(0))));
        };
    }

    private Document integerIn(ResolvedRule r, String field, long value) {
        return new Document(field, new Document("$in", candidates(r.rule().shape().field(field).orElseThrow(), List.of(value))));
    }

    private static String guard(FieldKind kind) {
        return switch (kind) {
            case INTEGER, DECIMAL -> "number";
            case STRING -> "string";
            case BOOLEAN -> "bool";
            case INSTANT -> "date";
            default -> throw new IllegalStateException("kind not usable in MongoDB");
        };
    }

    /** All the BSON values that stand for these rule values (Int32 and Int64 for an integer). */
    private static List<Object> candidates(ObjectShape.Field f, List<Object> values) {
        List<Object> out = new ArrayList<>();
        for (Object v : values) {
            if (f.kind() == FieldKind.INTEGER) {
                long n = ((Number) v).longValue();
                boolean fits32 = n >= Integer.MIN_VALUE && n <= Integer.MAX_VALUE;
                if (f.hasInt32() && fits32) {
                    out.add((int) n);
                }
                if (f.hasInt64() || !fits32) {
                    out.add(n);
                }
            } else {
                out.add(one(f, v));
            }
        }
        return out;
    }

    private static Object one(ObjectShape.Field f, Object v) {
        return switch (f.kind()) {
            case INTEGER -> ((Number) v).longValue();
            case DECIMAL -> new Decimal128(v instanceof BigDecimal b ? b : BigDecimal.valueOf(((Number) v).longValue()));
            case INSTANT -> date(v);
            default -> v;
        };
    }

    private static Date date(Object instant) {
        return Date.from((Instant) instant);
    }
}

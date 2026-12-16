package com.lifetrenz.darp.eligibility;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * A validated rule. Creation checks the definition against the object's snapshot and throws one
 * {@link InvalidRuleException} listing every problem. Pure model: no I/O, no clock.
 */
public final class EligibilityRule {
    static final int MAX_IN_VALUES = 1000;

    private final ObjectShape shape;
    private final RuleDefinition definition;

    private EligibilityRule(ObjectShape shape, RuleDefinition definition) {
        this.shape = shape;
        this.definition = definition;
    }

    public static EligibilityRule create(ObjectShape shape, RuleDefinition raw) {
        java.util.Objects.requireNonNull(shape, "shape");
        java.util.Objects.requireNonNull(raw, "rule definition");
        List<String> problems = new ArrayList<>();
        Ownership ownership = raw.ownership() == null ? new Ownership(null, null, null) : raw.ownership();
        Scope scope = raw.scope() == null ? new Scope(null, null, null) : raw.scope();
        // may still hold a null entry here: it is reported below with every other problem
        List<Condition> conditions = raw.conditions() == null ? List.of() : new ArrayList<>(raw.conditions());
        RuleDefinition def = new RuleDefinition(ownership, scope, raw.dateField(), raw.retention(), raw.cutoffZone(),
                raw.windowLowerBound(), conditions);

        if (def.retention() == null || def.retention().unit() == null || def.retention().amount() < 1
                || def.retention().amount() > 100_000) {
            problems.add("retention must be a unit and an amount from 1 to 100000");
        }
        if (def.cutoffZone() == null) {
            problems.add("cut-off zone is required");
        }
        if (def.windowLowerBound() != null && def.windowLowerBound().getNano() % 1_000_000 != 0) {
            problems.add("window lower bound must have millisecond precision");
        }
        checkDateField(shape, def.dateField(), problems);
        checkScope("customer", ownership.customerField(), scope.customerId(), shape, problems);
        checkScope("business", ownership.businessField(), scope.businessId(), shape, problems);
        checkScope("site", ownership.siteField(), scope.siteId(), shape, problems);
        for (Condition c : conditions) {
            checkCondition(shape, c, problems);
        }
        if (!problems.isEmpty()) {
            throw new InvalidRuleException(problems);
        }
        return new EligibilityRule(shape, new RuleDefinition(ownership, scope, def.dateField(), def.retention(),
                def.cutoffZone(), def.windowLowerBound(), List.copyOf(conditions)));
    }

    private static void checkDateField(ObjectShape shape, DateField f, List<String> problems) {
        if (f == null || f.name() == null || f.type() == null) {
            problems.add("date field (name and type) is required");
            return;
        }
        var field = shape.field(f.name());
        if (field.isEmpty()) {
            problems.add("date field '" + f.name() + "' is not a usable field of the object");
            return;
        }
        if (field.get().kind() != f.type().kind) {
            problems.add("date field '" + f.name() + "' is " + field.get().kind() + " in the snapshot, the rule says "
                    + f.type());
        }
        if (f.type() == DateFieldType.TIMESTAMP && f.storedZone() == null) {
            problems.add("date field '" + f.name() + "' is a zone-less timestamp: its stored zone must be given");
        }
        if (f.type() != DateFieldType.TIMESTAMP && f.storedZone() != null) {
            problems.add("date field '" + f.name() + "' is not a zone-less timestamp: no stored zone applies");
        }
    }

    private static void checkScope(String what, String fieldName, Long value, ObjectShape shape, List<String> problems) {
        if (value == null) {
            return;
        }
        if (fieldName == null) {
            problems.add(what + " is constrained but the object has no " + what + " field");
            return;
        }
        var field = shape.field(fieldName);
        if (field.isEmpty() || field.get().kind() != FieldKind.INTEGER) {
            problems.add(what + " field '" + fieldName + "' must be an integer field of the object");
        }
    }

    private static void checkCondition(ObjectShape shape, Condition c, List<String> problems) {
        if (c == null || c.field() == null || c.operator() == null) {
            problems.add("a condition needs a field and an operator");
            return;
        }
        var field = shape.field(c.field());
        if (field.isEmpty()) {
            problems.add("condition field '" + c.field() + "' is not a usable field of the object");
            return;
        }
        FieldKind kind = field.get().kind();
        if (kind == FieldKind.UNSUPPORTED) {
            problems.add("condition field '" + c.field() + "' has a type that rules do not support");
            return;
        }
        String where = "condition on '" + c.field() + "' " + c.operator();
        switch (c.operator()) {
            case IS_NULL, IS_NOT_NULL -> {
                if (!c.values().isEmpty()) {
                    problems.add(where + " takes no value");
                }
            }
            case EQ, NE, LT, LE, GT, GE -> {
                if (c.values().size() != 1) {
                    problems.add(where + " takes exactly one value");
                }
            }
            case IN, NOT_IN -> {
                if (c.values().isEmpty()) {
                    problems.add(where + " needs at least one value");
                }
                if (c.values().size() > MAX_IN_VALUES) {
                    problems.add(where + " takes at most " + MAX_IN_VALUES + " values");
                }
            }
        }
        boolean ordered = switch (c.operator()) {
            case LT, LE, GT, GE -> true;
            default -> false;
        };
        if (ordered && kind != FieldKind.INTEGER && kind != FieldKind.DECIMAL && kind != FieldKind.DATE
                && kind != FieldKind.TIMESTAMP && kind != FieldKind.INSTANT) {
            problems.add(where + " applies to numbers and dates only");
        }
        for (Object v : c.values()) {
            if (!valueFits(kind, v)) {
                problems.add(where + ": a value does not fit a " + kind + " field");
                break;
            }
        }
    }

    static boolean valueFits(FieldKind kind, Object v) {
        return switch (kind) {
            case INTEGER -> v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte;
            case DECIMAL -> v instanceof BigDecimal || v instanceof Integer || v instanceof Long;
            case STRING -> v instanceof String;
            case BOOLEAN -> v instanceof Boolean;
            case DATE -> v instanceof LocalDate;
            case TIMESTAMP -> v instanceof LocalDateTime t && t.getNano() % 1_000_000 == 0;
            case INSTANT -> v instanceof Instant i && i.getNano() % 1_000_000 == 0;
            case UNSUPPORTED -> false;
        };
    }

    public ObjectShape shape() {
        return shape;
    }

    public RuleDefinition definition() {
        return definition;
    }

    /** Fixes "now": the rule plus its cut-off, which every translator and the in-memory predicate share. */
    public ResolvedRule resolve(CutoffCalculator calculator) {
        return new ResolvedRule(this, calculator.cutoff(definition.retention(), definition.cutoffZone()));
    }
}

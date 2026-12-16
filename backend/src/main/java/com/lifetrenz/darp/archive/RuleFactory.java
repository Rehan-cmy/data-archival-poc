package com.lifetrenz.darp.archive;

import com.lifetrenz.darp.eligibility.Condition;
import com.lifetrenz.darp.eligibility.CutoffCalculator;
import com.lifetrenz.darp.eligibility.DateField;
import com.lifetrenz.darp.eligibility.EligibilityRule;
import com.lifetrenz.darp.eligibility.FieldKind;
import com.lifetrenz.darp.eligibility.InvalidRuleException;
import com.lifetrenz.darp.eligibility.ObjectShape;
import com.lifetrenz.darp.eligibility.ResolvedRule;
import com.lifetrenz.darp.eligibility.RuleDefinition;
import com.lifetrenz.darp.org.UnprocessableException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Turns a stored or requested rule into a validated {@link ResolvedRule}; every refusal is a 422. */
@Component
public class RuleFactory {

    /** A heuristic on the field name only: such a field moves when a record is edited. */
    private static final Pattern MUTABLE_NAME = Pattern.compile("(?i).*(updat|modif|edited|changed).*");
    private static final int SHORT_RETENTION_DAYS = 30;
    private static final Instant EARLIEST_BOUND = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant AFTER_LATEST_VALUE = Instant.parse("+10000-01-01T00:00:00Z");

    private final Clock clock;

    public RuleFactory(Clock clock) {
        this.clock = clock;
    }

    public ResolvedRule resolve(Map<String, Object> snapshotDefinition, ArchiveViews.RuleSpec spec) {
        if (spec.scope() == null || spec.scope().businessId() == null) {
            throw new UnprocessableException("scope.businessId is required");
        }
        ObjectShape shape = ObjectShape.fromSnapshot(snapshotDefinition);
        DateField dateField = null;
        if (spec.dateField() != null) {
            String stored = spec.dateField().storedZone();
            dateField = new DateField(spec.dateField().name(), spec.dateField().type(),
                    stored == null ? null : zone("dateField.storedZone", stored));
        }
        List<Condition> conditions = new ArrayList<>();
        for (ArchiveViews.ConditionSpec c : spec.conditions() == null
                ? List.<ArchiveViews.ConditionSpec>of() : spec.conditions()) {
            conditions.add(c == null ? null : condition(shape, c));
        }
        RuleDefinition definition = new RuleDefinition(spec.ownership(), spec.scope(), dateField, spec.retention(),
                spec.cutoffZone() == null ? null : zone("cutoffZone", spec.cutoffZone()), spec.windowLowerBound(),
                conditions);
        ResolvedRule rule;
        try {
            rule = EligibilityRule.create(shape, definition).resolve(new CutoffCalculator(clock));
        } catch (InvalidRuleException e) {
            throw new UnprocessableException(e.getMessage());
        } catch (DateTimeException e) {
            throw new UnprocessableException("retention reaches beyond the supported dates");
        }
        // before year 1 the databases cannot compare the bound
        if (rule.cutoff().getYear() < 1) {
            throw new UnprocessableException("retention reaches beyond the supported dates");
        }
        Instant lower = spec.windowLowerBound();
        if (lower != null && lower.isBefore(EARLIEST_BOUND)) {
            throw new UnprocessableException("windowLowerBound must not be before the year 1");
        }
        if (lower != null && !lower.isBefore(rule.cutoff().toInstant())) {
            throw new UnprocessableException("windowLowerBound must be before the cut-off " + rule.cutoff().toLocalDate());
        }
        return rule;
    }

    public List<String> warnings(ResolvedRule rule) {
        RuleDefinition d = rule.rule().definition();
        List<String> out = new ArrayList<>();
        if (MUTABLE_NAME.matcher(d.dateField().name()).matches()) {
            out.add("date field '" + d.dateField().name() + "' looks like it changes when a record is edited");
        }
        LocalDate today = LocalDate.now(clock.withZone(d.cutoffZone()));
        if (rule.cutoff().toLocalDate().isAfter(today.minusDays(SHORT_RETENTION_DAYS))) {
            out.add("retention is shorter than " + SHORT_RETENTION_DAYS + " days");
        }
        return out;
    }

    /**
     * Region ids only ("Europe/London", "UTC"). Offsets are refused because PostgreSQL reads "+05:30" with the
     * opposite sign to Java.
     */
    static ZoneId zone(String what, String id) {
        if (!ZoneId.getAvailableZoneIds().contains(id)) {
            throw new UnprocessableException(what + " must be a region time zone id such as UTC or Europe/London");
        }
        return ZoneId.of(id);
    }

    private static Condition condition(ObjectShape shape, ArchiveViews.ConditionSpec c) {
        FieldKind kind = shape.field(c.field()).map(ObjectShape.Field::kind).orElse(null);
        List<Object> values = new ArrayList<>();
        if (c.values() != null) {
            c.values().forEach(v -> values.add(typed(kind, v)));
        }
        values.forEach(v -> requireSupportedDate(c.field(), v));
        return new Condition(c.field(), c.operator(), values);
    }

    /** Outside the years 1 to 9999 the databases and their drivers fail or cannot compare the value. */
    private static void requireSupportedDate(String field, Object v) {
        boolean supported = switch (v) {
            case LocalDate d -> d.getYear() >= 1 && d.getYear() <= 9999;
            case LocalDateTime t -> t.getYear() >= 1 && t.getYear() <= 9999;
            case Instant i -> !i.isBefore(EARLIEST_BOUND) && i.isBefore(AFTER_LATEST_VALUE);
            case null, default -> true;
        };
        if (!supported) {
            throw new UnprocessableException("condition on '" + field + "': a date must be between the years 1 and 9999");
        }
    }

    /** The value in the Java type of the field's kind; anything that does not convert is left for validation. */
    private static Object typed(FieldKind kind, Object v) {
        if (kind == FieldKind.DECIMAL && v instanceof BigInteger b) {
            return new BigDecimal(b);
        }
        if (v instanceof String s && kind != null) {
            try {
                return switch (kind) {
                    case DATE -> LocalDate.parse(s);
                    case TIMESTAMP -> LocalDateTime.parse(s);
                    case INSTANT -> Instant.parse(s);
                    default -> v;
                };
            } catch (DateTimeException e) {
                return v;
            }
        }
        return v;
    }
}

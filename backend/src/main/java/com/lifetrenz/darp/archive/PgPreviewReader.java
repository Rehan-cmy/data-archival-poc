package com.lifetrenz.darp.archive;

import com.lifetrenz.darp.catalog.SnapshotIdentifiers;
import com.lifetrenz.darp.catalog.SourceUnavailableException;
import com.lifetrenz.darp.eligibility.DateField;
import com.lifetrenz.darp.eligibility.PgPredicateTranslator;
import com.lifetrenz.darp.eligibility.ResolvedRule;
import com.lifetrenz.darp.eligibility.SqlPredicate;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ReadLimit;
import com.lifetrenz.darp.registry.ResolvedConnection;
import com.lifetrenz.darp.registry.SourceConnectionFactory;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Identifiers come from the snapshot (SnapshotIdentifiers), every value is a parameter. All queries run in one
 * read-only REPEATABLE READ transaction, so the counts describe one state of the table.
 */
@Component
public class PgPreviewReader implements PreviewReader {

    private static final String SIZE_SQL = "SELECT pg_table_size(c.oid), c.reltuples FROM pg_class c "
            + "JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = ? AND c.relname = ?";

    private final SourceConnectionFactory factory;

    public PgPreviewReader(SourceConnectionFactory factory) {
        this.factory = factory;
    }

    @Override
    public DatabaseType type() {
        return DatabaseType.POSTGRESQL;
    }

    @Override
    public Data read(ResolvedConnection connection, ResolvedRule rule, ReadLimit limit) {
        var definition = rule.rule().shape().definition();
        SnapshotIdentifiers ids = new SnapshotIdentifiers(definition);
        PgPredicateTranslator translator = new PgPredicateTranslator(ids);
        try (Connection c = factory.postgres(connection).getConnection()) {
            c.setAutoCommit(false);
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try {
                List<Month> months = months(c, ids, rule, translator.eligible(rule), limit);
                SqlPredicate u = translator.unresolved(rule);
                long unresolved;
                try (PreparedStatement ps = prepare(c, "SELECT count(*) FROM " + ids.table() + " WHERE " + u.sql(),
                        u.params(), limit); ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    unresolved = rs.getLong(1);
                }
                Double average = null;
                try (PreparedStatement ps = prepare(c, SIZE_SQL,
                        List.of(definition.get("schema"), definition.get("name")), limit);
                     ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getDouble(2) > 0) {
                        average = rs.getLong(1) / rs.getDouble(2);
                    }
                }
                return new Data(months, unresolved, average);
            } finally {
                c.rollback();
            }
        } catch (SQLTimeoutException e) {
            throw new PreviewTimeoutException(limit.timeoutSeconds());
        } catch (SQLException e) {
            // 57014 = query_canceled: what the driver's query timeout produces
            if ("57014".equals(e.getSQLState())) {
                throw new PreviewTimeoutException(limit.timeoutSeconds());
            }
            throw new SourceUnavailableException(e);
        }
    }

    private static List<Month> months(Connection c, SnapshotIdentifiers ids, ResolvedRule rule, SqlPredicate p,
                                      ReadLimit limit) throws SQLException {
        DateField field = rule.rule().definition().dateField();
        String column = ids.column(field.name());
        String zone = rule.rule().definition().cutoffZone().getId();
        List<Object> params = new ArrayList<>();
        String local = switch (field.type()) {
            case DATE -> column;
            case TIMESTAMP -> {
                params.add(field.storedZone().getId());
                params.add(zone);
                yield "(" + column + " AT TIME ZONE ?) AT TIME ZONE ?";
            }
            case INSTANT -> {
                params.add(zone);
                yield column + " AT TIME ZONE ?";
            }
        };
        params.addAll(p.params());
        String sql = "SELECT to_char(" + local + ", 'YYYY-MM'), count(*), min(" + column + "), max(" + column + ") FROM "
                + ids.table() + " WHERE " + p.sql() + " GROUP BY 1 ORDER BY 1";
        List<Month> out = new ArrayList<>();
        try (PreparedStatement ps = prepare(c, sql, params, limit); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(new Month(rs.getString(1), rs.getLong(2), date(rs, 3, field), date(rs, 4, field)));
            }
        }
        return out;
    }

    private static Object date(ResultSet rs, int column, DateField field) throws SQLException {
        return switch (field.type()) {
            case DATE -> rs.getObject(column, LocalDate.class);
            case TIMESTAMP -> rs.getObject(column, LocalDateTime.class).atZone(field.storedZone()).toInstant();
            case INSTANT -> rs.getObject(column, OffsetDateTime.class).toInstant();
        };
    }

    private static PreparedStatement prepare(Connection c, String sql, List<?> params, ReadLimit limit)
            throws SQLException {
        PreparedStatement ps = limit.apply(c.prepareStatement(sql));
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
        return ps;
    }
}

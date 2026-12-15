package com.lifetrenz.darp.org;

import com.lifetrenz.darp.registry.ResolvedConnection;
import com.lifetrenz.darp.registry.SourceConnectionFactory;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * DOCUMENTED POC EXCEPTION to "a service never reads another service's database" (plan 2.2): this is the
 * ONLY class that reads the core (org) database, behind the {@link OrgSource} port so it can be replaced by
 * a call to the owning service. The SQL is fixed text with no parameters; the connection is read-only.
 */
@Component
public class CoreDbOrgSource implements OrgSource {

    private static final String CUSTOMERS = "SELECT id, name, active FROM customer ORDER BY id";
    private static final String BUSINESSES =
            "SELECT id, name, identifier, active, customer_id FROM customer_business ORDER BY id";
    private static final String REGIONS =
            "SELECT id, name_en, identifier_code, active FROM system_master WHERE type_identifier = 'REGN' ORDER BY id";
    private static final String SITES = "SELECT id, name, aliasname, active, customer_business_id, region_id, "
            + "time_zone, is_lab, is_external_clinic FROM customer_business_site ORDER BY id";

    private final SourceConnectionFactory factory;

    public CoreDbOrgSource(SourceConnectionFactory factory) {
        this.factory = factory;
    }

    @Override
    public OrgSnapshot read(ResolvedConnection core) {
        try (Connection c = factory.postgres(core).getConnection()) {
            // One REPEATABLE READ transaction so the four tables are read from the same snapshot.
            c.setAutoCommit(false);
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try (Statement st = c.createStatement()) {
                var customers = list(st, CUSTOMERS, rs -> new OrgRows.CustomerRow(
                        rs.getLong("id"), rs.getString("name"), flag(rs, "active")));
                var businesses = list(st, BUSINESSES, rs -> new OrgRows.BusinessRow(
                        rs.getLong("id"), rs.getString("name"), rs.getString("identifier"), flag(rs, "active"),
                        rs.getObject("customer_id", Long.class)));
                var regions = list(st, REGIONS, rs -> new OrgRows.RegionRow(
                        rs.getLong("id"), rs.getString("name_en"), rs.getString("identifier_code"), flag(rs, "active")));
                var sites = list(st, SITES, rs -> new OrgRows.SiteRow(
                        rs.getLong("id"), rs.getString("name"), rs.getString("aliasname"), flag(rs, "active"),
                        rs.getObject("customer_business_id", Long.class), rs.getObject("region_id", Long.class),
                        rs.getString("time_zone"), flag(rs, "is_lab"), flag(rs, "is_external_clinic")));
                c.rollback();
                return new OrgSnapshot(customers, businesses, regions, sites);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Reading the core database failed", e);
        }
    }

    /** A NULL flag in the core database is read as false (so a NULL active means inactive). Recorded as an assumption. */
    private static boolean flag(ResultSet rs, String column) throws SQLException {
        return Boolean.TRUE.equals(rs.getObject(column, Boolean.class));
    }

    private interface RowMapper<T> {
        T map(ResultSet rs) throws SQLException;
    }

    private static <T> List<T> list(Statement st, String sql, RowMapper<T> mapper) throws SQLException {
        List<T> rows = new ArrayList<>();
        try (ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                rows.add(mapper.map(rs));
            }
        }
        return rows;
    }
}

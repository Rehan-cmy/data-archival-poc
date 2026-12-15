package com.lifetrenz.darp.registry;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.springframework.stereotype.Component;

@Component
public class PgConnectionTester implements ConnectionTester {

    /**
     * True when the account can INSERT/UPDATE/DELETE/TRUNCATE any table outside the system schemas,
     * or CREATE on the database or on any non-system schema.
     */
    static final String CAN_WRITE_SQL = """
            SELECT
              EXISTS (
                SELECT 1 FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE c.relkind IN ('r', 'p')
                  AND n.nspname NOT IN ('pg_catalog', 'information_schema')
                  AND n.nspname NOT LIKE 'pg\\_toast%' AND n.nspname NOT LIKE 'pg\\_temp\\_%'
                  AND (has_table_privilege(c.oid, 'INSERT') OR has_table_privilege(c.oid, 'UPDATE')
                       OR has_table_privilege(c.oid, 'DELETE') OR has_table_privilege(c.oid, 'TRUNCATE')))
              OR has_database_privilege(current_database(), 'CREATE')
              OR EXISTS (
                SELECT 1 FROM pg_namespace n
                WHERE n.nspname NOT IN ('pg_catalog', 'information_schema')
                  AND n.nspname NOT LIKE 'pg\\_toast%' AND n.nspname NOT LIKE 'pg\\_temp\\_%'
                  AND has_schema_privilege(n.oid, 'CREATE'))
            """;

    private final SourceConnectionFactory factory;

    public PgConnectionTester(SourceConnectionFactory factory) {
        this.factory = factory;
    }

    @Override
    public DatabaseType type() {
        return DatabaseType.POSTGRESQL;
    }

    @Override
    public ConnectionTestResult test(ResolvedConnection c) {
        try (Connection conn = factory.postgres(c).getConnection(); Statement st = conn.createStatement()) {
            String version;
            try (ResultSet rs = st.executeQuery("SHOW server_version")) {
                rs.next();
                version = rs.getString(1);
            }
            try (ResultSet rs = st.executeQuery(CAN_WRITE_SQL)) {
                rs.next();
                return new ConnectionTestResult(true, version, null, rs.getBoolean(1), null);
            } catch (SQLException e) {
                return new ConnectionTestResult(true, version, null, null,
                        "could not determine write privileges (" + FailureReasons.describe(e) + ")");
            }
        } catch (SQLException | RuntimeException e) {
            return ConnectionTestResult.unreachable(FailureReasons.describe(e));
        }
    }
}

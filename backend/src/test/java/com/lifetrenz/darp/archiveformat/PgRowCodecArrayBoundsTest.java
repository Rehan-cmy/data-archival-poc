package com.lifetrenz.darp.archiveformat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T08 review item 3, against real PostgreSQL (throw-away container). A PostgreSQL array can start at any index
 * ({@code '[0:2]={1,2,3}'}); the canonical line is a plain JSON array and cannot hold the bound, so the line would
 * restore as {@code {1,2,3}} starting at 1. Such an array must be refused, in every dimension, naming the column.
 */
@Testcontainers(disabledWithoutDocker = true)
class PgRowCodecArrayBoundsTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    private static Connection conn;
    private static final AtomicInteger TABLES = new AtomicInteger();

    @BeforeAll
    static void connect() throws SQLException {
        conn = DriverManager.getConnection(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    @AfterAll
    static void close() throws SQLException {
        conn.close();
    }

    /** Stores the value in a real table, reads the row back through JDBC and encodes it. */
    private static String encode(String type, String expression) throws SQLException {
        String table = "bounds_" + TABLES.incrementAndGet();
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE " + table + " (arr " + type + ")");
            st.execute("INSERT INTO " + table + " VALUES (" + expression + ")");
        }
        PgRowCodec codec = new PgRowCodec(List.of(new PgColumn("arr", type)));
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT arr FROM " + table)) {
            assertThat(rs.next()).isTrue();
            return codec.encode(rs);
        }
    }

    @ParameterizedTest(name = "refuses {0}")
    @ValueSource(strings = {
            "'[0:2]={10,20,30}'::integer[]",
            "'[2:3]={10,20}'::integer[]",
            "'[-1:1]={10,20,30}'::integer[]",
            "'[1:2][0:1]={{10,20},{30,40}}'::integer[]",
            "'[0:1][1:2]={{10,20},{30,40}}'::integer[]",
            "'[2:3][2:3]={{10,20},{30,40}}'::integer[]",
            "'[5:5]={10}'::integer[]"})
    void anArrayWhoseLowerBoundIsNotOneIsRefusedInEveryDimension(String expression) {
        assertThatThrownBy(() -> encode("integer[]", expression)).as(expression)
                .isInstanceOf(RecordCodecException.class).hasMessageContaining("'arr'").hasMessageContaining("lower bound")
                .hasMessageNotContaining("10").hasMessageNotContaining("20");
    }

    @Test
    void theSameRuleHoldsForOtherElementTypes() {
        assertThatThrownBy(() -> encode("text[]", "'[0:0]={SECRET}'::text[]")).isInstanceOf(RecordCodecException.class)
                .hasMessageContaining("'arr'").hasMessageNotContaining("SECRET");
        assertThatThrownBy(() -> encode("numeric[]", "'[3:4]={1.5,2.5}'::numeric[]"))
                .isInstanceOf(RecordCodecException.class);
        assertThatThrownBy(() -> encode("boolean[]", "'[0:1]={t,f}'::boolean[]")).isInstanceOf(RecordCodecException.class);
    }

    @Test
    void arraysThatStartAtOneAreWrittenAsBefore() throws SQLException {
        assertThat(encode("integer[]", "'[1:3]={1,2,3}'::integer[]")).isEqualTo("{\"arr\":[1,2,3]}");
        assertThat(encode("integer[]", "'{1,2,3}'::integer[]")).isEqualTo("{\"arr\":[1,2,3]}");
        assertThat(encode("integer[]", "'[1:2][1:2]={{1,2},{3,4}}'::integer[]")).isEqualTo("{\"arr\":[[1,2],[3,4]]}");
        assertThat(encode("integer[]", "'{}'::integer[]")).isEqualTo("{\"arr\":[]}");
        assertThat(encode("integer[]", "NULL::integer[]")).isEqualTo("{\"arr\":null}");
        assertThat(encode("text[]", "ARRAY['[0:1]=x','{a}', '[']")).isEqualTo("{\"arr\":[\"[0:1]=x\",\"{a}\",\"[\"]}");
    }
}

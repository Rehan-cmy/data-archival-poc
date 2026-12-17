package com.lifetrenz.darp.archiveformat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Codec fidelity matrix for PostgreSQL (05-testing-strategy 2.1): value written by PostgreSQL itself, read through
 * JDBC, written as a canonical line, decoded, inserted into a second table, read back, written again; both lines
 * equal and both hashes equal. Synthetic values only, in a throw-away server (never a compose or v2qa database).
 */
@Testcontainers(disabledWithoutDocker = true)
class PgRowCodecMatrixTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    private static Connection conn;
    private static final AtomicInteger TABLES = new AtomicInteger();

    @BeforeAll
    static void connect() throws SQLException {
        conn = DriverManager.getConnection(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TYPE mood AS ENUM ('sad', 'ok', 'happy')");
        }
    }

    @AfterAll
    static void close() throws SQLException {
        conn.close();
    }

    /** Runs the round trip for one value; returns the canonical line. */
    private static String roundTrip(String sqlType, String sqlExpr, boolean enumType) throws SQLException {
        int n = TABLES.incrementAndGet();
        String src = "src_" + n;
        String dst = "dst_" + n;
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE " + src + " (id integer, v " + sqlType + ")");
            st.execute("CREATE TABLE " + dst + " (id integer, v " + sqlType + ")");
            st.execute("INSERT INTO " + src + " VALUES (1, " + sqlExpr + ")");
        }
        PgRowCodec codec = new PgRowCodec(List.of(new PgColumn("id", "integer"), new PgColumn("v", sqlType, enumType)));
        String line;
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT id, v FROM " + src)) {
            assertThat(rs.next()).isTrue();
            line = codec.encode(rs);
        }
        List<Object> decoded = codec.decode(line);
        assertThat(codec.encode(decoded)).as("encode(decode(line))").isEqualTo(line);
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + dst + " VALUES (?, ?)")) {
            codec.bind(ps, 1, decoded);
            ps.executeUpdate();
        }
        String second;
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT id, v FROM " + dst)) {
            assertThat(rs.next()).isTrue();
            second = codec.encode(rs);
        }
        assertThat(second).as("line after insert into the target and read back").isEqualTo(line);
        assertThat(RecordHasher.hash(second)).isEqualTo(RecordHasher.hash(line));
        // the target holds what the source holds, compared by PostgreSQL itself (plain json keeps its text, so it is
        // compared as jsonb; the golden line assertions in the tests cover its key order and duplicate keys)
        String cmp = sqlType.equals("json") ? "::jsonb" : "::text";
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT count(*) FROM " + src + " s JOIN " + dst
                        + " d ON s.id = d.id WHERE s.v" + cmp + " IS NOT DISTINCT FROM d.v" + cmp)) {
            rs.next();
            assertThat(rs.getInt(1)).as("source and target rows equal in PostgreSQL").isEqualTo(1);
        }
        return line;
    }

    /** A numeric literal needs parentheses ("-1::bigint" is "-(1::bigint)"); NaN, Infinity and -0 need quotes. */
    private static String lit(String value, String type) {
        String v = value.matches("-?(NaN|Infinity)|-0") ? "'" + value + "'" : value;
        return "(" + v + ")::" + type;
    }

    private static String roundTrip(String sqlType, String sqlExpr) throws SQLException {
        return roundTrip(sqlType, sqlExpr, false);
    }

    private static String line(String jsonValue) {
        return "{\"id\":1,\"v\":" + jsonValue + "}";
    }

    // ---- integers ----------------------------------------------------------------------------------------------

    @ParameterizedTest(name = "bigint {0}")
    @CsvSource({"0,0", "-1,-1", "9007199254740993,9007199254740993", "9007199254740992,9007199254740992",
            "9223372036854775807,9223372036854775807", "-9223372036854775808,-9223372036854775808"})
    void bigintKeepsEveryDigit(String sql, String json) throws SQLException {
        assertThat(roundTrip("bigint", lit(sql, "bigint"))).isEqualTo(line(json));
    }

    @ParameterizedTest(name = "smallint/integer {0}")
    @CsvSource({"-32768", "32767", "0"})
    void smallint(String v) throws SQLException {
        assertThat(roundTrip("smallint", lit(v, "smallint"))).isEqualTo(line(v));
    }

    @ParameterizedTest(name = "integer {0}")
    @CsvSource({"-2147483648", "2147483647", "0"})
    void integer(String v) throws SQLException {
        assertThat(roundTrip("integer", lit(v, "integer"))).isEqualTo(line(v));
    }

    // ---- numeric -----------------------------------------------------------------------------------------------

    @ParameterizedTest(name = "numeric {0}")
    @CsvSource(delimiter = '|', value = {
            "0.1|\"0.1\"", "1234.5000|\"1234.5000\"", "-0.50|\"-0.50\"", "0|\"0\"",
            "12345678901234567890123456789012345678|\"12345678901234567890123456789012345678\"",
            "-1234567890123456789.1234567890123456789|\"-1234567890123456789.1234567890123456789\"",
            "0.000000000000000000000000000001|\"0.000000000000000000000000000001\"",
            "NaN|\"NaN\"", "Infinity|\"Infinity\"", "-Infinity|\"-Infinity\""})
    void numericIsAStringWithExactDigits(String sql, String json) throws SQLException {
        assertThat(roundTrip("numeric", lit(sql, "numeric"))).isEqualTo(line(json));
    }

    @Test
    void numericWithPrecisionKeepsTheStoredScale() throws SQLException {
        assertThat(roundTrip("numeric(10,4)", "12.5::numeric(10,4)")).isEqualTo(line("\"12.5000\""));
    }

    // ---- real and double ---------------------------------------------------------------------------------------

    @ParameterizedTest(name = "real {0}")
    @CsvSource(delimiter = '|', value = {
            "0.1|0.1", "1|1.0", "-0|-0.0", "1.4e-45|1.4E-45", "3.4028235e38|3.4028235E38", "16777217|1.6777216E7",
            "0.33333334|0.33333334", "100.5|100.5", "NaN|\"NaN\"", "Infinity|\"Infinity\"", "-Infinity|\"-Infinity\""})
    void realUsesTheShortestFloatFormAndReadsBackToTheSameFloat(String sql, String json) throws SQLException {
        assertThat(roundTrip("real", lit(sql, "real"))).isEqualTo(line(json));
    }

    @ParameterizedTest(name = "double {0}")
    @CsvSource(delimiter = '|', value = {
            "0.1|0.1", "-0|-0.0", "4.9e-324|4.9E-324", "2.2250738585072014e-308|2.2250738585072014E-308",
            "1.7976931348623157e308|1.7976931348623157E308", "1e23|1.0E23", "NaN|\"NaN\"", "Infinity|\"Infinity\"",
            "-Infinity|\"-Infinity\""})
    void doubleKeepsNegativeZeroSubnormalsAndNonFiniteTokens(String sql, String json) throws SQLException {
        assertThat(roundTrip("double precision", lit(sql, "double precision"))).isEqualTo(line(json));
    }

    // ---- timestamp, timestamptz, date, time --------------------------------------------------------------------

    @ParameterizedTest(name = "timestamp {0}")
    @CsvSource(delimiter = '|', value = {
            "2024-03-31 01:30:00.123456|2024-03-31T01:30:00.123456",
            "2024-03-10 02:30:00|2024-03-10T02:30:00.000000",
            "2024-10-27 01:30:00.5|2024-10-27T01:30:00.500000",
            "2024-01-01 00:00:00.000001|2024-01-01T00:00:00.000001",
            "0001-01-01 00:00:00|0001-01-01T00:00:00.000000",
            "9999-12-31 23:59:59.999999|9999-12-31T23:59:59.999999"})
    void timestampWithoutZoneIsWrittenAsStoredWithMicrosecondsAndNeverShifts(String sql, String json) throws SQLException {
        assertThat(roundTrip("timestamp", "'" + sql + "'::timestamp")).isEqualTo(line("\"" + json + "\""));
    }

    @ParameterizedTest(name = "timestamptz {0}")
    @CsvSource(delimiter = '|', value = {
            "2024-06-01 12:00:00+05:30|2024-06-01T06:30:00.000000Z",
            "2024-06-01 12:00:00.000001+00|2024-06-01T12:00:00.000001Z",
            "0001-01-01 00:00:00+00|0001-01-01T00:00:00.000000Z",
            "9999-12-31 23:59:59.999999+00|9999-12-31T23:59:59.999999Z"})
    void timestampWithZoneIsUtcWithZ(String sql, String json) throws SQLException {
        assertThat(roundTrip("timestamptz", "'" + sql + "'::timestamptz")).isEqualTo(line("\"" + json + "\""));
    }

    @ParameterizedTest(name = "date {0}")
    @CsvSource({"0001-01-01", "2024-02-29", "9999-12-31", "1970-01-01"})
    void dateBoundaries(String v) throws SQLException {
        assertThat(roundTrip("date", "'" + v + "'::date")).isEqualTo(line("\"" + v + "\""));
    }

    @ParameterizedTest(name = "time {0}")
    @CsvSource(delimiter = '|', value = {"00:00:00|00:00:00.000000", "23:59:59.999999|23:59:59.999999",
            "12:34:56.5|12:34:56.500000"})
    void timeBoundaries(String sql, String json) throws SQLException {
        assertThat(roundTrip("time", "'" + sql + "'::time")).isEqualTo(line("\"" + json + "\""));
    }

    @ParameterizedTest(name = "refused: {0} {1}")
    @CsvSource(delimiter = '|', value = {
            "timestamp|'infinity'::timestamp", "timestamp|'-infinity'::timestamp",
            "timestamp|'0044-03-15 12:00:00 BC'::timestamp", "timestamptz|'infinity'::timestamptz",
            "date|'infinity'::date", "date|'-infinity'::date", "date|'0044-03-15 BC'::date"})
    void infiniteAndBcValuesAreRefusedNamingTheColumnNotChangedSilently(String type, String expr) {
        assertThatThrownBy(() -> roundTrip(type, expr)).isInstanceOf(RecordCodecException.class)
                .hasMessageContaining("'v'");
    }

    @Test
    void time2400IsRefusedBecauseItCannotBeWrittenWithoutChangingIt() throws SQLException {
        // PostgreSQL accepts 24:00:00; the JDBC driver turns it into 23:59:59.999999999 (a fraction below a microsecond)
        assertThatThrownBy(() -> roundTrip("time", "'24:00:00'::time")).isInstanceOf(RecordCodecException.class)
                .hasMessageContaining("'v'");
    }

    // ---- text --------------------------------------------------------------------------------------------------

    @Test
    void emptyTextAndNullAreDifferent() throws SQLException {
        assertThat(roundTrip("text", "''")).isEqualTo(line("\"\""));
        assertThat(roundTrip("text", "NULL::text")).isEqualTo(line("null"));
    }

    @Test
    void unicodeIsWrittenAsRawUtf8() throws SQLException {
        String text = "\u0645\u0631\u062d\u0628\u0627 \u0928\u092e\u0938\u094d\u0924\u0947 \ud83d\ude00 caf\u00e9";

        assertThat(roundTrip("text", "'" + text + "'")).isEqualTo(line("\"" + text + "\""));
    }

    @Test
    void controlCharactersQuoteAndBackslashAreEscapedAndSpacesAreNotChanged() throws SQLException {
        String sql = "E'  a\\t\\n\\r\\001\\037\\177 \"q\" \\\\  b  '";

        assertThat(roundTrip("text", sql)).isEqualTo(line("\"  a\\t\\n\\r\\u0001\\u001f\u007f \\\"q\\\" \\\\  b  \""));
    }

    @Test
    void varcharAndCharKeepTheStoredValueIncludingPadding() throws SQLException {
        assertThat(roundTrip("varchar(20)", "'abc'")).isEqualTo(line("\"abc\""));
        assertThat(roundTrip("char(5)", "'ab'")).isEqualTo(line("\"ab   \""));
    }

    @Test
    void aTenMegabyteTextRoundTripsExactly() throws SQLException {
        String line = roundTrip("text", "repeat('0123456789', 1048576) || E'\\n' || '\u00e9'");

        assertThat(line.length()).isGreaterThan(10_485_760);
        assertThat(line).startsWith("{\"id\":1,\"v\":\"0123456789").endsWith("\\n\u00e9\"}");
        assertThat(line).doesNotContain("\n");
    }

    // ---- boolean, uuid, enum, bytea ----------------------------------------------------------------------------

    @Test
    void booleanUuidAndEnum() throws SQLException {
        assertThat(roundTrip("boolean", "true")).isEqualTo(line("true"));
        assertThat(roundTrip("boolean", "false")).isEqualTo(line("false"));
        assertThat(roundTrip("uuid", "'123E4567-E89B-12D3-A456-426614174000'::uuid"))
                .isEqualTo(line("\"123e4567-e89b-12d3-a456-426614174000\""));
        assertThat(roundTrip("mood", "'happy'", true)).isEqualTo(line("\"happy\""));
    }

    @Test
    void byteaWithEveryByteValueAndEmpty() throws SQLException {
        byte[] all = new byte[256];
        for (int i = 0; i < 256; i++) {
            all[i] = (byte) i;
        }
        String expected = java.util.Base64.getEncoder().encodeToString(all);

        assertThat(roundTrip("bytea",
                "(SELECT decode(string_agg(lpad(to_hex(i), 2, '0'), '' ORDER BY i), 'hex') FROM generate_series(0, 255) i)"))
                .isEqualTo(line("\"" + expected + "\""));
        assertThat(roundTrip("bytea", "''::bytea")).isEqualTo(line("\"\""));
    }

    // ---- json and jsonb ----------------------------------------------------------------------------------------

    @Test
    void jsonbIsEmbeddedCompactWithPostgresKeyOrderAndNumbersAsPostgresPrintsThem() throws SQLException {
        String line = roundTrip("jsonb", "'{\"b\": 1, \"a\": {\"z\": [1, 2e3, 1.50, -0.0, 1E-7, null, true], \"y\": \"x  y\"}, \"ccc\": []}'::jsonb");

        // PostgreSQL stores jsonb keys by length then bytes ("a", "b", "ccc") and keeps numeric digits.
        assertThat(line).isEqualTo(line("{\"a\":{\"y\":\"x  y\",\"z\":[1,2000,1.50,0.0,0.0000001,null,true]},\"b\":1,\"ccc\":[]}"));
    }

    @Test
    void jsonbScalarsAndBigNumbers() throws SQLException {
        assertThat(roundTrip("jsonb", "'\"text\"'::jsonb")).isEqualTo(line("\"text\""));
        assertThat(roundTrip("jsonb", "'[null]'::jsonb")).isEqualTo(line("[null]"));
        assertThat(roundTrip("jsonb", "'12345678901234567890123456789.123456789'::jsonb"))
                .isEqualTo(line("12345678901234567890123456789.123456789"));
        assertThat(roundTrip("jsonb", "'{}'::jsonb")).isEqualTo(line("{}"));
    }

    @Test
    void aJsonNullIsRefusedNotTurnedIntoAnSqlNull() {
        assertThatThrownBy(() -> roundTrip("jsonb", "'null'::jsonb")).isInstanceOf(RecordCodecException.class)
                .hasMessageContaining("'v'");
        assertThatThrownBy(() -> roundTrip("json", "'null'::json")).isInstanceOf(RecordCodecException.class);
    }

    @Test
    void plainJsonIsCompactedAndKeepsKeyOrderAndDuplicateKeys() throws SQLException {
        assertThat(roundTrip("json", "'{\"b\": 1,\n \"a\" : [1 , 2.50], \"b\": 2}'::json"))
                .isEqualTo(line("{\"b\":1,\"a\":[1,2.50],\"b\":2}"));
    }

    // ---- arrays ------------------------------------------------------------------------------------------------

    @Test
    void arraysKeepEmptyNullElementsAndDimensions() throws SQLException {
        assertThat(roundTrip("integer[]", "'{}'::integer[]")).isEqualTo(line("[]"));
        assertThat(roundTrip("integer[]", "'{1,NULL,3}'::integer[]")).isEqualTo(line("[1,null,3]"));
        assertThat(roundTrip("integer[]", "NULL::integer[]")).isEqualTo(line("null"));
        assertThat(roundTrip("integer[]", "'{{1,2},{3,4}}'::integer[]")).isEqualTo(line("[[1,2],[3,4]]"));
        assertThat(roundTrip("bigint[]", "'{9007199254740993,-1}'::bigint[]")).isEqualTo(line("[9007199254740993,-1]"));
        assertThat(roundTrip("smallint[]", "'{1,2}'::smallint[]")).isEqualTo(line("[1,2]"));
        assertThat(roundTrip("boolean[]", "'{t,f,NULL}'::boolean[]")).isEqualTo(line("[true,false,null]"));
        assertThat(roundTrip("numeric[]", "'{1.50,-0.1}'::numeric[]")).isEqualTo(line("[\"1.50\",\"-0.1\"]"));
        assertThat(roundTrip("real[]", "'{0.1,1}'::real[]")).isEqualTo(line("[0.1,1.0]"));
        assertThat(roundTrip("double precision[]", "'{0.1,-0}'::double precision[]")).isEqualTo(line("[0.1,-0.0]"));
        assertThat(roundTrip("uuid[]", "'{123e4567-e89b-12d3-a456-426614174000}'::uuid[]"))
                .isEqualTo(line("[\"123e4567-e89b-12d3-a456-426614174000\"]"));
    }

    @Test
    void textArraysKeepSpecialStringsNullAndTheWordNull() throws SQLException {
        assertThat(roundTrip("text[]", "ARRAY['a b', 'c\"d', 'NULL', NULL, '', E'x\\ny', 'back\\slash']"))
                .isEqualTo(line("[\"a b\",\"c\\\"d\",\"NULL\",null,\"\",\"x\\ny\",\"back\\\\slash\"]"));
        assertThat(roundTrip("varchar(5)[]", "ARRAY['ab','cd']::varchar(5)[]")).isEqualTo(line("[\"ab\",\"cd\"]"));
    }

    @Test
    void arraysOfByteaAreRefusedBecauseTheDriverCannotBindThem() {
        assertThatThrownBy(() -> new PgRowCodec(List.of(new PgColumn("v", "bytea[]"))))
                .isInstanceOf(UnsupportedColumnTypeException.class).hasMessageContaining("'bytea[]'");
    }

    // ---- whole row, hash, ordering -------------------------------------------------------------------------------

    @Test
    void aWholeRowKeepsColumnOrderAndEveryNull() throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE whole (z bigint PRIMARY KEY, a text, m numeric(8,2), t timestamp, b boolean)");
            st.execute("INSERT INTO whole VALUES (5, NULL, 3.1, NULL, NULL)");
        }
        PgRowCodec codec = new PgRowCodec(List.of(new PgColumn("z", "bigint"), new PgColumn("a", "text"),
                new PgColumn("m", "numeric(8,2)"), new PgColumn("t", "timestamp without time zone"),
                new PgColumn("b", "boolean")));
        List<String> lines = new ArrayList<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT z, a, m, t, b FROM whole")) {
            while (rs.next()) {
                lines.add(codec.encode(rs));
            }
        }

        assertThat(lines).containsExactly("{\"z\":5,\"a\":null,\"m\":\"3.10\",\"t\":null,\"b\":null}");
        assertThat(codec.encode(codec.decode(lines.get(0)))).isEqualTo(lines.get(0));
    }

    @Test
    void unsupportedColumnTypesFromARealCatalogAreRefusedNamingTheType() throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE odd (id integer, price money, span interval, ip inet)");
        }
        List<PgColumn> columns = new ArrayList<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT a.attname, format_type(a.atttypid, a.atttypmod) FROM pg_attribute a "
                        + "WHERE a.attrelid = 'odd'::regclass AND a.attnum > 0 ORDER BY a.attnum")) {
            while (rs.next()) {
                columns.add(new PgColumn(rs.getString(1), rs.getString(2)));
            }
        }

        assertThatThrownBy(() -> new PgRowCodec(columns)).isInstanceOf(UnsupportedColumnTypeException.class)
                .hasMessageContaining("'price'").hasMessageContaining("'money'");
    }

    @Test
    void theCodecAcceptsTheTypeTextPostgresReportsForEverySupportedType() throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE ft (c1 smallint, c2 integer, c3 bigint, c4 numeric(10,2), c5 real, c6 double precision, "
                    + "c7 boolean, c8 text, c9 varchar(10), c10 char(3), c11 timestamp(3), c12 timestamptz(6), c13 date, "
                    + "c14 time(3), c15 uuid, c16 json, c17 jsonb, c18 bytea, c19 integer[], c20 text[], c21 numeric(5,1)[])");
        }
        List<PgColumn> columns = new ArrayList<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT a.attname, format_type(a.atttypid, a.atttypmod) FROM pg_attribute a "
                        + "WHERE a.attrelid = 'ft'::regclass AND a.attnum > 0 ORDER BY a.attnum")) {
            while (rs.next()) {
                columns.add(new PgColumn(rs.getString(1), rs.getString(2)));
            }
        }

        assertThat(columns).hasSize(21);
        assertThat(new PgRowCodec(columns).columnCount()).isEqualTo(21);
    }
}

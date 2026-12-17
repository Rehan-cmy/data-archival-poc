package com.lifetrenz.darp.archiveformat;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.jdbc.PgResultSet;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * pgjdbc can receive results in binary instead of text, but only for a server-prepared statement: the driver switches
 * after {@code prepareThreshold} executions of one PreparedStatement (default 5), or from the first execution with
 * {@code prepareThreshold=-1}. The other matrix tests use plain Statements, so they only ever saw text. Here every
 * supported type is read through a PreparedStatement executed many times, with binary transfer proven active through
 * the driver's own {@code isBinary}, and the encoded line (or the refusal) must be the same as in text mode.
 * Synthetic values only, in a throw-away server.
 */
@Testcontainers(disabledWithoutDocker = true)
class PgRowCodecBinaryTransferTest {

    /** Every type the driver can be asked to send in binary (unknown or unsupported names are ignored by the driver). */
    private static final String BINARY_TYPES = "INT2,INT4,INT8,FLOAT4,FLOAT8,NUMERIC,BOOL,TEXT,VARCHAR,BPCHAR,DATE,TIME,"
            + "TIMESTAMP,TIMESTAMPTZ,UUID,BYTEA,"
            + "INT2_ARRAY,INT4_ARRAY,INT8_ARRAY,FLOAT4_ARRAY,FLOAT8_ARRAY,NUMERIC_ARRAY,BOOL_ARRAY,TEXT_ARRAY,"
            + "VARCHAR_ARRAY,BPCHAR_ARRAY,UUID_ARRAY";

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    private static Connection admin;
    private static Connection text;
    private static Connection byDefault;
    private static Connection forced;
    private static final AtomicInteger TABLES = new AtomicInteger();
    private static final Map<String, String> BINARY_REPORT = new LinkedHashMap<>();

    private record Read(boolean binary, String outcome) {
    }

    private static Connection connect(String... keyValues) throws SQLException {
        Properties props = new Properties();
        props.setProperty("user", PG.getUsername());
        props.setProperty("password", PG.getPassword());
        for (int i = 0; i < keyValues.length; i += 2) {
            props.setProperty(keyValues[i], keyValues[i + 1]);
        }
        return DriverManager.getConnection(PG.getJdbcUrl(), props);
    }

    @BeforeAll
    static void openConnections() throws SQLException {
        admin = connect("binaryTransfer", "false");
        try (Statement st = admin.createStatement()) {
            st.execute("CREATE TYPE mood AS ENUM ('sad', 'ok', 'happy')");
        }
        text = connect("binaryTransfer", "false");
        byDefault = connect(); // binary transfer on, prepareThreshold 5
        forced = connect("prepareThreshold", "-1", "binaryTransferEnable", BINARY_TYPES);
    }

    @AfterAll
    static void close() throws SQLException {
        for (Connection c : List.of(forced, byDefault, text, admin)) {
            c.close();
        }
        BINARY_REPORT.forEach((k, v) -> System.out.println("T08-BINARY: " + k + " -> " + v));
    }

    private static boolean isBinary(ResultSet rs, int column) throws Exception {
        PgResultSet pg = rs.unwrap(PgResultSet.class);
        Method method = PgResultSet.class.getDeclaredMethod("isBinary", int.class);
        method.setAccessible(true);
        return (boolean) method.invoke(pg, column);
    }

    /** One table with one column and one row, made through the text-only admin connection. */
    private static String table(String type, String expression) throws SQLException {
        String name = "bin_" + TABLES.incrementAndGet();
        try (Statement st = admin.createStatement()) {
            st.execute("CREATE TABLE " + name + " (v " + type + ")");
            st.execute("INSERT INTO " + name + " VALUES (" + expression + ")");
        }
        return name;
    }

    /** Runs the same PreparedStatement {@code executions} times and encodes the row each time. */
    private static List<Read> readMany(Connection c, String table, PgRowCodec codec, int executions) throws Exception {
        List<Read> reads = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT v FROM " + table)) {
            for (int i = 0; i < executions; i++) {
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                    boolean binary = isBinary(rs, 1);
                    String outcome;
                    try {
                        outcome = "LINE " + codec.encode(rs);
                    } catch (RecordCodecException e) {
                        outcome = "REFUSED " + e.getMessage();
                    } catch (RuntimeException | SQLException | StackOverflowError e) {
                        outcome = "ERROR " + e.getClass().getSimpleName();
                    }
                    reads.add(new Read(binary, outcome));
                }
            }
        }
        return reads;
    }

    private static String textOutcome(String table, PgRowCodec codec) throws Exception {
        List<Read> reads = readMany(text, table, codec, 8);
        assertThat(reads).as("the text-only connection never receives binary").allMatch(r -> !r.binary());
        assertThat(reads.stream().map(Read::outcome).distinct()).hasSize(1);
        return reads.get(0).outcome();
    }

    /** What one value did in the three modes. {@code problem} is null when all outcomes were the same. */
    private record Compared(String problem, boolean defaultWentBinary, boolean forcedWasBinary, String textOutcome) {
    }

    /** On the forced connection every supported type is enabled for binary except json, jsonb and enums (text only). */
    private static boolean forcedExpectedBinary(String type, boolean enumType) {
        return !enumType && !type.startsWith("json");
    }

    /** What the driver sends in binary by default (after prepareThreshold): numbers, temporal types, uuid, bytea and most arrays. */
    private static boolean defaultExpectedBinary(String type, boolean enumType) {
        if (enumType || type.startsWith("json") || type.startsWith("boolean") || type.startsWith("char")
                || type.startsWith("text") && !type.endsWith("[]") || type.startsWith("varchar") && !type.endsWith("[]")) {
            return false;
        }
        if (type.endsWith("[]")) {
            return type.startsWith("smallint") || type.startsWith("integer") || type.startsWith("bigint")
                    || type.startsWith("real") || type.startsWith("double") || type.startsWith("text")
                    || type.startsWith("varchar");
        }
        return true;
    }

    private static String shortText(String s) {
        return s.length() > 90 ? s.substring(0, 90) + "..." : s;
    }

    /**
     * Reads the value in text mode, with the defaults (past prepareThreshold) and forced binary; every outcome must be
     * the same as in text mode.
     */
    private static Compared compare(String type, String expression, boolean enumType) throws Exception {
        String table = table(type, expression);
        PgRowCodec codec = new PgRowCodec(List.of(new PgColumn("v", type, enumType)));
        String expected = textOutcome(table, codec);

        List<Read> defaults = readMany(byDefault, table, codec, 10);
        List<Read> forcedReads = readMany(forced, table, codec, 4);

        List<String> problems = new ArrayList<>();
        for (Read r : defaults) {
            if (!r.outcome().equals(expected)) {
                problems.add("default connection (binary=" + r.binary() + ") gave " + shortText(r.outcome()));
                break;
            }
        }
        for (Read r : forcedReads) {
            if (!r.outcome().equals(expected)) {
                problems.add("forced binary (binary=" + r.binary() + ") gave " + shortText(r.outcome()));
                break;
            }
        }
        boolean defaultBinary = defaults.stream().anyMatch(Read::binary);
        boolean forcedBinary = forcedReads.stream().allMatch(Read::binary);
        // an unexpected exception (anything that is neither a line nor a RecordCodecException refusal) is a failure
        // in every mode, even when all modes fail the same way
        if (expected.startsWith("ERROR")) {
            problems.add("text mode gave an unexpected " + expected);
        }
        for (Read r : defaults) {
            if (r.outcome().startsWith("ERROR")) {
                problems.add("default connection gave an unexpected " + r.outcome());
                break;
            }
        }
        for (Read r : forcedReads) {
            if (r.outcome().startsWith("ERROR")) {
                problems.add("forced binary gave an unexpected " + r.outcome());
                break;
            }
        }
        // binary mode must really have been active in every case where the driver is able to use it
        if (forcedBinary != forcedExpectedBinary(type, enumType)) {
            problems.add("forced connection binary=" + forcedBinary + ", expected " + forcedExpectedBinary(type, enumType));
        }
        if (defaultBinary != defaultExpectedBinary(type, enumType)) {
            problems.add("default connection binary after the threshold=" + defaultBinary + ", expected "
                    + defaultExpectedBinary(type, enumType));
        }
        BINARY_REPORT.put(type + " " + expression, "default connection binary after threshold: " + defaultBinary
                + ", forced binary every time: " + forcedBinary + ", outcome " + shortText(expected));
        String problem = problems.isEmpty() ? null
                : type + " " + expression + ": text gave " + shortText(expected) + "; " + String.join("; ", problems);
        return new Compared(problem, defaultBinary, forcedBinary, expected);
    }

    // ---- arrays whose lower bound is not 1, every supported element type ------------------------------------------

    private static final List<String[]> BOUNDS_ARRAYS = List.of(
            new String[] {"smallint[]", "'[0:1]={1,2}'::smallint[]"},
            new String[] {"integer[]", "'[0:2]={10,20,30}'::integer[]"},
            new String[] {"integer[]", "'[1:2][0:1]={{1,2},{3,4}}'::integer[]"},
            new String[] {"integer[]", "'[0:1][1:2]={{1,2},{3,4}}'::integer[]"},
            new String[] {"bigint[]", "'[2:3]={9007199254740993,-1}'::bigint[]"},
            new String[] {"numeric[]", "'[3:4]={1.50,2.5}'::numeric[]"},
            new String[] {"real[]", "'[0:1]={0.1,1}'::real[]"},
            new String[] {"double precision[]", "'[0:1]={0.1,-0}'::double precision[]"},
            new String[] {"boolean[]", "'[0:1]={t,f}'::boolean[]"},
            new String[] {"text[]", "'[0:1]={a,b}'::text[]"},
            new String[] {"varchar(5)[]", "'[5:6]={ab,cd}'::varchar(5)[]"},
            new String[] {"char(3)[]", "'[-1:0]={ab,cd}'::char(3)[]"},
            new String[] {"uuid[]", "'[0:0]={123e4567-e89b-12d3-a456-426614174000}'::uuid[]"});

    @Test
    void arraysWithALowerBoundOtherThanOneAreRefusedInTextAndInBinaryMode() throws Exception {
        List<String> problems = new ArrayList<>();
        int binaryDefault = 0;
        int binaryForced = 0;
        for (String[] c : BOUNDS_ARRAYS) {
            Compared r = compare(c[0], c[1], false);
            if (r.problem() != null) {
                problems.add(r.problem());
            }
            if (!r.textOutcome().startsWith("REFUSED") || !r.textOutcome().contains("lower bound")) {
                problems.add(c[0] + " " + c[1] + ": text mode did not refuse: " + shortText(r.textOutcome()));
            }
            binaryDefault += r.defaultWentBinary() ? 1 : 0;
            binaryForced += r.forcedWasBinary() ? 1 : 0;
        }
        assertThat(problems).as("arrays that were not refused or differ between text and binary").isEmpty();
        assertThat(binaryDefault).as("arrays read in binary on the default connection").isPositive();
        assertThat(binaryForced).as("arrays read in binary with prepareThreshold=-1").isPositive();
    }

    @Test
    void binaryTransferReallyIsActiveForTheArrayTypesThePostgresDriverSupportsInBinary() throws Exception {
        for (String type : List.of("smallint[]", "integer[]", "bigint[]", "real[]", "double precision[]", "text[]",
                "varchar(5)[]")) {
            String expression = "'[0:0]={1}'::" + type;
            if (type.startsWith("text") || type.startsWith("varchar")) {
                expression = "'[0:0]={a}'::" + type;
            }
            String table = table(type, expression);
            PgRowCodec codec = new PgRowCodec(List.of(new PgColumn("v", type)));

            List<Read> defaults = readMany(byDefault, table, codec, 10);
            List<Read> forcedReads = readMany(forced, table, codec, 3);

            assertThat(defaults.get(0).binary()).as("%s first execution is text", type).isFalse();
            assertThat(defaults.get(defaults.size() - 1).binary()).as("%s binary after prepareThreshold", type).isTrue();
            assertThat(forcedReads).as("%s with prepareThreshold=-1 is binary from the first execution", type)
                    .allMatch(Read::binary);
        }
    }

    @Test
    void arraysThatStartAtOneGiveTheSameLineInTextAndInBinaryMode() throws Exception {
        String[][] normal = {
                {"smallint[]", "'{1,2,-3}'::smallint[]"}, {"integer[]", "'{1,NULL,3}'::integer[]"},
                {"integer[]", "'[1:2][1:2]={{1,2},{3,4}}'::integer[]"}, {"integer[]", "'{}'::integer[]"},
                {"integer[]", "NULL::integer[]"}, {"bigint[]", "'{9007199254740993,-9223372036854775808}'::bigint[]"},
                {"real[]", "'{0.1,1,NaN,-Infinity,-0}'::real[]"},
                {"double precision[]", "'{0.1,-0,1e300,NaN,Infinity}'::double precision[]"},
                {"boolean[]", "'{t,f,NULL}'::boolean[]"},
                {"text[]", "ARRAY['a b','c\"d','NULL',NULL,'',E'x\\ny','back\\slash','\u0645\u0631\u062d\u0628\u0627','[0:1]=x']"},
                {"varchar(5)[]", "ARRAY['ab','cd']::varchar(5)[]"}, {"char(3)[]", "ARRAY['ab','c']::char(3)[]"},
                {"uuid[]", "'{123e4567-e89b-12d3-a456-426614174000,NULL}'::uuid[]"}};
        List<String> problems = new ArrayList<>();
        for (String[] c : normal) {
            Compared r = compare(c[0], c[1], false);
            if (r.problem() != null) {
                problems.add(r.problem());
            }
        }
        assertThat(problems).as("arrays whose line differs between text and binary mode").isEmpty();
    }

    /**
     * The driver cannot read numeric[] in binary at all, and cannot read NaN or Infinity inside numeric[] in text mode
     * either. The rule: never a different line. Text mode gives the line (or fails), and binary mode gives the same
     * line or a clear refusal that names the fix (binaryTransfer=false).
     */
    @Test
    void numericArraysNeverGiveADifferentLineInBinaryModeAndAnyRefusalNamesTheFix() throws Exception {
        for (String expression : List.of("'{1.50,-0.000000001,NULL,123456789012345678901234567890.5}'::numeric[]",
                "'{1,NaN}'::numeric[]", "'{Infinity}'::numeric[]", "'{{1,2},{3,4}}'::numeric[]")) {
            String table = table("numeric[]", expression);
            PgRowCodec codec = new PgRowCodec(List.of(new PgColumn("v", "numeric[]")));
            String inText = textOutcome(table, codec);
            assertThat(inText).as("%s in text mode: a line or a refusal naming the column, never another exception",
                    expression).doesNotStartWith("ERROR");
            if (expression.contains("NaN") || expression.contains("Infinity")) {
                assertThat(inText).as("NaN or Infinity inside numeric[]").startsWith("REFUSED").contains("'v'");
            }
            for (Connection c : List.of(byDefault, forced)) {
                for (Read r : readMany(c, table, codec, 8)) {
                    boolean same = r.outcome().equals(inText);
                    boolean clearRefusal = r.binary() && r.outcome().startsWith("REFUSED")
                            && r.outcome().contains("binaryTransfer=false");
                    assertThat(same || clearRefusal).as("%s binary=%s gave %s; text gave %s", expression, r.binary(),
                            shortText(r.outcome()), shortText(inText)).isTrue();
                    assertThat(r.outcome()).as("never a line the text mode did not give").satisfiesAnyOf(
                            o -> assertThat(o).isEqualTo(inText), o -> assertThat(o).doesNotStartWith("LINE"));
                }
            }
        }
    }

    // ---- text arrays with awkward elements: fixed expected output, text and binary ------------------------------------

    private static final String EMOJI = "\ud83d\ude00";
    private static final String ARABIC = "\u0645\u0631\u062d\u0628\u0627";

    /** SQL literal for one element: E'...' with backslashes and quotes doubled, or NULL. */
    private static String sql(String raw) {
        return raw == null ? "NULL" : "E'" + raw.replace("\\", "\\\\").replace("'", "''") + "'";
    }

    /** JSON text of one element as the canonical line writes it (quote, backslash and control characters escaped). */
    private static String json(String raw, int width) {
        if (raw == null) {
            return "null";
        }
        String padded = width > 0 ? raw + " ".repeat(width - raw.codePointCount(0, raw.length())) : raw;
        return "\"" + padded.replace("\\", "\\\\").replace("\"", "\\\"").replace("\t", "\\t") + "\"";
    }

    private static String sqlArray(String cast, String... raw) {
        return "ARRAY[" + String.join(",", java.util.Arrays.stream(raw).map(PgRowCodecBinaryTransferTest::sql).toList())
                + "]::" + cast;
    }

    private static String line(int width, String... raw) {
        return "{\"v\":[" + String.join(",", java.util.Arrays.stream(raw).map(e -> json(e, width)).toList()) + "]}";
    }

    /** Reads the value in every mode and requires the line to be exactly the expected one (and no mode to differ). */
    private static Compared fixed(String type, String expression, String expectedLine) throws Exception {
        Compared r = compare(type, expression, false);
        assertThat(r.problem()).as("%s %s", type, shortText(expression)).isNull();
        assertThat(r.textOutcome()).isEqualTo("LINE " + expectedLine);
        return r;
    }

    private static final String[] AWKWARD = {"a,b", "{x}", "}{", " lead", "trail ", "  both  ", "tab\there", "x\"y",
            "back\\\"quote", "end\\", EMOJI + " emoji", ARABIC, ",", "{", "}", "", "NULL", null, "a\\b"};

    @Test
    void textArraysWithCommasBracesSpacesTabsBackslashesQuotesAndEmojiGiveTheFixedLineInEveryMode() throws Exception {
        for (String type : List.of("text[]", "varchar(30)[]")) {
            fixed(type, sqlArray(type, AWKWARD), line(0, AWKWARD));
        }
    }

    @Test
    void theAwkwardElementsAreWhatThisTestThinksTheyAre() {
        // guards the helpers: a backslash before a quote is one backslash and one quote, escaped as \\ and \"
        assertThat(json("back\\\"quote", 0)).isEqualTo("\"back\\\\\\\"quote\"");
        assertThat(sql("back\\\"quote")).isEqualTo("E'back\\\\\"quote'");
        assertThat(json("tab\there", 0)).isEqualTo("\"tab\\there\"");
    }

    @Test
    void aTwoDimensionalTextArrayWithAwkwardElementsGivesTheFixedLineInEveryMode() throws Exception {
        fixed("text[]", "ARRAY[[" + sql("a,b") + "," + sql("q\\\"") + "],[NULL," + sql(EMOJI) + "]]::text[]",
                "{\"v\":[[" + json("a,b", 0) + "," + json("q\\\"", 0) + "],[null," + json(EMOJI, 0) + "]]}");
    }

    // ---- char(n)[] in binary: the codec's own decoder ----------------------------------------------------------------

    /** Like fixed(), and proves the codec's own char(n)[] decoder ran for every read on the forced connection. */
    private static void fixedAndDecodedByTheCodec(String type, String expression, String expectedLine) throws Exception {
        long before = PgRowCodec.BINARY_CHAR_ARRAY_DECODES.get();
        fixed(type, expression, expectedLine);
        assertThat(PgRowCodec.BINARY_CHAR_ARRAY_DECODES.get() - before)
                .as("the char(n)[] raw-bytes decoder ran on each of the 4 forced binary reads of %s", shortText(expression))
                .isEqualTo(4);
    }

    @Test
    void charArraysWithNullEmojiArabicQuotesAndBackslashesAreDecodedFromBinaryAndGiveTheFixedLine() throws Exception {
        String[] raw = {"ab", null, "c\"d", "x\\y", ARABIC, EMOJI, "a,b", "{}", "\\\"", "q'r"};
        fixedAndDecodedByTheCodec("char(8)[]", sqlArray("char(8)[]", raw), line(8, raw));
    }

    @Test
    void aTwoDimensionalCharArrayIsDecodedFromBinaryInRowMajorOrder() throws Exception {
        fixedAndDecodedByTheCodec("char(3)[]", "ARRAY[['ab','cd'],['ef',NULL],[NULL,'g']]::char(3)[]",
                "{\"v\":[[\"ab \",\"cd \"],[\"ef \",null],[null,\"g  \"]]}");
    }

    @Test
    void anEmptyAndANullCharArrayAreHandledInBinary() throws Exception {
        fixedAndDecodedByTheCodec("char(3)[]", "'{}'::char(3)[]", "{\"v\":[]}");
        long before = PgRowCodec.BINARY_CHAR_ARRAY_DECODES.get();
        fixed("char(3)[]", "NULL::char(3)[]", "{\"v\":null}");
        assertThat(PgRowCodec.BINARY_CHAR_ARRAY_DECODES.get() - before).as("SQL NULL never reaches the decoder").isZero();
    }

    @Test
    void aCharArrayOfMoreThan64KilobytesIsDecodedFromBinary() throws Exception {
        int count = 30_000; // 30,000 elements of 4 + 3 bytes: about 210 KB, more than 64 KB
        StringBuilder expected = new StringBuilder("{\"v\":[");
        for (int i = 1; i <= count; i++) {
            expected.append(i > 1 ? "," : "").append(i % 5 == 0 ? "null" : "\"ab \"");
        }
        expected.append("]}");
        fixedAndDecodedByTheCodec("char(3)[]",
                "ARRAY(SELECT CASE WHEN g % 5 = 0 THEN NULL ELSE 'ab' END FROM generate_series(1," + count + ") g)::char(3)[]",
                expected.toString());
    }

    // ---- scalars: the same line in text and binary mode ------------------------------------------------------------

    @Test
    void everyScalarTypeGivesTheSameLineInTextAndInBinaryMode() throws Exception {
        String[][] scalars = {
                {"smallint", "-32768"}, {"smallint", "32767"}, {"integer", "-2147483648"}, {"integer", "2147483647"},
                {"bigint", "9007199254740993"}, {"bigint", "-9223372036854775808"}, {"bigint", "9223372036854775807"},
                {"numeric", "'1234.5000'"}, {"numeric(10,4)", "'-0.0000'"}, {"numeric", "'0.000000001'"},
                {"numeric", "'123456789012345678901234567890.123456789012345678901234567890'"},
                {"numeric", "'1e100'::numeric"}, {"numeric", "'NaN'"}, {"numeric", "'Infinity'"}, {"numeric", "'-Infinity'"},
                {"numeric", "'0'"}, {"numeric(5,2)", "'-123.40'"},
                {"real", "'0.1'"}, {"real", "'1.4e-45'"}, {"real", "'3.4028235e38'"}, {"real", "'-0'"}, {"real", "'NaN'"},
                {"real", "'-Infinity'"}, {"real", "'16777217'"},
                {"double precision", "'0.1'"}, {"double precision", "'-0'"}, {"double precision", "'4.9e-324'"},
                {"double precision", "'1.7976931348623157e308'"}, {"double precision", "'NaN'"},
                {"double precision", "'Infinity'"}, {"double precision", "'1e23'"},
                {"boolean", "true"}, {"boolean", "false"}, {"boolean", "NULL"},
                {"text", "''"}, {"text", "'  two  spaces  '"}, {"text", "E'q\"b\\\\t\\tn\\n\\u0001'"},
                {"text", "'\u0645\u0631\u062d\u0628\u0627 \u0928\u092e\u0938\u094d\u0924\u0947 \ud83d\ude00'"},
                {"varchar(5)", "'ab'"}, {"char(3)", "'a'"},
                {"timestamp without time zone", "'2024-03-31 01:30:00.123456'"},
                {"timestamp without time zone", "'0001-01-01 00:00:00'"},
                {"timestamp without time zone", "'9999-12-31 23:59:59.999999'"},
                {"timestamp without time zone", "'infinity'"}, {"timestamp without time zone", "'-infinity'"},
                {"timestamp without time zone", "'0001-12-31 23:59:59 BC'"},
                {"timestamp(3) without time zone", "'2024-01-01 00:00:00.5'"},
                {"timestamp with time zone", "'2024-06-01 12:00:00.000001+05:30'"},
                {"timestamp with time zone", "'2024-03-10 02:30:00-08'"},
                {"timestamp with time zone", "'infinity'"}, {"timestamp with time zone", "'-infinity'"},
                {"timestamp with time zone", "'0001-01-01 00:00:00+00'"},
                {"date", "'0001-01-01'"}, {"date", "'9999-12-31'"}, {"date", "'2024-02-29'"}, {"date", "'infinity'"},
                {"date", "'-infinity'"}, {"date", "'0001-12-31 BC'"},
                {"time without time zone", "'00:00:00'"}, {"time without time zone", "'23:59:59.999999'"},
                {"time without time zone", "'24:00:00'"}, {"time(3) without time zone", "'12:34:56.789'"},
                {"uuid", "'123e4567-e89b-12d3-a456-426614174000'"}, {"uuid", "'00000000-0000-0000-0000-000000000000'"},
                {"json", "'{ \"b\" : 1,  \"a\" : [1 , 2.50] , \"b\" : \"x  y\" }'"},
                {"jsonb", "'{ \"b\" : 1,  \"a\" : [1 , 2.50] , \"c\" : \"x  y\" }'"}, {"jsonb", "'123456789012345678901234567890'"},
                {"jsonb", "'null'"},
                {"bytea", "'\\x'"}, {"bytea", "'\\x00ff0a0d'"}};
        List<String> problems = new ArrayList<>();
        int binaryDefault = 0;
        for (String[] c : scalars) {
            Compared r = compare(c[0], c[1], false);
            if (r.problem() != null) {
                problems.add(r.problem());
            }
            binaryDefault += r.defaultWentBinary() ? 1 : 0;
        }
        Compared mood = compare("mood", "'happy'", true);
        if (mood.problem() != null) {
            problems.add(mood.problem());
        }
        assertThat(problems).as("scalars whose line differs between text and binary mode").isEmpty();
        assertThat(binaryDefault).as("scalars really read in binary on the default connection").isPositive();
    }

    @Test
    void whenPrepareThresholdIsMinusOneBinaryIsUsedFromTheFirstExecution() throws Exception {
        String table = table("integer", "7");
        PgRowCodec codec = new PgRowCodec(List.of(new PgColumn("v", "integer")));

        List<Read> reads = readMany(forced, table, codec, 3);

        assertThat(reads).allMatch(Read::binary);
        assertThat(reads.get(0).outcome()).isEqualTo("LINE {\"v\":7}");
    }
}

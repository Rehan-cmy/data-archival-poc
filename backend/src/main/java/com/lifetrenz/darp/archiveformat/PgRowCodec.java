package com.lifetrenz.darp.archiveformat;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.postgresql.util.PGobject;

/**
 * PostgreSQL row to canonical line and back, convention darp-pg-v1 (TDD 7.3, 7.4): keys are the column names in the
 * given (snapshot ordinal) order, every column is present (null as {@code null}), no whitespace outside strings.
 *
 * <p>A decoded row is a list of values in column order: Short, Integer, Long, BigDecimal (numeric; the strings NaN,
 * Infinity, -Infinity for the specials), Float, Double, Boolean, String (text, enum, and compact JSON text for json
 * and jsonb), LocalDateTime, OffsetDateTime (UTC), LocalDate, LocalTime, UUID, byte[], and List for arrays.</p>
 *
 * <p>Refused with {@link UnsupportedColumnTypeException} (named): any type not listed in TDD 7.3 (money, interval,
 * inet, xml, timetz, geometric, ranges, bit, domains...), and arrays whose element is temporal, json, bytea or an enum. Refused
 * with {@link RecordCodecException} (column named, value never shown): a json or jsonb value that is the JSON
 * {@code null} (the line cannot tell it from an SQL NULL), a timestamp, timestamptz or date that is infinity
 * or outside the years 1 to 9999, a time with a fraction below a microsecond (for example 24:00:00).</p>
 */
public final class PgRowCodec implements RecordCodec<List<Object>> {

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter
            .ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS").withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter TIMESTAMPTZ = DateTimeFormatter
            .ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter DATE = DateTimeFormatter
            .ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter TIME = DateTimeFormatter
            .ofPattern("HH:mm:ss.SSSSSS").withResolverStyle(ResolverStyle.STRICT);

    private record Spec(String name, String sqlType, PgType type, boolean array) {
    }

    private final List<Spec> specs;

    /** @throws UnsupportedColumnTypeException naming the first column whose type is not supported */
    public PgRowCodec(List<PgColumn> columns) {
        List<Spec> built = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (PgColumn column : columns) {
            if (!names.add(column.name())) {
                throw new IllegalArgumentException("Duplicate column name '" + column.name() + "'");
            }
            boolean array = PgType.isArray(column.sqlType());
            PgType type = column.enumType() ? PgType.ENUM : PgType.lookup(column.sqlType());
            if (type == null) {
                throw new UnsupportedColumnTypeException(column.name(), column.sqlType(), "");
            }
            if (array && !PgType.ARRAY_ELEMENTS.contains(type)) {
                throw new UnsupportedColumnTypeException(column.name(), column.sqlType(),
                        "arrays of this element type are not supported");
            }
            built.add(new Spec(column.name(), column.sqlType(), type, array));
        }
        this.specs = List.copyOf(built);
    }

    public int columnCount() {
        return specs.size();
    }

    // ---- reading from JDBC -----------------------------------------------------------------------------------
    // T10 helper (extraction path): built in T08 only so the matrix tests read real rows; T10 owns it from here on.

    /** The values of the current row, in column order. The result set must select the columns in the codec's order. */
    public List<Object> read(ResultSet rs) throws SQLException {
        if (rs.getMetaData().getColumnCount() != specs.size()) {
            throw new RecordCodecException("The result set has " + rs.getMetaData().getColumnCount()
                    + " columns; the codec has " + specs.size());
        }
        List<Object> row = new ArrayList<>(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            Spec spec = specs.get(i);
            row.add(spec.array() ? readArray(rs, i + 1, spec) : readScalar(rs, i + 1, spec));
        }
        return row;
    }

    /** Canonical line of the current row. */
    public String encode(ResultSet rs) throws SQLException {
        return encode(read(rs));
    }

    private static Object readScalar(ResultSet rs, int i, Spec spec) throws SQLException {
        Object value = switch (spec.type()) {
            case SMALLINT -> rs.getShort(i);
            case INTEGER -> rs.getInt(i);
            case BIGINT -> rs.getLong(i);
            case NUMERIC -> rs.getString(i);
            case REAL -> rs.getFloat(i);
            case DOUBLE -> rs.getDouble(i);
            case BOOLEAN -> rs.getBoolean(i);
            case TEXT -> readText(rs, i);
            case ENUM, JSON, JSONB -> rs.getString(i);
            case TIMESTAMP -> rs.getObject(i, LocalDateTime.class);
            case TIMESTAMPTZ -> rs.getObject(i, OffsetDateTime.class);
            case DATE -> rs.getObject(i, LocalDate.class);
            case TIME -> rs.getObject(i, LocalTime.class);
            case UUID -> rs.getObject(i, UUID.class);
            case BYTEA -> rs.getBytes(i);
        };
        if (rs.wasNull() || value == null) {
            return null;
        }
        if (spec.type() == PgType.NUMERIC) {
            return numericFromText((String) value, spec.name());
        }
        if (value instanceof OffsetDateTime odt) {
            requireYear(odt.getYear(), "column '" + spec.name() + "'"); // infinity arrives as OffsetDateTime.MAX/MIN
            return odt.withOffsetSameInstant(ZoneOffset.UTC);
        }
        return value;
    }

    /**
     * A text column. pgjdbc cannot read a binary-transferred char(n) (bpchar) column with getString (it calls itself
     * until the stack overflows, once prepareThreshold is passed with binary transfer enabled for bpchar), so such
     * columns are read as bytes: UTF-8 text in both modes, with the same blank padding.
     */
    private static String readText(ResultSet rs, int i) throws SQLException {
        if ("bpchar".equals(rs.getMetaData().getColumnTypeName(i))) {
            byte[] raw = rs.getBytes(i);
            return raw == null ? null : new String(raw, java.nio.charset.StandardCharsets.UTF_8);
        }
        return rs.getString(i);
    }

    private static Object readArray(ResultSet rs, int i, Spec spec) throws SQLException {
        // A JSON array cannot hold a lower bound, and the driver's array object drops it, so an array whose lower
        // bound is not 1 in some dimension would come back starting at 1: refused instead. The bounds are read from
        // the raw bytes, which are the same data in either transfer mode: in text mode PostgreSQL prints
        // "[lower:upper]=" in front of the braces only when some bound is not 1; in binary mode the header holds
        // dimension count, flags, element type and then a (size, lower bound) pair per dimension. Text can never
        // start with a zero byte, so a leading zero byte is the binary form.
        byte[] raw = rs.getBytes(i);
        if (raw == null) {
            return null;
        }
        requireLowerBoundsAreOne(raw, spec);
        java.sql.Array array = rs.getArray(i);
        if (array == null) {
            return null;
        }
        try {
            return toList(array.getArray(), spec);
        } catch (java.sql.SQLFeatureNotSupportedException e) {
            if (spec.type() == PgType.TEXT && raw.length >= 12 && raw[0] == 0
                    && java.nio.ByteBuffer.wrap(raw).getInt(8) == BPCHAR_OID) {
                BINARY_CHAR_ARRAY_DECODES.incrementAndGet();
                return decodeBinaryTextArray(raw, spec); // the driver cannot read char(n)[] in binary
            }
            throw new RecordCodecException("Column '" + spec.name() + "' of type " + spec.type().jdbcName
                    + "[] arrived in binary transfer mode, which the driver cannot read for this type; the "
                    + "extraction connection must be opened with binaryTransfer=false");
        } catch (SQLException | RuntimeException e) {
            if (spec.type() == PgType.NUMERIC && !(e instanceof RecordCodecException)) {
                // The driver cannot read NaN or Infinity inside numeric[] (it fails with its own exception).
                throw new RecordCodecException("Column '" + spec.name() + "' holds a numeric[] value that the "
                        + "driver cannot read (NaN or Infinity inside an array); it cannot be written without "
                        + "changing it");
            }
            throw e;
        } finally {
            array.free();
        }
    }

    private static final int BPCHAR_OID = 1042;

    /** How many char(n)[] values were decoded by {@link #decodeBinaryTextArray}; lets a test prove the path runs. */
    static final java.util.concurrent.atomic.AtomicLong BINARY_CHAR_ARRAY_DECODES =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * A binary char(n)[] value: header (dimension count, flags, element type, then size and lower bound per
     * dimension; the bounds were already checked) and then, in row-major order, a 4-byte length (-1 for NULL) and the
     * UTF-8 bytes of each element, blank padding included, the same text the text form gives.
     */
    /** Test entry: decodes a binary char(n)[] value (bytes as the driver receives them) for the named column. */
    static List<Object> decodeBinaryCharArray(byte[] raw, String column) {
        return decodeBinaryTextArray(raw, new Spec(column, "character(3)[]", PgType.TEXT, true));
    }

    private static List<Object> decodeBinaryTextArray(byte[] raw, Spec spec) {
        RecordCodecException unreadable = new RecordCodecException(
                "Column '" + spec.name() + "' has an array value that cannot be read");
        if (raw.length < 12) {
            throw unreadable;
        }
        java.nio.ByteBuffer in = java.nio.ByteBuffer.wrap(raw);
        int dimensions = in.getInt(0);
        if (dimensions < 0 || dimensions > 6 || raw.length < 12 + 8 * dimensions) {
            throw unreadable;
        }
        if (dimensions == 0) {
            if (raw.length != 12) {
                throw unreadable; // bytes after the header of an empty array
            }
            return new ArrayList<>();
        }
        int[] sizes = new int[dimensions];
        long elements = 1;
        for (int d = 0; d < dimensions; d++) {
            sizes[d] = in.getInt(12 + 8 * d);
            if (sizes[d] < 1) {
                throw unreadable; // PostgreSQL never stores a zero or negative dimension
            }
            elements *= sizes[d];
            if (elements > raw.length / 4) {
                throw unreadable; // every element has at least its 4-byte length
            }
        }
        in.position(12 + 8 * dimensions);
        List<Object> result;
        try {
            result = decodeLevel(in, sizes, 0);
        } catch (java.nio.BufferUnderflowException | IllegalArgumentException e) {
            throw unreadable;
        }
        if (in.hasRemaining()) {
            throw unreadable; // bytes left over after the last element
        }
        return result;
    }

    private static List<Object> decodeLevel(java.nio.ByteBuffer in, int[] sizes, int level) {
        List<Object> list = new ArrayList<>(sizes[level]);
        for (int i = 0; i < sizes[level]; i++) {
            if (level + 1 < sizes.length) {
                list.add(decodeLevel(in, sizes, level + 1));
            } else {
                int length = in.getInt();
                if (length < -1) {
                    throw new IllegalArgumentException("bad element length");
                }
                if (length == -1) {
                    list.add(null);
                } else {
                    byte[] bytes = new byte[length];
                    in.get(bytes);
                    list.add(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                }
            }
        }
        return list;
    }

    private static void requireLowerBoundsAreOne(byte[] raw, Spec spec) {
        if (raw.length == 0) {
            return;
        }
        boolean refuse;
        if (raw[0] == '[') {
            refuse = true;
        } else if (raw[0] == 0) {
            if (raw.length < 12) {
                throw new RecordCodecException("Column '" + spec.name() + "' has an array header that cannot be read");
            }
            java.nio.ByteBuffer header = java.nio.ByteBuffer.wrap(raw);
            int dimensions = header.getInt(0);
            if (dimensions < 0 || dimensions > 6 || raw.length < 12 + 8 * dimensions) {
                throw new RecordCodecException("Column '" + spec.name() + "' has an array header that cannot be read");
            }
            refuse = false;
            for (int d = 0; d < dimensions; d++) {
                if (header.getInt(12 + 8 * d + 4) != 1) {
                    refuse = true;
                }
            }
        } else {
            refuse = false;
        }
        if (refuse) {
            throw new RecordCodecException("Column '" + spec.name() + "' holds an array whose lower bound is not 1 "
                    + "in some dimension; it cannot be written without changing it");
        }
    }

    private static List<Object> toList(Object javaArray, Spec spec) {
        int length = Array.getLength(javaArray);
        List<Object> list = new ArrayList<>(length);
        for (int i = 0; i < length; i++) {
            Object element = Array.get(javaArray, i);
            if (element == null) {
                list.add(null);
            } else if (element.getClass().isArray()) {
                list.add(toList(element, spec));
            } else {
                list.add(leafFromJdbc(element, spec));
            }
        }
        return list;
    }

    private static Object leafFromJdbc(Object e, Spec spec) {
        return switch (spec.type()) {
            case SMALLINT -> ((Number) e).shortValue();
            case INTEGER -> ((Number) e).intValue();
            case BIGINT -> ((Number) e).longValue();
            case NUMERIC -> numericFromText(e.toString(), spec.name());
            case REAL -> ((Number) e).floatValue();
            case DOUBLE -> ((Number) e).doubleValue();
            case BOOLEAN -> (Boolean) e;
            case TEXT -> e.toString();
            case UUID -> (UUID) e;
            default -> throw new IllegalStateException("not an array element type");
        };
    }

    private static Object numericFromText(String text, String column) {
        if (text.equals(CanonicalFormat.NAN) || text.equals(CanonicalFormat.POSITIVE_INFINITY)
                || text.equals(CanonicalFormat.NEGATIVE_INFINITY)) {
            return text;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            throw new RecordCodecException("Column '" + column + "' has a numeric value that cannot be read");
        }
    }

    // ---- encode -----------------------------------------------------------------------------------------------

    @Override
    public String encode(List<Object> row) {
        if (row.size() != specs.size()) {
            throw new RecordCodecException("The row has " + row.size() + " values; the codec has " + specs.size()
                    + " columns");
        }
        StringBuilder out = new StringBuilder(256);
        out.append('{');
        for (int i = 0; i < specs.size(); i++) {
            Spec spec = specs.get(i);
            if (i > 0) {
                out.append(',');
            }
            CanonicalJson.string(out, spec.name(), "column name");
            out.append(':');
            try {
                appendValue(out, spec, row.get(i), spec.array());
            } catch (ClassCastException e) {
                throw new RecordCodecException("Column '" + spec.name() + "' holds a value of the wrong Java type");
            }
        }
        return out.append('}').toString();
    }

    private void appendValue(StringBuilder out, Spec spec, Object value, boolean listExpected) {
        if (value == null) {
            out.append("null");
        } else if (listExpected || value instanceof List<?> && spec.array()) {
            List<?> list = (List<?>) value;
            out.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                appendValue(out, spec, list.get(i), false);
            }
            out.append(']');
        } else {
            appendScalar(out, spec, value);
        }
    }

    private static void appendScalar(StringBuilder out, Spec spec, Object value) {
        String where = "column '" + spec.name() + "'";
        switch (spec.type()) {
            case SMALLINT -> out.append(integral(value, Short.MIN_VALUE, Short.MAX_VALUE, spec, "smallint"));
            case INTEGER -> out.append(integral(value, Integer.MIN_VALUE, Integer.MAX_VALUE, spec, "integer"));
            case BIGINT -> out.append(integral(value, Long.MIN_VALUE, Long.MAX_VALUE, spec, "bigint"));
            case NUMERIC -> {
                if (value instanceof BigDecimal d) {
                    out.append('"').append(d.toPlainString()).append('"');
                } else {
                    out.append('"').append(specialToken((String) value, where)).append('"');
                }
            }
            case REAL -> {
                float f = (Float) value;
                if (Float.isNaN(f) || Float.isInfinite(f)) {
                    out.append('"').append(nonFinite(f)).append('"');
                } else {
                    out.append(CanonicalFormat.floatText(f));
                }
            }
            case DOUBLE -> {
                double d = (Double) value;
                if (Double.isNaN(d) || Double.isInfinite(d)) {
                    out.append('"').append(nonFinite(d)).append('"');
                } else {
                    out.append(CanonicalFormat.doubleText(d));
                }
            }
            case BOOLEAN -> out.append(((Boolean) value) ? "true" : "false");
            case TEXT, ENUM -> CanonicalJson.string(out, (String) value, where);
            case TIMESTAMP -> {
                LocalDateTime t = (LocalDateTime) value;
                requireYear(t.getYear(), where);
                requireMicroseconds(t.getNano(), "Timestamp", where);
                out.append('"').append(TIMESTAMP.format(t)).append('"');
            }
            case TIMESTAMPTZ -> {
                OffsetDateTime t = ((OffsetDateTime) value).withOffsetSameInstant(ZoneOffset.UTC);
                requireYear(t.getYear(), where);
                requireMicroseconds(t.getNano(), "Timestamp", where);
                out.append('"').append(TIMESTAMPTZ.format(t)).append('"');
            }
            case DATE -> {
                LocalDate d = (LocalDate) value;
                requireYear(d.getYear(), where);
                out.append('"').append(DATE.format(d)).append('"');
            }
            case TIME -> {
                LocalTime t = (LocalTime) value;
                if (t.getNano() % 1000 != 0) {
                    throw new RecordCodecException("Time in " + where + " has a fraction below one microsecond "
                            + "(for example 24:00:00); it cannot be written without changing it");
                }
                out.append('"').append(TIME.format(t)).append('"');
            }
            case UUID -> {
                if (!(value instanceof UUID uuid)) {
                    throw wrongJavaType(spec);
                }
                out.append('"').append(uuid).append('"'); // UUID.toString is the canonical lower-case form
            }
            case JSON, JSONB -> appendJson(out, (String) value, where);
            case BYTEA -> out.append('"').append(Base64.getEncoder().encodeToString((byte[]) value)).append('"');
        }
    }

    /**
     * The value of an integer column as a long, only if it is a Byte, Short, Integer or Long inside the column's
     * range. Any other type (Double, BigDecimal, String, ...) or an out-of-range number is refused, never narrowed.
     */
    private static long integral(Object value, long min, long max, Spec spec, String sqlName) {
        long number;
        if (value instanceof Long l) {
            number = l;
        } else if (value instanceof Integer i) {
            number = i;
        } else if (value instanceof Short s) {
            number = s;
        } else if (value instanceof Byte b) {
            number = b;
        } else {
            throw wrongJavaType(spec);
        }
        if (number < min || number > max) {
            throw new RecordCodecException("Value in column '" + spec.name() + "' is outside the range of " + sqlName
                    + "; it cannot be written without changing it");
        }
        return number;
    }

    private static void requireMicroseconds(int nano, String what, String where) {
        if (nano % 1000 != 0) {
            throw new RecordCodecException(what + " in " + where + " has a fraction below one microsecond; "
                    + "it cannot be written without changing it");
        }
    }

    private static RecordCodecException wrongJavaType(Spec spec) {
        return new RecordCodecException("Column '" + spec.name() + "' holds a value of the wrong Java type");
    }

    private static String specialToken(String token, String where) {
        if (token.equals(CanonicalFormat.NAN) || token.equals(CanonicalFormat.POSITIVE_INFINITY)
                || token.equals(CanonicalFormat.NEGATIVE_INFINITY)) {
            return token;
        }
        throw new RecordCodecException("Numeric value in " + where + " is not a number or NaN/Infinity/-Infinity");
    }

    private static String nonFinite(double d) {
        return Double.isNaN(d) ? CanonicalFormat.NAN
                : d > 0 ? CanonicalFormat.POSITIVE_INFINITY : CanonicalFormat.NEGATIVE_INFINITY;
    }

    private static void requireYear(int year, String where) {
        if (year < 1 || year > 9999) {
            throw new RecordCodecException("Date or time value in " + where + " is infinity or outside the years 1 to "
                    + "9999; it cannot be written without changing it");
        }
    }

    private static void appendJson(StringBuilder out, String json, String where) {
        try (JsonParser p = CanonicalJson.FACTORY.createParser(json)) {
            if (p.nextToken() == null) {
                throw new RecordCodecException("Empty JSON value in " + where);
            }
            if (p.currentToken() == JsonToken.VALUE_NULL) {
                throw new RecordCodecException("JSON null in " + where + " cannot be told from an SQL NULL in a "
                        + "canonical line, so it cannot be written without changing it");
            }
            CanonicalJson.copyValue(p, out, where);
            if (p.nextToken() != null) {
                throw new RecordCodecException("More than one JSON value in " + where);
            }
        } catch (IOException e) {
            throw new RecordCodecException("JSON value in " + where + " is not valid JSON");
        }
    }

    // ---- decode -----------------------------------------------------------------------------------------------

    @Override
    public List<Object> decode(String line) {
        try (JsonParser p = CanonicalJson.FACTORY.createParser(line)) {
            if (p.nextToken() != JsonToken.START_OBJECT) {
                throw new RecordCodecException("A line must be a JSON object");
            }
            List<Object> row = new ArrayList<>(specs.size());
            for (Spec spec : specs) {
                if (p.nextToken() != JsonToken.FIELD_NAME || !p.currentName().equals(spec.name())) {
                    throw new RecordCodecException("Expected column '" + spec.name() + "' at this position");
                }
                p.nextToken();
                row.add(spec.array() ? readArrayValue(p, spec) : readScalarValue(p, spec));
            }
            if (p.nextToken() != JsonToken.END_OBJECT) {
                throw new RecordCodecException("The line has more fields than the codec has columns");
            }
            if (p.nextToken() != null) {
                throw new RecordCodecException("The line has content after the JSON object");
            }
            return row;
        } catch (IOException e) {
            throw new RecordCodecException("The line is not valid JSON");
        }
    }

    private static Object readArrayValue(JsonParser p, Spec spec) throws IOException {
        if (p.currentToken() == JsonToken.VALUE_NULL) {
            return null;
        }
        if (p.currentToken() != JsonToken.START_ARRAY) {
            throw wrongToken(spec);
        }
        List<Object> list = new ArrayList<>();
        while (p.nextToken() != JsonToken.END_ARRAY) {
            list.add(p.currentToken() == JsonToken.START_ARRAY ? readArrayValue(p, spec) : readScalarValue(p, spec));
        }
        return list;
    }

    private static Object readScalarValue(JsonParser p, Spec spec) throws IOException {
        JsonToken kind = p.currentToken();
        if (kind == JsonToken.VALUE_NULL) {
            return null;
        }
        try {
            return switch (spec.type()) {
                case SMALLINT -> Short.parseShort(integerText(p, spec));
                case INTEGER -> Integer.parseInt(integerText(p, spec));
                case BIGINT -> Long.parseLong(integerText(p, spec));
                case NUMERIC -> numericFromText(stringText(p, spec), spec.name());
                case REAL -> kind == JsonToken.VALUE_STRING ? (Object) (float) nonFiniteValue(p.getText(), spec)
                        : (Object) Float.parseFloat(numberText(p, spec));
                case DOUBLE -> kind == JsonToken.VALUE_STRING ? (Object) nonFiniteValue(p.getText(), spec)
                        : (Object) Double.parseDouble(numberText(p, spec));
                case BOOLEAN -> kind == JsonToken.VALUE_TRUE ? Boolean.TRUE
                        : kind == JsonToken.VALUE_FALSE ? Boolean.FALSE : fail(spec);
                case TEXT, ENUM -> stringText(p, spec);
                case TIMESTAMP -> LocalDateTime.parse(stringText(p, spec), TIMESTAMP);
                case TIMESTAMPTZ -> LocalDateTime.parse(stringText(p, spec), TIMESTAMPTZ).atOffset(ZoneOffset.UTC);
                case DATE -> LocalDate.parse(stringText(p, spec), DATE);
                case TIME -> LocalTime.parse(stringText(p, spec), TIME);
                case UUID -> UUID.fromString(stringText(p, spec));
                case JSON, JSONB -> {
                    StringBuilder json = new StringBuilder();
                    CanonicalJson.copyValue(p, json, "column '" + spec.name() + "'");
                    yield json.toString();
                }
                case BYTEA -> Base64.getDecoder().decode(stringText(p, spec));
            };
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw new RecordCodecException("Column '" + spec.name() + "' holds a value that is not a valid "
                    + spec.sqlType());
        }
    }

    private static double nonFiniteValue(String text, Spec spec) {
        return switch (text) {
            case CanonicalFormat.NAN -> Double.NaN;
            case CanonicalFormat.POSITIVE_INFINITY -> Double.POSITIVE_INFINITY;
            case CanonicalFormat.NEGATIVE_INFINITY -> Double.NEGATIVE_INFINITY;
            default -> throw wrongToken(spec);
        };
    }

    private static String integerText(JsonParser p, Spec spec) throws IOException {
        if (p.currentToken() != JsonToken.VALUE_NUMBER_INT) {
            throw wrongToken(spec);
        }
        return p.getText();
    }

    private static String numberText(JsonParser p, Spec spec) throws IOException {
        if (p.currentToken() != JsonToken.VALUE_NUMBER_INT && p.currentToken() != JsonToken.VALUE_NUMBER_FLOAT) {
            throw wrongToken(spec);
        }
        return p.getText();
    }

    private static String stringText(JsonParser p, Spec spec) throws IOException {
        if (p.currentToken() != JsonToken.VALUE_STRING) {
            throw wrongToken(spec);
        }
        return p.getText();
    }

    private static Object fail(Spec spec) {
        throw wrongToken(spec);
    }

    private static RecordCodecException wrongToken(Spec spec) {
        return new RecordCodecException("Column '" + spec.name() + "' has a JSON value of the wrong kind for "
                + spec.sqlType());
    }

    // ---- binding for restore ----------------------------------------------------------------------------------
    // T13 helper (restore path): built in T08 only so the matrix tests can store a decoded row and read it back;
    // T13 owns it from here on.

    /** Sets the row's values as parameters {@code firstIndex...} of the statement (restore path, T13). */
    public void bind(PreparedStatement ps, int firstIndex, List<Object> row) throws SQLException {
        for (int i = 0; i < specs.size(); i++) {
            Spec spec = specs.get(i);
            int index = firstIndex + i;
            Object value = row.get(i);
            if (value == null) {
                ps.setNull(index, spec.array() ? Types.ARRAY : sqlTypeCode(spec.type()));
            } else if (spec.array()) {
                ps.setArray(index, ps.getConnection().createArrayOf(spec.type().jdbcName, toJdbcArray((List<?>) value)));
            } else {
                bindScalar(ps, index, spec, value);
            }
        }
    }

    private static Object[] toJdbcArray(List<?> list) {
        Object[] out = new Object[list.size()];
        for (int i = 0; i < out.length; i++) {
            Object e = list.get(i);
            out[i] = e instanceof List<?> nested ? toJdbcArray(nested)
                    : e instanceof String s && isNumericToken(s) ? numericParameter(s) : e;
        }
        return out;
    }

    private static boolean isNumericToken(String s) {
        return s.equals(CanonicalFormat.NAN) || s.equals(CanonicalFormat.POSITIVE_INFINITY)
                || s.equals(CanonicalFormat.NEGATIVE_INFINITY);
    }

    private static Object numericParameter(String token) {
        return nonFiniteValue(token, null);
    }

    private static void bindScalar(PreparedStatement ps, int i, Spec spec, Object value) throws SQLException {
        switch (spec.type()) {
            case SMALLINT -> ps.setShort(i, (Short) value);
            case INTEGER -> ps.setInt(i, (Integer) value);
            case BIGINT -> ps.setLong(i, (Long) value);
            case NUMERIC -> {
                if (value instanceof BigDecimal d) {
                    ps.setBigDecimal(i, d);
                } else {
                    ps.setDouble(i, nonFiniteValue((String) value, spec));
                }
            }
            case REAL -> ps.setFloat(i, (Float) value);
            case DOUBLE -> ps.setDouble(i, (Double) value);
            case BOOLEAN -> ps.setBoolean(i, (Boolean) value);
            case TEXT -> ps.setString(i, (String) value);
            case ENUM -> ps.setObject(i, value, Types.OTHER);
            case TIMESTAMP, TIMESTAMPTZ, DATE, TIME, UUID -> ps.setObject(i, value);
            case JSON, JSONB -> {
                PGobject json = new PGobject();
                json.setType(spec.type() == PgType.JSON ? "json" : "jsonb");
                json.setValue((String) value);
                ps.setObject(i, json);
            }
            case BYTEA -> ps.setBytes(i, (byte[]) value);
        }
    }

    private static int sqlTypeCode(PgType type) {
        return switch (type) {
            case SMALLINT -> Types.SMALLINT;
            case INTEGER -> Types.INTEGER;
            case BIGINT -> Types.BIGINT;
            case NUMERIC -> Types.NUMERIC;
            case REAL -> Types.REAL;
            case DOUBLE -> Types.DOUBLE;
            case BOOLEAN -> Types.BOOLEAN;
            case TEXT -> Types.VARCHAR;
            case BYTEA -> Types.BINARY;
            case TIMESTAMP -> Types.TIMESTAMP;
            case TIMESTAMPTZ -> Types.TIMESTAMP_WITH_TIMEZONE;
            case DATE -> Types.DATE;
            case TIME -> Types.TIME;
            case UUID, JSON, JSONB, ENUM -> Types.OTHER;
        };
    }
}

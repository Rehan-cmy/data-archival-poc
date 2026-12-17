package com.lifetrenz.darp.archiveformat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * T08 review item 4: {@code encode(List)} takes hand-built rows, so it must refuse a wrong Java type, an integer
 * outside the column's range, a time value finer than a microsecond and anything that is not a UUID in a uuid column.
 * It must never truncate, narrow or write a value as something else. The error names the column and never the value.
 */
class PgRowCodecStrictEncodeTest {

    private static PgRowCodec codec(String type) {
        return new PgRowCodec(List.of(new PgColumn("c", type)));
    }

    private static void refused(String type, Object value) {
        assertThatThrownBy(() -> codec(type).encode(Arrays.asList(value)))
                .as("%s column given %s", type, value == null ? "null" : value.getClass().getSimpleName())
                .isInstanceOf(RecordCodecException.class).hasMessageContaining("'c'")
                .hasMessageNotContaining("123456789").hasMessageNotContaining("SECRET");
    }

    private static String encoded(String type, Object value) {
        return codec(type).encode(Arrays.asList(value));
    }

    // ---- integers ------------------------------------------------------------------------------------------------

    @Test
    void integersOutsideTheRangeOfTheColumnAreRefusedNotWritten() {
        refused("smallint", 100_000L);
        refused("smallint", 32_768);
        refused("smallint", -32_769);
        refused("integer", 2_147_483_648L);
        refused("integer", -2_147_483_649L);
        refused("smallint[]", List.of((short) 1, 70_000));
        refused("integer[]", List.of(1, 5_000_000_000L));
    }

    @Test
    void theBoundariesOfEveryIntegerColumnAreAccepted() {
        assertThat(encoded("smallint", (short) 32_767)).isEqualTo("{\"c\":32767}");
        assertThat(encoded("smallint", -32_768)).isEqualTo("{\"c\":-32768}");
        assertThat(encoded("integer", Integer.MIN_VALUE)).isEqualTo("{\"c\":-2147483648}");
        assertThat(encoded("integer", 7L)).isEqualTo("{\"c\":7}");
        assertThat(encoded("bigint", Long.MAX_VALUE)).isEqualTo("{\"c\":9223372036854775807}");
        assertThat(encoded("bigint", 5)).isEqualTo("{\"c\":5}");
    }

    @Test
    void aNonIntegerJavaTypeIsRefusedForAnIntegerColumnInsteadOfBeingTruncated() {
        refused("smallint", 1.5d);
        refused("integer", 1.9f);
        refused("bigint", 1000.0d);
        refused("bigint", new BigDecimal("12"));
        refused("bigint", BigInteger.TEN);
        refused("integer", "12");
        refused("integer", true);
        refused("integer[]", List.of(1, 2.5d));
    }

    // ---- other wrong types -------------------------------------------------------------------------------------------

    @Test
    void everyOtherWrongJavaTypeIsRefused() {
        refused("numeric", 1.5d);
        refused("numeric", 12L);
        refused("real", 0.1d);
        refused("double precision", 0.1f);
        refused("boolean", "true");
        refused("text", 12);
        refused("bytea", "abc");
        refused("jsonb", 12);
        refused("timestamp without time zone", "2024-01-01T00:00:00.000000");
        refused("date", LocalDateTime.of(2024, 1, 1, 0, 0));
        refused("text[]", List.of("a", 5));
        refused("text[]", "not a list");
        refused("text", List.of("a"));
    }

    // ---- sub-microsecond time ------------------------------------------------------------------------------------------

    @Test
    void aTimestampFinerThanAMicrosecondIsRefusedNotTruncated() {
        refused("timestamp without time zone", LocalDateTime.of(2024, 1, 1, 0, 0, 0, 1));
        refused("timestamp without time zone", LocalDateTime.of(2024, 1, 1, 0, 0, 0, 123_456_789));
        refused("timestamp with time zone", OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 999, ZoneOffset.UTC));
        refused("timestamp with time zone", OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 1, ZoneOffset.ofHours(5)));
    }

    @Test
    void aTimestampOfExactlyOneMicrosecondOrMoreIsKept() {
        assertThat(encoded("timestamp without time zone", LocalDateTime.of(2024, 1, 1, 0, 0, 0, 1_000)))
                .isEqualTo("{\"c\":\"2024-01-01T00:00:00.000001\"}");
        assertThat(encoded("timestamp without time zone", LocalDateTime.of(2024, 1, 1, 0, 0, 0, 123_456_000)))
                .isEqualTo("{\"c\":\"2024-01-01T00:00:00.123456\"}");
        assertThat(encoded("timestamp with time zone", OffsetDateTime.of(2024, 1, 1, 5, 0, 0, 0, ZoneOffset.ofHours(5))))
                .isEqualTo("{\"c\":\"2024-01-01T00:00:00.000000Z\"}");
        assertThat(encoded("date", LocalDate.of(2024, 2, 29))).isEqualTo("{\"c\":\"2024-02-29\"}");
    }

    // ---- uuid ------------------------------------------------------------------------------------------------------------

    @Test
    void aUuidColumnAcceptsOnlyAUuidAndNeverWritesAStringAsItIs() {
        refused("uuid", "not-a-uuid");
        refused("uuid", "123e4567-e89b-12d3-a456-426614174000"); // right text, wrong type
        refused("uuid", "x\",\"injected\":\"SECRET");
        refused("uuid", 12);
        refused("uuid[]", List.of("123e4567-e89b-12d3-a456-426614174000"));
        assertThat(encoded("uuid", UUID.fromString("123e4567-e89b-12d3-a456-426614174000")))
                .isEqualTo("{\"c\":\"123e4567-e89b-12d3-a456-426614174000\"}");
    }

    // ---- what is not touched -----------------------------------------------------------------------------------------------

    @Test
    void correctlyTypedRowsAndNullsAreUnchanged() {
        PgRowCodec codec = new PgRowCodec(List.of(new PgColumn("a", "smallint"), new PgColumn("b", "text"),
                new PgColumn("n", "numeric(10,2)"), new PgColumn("t", "timestamp without time zone"),
                new PgColumn("u", "uuid"), new PgColumn("arr", "integer[]")));
        List<Object> row = new ArrayList<>(Arrays.asList((short) 3, "x", new BigDecimal("1.50"),
                LocalDateTime.of(2024, 1, 2, 3, 4, 5, 6_000), UUID.fromString("123e4567-e89b-12d3-a456-426614174000"),
                Arrays.asList(1, null, 3)));

        String line = codec.encode(row);

        assertThat(line).isEqualTo("{\"a\":3,\"b\":\"x\",\"n\":\"1.50\",\"t\":\"2024-01-02T03:04:05.000006\","
                + "\"u\":\"123e4567-e89b-12d3-a456-426614174000\",\"arr\":[1,null,3]}");
        assertThat(codec.encode(codec.decode(line))).isEqualTo(line);
        assertThat(codec.encode(Arrays.asList(null, null, null, null, null, null)))
                .isEqualTo("{\"a\":null,\"b\":null,\"n\":null,\"t\":null,\"u\":null,\"arr\":null}");
    }
}

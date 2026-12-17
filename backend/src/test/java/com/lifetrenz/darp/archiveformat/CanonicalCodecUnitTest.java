package com.lifetrenz.darp.archiveformat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.bson.BsonDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Codec rules that need no database: golden lines, escaping, floats, hash, unsupported types, strict decode. */
class CanonicalCodecUnitTest {

    private static PgRowCodec codec(String... nameAndType) {
        List<PgColumn> columns = new ArrayList<>();
        for (int i = 0; i < nameAndType.length; i += 2) {
            columns.add(new PgColumn(nameAndType[i], nameAndType[i + 1]));
        }
        return new PgRowCodec(columns);
    }

    // ---- record hash ---------------------------------------------------------------------------------------------

    @Test
    void theHashIsSha256HexOfTheUtf8BytesWithoutTheNewline() {
        assertThat(RecordHasher.hash("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(CanonicalFormat.HASH_INCLUDES_NEWLINE).isFalse();
        assertThat(RecordHasher.hash("abc")).isNotEqualTo(RecordHasher.hash("abc\n".getBytes(StandardCharsets.UTF_8)));
        assertThat(RecordHasher.hash("é".getBytes(StandardCharsets.UTF_8))).isEqualTo(RecordHasher.hash("é"));
    }

    @Test
    void aLineWithALineBreakCannotBeHashed() {
        assertThatThrownBy(() -> RecordHasher.hash("a\nb")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RecordHasher.hash("a\rb")).isInstanceOf(IllegalArgumentException.class);
    }

    // ---- string escaping (decision 9: only quote, backslash and control characters) ------------------------------

    @Test
    void onlyQuoteBackslashAndControlCharactersAreEscaped() {
        PgRowCodec c = codec("t", "text");
        String text = "q\" b\\ \b\t\n\f\r \u0001\u001f \u007f   é ا न 😀 / <>&'  two  spaces ";

        String line = c.encode(List.of(text));

        assertThat(line).isEqualTo("{\"t\":\"q\\\" b\\\\ \\b\\t\\n\\f\\r \\u0001\\u001f \u007f   é ا न "
                + "😀 / <>&'  two  spaces \"}");
        assertThat(line).doesNotContain("\n").doesNotContain("\r");
        assertThat(c.decode(line).get(0)).isEqualTo(text);
        assertThat(c.encode(c.decode(line))).isEqualTo(line);
    }

    @Test
    void anUnpairedSurrogateIsRefusedNamingTheColumn() {
        PgRowCodec c = codec("t", "text");

        assertThatThrownBy(() -> c.encode(List.of("a\ud83d")))
                .isInstanceOf(RecordCodecException.class).hasMessageContaining("'t'");
    }

    @Test
    void spacesInsideJsonbStringsAreKeptAndOutsideAreRemoved() {
        PgRowCodec c = codec("j", "jsonb");

        String line = c.encode(List.of("{ \"a\" : \"x  y\" ,\n \"b\": [ 1 , 2.50 , 1E+2 , null , true ] }"));

        assertThat(line).isEqualTo("{\"j\":{\"a\":\"x  y\",\"b\":[1,2.50,1E+2,null,true]}}");
    }

    @Test
    void jsonNumbersKeepTheirDigitsAndAreNeverReadAsDouble() {
        PgRowCodec c = codec("j", "jsonb");
        String big = "123456789012345678901234567890.123456789012345678901234567890";

        assertThat(c.encode(List.of("[" + big + ",9007199254740993,1e400]")))
                .isEqualTo("{\"j\":[" + big + ",9007199254740993,1e400]}");
    }

    // ---- real and double (decision 4) --------------------------------------------------------------------------

    @Test
    void aRealIsWrittenInTheShortestFloatFormAndNeverWidenedToDouble() {
        PgRowCodec c = codec("r", "real");

        assertThat(c.encode(List.of(0.1f))).isEqualTo("{\"r\":0.1}");
        assertThat(c.encode(List.of(1.4E-45f))).isEqualTo("{\"r\":1.4E-45}");
        assertThat(c.encode(List.of(3.4028235E38f))).isEqualTo("{\"r\":3.4028235E38}");
        assertThat(c.encode(List.of(-0.0f))).isEqualTo("{\"r\":-0.0}");
        assertThat(c.encode(List.of(1.0f))).isEqualTo("{\"r\":1.0}");
        assertThat(c.encode(List.of(Float.NaN))).isEqualTo("{\"r\":\"NaN\"}");
        assertThat(c.encode(List.of(Float.POSITIVE_INFINITY))).isEqualTo("{\"r\":\"Infinity\"}");
        assertThat(c.encode(List.of(Float.NEGATIVE_INFINITY))).isEqualTo("{\"r\":\"-Infinity\"}");
        assertThat(c.encode(List.of((float) 0.1d))).isEqualTo("{\"r\":0.1}");
    }

    @Test
    void aRealReadsBackToTheSameValueForRandomAndBoundaryBitPatterns() {
        PgRowCodec c = codec("r", "real");
        Random random = new Random(42);
        List<Float> values = new ArrayList<>(List.of(0.0f, -0.0f, Float.MIN_VALUE, -Float.MIN_VALUE, Float.MIN_NORMAL,
                Float.MAX_VALUE, -Float.MAX_VALUE, 0.1f, 1.0f / 3, 16777216f, 16777217f, 1e10f, 1e-10f));
        for (int i = 0; i < 300_000; i++) {
            float f = Float.intBitsToFloat(random.nextInt());
            if (!Float.isNaN(f)) {
                values.add(f);
            }
        }

        for (float value : values) {
            float back = (Float) c.decode(c.encode(List.of(value))).get(0);
            assertThat(Float.floatToRawIntBits(back)).as("float %s", value).isEqualTo(Float.floatToRawIntBits(value));
        }
        assertThat(((Float) c.decode(c.encode(List.of(Float.NaN))).get(0))).isNaN();
    }

    @Test
    void aDoubleReadsBackToTheSameValueAndKeepsNegativeZeroAndTheNonFiniteTokens() {
        PgRowCodec c = codec("d", "double precision");
        Random random = new Random(43);
        List<Double> values = new ArrayList<>(List.of(0.0, -0.0, Double.MIN_VALUE, Double.MAX_VALUE, 0.1, 1e23, 4.9E-324));
        for (int i = 0; i < 200_000; i++) {
            double d = Double.longBitsToDouble(random.nextLong());
            if (!Double.isNaN(d)) {
                values.add(d);
            }
        }

        for (double value : values) {
            double back = (Double) c.decode(c.encode(List.of(value))).get(0);
            assertThat(Double.doubleToRawLongBits(back)).as("double %s", value).isEqualTo(Double.doubleToRawLongBits(value));
        }
        assertThat(c.encode(List.of(-0.0))).isEqualTo("{\"d\":-0.0}");
        assertThat(c.encode(List.of(Double.NEGATIVE_INFINITY))).isEqualTo("{\"d\":\"-Infinity\"}");
        assertThat(c.encode(List.of(Double.POSITIVE_INFINITY))).isEqualTo("{\"d\":\"Infinity\"}");
        assertThat(c.encode(List.of(Double.NaN))).isEqualTo("{\"d\":\"NaN\"}");
        assertThat((Double) c.decode("{\"d\":\"-Infinity\"}").get(0)).isEqualTo(Double.NEGATIVE_INFINITY);
    }

    // ---- golden lines for every type, built from Java values ----------------------------------------------------

    @Test
    void everyTypeHasTheDocumentedJsonForm() {
        PgRowCodec c = codec("a", "smallint", "b", "integer", "c", "bigint", "d", "numeric(10,4)", "e", "boolean",
                "f", "character varying(5)", "g", "timestamp without time zone", "h", "timestamp(3) with time zone",
                "i", "date", "j", "time without time zone", "k", "uuid", "l", "jsonb", "m", "bytea", "n", "integer[]");
        List<Object> row = Arrays.asList((short) -5, 7, 9007199254740993L, new BigDecimal("1234.5000"), true, "x",
                LocalDateTime.of(2024, 3, 31, 1, 30, 0, 123_456_000), OffsetDateTime.of(2024, 6, 1, 12, 0, 0, 1000,
                        ZoneOffset.ofHoursMinutes(5, 30)), LocalDate.of(1, 1, 1), LocalTime.of(23, 59, 59, 999_999_000),
                UUID.fromString("123e4567-e89b-12d3-a456-426614174000"), "{\"k\" : [1, 2]}", new byte[] {0, 1, (byte) 255},
                Arrays.asList(1, null, 3));

        String line = c.encode(row);

        assertThat(line).isEqualTo("{\"a\":-5,\"b\":7,\"c\":9007199254740993,\"d\":\"1234.5000\",\"e\":true,\"f\":\"x\","
                + "\"g\":\"2024-03-31T01:30:00.123456\",\"h\":\"2024-06-01T06:30:00.000001Z\",\"i\":\"0001-01-01\","
                + "\"j\":\"23:59:59.999999\",\"k\":\"123e4567-e89b-12d3-a456-426614174000\",\"l\":{\"k\":[1,2]},"
                + "\"m\":\"AAH/\",\"n\":[1,null,3]}");
        List<Object> back = c.decode(line);
        assertThat(c.encode(back)).isEqualTo(line);
        assertThat(RecordHasher.hash(c.encode(back))).isEqualTo(RecordHasher.hash(line));
        assertThat(back.get(2)).isEqualTo(9007199254740993L).isInstanceOf(Long.class);
        assertThat(back.get(3)).isEqualTo(new BigDecimal("1234.5000"));
        assertThat((byte[]) back.get(12)).containsExactly(0, 1, (byte) 255);
    }

    @Test
    void numericKeepsTrailingZerosAndNeverUsesExponentNotation() {
        PgRowCodec c = codec("n", "numeric");

        assertThat(c.encode(List.of(new BigDecimal("1E+3")))).isEqualTo("{\"n\":\"1000\"}");
        assertThat(c.encode(List.of(new BigDecimal("0.000000001")))).isEqualTo("{\"n\":\"0.000000001\"}");
        assertThat(c.encode(List.of(new BigDecimal("-12.50")))).isEqualTo("{\"n\":\"-12.50\"}");
        assertThat(c.encode(List.of("NaN"))).isEqualTo("{\"n\":\"NaN\"}");
        assertThat(c.encode(List.of("-Infinity"))).isEqualTo("{\"n\":\"-Infinity\"}");
        assertThatThrownBy(() -> c.encode(List.of("12"))).isInstanceOf(RecordCodecException.class);
    }

    @Test
    void nullAndEmptyAreDifferentForEveryTextLikeType() {
        PgRowCodec c = codec("t", "text", "b", "bytea", "a", "text[]");

        assertThat(c.encode(Arrays.asList(null, null, null))).isEqualTo("{\"t\":null,\"b\":null,\"a\":null}");
        assertThat(c.encode(Arrays.asList("", new byte[0], List.of()))).isEqualTo("{\"t\":\"\",\"b\":\"\",\"a\":[]}");
    }

    // ---- unsupported and unreadable values ---------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"money", "interval", "inet", "cidr", "macaddr", "xml", "time with time zone", "point", "bit(3)",
            "tsvector", "int4range", "name", "oid", "timestamp without time zone[]",
            "time without time zone[]", "date[]", "jsonb[]", "money[]", "bytea[]"})
    void anUnsupportedTypeIsRefusedAtConstructionNamingTheColumnAndTheType(String type) {
        assertThatThrownBy(() -> codec("price", type))
                .isInstanceOf(UnsupportedColumnTypeException.class)
                .hasMessageContaining("'price'").hasMessageContaining("'" + type + "'");
    }

    @Test
    void anEnumIsAcceptedOnlyWhenDeclaredAsAnEnumAndAnEnumArrayIsRefused() {
        PgRowCodec c = new PgRowCodec(List.of(new PgColumn("mood", "mood", true)));

        assertThat(c.encode(List.of("happy"))).isEqualTo("{\"mood\":\"happy\"}");
        assertThatThrownBy(() -> new PgRowCodec(List.of(new PgColumn("mood", "mood", false))))
                .isInstanceOf(UnsupportedColumnTypeException.class).hasMessageContaining("mood");
        assertThatThrownBy(() -> new PgRowCodec(List.of(new PgColumn("moods", "mood[]", true))))
                .isInstanceOf(UnsupportedColumnTypeException.class).hasMessageContaining("moods");
    }

    @Test
    void anInfiniteBcOrOutOfRangeDateIsRefusedNamingTheColumnAndNotTheValue() {
        PgRowCodec c = codec("created", "timestamp without time zone");

        assertThatThrownBy(() -> c.encode(List.of(LocalDateTime.MAX)))
                .isInstanceOf(RecordCodecException.class).hasMessageContaining("'created'").hasMessageNotContaining("999999");
        assertThatThrownBy(() -> c.encode(List.of(LocalDateTime.of(0, 12, 31, 0, 0))))
                .isInstanceOf(RecordCodecException.class).hasMessageContaining("'created'");
        assertThatThrownBy(() -> codec("t", "time without time zone").encode(List.of(LocalTime.MAX)))
                .isInstanceOf(RecordCodecException.class).hasMessageContaining("'t'");
    }

    @Test
    void decodeRefusesLinesThatDoNotMatchTheColumns() {
        PgRowCodec c = codec("a", "integer", "b", "text");

        assertThatThrownBy(() -> c.decode("{\"b\":\"x\",\"a\":1}")).isInstanceOf(RecordCodecException.class);
        assertThatThrownBy(() -> c.decode("{\"a\":1}")).isInstanceOf(RecordCodecException.class);
        assertThatThrownBy(() -> c.decode("{\"a\":1,\"b\":\"x\",\"c\":2}")).isInstanceOf(RecordCodecException.class);
        assertThatThrownBy(() -> c.decode("{\"a\":1.5,\"b\":\"x\"}")).isInstanceOf(RecordCodecException.class)
                .hasMessageContaining("'a'");
        assertThatThrownBy(() -> c.decode("{\"a\":\"1\",\"b\":\"x\"}")).isInstanceOf(RecordCodecException.class);
        assertThatThrownBy(() -> c.decode("{\"a\":1,\"b\":\"x\"} x")).isInstanceOf(RecordCodecException.class);
        assertThatThrownBy(() -> c.decode("[1]")).isInstanceOf(RecordCodecException.class);
        assertThatThrownBy(() -> c.decode("{\"a\":1,\"b\":")).isInstanceOf(RecordCodecException.class);
        assertThatThrownBy(() -> c.decode("{\"a\":99999999999,\"b\":\"x\"}")).isInstanceOf(RecordCodecException.class);
    }

    @Test
    void errorMessagesNeverContainTheValues() {
        PgRowCodec c = codec("a", "integer");

        assertThatThrownBy(() -> c.decode("{\"a\":\"SECRET-PATIENT-NAME\"}")).isInstanceOf(RecordCodecException.class)
                .hasMessageNotContaining("SECRET");
        assertThatThrownBy(() -> c.decode("{\"a\":SECRET-PATIENT-NAME}")).isInstanceOf(RecordCodecException.class)
                .hasMessageNotContaining("SECRET");
    }

    @Test
    void aJsonNullIsRefusedBecauseALineCannotTellItFromAnSqlNull() {
        PgRowCodec c = codec("j", "jsonb");

        assertThatThrownBy(() -> c.encode(List.of("null"))).isInstanceOf(RecordCodecException.class)
                .hasMessageContaining("'j'").hasMessageContaining("SQL NULL");
        assertThat(c.encode(java.util.Collections.singletonList(null))).isEqualTo("{\"j\":null}");
        assertThat(c.encode(List.of("[null]"))).isEqualTo("{\"j\":[null]}");
        assertThat(c.encode(List.of("{\"a\":null}"))).isEqualTo("{\"j\":{\"a\":null}}");
    }

    // ---- Mongo, no database ------------------------------------------------------------------------------------

    @Test
    void mongoLinesAreCompactAndKeepSpacesInsideStrings() {
        MongoDocCodec c = new MongoDocCodec();
        BsonDocument doc = BsonDocument.parse("{\"_id\": {\"$oid\": \"507f1f77bcf86cd799439011\"}, \"s\": \"a  b \", "
                + "\"n\": {\"$numberInt\": \"1\"}, \"nested\": {\"arr\": [{\"$numberLong\": \"2\"}, null, \"x y\"]}}");

        String line = c.encode(doc);

        assertThat(line).isEqualTo("{\"_id\":{\"$oid\":\"507f1f77bcf86cd799439011\"},\"s\":\"a  b \","
                + "\"n\":{\"$numberInt\":\"1\"},\"nested\":{\"arr\":[{\"$numberLong\":\"2\"},null,\"x y\"]}}");
        assertThat(c.decode(line)).isEqualTo(doc);
        assertThat(c.encode(c.decode(line))).isEqualTo(line);
    }

    @Test
    void everyBsonTypeWrittenAndReadBackIsTheSameValue() {
        MongoDocCodec c = new MongoDocCodec();
        BsonDocument doc = BsonDocument.parse("{\"a\":{\"$numberDouble\":\"1.5\"},\"b\":{\"$numberDouble\":\"NaN\"},"
                + "\"c\":{\"$numberDouble\":\"-Infinity\"},\"d\":{\"$numberDouble\":\"-0.0\"},"
                + "\"e\":{\"$numberDecimal\":\"1.50\"},\"f\":{\"$date\":{\"$numberLong\":\"-1\"}},"
                + "\"g\":{\"$binary\":{\"base64\":\"AAEC\",\"subType\":\"80\"}},"
                + "\"h\":{\"$regularExpression\":{\"pattern\":\"a.b\\\"\",\"options\":\"i\"}},"
                + "\"i\":{\"$timestamp\":{\"t\":4294967295,\"i\":1}},\"j\":{\"$minKey\":1},\"k\":{\"$maxKey\":1},"
                + "\"l\":{\"$code\":\"x\"},\"m\":{\"$code\":\"x\",\"$scope\":{\"y\":{\"$numberInt\":\"1\"}}},"
                + "\"n\":{\"$symbol\":\"s\"},\"o\":{\"$undefined\":true},"
                + "\"p\":{\"$dbPointer\":{\"$ref\":\"db.c\",\"$id\":{\"$oid\":\"507f1f77bcf86cd799439011\"}}},"
                + "\"q\":true,\"r\":null,\"s\":{},\"t\":[]}");

        String line = c.encode(doc);

        assertThat(c.decode(line)).isEqualTo(doc);
        assertThat(c.encode(c.decode(line))).isEqualTo(line);
        assertThat(line).contains("\"d\":{\"$numberDouble\":\"-0.0\"}").contains("\"subType\":\"80\"")
                .contains("{\"t\":4294967295,\"i\":1}").contains("\"s\":{},\"t\":[]");
    }

    @Test
    void theSidecarIdentityOfAnObjectIdIsTheOidObject() {
        MongoDocCodec c = new MongoDocCodec();

        assertThat(c.encodeValue(new org.bson.BsonObjectId(new org.bson.types.ObjectId("507f1f77bcf86cd799439011"))))
                .isEqualTo("{\"$oid\":\"507f1f77bcf86cd799439011\"}");
        assertThat(c.encodeValue(new org.bson.BsonInt32(5))).isEqualTo("{\"$numberInt\":\"5\"}");
        assertThat(c.encodeValue(new org.bson.BsonString("a b"))).isEqualTo("\"a b\"");
    }

    @Test
    void theUnconfirmedDefaultsLiveInOnePlaceWithTheirDecidedValues() {
        assertThat(CanonicalFormat.NEGATIVE_INFINITY).isEqualTo("-Infinity");
        assertThat(CanonicalFormat.POSITIVE_INFINITY).isEqualTo("Infinity");
        assertThat(CanonicalFormat.NAN).isEqualTo("NaN");
        assertThat(CanonicalFormat.HASH_INCLUDES_NEWLINE).isFalse();
        assertThat(CanonicalFormat.SIDECAR_FIRST_LINE_NUMBER).isEqualTo(1);
        assertThat(CanonicalFormat.ESCAPE_BELOW).isEqualTo(0x20);
        assertThat(CanonicalFormat.doubleText(-0.0)).isEqualTo("-0.0");
        assertThat(CanonicalFormat.floatText(0.1f)).isEqualTo("0.1");
        assertThat(com.lifetrenz.darp.storage.ArchiveKeys.MAX_LENGTH).isEqualTo(120);
        assertThat(com.lifetrenz.darp.storage.ObjectFolderName.HASH_LENGTH).isEqualTo(8);
    }

    @Test
    void aLineThatIsNotExtendedJsonIsRefused() {
        assertThatThrownBy(() -> new MongoDocCodec().decode("{\"a\":")).isInstanceOf(RecordCodecException.class);
    }
}

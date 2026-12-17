package com.lifetrenz.darp.archiveformat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.bson.BsonDocument;
import org.bson.BsonDouble;
import org.bson.BsonInt32;
import org.bson.BsonInt64;
import org.bson.BsonNull;
import org.bson.BsonObjectId;
import org.bson.BsonString;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

/** The identity in a sidecar line (T09 decision F): one column, written in the codec's own form for its type. */
class RecordIdentityTest {

    @Test
    void aBigintIsAJsonNumber() {
        RecordIdentity id = RecordIdentity.ofPg(9007199254740993L);
        assertThat(id.json()).isEqualTo("9007199254740993");
        assertThat(id.displayText()).isEqualTo("9007199254740993");
        assertThat(id.isLong()).isTrue();
        assertThat(id.longValue()).isEqualTo(9007199254740993L);
    }

    @Test
    void smallerIntegerTypesAreNumbersToo() {
        assertThat(RecordIdentity.ofPg(7).json()).isEqualTo("7");
        assertThat(RecordIdentity.ofPg((short) -3).json()).isEqualTo("-3");
        assertThat(RecordIdentity.ofPg(Long.MIN_VALUE).json()).isEqualTo("-9223372036854775808");
    }

    @Test
    void aTextKeyIsAQuotedStringWithTheCanonicalEscapes() {
        assertThat(RecordIdentity.ofPg("ab\"c\\d\n").json()).isEqualTo("\"ab\\\"c\\\\d\\n\"");
        assertThat(RecordIdentity.ofPg("ك€").json()).isEqualTo("\"ك€\"");
        assertThat(RecordIdentity.ofPg("ab").displayText()).isEqualTo("ab");
        assertThat(RecordIdentity.ofPg("ab").isLong()).isFalse();
    }

    @Test
    void aUuidIsAQuotedString() {
        UUID uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        assertThat(RecordIdentity.ofPg(uuid).json()).isEqualTo("\"123e4567-e89b-12d3-a456-426614174000\"");
    }

    @Test
    void anObjectIdIsTheOidObject() {
        RecordIdentity id = RecordIdentity.ofMongo(new BsonObjectId(new ObjectId("507f1f77bcf86cd799439011")));
        assertThat(id.json()).isEqualTo("{\"$oid\":\"507f1f77bcf86cd799439011\"}");
        assertThat(id.displayText()).isEqualTo("507f1f77bcf86cd799439011");
        assertThat(id.isLong()).isFalse();
    }

    @Test
    void otherMongoKeyTypesUseTheCodecsOwnForm() {
        assertThat(RecordIdentity.ofMongo(new BsonInt32(5)).json()).isEqualTo("{\"$numberInt\":\"5\"}");
        assertThat(RecordIdentity.ofMongo(new BsonInt64(5)).json()).isEqualTo("{\"$numberLong\":\"5\"}");
        assertThat(RecordIdentity.ofMongo(new BsonString("a b")).json()).isEqualTo("\"a b\"");
        assertThat(RecordIdentity.ofMongo(new BsonInt32(5)).displayText()).isEqualTo("5");
    }

    // ---- archive order (T09 fix round): number order, unsigned byte order for the rest -------------------------------

    private static int order(RecordIdentity a, RecordIdentity b) {
        return Integer.signum(a.compareInArchiveOrder(b));
    }

    @Test
    void identitiesWithTheSameTypeAndFormAreEqual() {
        assertThat(RecordIdentity.ofPg(5L)).isEqualTo(RecordIdentity.ofPg(5)).hasSameHashCodeAs(RecordIdentity.ofPg(5));
        assertThat(RecordIdentity.ofPg(5L)).isNotEqualTo(RecordIdentity.ofPg("5"));
        assertThat(RecordIdentity.ofPg("a")).isNotEqualTo(RecordIdentity.ofPg("b"));
    }

    @Test
    void numbersAreOrderedAsSignedNumbers() {
        assertThat(order(RecordIdentity.ofPg(-5L), RecordIdentity.ofPg(3L))).isEqualTo(-1);
        assertThat(order(RecordIdentity.ofPg(Long.MAX_VALUE), RecordIdentity.ofPg(Long.MIN_VALUE))).isEqualTo(1);
        assertThat(order(RecordIdentity.ofPg(7), RecordIdentity.ofPg(7L))).isZero();
    }

    @Test
    void mongoNumbersAreNumbersAndInt32AndInt64CompareByValue() {
        RecordIdentity small = RecordIdentity.ofMongo(new BsonInt32(5));
        RecordIdentity big = RecordIdentity.ofMongo(new BsonInt64(7));
        assertThat(small.isLong()).isTrue();
        assertThat(order(small, big)).isEqualTo(-1);
        assertThat(order(big, small)).isEqualTo(1);
    }

    @Test
    void textIsOrderedByUnsignedUtf8BytesNotByJavaStringOrder() {
        assertThat(order(RecordIdentity.ofPg("a"), RecordIdentity.ofPg("b"))).isEqualTo(-1);
        assertThat(order(RecordIdentity.ofPg("ab"), RecordIdentity.ofPg("abc"))).isEqualTo(-1);
        assertThat(order(RecordIdentity.ofPg("Z"), RecordIdentity.ofPg("a"))).isEqualTo(-1);
        // a byte of 0x80 or more is larger than any ASCII byte (a signed byte compare would say the opposite)
        assertThat(order(RecordIdentity.ofPg("z"), RecordIdentity.ofPg("é"))).isEqualTo(-1);
        // U+FF5E is EF BD 9E and U+1F600 is F0 9F 98 80 in UTF-8, so the first sorts first; Java's String order says the opposite
        String fullwidth = "\uFF5E";
        String emoji = new String(Character.toChars(0x1F600));
        assertThat(fullwidth.compareTo(emoji)).isPositive();
        assertThat(order(RecordIdentity.ofPg(fullwidth), RecordIdentity.ofPg(emoji))).isEqualTo(-1);
        assertThat(order(RecordIdentity.ofMongo(new BsonString("a")), RecordIdentity.ofMongo(new BsonString("b"))))
                .isEqualTo(-1);
    }

    @Test
    void uuidsAreOrderedByTheirSixteenBytesUnsignedNotByJavaUuidCompareTo() {
        UUID high = UUID.fromString("ffffffff-ffff-ffff-0000-000000000000");
        UUID low = UUID.fromString("00000000-0000-0001-0000-000000000000");
        assertThat(high.compareTo(low)).as("Java compares the signed halves").isNegative();
        assertThat(order(RecordIdentity.ofPg(high), RecordIdentity.ofPg(low))).isEqualTo(1);
        assertThat(order(RecordIdentity.ofPg(low), RecordIdentity.ofPg(high))).isEqualTo(-1);
        assertThat(order(RecordIdentity.ofPg(low), RecordIdentity.ofPg(UUID.fromString(low.toString())))).isZero();
        UUID a = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        UUID b = UUID.fromString("123e4567-e89b-12d3-a456-426614174001");
        assertThat(order(RecordIdentity.ofPg(a), RecordIdentity.ofPg(b))).isEqualTo(-1);
    }

    @Test
    void objectIdsAreOrderedByTheirTwelveBytes() {
        RecordIdentity a = RecordIdentity.ofMongo(new BsonObjectId(new ObjectId("507f1f77bcf86cd799439011")));
        RecordIdentity b = RecordIdentity.ofMongo(new BsonObjectId(new ObjectId("507f1f77bcf86cd799439012")));
        RecordIdentity top = RecordIdentity.ofMongo(new BsonObjectId(new ObjectId("ff7f1f77bcf86cd799439011")));
        assertThat(order(a, b)).isEqualTo(-1);
        assertThat(order(top, a)).isEqualTo(1);
        assertThat(order(a, a)).isZero();
    }

    @Test
    void identitiesOfDifferentTypesCannotBeCompared() {
        RecordIdentity number = RecordIdentity.ofPg(1L);
        RecordIdentity text = RecordIdentity.ofPg("1");
        RecordIdentity uuid = RecordIdentity.ofPg(UUID.fromString("123e4567-e89b-12d3-a456-426614174000"));
        RecordIdentity oid = RecordIdentity.ofMongo(new BsonObjectId(new ObjectId("507f1f77bcf86cd799439011")));
        for (RecordIdentity[] pair : new RecordIdentity[][] {{number, text}, {text, number}, {uuid, text}, {text, uuid},
                {oid, text}, {oid, uuid}, {number, oid}}) {
            assertThatThrownBy(() -> pair[0].compareInArchiveOrder(pair[1])).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("type").hasMessageNotContaining("507f1f77");
        }
    }

    @Test
    void aCompositeKeyIsRefusedClearly() {
        assertThatThrownBy(() -> RecordIdentity.ofColumns(List.of(1L, 2L)))
                .isInstanceOf(RecordCodecException.class)
                .hasMessageContaining("composite");
        assertThatThrownBy(() -> RecordIdentity.ofColumns(List.of()))
                .isInstanceOf(RecordCodecException.class)
                .hasMessageContaining("composite");
        assertThat(RecordIdentity.ofColumns(List.of(5L)).json()).isEqualTo("5");
    }

    @Test
    void typesThatAreNotIdentitiesAreRefusedWithoutPrintingTheValue() {
        for (Object bad : new Object[] {1.5d, new BigDecimal("12345.678"), true, new byte[] {1}}) {
            assertThatThrownBy(() -> RecordIdentity.ofPg(bad)).isInstanceOf(RecordCodecException.class)
                    .hasMessageNotContaining("12345").hasMessageNotContaining("1.5");
        }
        assertThatThrownBy(() -> RecordIdentity.ofPg(null)).isInstanceOf(RecordCodecException.class);
        assertThatThrownBy(() -> RecordIdentity.ofMongo(BsonNull.VALUE)).isInstanceOf(RecordCodecException.class);
        assertThatThrownBy(() -> RecordIdentity.ofMongo(new BsonDouble(1.5))).isInstanceOf(RecordCodecException.class);
        assertThatThrownBy(() -> RecordIdentity.ofMongo(new BsonDocument("a", new BsonInt32(1))))
                .isInstanceOf(RecordCodecException.class);
        assertThatThrownBy(() -> RecordIdentity.ofColumns(Arrays.asList((Object) null)))
                .isInstanceOf(RecordCodecException.class);
    }
}

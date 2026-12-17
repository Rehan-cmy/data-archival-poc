package com.lifetrenz.darp.archiveformat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonInt32;
import org.bson.BsonInt64;
import org.bson.BsonObjectId;
import org.bson.BsonString;
import org.bson.BsonValue;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

/**
 * T08 review item 1. A field name that the driver's Extended JSON parser reads as a wrapper ($oid, $numberInt, $date,
 * ...) would turn a plain sub-document into a value of another type when the line is read back, and the re-encoded
 * line would be identical, so nothing would notice. The codec must refuse such a document with a clear error. Normal
 * DBRef fields ($ref, $id, $db) must keep working. Which names count is decided by the driver's own parser, not by a
 * list in the codec, so the expectations below are computed from the driver.
 */
class MongoDocCodecWrapperNamesTest {

    private static final MongoDocCodec CODEC = new MongoDocCodec();

    private static final List<String> NAMES = List.of("$oid", "$numberInt", "$numberLong", "$numberDouble",
            "$numberDecimal", "$date", "$binary", "$type", "$uuid", "$regularExpression", "$regex", "$options", "$code",
            "$scope", "$symbol", "$timestamp", "$undefined", "$minKey", "$maxKey", "$dbPointer", "$ref", "$id", "$db",
            "$foo", "$set", "$");

    private static List<BsonValue> valuesFor() {
        return List.of(new BsonString("x"), new BsonString("507f1f77bcf86cd799439011"), new BsonInt32(1),
                new BsonInt64(2), new BsonDocument(), new BsonDocument("t", new BsonInt32(1)).append("i", new BsonInt32(2)),
                new BsonString("2020-01-01T00:00:00Z"), new BsonString("123e4567-e89b-12d3-a456-426614174000"));
    }

    /** Does the driver read {"x": <sub>} back as the same plain sub-document? */
    private static boolean driverReadsItAsPlainDocument(BsonDocument sub) {
        String json = sub.toJson(JsonWriterSettings.builder().outputMode(JsonMode.EXTENDED).build());
        try {
            BsonDocument parsed = BsonDocument.parse("{\"x\": " + json + "}");
            return sub.equals(parsed.get("x"));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static BsonDocument wrap(BsonDocument sub) {
        return new BsonDocument("_id", new BsonInt32(1)).append("x", sub);
    }

    // ---- the problem ---------------------------------------------------------------------------------------------

    @Test
    void theDriverReallyReadsASubDocumentWithAWrapperNameAsAValueOfAnotherType() {
        BsonDocument sub = new BsonDocument("$numberInt", new BsonString("5"));
        String json = "{\"_id\":{\"$numberInt\":\"1\"},\"x\":{\"$numberInt\":\"5\"}}";

        BsonDocument back = BsonDocument.parse(json);

        assertThat(back.get("x")).as("a string field named $numberInt comes back as an Int32").isEqualTo(new BsonInt32(5));
        assertThat(back.get("x")).isNotEqualTo(sub);
    }

    @Test
    void aSubDocumentWithAWrapperNameIsRefusedWithAClearErrorAndNeverWrittenAsAnotherType() {
        BsonDocument doc = wrap(new BsonDocument("$numberInt", new BsonString("SECRET-VALUE")));

        assertThatThrownBy(() -> CODEC.encode(doc)).isInstanceOf(RecordCodecException.class)
                .hasMessageContaining("Extended JSON").hasMessageNotContaining("$numberInt")
                .hasMessageNotContaining("SECRET");
    }

    @Test
    void everyNameAndValueTheDriverReadsAsAWrapperIsRefusedAndEveryOtherOneStillWorks() {
        int refused = 0;
        int accepted = 0;
        List<String> wrong = new ArrayList<>();
        for (String name : NAMES) {
            for (BsonValue value : valuesFor()) {
                BsonDocument doc = wrap(new BsonDocument(name, value));
                boolean plain = driverReadsItAsPlainDocument((BsonDocument) doc.get("x"));
                try {
                    String line = CODEC.encode(doc);
                    accepted++;
                    if (!plain) {
                        wrong.add("written although the driver reads it as a wrapper: " + name + " = " + value.getBsonType());
                    } else if (!CODEC.decode(line).equals(doc)) {
                        wrong.add("accepted but read back differently: " + name + " = " + value.getBsonType());
                    }
                } catch (RecordCodecException e) {
                    refused++;
                    if (plain) {
                        wrong.add("refused although the driver reads it as a plain document: " + name + " = "
                                + value.getBsonType());
                    }
                }
            }
        }

        assertThat(wrong).isEmpty();
        assertThat(refused).as("some names really are wrappers").isGreaterThan(40);
        assertThat(accepted).as("and some are not").isGreaterThan(0);
    }

    @Test
    void legacyWrapperFormsAreRefusedToo() {
        List<BsonDocument> legacy = List.of(
                new BsonDocument("$regex", new BsonString("a")).append("$options", new BsonString("i")),
                new BsonDocument("$binary", new BsonString("AAEC")).append("$type", new BsonString("00")),
                new BsonDocument("$date", new BsonString("2020-01-01T00:00:00Z")),
                new BsonDocument("$date", new BsonInt64(1)),
                new BsonDocument("$code", new BsonString("x")).append("$scope", new BsonDocument()),
                new BsonDocument("$uuid", new BsonString("123e4567-e89b-12d3-a456-426614174000")),
                new BsonDocument("$timestamp", new BsonDocument("t", new BsonInt32(1)).append("i", new BsonInt32(2))),
                new BsonDocument("$oid", new BsonString("507f1f77bcf86cd799439011")));

        for (BsonDocument sub : legacy) {
            assertThat(driverReadsItAsPlainDocument(sub)).as("the driver reads %s as a wrapper", sub.keySet()).isFalse();
            assertThatThrownBy(() -> CODEC.encode(wrap(sub))).as(sub.keySet().toString())
                    .isInstanceOf(RecordCodecException.class);
        }
    }

    @Test
    void aWrapperNameIsRefusedAtTheTopLevelInsideArraysAndDeepInside() {
        BsonDocument top = new BsonDocument("$oid", new BsonString("507f1f77bcf86cd799439011"));
        BsonDocument inArray = new BsonDocument("_id", new BsonInt32(1))
                .append("arr", new BsonArray(List.of(new BsonInt32(1), new BsonDocument("$numberLong", new BsonString("7")))));
        BsonDocument deep = new BsonDocument("_id", new BsonInt32(1)).append("a", new BsonDocument("b",
                new BsonDocument("c", new BsonDocument("$numberDouble", new BsonString("1.5")))));

        for (BsonDocument doc : List.of(top, inArray, deep)) {
            assertThatThrownBy(() -> CODEC.encode(doc)).isInstanceOf(RecordCodecException.class);
        }
    }

    // ---- what must keep working ----------------------------------------------------------------------------------

    @Test
    void normalDbRefFieldsStillWork() {
        ObjectId oid = new ObjectId("507f1f77bcf86cd799439011");
        List<BsonDocument> refs = List.of(
                new BsonDocument("$ref", new BsonString("customers")).append("$id", new BsonObjectId(oid)),
                new BsonDocument("$ref", new BsonString("customers")).append("$id", new BsonObjectId(oid))
                        .append("$db", new BsonString("other")),
                new BsonDocument("$ref", new BsonString("c")).append("$id", new BsonInt32(7)),
                new BsonDocument("$ref", new BsonString("c")).append("$id", new BsonString("abc"))
                        .append("$db", new BsonString("d")),
                new BsonDocument("$ref", new BsonString("c")).append("$id", new BsonInt64(7)));

        for (BsonDocument ref : refs) {
            BsonDocument doc = new BsonDocument("_id", new BsonInt32(1)).append("owner", ref)
                    .append("list", new BsonArray(List.of(ref)));

            String line = CODEC.encode(doc);

            assertThat(line).contains("\"$ref\":\"");
            assertThat(CODEC.decode(line)).as(ref.toString()).isEqualTo(doc);
            assertThat(CODEC.encode(CODEC.decode(line))).isEqualTo(line);
        }
    }

    @Test
    void fieldNamesWithoutADollarAndDollarNamesInLaterPositionsFollowTheDriver() {
        BsonDocument later = new BsonDocument("a", new BsonInt32(1)).append("$numberInt", new BsonString("5"));
        BsonDocument plainNames = new BsonDocument("numberInt", new BsonString("5")).append("oid", new BsonString("x"));

        assertThat(CODEC.decode(CODEC.encode(wrap(plainNames)))).isEqualTo(wrap(plainNames));
        boolean driverAccepts = driverReadsItAsPlainDocument(later);
        if (driverAccepts) {
            assertThat(CODEC.decode(CODEC.encode(wrap(later)))).isEqualTo(wrap(later));
        } else {
            assertThatThrownBy(() -> CODEC.encode(wrap(later))).isInstanceOf(RecordCodecException.class);
        }
    }

    @Test
    void theErrorNeverPrintsTheFieldNameOrTheValue() {
        BsonDocument doc = wrap(new BsonDocument("$date", new BsonString("PATIENT-SECRET")));

        assertThatThrownBy(() -> CODEC.encode(doc)).isInstanceOf(RecordCodecException.class)
                .hasMessageContaining("Extended JSON").hasMessageNotContaining("$date")
                .hasMessageNotContaining("PATIENT-SECRET");
        // a field name can itself be real data: a name that starts with $ but holds an identifier
        BsonDocument named = wrap(new BsonDocument("$date", new BsonString("x")).append("$PATIENT-4711", new BsonString("y")));
        assertThatThrownBy(() -> CODEC.encode(named)).isInstanceOf(RecordCodecException.class)
                .hasMessageNotContaining("4711").hasMessageNotContaining("PATIENT");
    }
}

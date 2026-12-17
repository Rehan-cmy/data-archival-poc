package com.lifetrenz.darp.archiveformat;

import java.util.Base64;
import java.util.Map;
import org.bson.BsonBinary;
import org.bson.BsonDbPointer;
import org.bson.BsonDocument;
import org.bson.BsonRegularExpression;
import org.bson.BsonTimestamp;
import org.bson.BsonValue;
import org.bson.Document;
import org.bson.json.JsonParseException;
import org.bson.codecs.configuration.CodecRegistries;
import org.bson.codecs.DocumentCodec;

/**
 * MongoDB document to canonical line and back: MongoDB Canonical Extended JSON v2 (TDD 7.3), compact (T08 decision 5),
 * one document per line, fields in the order they are stored. Missing and null stay different, Int32 and Int64 stay
 * different ({@code $numberInt} and {@code $numberLong}).
 *
 * <p>The text is written here, not by the driver, so that the bytes (and the record hash) do not depend on the driver
 * or JDK version: the string escaping is the one shared with {@link PgRowCodec} ({@link CanonicalFormat#ESCAPE_BELOW}),
 * and spaces inside string values are never changed. Decoding uses the driver's extended-JSON parser.</p>
 */
public final class MongoDocCodec implements RecordCodec<BsonDocument> {

    /** Canonical line for a driver {@link Document}. Prefer reading as {@link BsonDocument}, which keeps every type. */
    public String encode(Document document) {
        return encode(document.toBsonDocument(BsonDocument.class,
                CodecRegistries.fromCodecs(new DocumentCodec())));
    }

    @Override
    public String encode(BsonDocument document) {
        StringBuilder out = new StringBuilder(256);
        appendDocument(out, document);
        return out.toString();
    }

    /**
     * Canonical text of one value, for example the identity in a sidecar line: an ObjectId is
     * {@code {"$oid":"..."}} (T08 decision 6), an Int32 {@code {"$numberInt":"5"}}, a string is quoted.
     */
    public String encodeValue(BsonValue value) {
        StringBuilder out = new StringBuilder(64);
        appendValue(out, value, "value");
        return out.toString();
    }

    @Override
    public BsonDocument decode(String line) {
        try {
            return BsonDocument.parse(line);
        } catch (JsonParseException e) {
            throw new RecordCodecException("The line is not valid Extended JSON");
        }
    }

    private static void appendDocument(StringBuilder out, BsonDocument document) {
        int start = out.length();
        out.append('{');
        boolean first = true;
        String dollarName = null;
        for (Map.Entry<String, BsonValue> field : document.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            if (dollarName == null && field.getKey().startsWith("$")) {
                dollarName = field.getKey();
            }
            CanonicalJson.string(out, field.getKey(), "field name");
            out.append(':');
            appendValue(out, field.getValue(), field.getKey());
        }
        out.append('}');
        if (dollarName != null) {
            requireReadsBackAsThisDocument(out.substring(start), document, dollarName);
        }
    }

    /**
     * A field name that starts with "$" may be one the driver's Extended JSON parser reads as a wrapper ($oid,
     * $numberInt, $date, ... and the legacy forms such as $regex with $options): the sub-document would come back as a
     * value of another type, and the re-encoded line would be identical, so nothing would notice. Which names count is
     * decided by the driver itself: the text is read back in place and must give the same document. Normal DBRef
     * fields ($ref, $id, $db) pass because the driver reads them as plain fields. Only documents with a "$" name pay
     * for the extra read. The error names the field, never a value.
     */
    private static void requireReadsBackAsThisDocument(String documentText, BsonDocument document, String dollarName) {
        boolean same;
        try {
            same = document.equals(BsonDocument.parse("{\"x\":" + documentText + "}").get("x"));
        } catch (RuntimeException e) {
            same = false;
        }
        if (!same) {
            throw new RecordCodecException("A document has the field name '" + printable(dollarName)
                    + "', which the Extended JSON parser reads as a type wrapper, so it would come back as another "
                    + "value; it cannot be written without changing it");
        }
    }

    private static String printable(String name) {
        StringBuilder shown = new StringBuilder();
        for (int i = 0; i < name.length() && i < 40; i++) {
            char c = name.charAt(i);
            shown.append(c >= 0x20 && c < 0x7f ? c : '?');
        }
        return name.length() > 40 ? shown + "..." : shown.toString();
    }

    private static void appendValue(StringBuilder out, BsonValue value, String field) {
        switch (value.getBsonType()) {
            case DOCUMENT -> appendDocument(out, value.asDocument());
            case ARRAY -> {
                out.append('[');
                boolean first = true;
                for (BsonValue element : value.asArray()) {
                    if (!first) {
                        out.append(',');
                    }
                    first = false;
                    appendValue(out, element, field);
                }
                out.append(']');
            }
            case STRING -> CanonicalJson.string(out, value.asString().getValue(), "field '" + field + "'");
            case INT32 -> out.append("{\"$numberInt\":\"").append(value.asInt32().getValue()).append("\"}");
            case INT64 -> out.append("{\"$numberLong\":\"").append(value.asInt64().getValue()).append("\"}");
            case DOUBLE -> {
                double d = value.asDouble().getValue();
                out.append("{\"$numberDouble\":\"")
                        .append(Double.isNaN(d) ? CanonicalFormat.NAN
                                : Double.isInfinite(d)
                                        ? (d > 0 ? CanonicalFormat.POSITIVE_INFINITY : CanonicalFormat.NEGATIVE_INFINITY)
                                        : CanonicalFormat.doubleText(d))
                        .append("\"}");
            }
            case DECIMAL128 -> out.append("{\"$numberDecimal\":\"").append(value.asDecimal128().getValue().toString())
                    .append("\"}");
            case BOOLEAN -> out.append(value.asBoolean().getValue() ? "true" : "false");
            case NULL -> out.append("null");
            case OBJECT_ID -> out.append("{\"$oid\":\"").append(value.asObjectId().getValue().toHexString())
                    .append("\"}");
            case DATE_TIME -> out.append("{\"$date\":{\"$numberLong\":\"").append(value.asDateTime().getValue())
                    .append("\"}}");
            case BINARY -> {
                BsonBinary binary = value.asBinary();
                out.append("{\"$binary\":{\"base64\":\"").append(Base64.getEncoder().encodeToString(binary.getData()))
                        .append("\",\"subType\":\"").append(String.format("%02x", binary.getType() & 0xFF))
                        .append("\"}}");
            }
            case REGULAR_EXPRESSION -> {
                BsonRegularExpression regex = value.asRegularExpression();
                out.append("{\"$regularExpression\":{\"pattern\":");
                CanonicalJson.string(out, regex.getPattern(), "field '" + field + "'");
                out.append(",\"options\":");
                CanonicalJson.string(out, regex.getOptions(), "field '" + field + "'");
                out.append("}}");
            }
            case TIMESTAMP -> {
                BsonTimestamp timestamp = value.asTimestamp();
                out.append("{\"$timestamp\":{\"t\":").append(Integer.toUnsignedString(timestamp.getTime()))
                        .append(",\"i\":").append(Integer.toUnsignedString(timestamp.getInc())).append("}}");
            }
            case JAVASCRIPT -> {
                out.append("{\"$code\":");
                CanonicalJson.string(out, value.asJavaScript().getCode(), "field '" + field + "'");
                out.append('}');
            }
            case JAVASCRIPT_WITH_SCOPE -> {
                out.append("{\"$code\":");
                CanonicalJson.string(out, value.asJavaScriptWithScope().getCode(), "field '" + field + "'");
                out.append(",\"$scope\":");
                appendDocument(out, value.asJavaScriptWithScope().getScope());
                out.append('}');
            }
            case SYMBOL -> {
                out.append("{\"$symbol\":");
                CanonicalJson.string(out, value.asSymbol().getSymbol(), "field '" + field + "'");
                out.append('}');
            }
            case DB_POINTER -> {
                BsonDbPointer pointer = value.asDBPointer();
                out.append("{\"$dbPointer\":{\"$ref\":");
                CanonicalJson.string(out, pointer.getNamespace(), "field '" + field + "'");
                out.append(",\"$id\":{\"$oid\":\"").append(pointer.getId().toHexString()).append("\"}}}");
            }
            case MIN_KEY -> out.append("{\"$minKey\":1}");
            case MAX_KEY -> out.append("{\"$maxKey\":1}");
            case UNDEFINED -> out.append("{\"$undefined\":true}");
            default -> throw new RecordCodecException("Field '" + field + "' has the BSON type "
                    + value.getBsonType() + ", which the canonical format does not cover");
        }
    }
}

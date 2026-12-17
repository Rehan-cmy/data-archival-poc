package com.lifetrenz.darp.archiveformat;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.bson.BsonInt32;
import org.bson.BsonInt64;
import org.bson.BsonObjectId;
import org.bson.BsonString;
import org.bson.BsonValue;

/**
 * The identity of a record as it is written in the sidecar {@code id} field (TDD 7.5, T09 decision F): a single key
 * column in the codec's own form for its type. A numeric key is a JSON number, text and uuid are JSON strings, and a
 * MongoDB key uses the Canonical Extended JSON form ({@code {"$oid":"..."}} for an ObjectId). The TDD does not define
 * composite keys, so they are refused, never flattened.
 *
 * <p>Order (the TDD only says "keyset order"): numbers by signed value; text by unsigned UTF-8 bytes; a uuid by its 16
 * bytes, unsigned (not {@link java.util.UUID#compareTo}, which compares signed halves); an ObjectId by its 12 bytes,
 * unsigned. Identities of different types cannot be compared. The database query that feeds the writers must return the
 * same order (for PostgreSQL text keys that means {@code COLLATE "C"}; MongoDB compares strings by bytes already).</p>
 */
public final class RecordIdentity {

    private enum Kind { NUMBER, TEXT, UUID, OBJECT_ID }

    private final String json;
    private final String displayText;
    private final Long longValue;
    private final Kind kind;
    private final byte[] orderBytes;

    private RecordIdentity(String json, String displayText, Long longValue, Kind kind, byte[] orderBytes) {
        this.json = json;
        this.displayText = displayText;
        this.longValue = longValue;
        this.kind = kind;
        this.orderBytes = orderBytes;
    }

    /** A PostgreSQL key value: Long, Integer, Short, Byte (number), String or UUID (string). */
    public static RecordIdentity ofPg(Object value) {
        if (value == null) {
            throw new RecordCodecException("A record identity cannot be null");
        }
        if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
            long number = ((Number) value).longValue();
            return number(number);
        }
        if (value instanceof String || value instanceof UUID) {
            String text = value.toString();
            StringBuilder quoted = new StringBuilder();
            CanonicalJson.string(quoted, text, "the record identity");
            if (value instanceof UUID uuid) {
                byte[] bytes = ByteBuffer.allocate(16).putLong(uuid.getMostSignificantBits())
                        .putLong(uuid.getLeastSignificantBits()).array();
                return new RecordIdentity(quoted.toString(), text, null, Kind.UUID, bytes);
            }
            return new RecordIdentity(quoted.toString(), text, null, Kind.TEXT, text.getBytes(StandardCharsets.UTF_8));
        }
        throw new RecordCodecException("The type " + value.getClass().getName() + " is not supported as a record identity");
    }

    private static RecordIdentity number(long number) {
        return new RecordIdentity(Long.toString(number), Long.toString(number), number, Kind.NUMBER, null);
    }

    /** A MongoDB {@code _id}: ObjectId, String, Int32 or Int64. */
    public static RecordIdentity ofMongo(BsonValue value) {
        if (value == null) {
            throw new RecordCodecException("A record identity cannot be null");
        }
        String json = null;
        String display;
        Long number = null;
        Kind kind;
        byte[] order = null;
        if (value instanceof BsonObjectId oid) {
            display = oid.getValue().toHexString();
            kind = Kind.OBJECT_ID;
            order = HexFormat.of().parseHex(display);
        } else if (value instanceof BsonString string) {
            display = string.getValue();
            kind = Kind.TEXT;
            order = display.getBytes(StandardCharsets.UTF_8);
        } else if (value instanceof BsonInt32 int32) {
            display = Integer.toString(int32.getValue());
            kind = Kind.NUMBER;
            number = (long) int32.getValue();
        } else if (value instanceof BsonInt64 int64) {
            display = Long.toString(int64.getValue());
            kind = Kind.NUMBER;
            number = int64.getValue();
        } else {
            throw new RecordCodecException("The BSON type " + value.getBsonType() + " is not supported as a record identity");
        }
        json = new MongoDocCodec().encodeValue(value);
        return new RecordIdentity(json, display, number, kind, order);
    }

    /** The key columns of one record. Exactly one column is allowed; a composite key is not defined by the TDD. */
    public static RecordIdentity ofColumns(List<?> values) {
        if (values == null || values.size() != 1) {
            throw new RecordCodecException("A composite or empty key is not supported: the identity must be one column "
                    + "(the TDD does not define composite keys)");
        }
        return ofPg(values.get(0));
    }

    /** The text written after {@code "id":} in the sidecar line. */
    public String json() {
        return json;
    }

    /** Plain text for the manifest (firstId, lastId): the number, the string, or the ObjectId hex. */
    public String displayText() {
        return displayText;
    }

    /** True for a numeric key (PostgreSQL integer, MongoDB Int32 or Int64). */
    public boolean isLong() {
        return longValue != null;
    }

    public long longValue() {
        if (longValue == null) {
            throw new IllegalStateException("The identity is not a number");
        }
        return longValue;
    }

    /**
     * Compares in archive order (see the class comment): negative if this comes first.
     *
     * @throws IllegalArgumentException if the two identities are not of the same type
     */
    public int compareInArchiveOrder(RecordIdentity other) {
        if (kind != other.kind) {
            throw new IllegalArgumentException("Identities of different types cannot be put in order");
        }
        if (kind == Kind.NUMBER) {
            return Long.compare(longValue, other.longValue);
        }
        return Arrays.compareUnsigned(orderBytes, other.orderBytes);
    }

    /** Two identities are equal when they have the same type and the same sidecar form. */
    @Override
    public boolean equals(Object other) {
        return other instanceof RecordIdentity that && kind == that.kind && json.equals(that.json);
    }

    @Override
    public int hashCode() {
        return json.hashCode() * 31 + kind.hashCode();
    }

    @Override
    public String toString() {
        return "RecordIdentity[" + json + "]";
    }
}

package com.lifetrenz.darp.eligibility;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What a rule may know about the object: its fields and their kinds, read from a stored catalog snapshot
 * ({@code schema_snapshot.definition}). Only top-level fields are usable; nested paths (a dot) and array
 * elements ("[]") are not offered, so a rule naming one is rejected.
 */
public final class ObjectShape {

    public enum Store { POSTGRESQL, MONGODB }

    /** {@code hasInt32}/{@code hasInt64}: for a MongoDB INTEGER field, which BSON integer types the snapshot saw. */
    public record Field(String name, FieldKind kind, boolean hasInt32, boolean hasInt64) {
    }

    private final Store store;
    private final Map<String, Field> fields;
    private final Map<String, Object> definition;

    private ObjectShape(Store store, Map<String, Field> fields, Map<String, Object> definition) {
        this.store = store;
        this.fields = fields;
        this.definition = definition;
    }

    public Store store() {
        return store;
    }

    public Optional<Field> field(String name) {
        return Optional.ofNullable(name == null ? null : fields.get(name));
    }

    /** The snapshot this shape was read from (PostgreSQL identifiers come from it through SnapshotIdentifiers). */
    public Map<String, Object> definition() {
        return definition;
    }

    @SuppressWarnings("unchecked")
    public static ObjectShape fromSnapshot(Map<String, Object> definition) {
        Map<String, Field> fields = new LinkedHashMap<>();
        Object kind = definition.get("kind");
        if ("POSTGRESQL".equals(kind)) {
            for (Map<String, Object> c : (List<Map<String, Object>>) definition.get("columns")) {
                String name = (String) c.get("name");
                fields.put(name, new Field(name, pgKind((String) c.get("udt")), false, false));
            }
            return new ObjectShape(Store.POSTGRESQL, fields, definition);
        }
        if ("MONGODB".equals(kind)) {
            for (Map<String, Object> p : (List<Map<String, Object>>) definition.get("paths")) {
                String path = (String) p.get("path");
                if (path.contains(".") || path.contains("[]")) {
                    continue;
                }
                Set<String> types = new HashSet<>((List<String>) p.get("types"));
                types.remove("null");
                fields.put(path, new Field(path, mongoKind(types), types.contains("int"), types.contains("long")));
            }
            return new ObjectShape(Store.MONGODB, fields, definition);
        }
        throw new IllegalArgumentException("unknown snapshot kind");
    }

    /** bpchar (padded), floats, json, uuid and the rest are UNSUPPORTED: their equality differs between engines. */
    private static FieldKind pgKind(String udt) {
        return switch (udt) {
            case "int2", "int4", "int8" -> FieldKind.INTEGER;
            case "numeric" -> FieldKind.DECIMAL;
            case "varchar", "text" -> FieldKind.STRING;
            case "bool" -> FieldKind.BOOLEAN;
            case "date" -> FieldKind.DATE;
            case "timestamp" -> FieldKind.TIMESTAMP;
            case "timestamptz" -> FieldKind.INSTANT;
            default -> FieldKind.UNSUPPORTED;
        };
    }

    /** A field whose sampled types are mixed (other than int with long, or a number with decimal) is UNSUPPORTED. */
    private static FieldKind mongoKind(Set<String> types) {
        if (types.isEmpty()) {
            return FieldKind.UNSUPPORTED;
        }
        if (Set.of("int", "long").containsAll(types)) {
            return FieldKind.INTEGER;
        }
        if (Set.of("int", "long", "decimal").containsAll(types)) {
            return FieldKind.DECIMAL;
        }
        if (types.equals(Set.of("string"))) {
            return FieldKind.STRING;
        }
        if (types.equals(Set.of("bool"))) {
            return FieldKind.BOOLEAN;
        }
        if (types.equals(Set.of("date"))) {
            return FieldKind.INSTANT;
        }
        return FieldKind.UNSUPPORTED;
    }
}

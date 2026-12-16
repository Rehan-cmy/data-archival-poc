package com.lifetrenz.darp.catalog;

import static com.mongodb.client.model.Sorts.ascending;

import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ReadLimit;
import com.lifetrenz.darp.registry.ResolvedConnection;
import com.lifetrenz.darp.registry.SourceConnectionFactory;
import com.mongodb.MongoException;
import com.mongodb.MongoExecutionTimeoutException;
import com.mongodb.client.MongoDatabase;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonType;
import org.bson.BsonValue;
import org.bson.Document;
import org.springframework.stereotype.Component;

/**
 * MongoDB introspection. The shape is read from the FIRST {@value #SAMPLE_LIMIT} documents in _id order (not a
 * random sample), so the same data always gives the same result. A path that only appears after those documents
 * is not seen. Documents are walked in memory for paths and BSON types and are never stored or logged.
 */
@Component("mongoSchemaIntrospector")
public class MongoSchemaIntrospector implements SchemaIntrospector {

    public static final int SAMPLE_LIMIT = 500;

    private final SourceConnectionFactory connections;

    public MongoSchemaIntrospector(SourceConnectionFactory connections) {
        this.connections = connections;
    }

    @Override
    public DatabaseType type() {
        return DatabaseType.MONGODB;
    }

    @Override
    public String schemaName() {
        return "";
    }

    @Override
    public List<AvailableObject> available(ResolvedConnection connection) {
        try {
            MongoDatabase db = db(connection);
            List<String> names = new ArrayList<>();
            for (Document d : db.listCollections().filter(new Document("type", "collection"))) {
                String name = d.getString("name");
                if (!name.startsWith("system.")) {
                    names.add(name);
                }
            }
            names.sort(Comparator.naturalOrder());
            List<AvailableObject> out = new ArrayList<>();
            for (String name : names) {
                out.add(new AvailableObject("", name, db.getCollection(name).estimatedDocumentCount()));
            }
            return out;
        } catch (MongoException e) {
            throw new SourceUnavailableException(e);
        }
    }

    @Override
    public Optional<ObjectSchema> introspect(ResolvedConnection connection, String objectName) {
        return introspect(connection, objectName, ReadLimit.none());
    }

    @Override
    public Optional<ObjectSchema> introspect(ResolvedConnection connection, String objectName, ReadLimit limit) {
        // maxTime 0 means none
        long max = limit.timeoutSeconds();
        try {
            MongoDatabase db = db(connection);
            boolean exists = false;
            for (Document d : db.listCollections().filter(new Document("type", "collection"))
                    .maxTime(max, TimeUnit.SECONDS)) {
                String name = d.getString("name");
                exists |= name.equals(objectName) && !name.startsWith("system.");
            }
            if (!exists) {
                return Optional.empty();
            }
            Map<String, Set<String>> types = new TreeMap<>();
            Map<String, Integer> docsWithPath = new HashMap<>();
            int sampled = 0;
            for (BsonDocument doc : db.getCollection(objectName, BsonDocument.class)
                    .find().sort(ascending("_id")).limit(SAMPLE_LIMIT).maxTime(max, TimeUnit.SECONDS)) {
                limit.check();
                sampled++;
                Set<String> seenInDoc = new HashSet<>();
                walk("", doc, types, seenInDoc);
                for (String path : seenInDoc) {
                    docsWithPath.merge(path, 1, Integer::sum);
                }
            }
            List<Map<String, Object>> paths = new ArrayList<>();
            Map<String, Object> presence = new TreeMap<>();
            for (Map.Entry<String, Set<String>> e : types.entrySet()) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("path", e.getKey());
                p.put("types", new ArrayList<>(new TreeSet<>(e.getValue())));
                paths.add(p);
                presence.put(e.getKey(), Math.round(1000.0 * docsWithPath.get(e.getKey()) / sampled) / 10.0);
            }
            Map<String, Object> definition = new LinkedHashMap<>();
            definition.put("kind", "MONGODB");
            definition.put("database", connection.database());
            definition.put("name", objectName);
            definition.put("paths", paths);
            definition.put("indexes", indexes(db, objectName, max));
            Map<String, Object> stats = new LinkedHashMap<>();
            stats.put("sampledDocuments", sampled);
            stats.put("sampleLimit", SAMPLE_LIMIT);
            stats.put("sampleOrder", "_id ascending");
            stats.put("presencePercent", presence);
            return Optional.of(new ObjectSchema("", objectName, List.of("_id"), definition, stats));
        } catch (MongoExecutionTimeoutException e) {
            throw new SourceTimeoutException();
        } catch (MongoException e) {
            throw new SourceUnavailableException(e);
        }
    }

    private MongoDatabase db(ResolvedConnection connection) {
        return connections.mongo(connection).getDatabase(connection.database());
    }

    private static List<Map<String, Object>> indexes(MongoDatabase db, String collection, long maxSeconds) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document ix : db.getCollection(collection).listIndexes().maxTime(maxSeconds, TimeUnit.SECONDS)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", ix.getString("name"));
            List<Map<String, Object>> key = new ArrayList<>();
            for (Map.Entry<String, Object> k : ((Document) ix.get("key")).entrySet()) {
                Map<String, Object> part = new LinkedHashMap<>();
                part.put("field", k.getKey());
                part.put("direction", String.valueOf(k.getValue()));
                key.add(part);
            }
            m.put("key", key);
            m.put("unique", Boolean.TRUE.equals(ix.getBoolean("unique")));
            m.put("sparse", Boolean.TRUE.equals(ix.getBoolean("sparse")));
            Object ttl = ix.get("expireAfterSeconds");
            m.put("expireAfterSeconds", ttl == null ? null : String.valueOf(ttl));
            Object partial = ix.get("partialFilterExpression");
            m.put("partialFilter", partial == null ? null : ((Document) partial).toJson());
            out.add(m);
        }
        out.sort(Comparator.comparing(m -> (String) m.get("name")));
        return out;
    }

    private static void walk(String prefix, BsonDocument doc, Map<String, Set<String>> types, Set<String> seen) {
        for (Map.Entry<String, BsonValue> e : doc.entrySet()) {
            visit(prefix.isEmpty() ? e.getKey() : prefix + "." + e.getKey(), e.getValue(), types, seen);
        }
    }

    private static void visit(String path, BsonValue value, Map<String, Set<String>> types, Set<String> seen) {
        types.computeIfAbsent(path, p -> new TreeSet<>()).add(typeName(value.getBsonType()));
        seen.add(path);
        if (value.isDocument()) {
            walk(path, value.asDocument(), types, seen);
        } else if (value.isArray()) {
            BsonArray array = value.asArray();
            for (BsonValue item : array) {
                visit(path + "[]", item, types, seen);
            }
        }
    }

    /** BSON type as the server spells it where it differs from a plain camel-cased enum name. */
    static String typeName(BsonType t) {
        return switch (t) {
            case DOUBLE -> "double";
            case STRING -> "string";
            case DOCUMENT -> "object";
            case ARRAY -> "array";
            case BINARY -> "binData";
            case OBJECT_ID -> "objectId";
            case BOOLEAN -> "bool";
            case DATE_TIME -> "date";
            case NULL -> "null";
            case REGULAR_EXPRESSION -> "regex";
            case JAVASCRIPT -> "javascript";
            case JAVASCRIPT_WITH_SCOPE -> "javascriptWithScope";
            case INT32 -> "int";
            case TIMESTAMP -> "timestamp";
            case INT64 -> "long";
            case DECIMAL128 -> "decimal";
            case MIN_KEY -> "minKey";
            case MAX_KEY -> "maxKey";
            default -> t.name().toLowerCase(java.util.Locale.ROOT);
        };
    }
}

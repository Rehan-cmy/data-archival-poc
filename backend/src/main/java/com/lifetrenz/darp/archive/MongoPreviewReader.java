package com.lifetrenz.darp.archive;

import com.lifetrenz.darp.catalog.SourceUnavailableException;
import com.lifetrenz.darp.eligibility.MongoFilterTranslator;
import com.lifetrenz.darp.eligibility.ResolvedRule;
import com.lifetrenz.darp.org.UnprocessableException;
import com.lifetrenz.darp.registry.ReadLimit;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ResolvedConnection;
import com.lifetrenz.darp.registry.SourceConnectionFactory;
import com.mongodb.MongoCommandException;
import com.mongodb.MongoException;
import com.mongodb.MongoExecutionTimeoutException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.CountOptions;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.springframework.stereotype.Component;

/** Only aggregate, count and $collStats are used. The two counts are separate reads (no snapshot session). */
@Component
public class MongoPreviewReader implements PreviewReader {

    /** QueryExceededMemoryLimitNoDiskUseAllowed */
    private static final int MEMORY_LIMIT_EXCEEDED = 292;

    private final SourceConnectionFactory factory;

    public MongoPreviewReader(SourceConnectionFactory factory) {
        this.factory = factory;
    }

    @Override
    public DatabaseType type() {
        return DatabaseType.MONGODB;
    }

    @Override
    public Data read(ResolvedConnection connection, ResolvedRule rule, ReadLimit limit) {
        int timeoutSeconds = limit.timeoutSeconds();
        String name = (String) rule.rule().shape().definition().get("name");
        String dateField = "$" + rule.rule().definition().dateField().name();
        MongoFilterTranslator translator = new MongoFilterTranslator();
        try {
            MongoCollection<Document> collection = factory.mongo(connection).getDatabase(connection.database())
                    .getCollection(name);
            Document month = new Document("$dateToString", new Document("format", "%Y-%m").append("date", dateField)
                    .append("timezone", rule.rule().definition().cutoffZone().getId()));
            List<Month> months = new ArrayList<>();
            for (Document d : collection.aggregate(List.of(
                    new Document("$match", translator.eligible(rule)),
                    new Document("$group", new Document("_id", month).append("n", new Document("$sum", 1))
                            .append("oldest", new Document("$min", dateField))
                            .append("newest", new Document("$max", dateField))),
                    new Document("$sort", new Document("_id", 1))))
                    // no temporary files on the source; the server's default would allow them
                    .allowDiskUse(false).maxTime(timeoutSeconds, TimeUnit.SECONDS)) {
                months.add(new Month(d.getString("_id"), ((Number) d.get("n")).longValue(),
                        ((Date) d.get("oldest")).toInstant(), ((Date) d.get("newest")).toInstant()));
            }
            limit.check();
            long unresolved = collection.countDocuments(translator.unresolved(rule),
                    new CountOptions().maxTime(timeoutSeconds, TimeUnit.SECONDS));
            return new Data(months, unresolved, averageBytes(collection, timeoutSeconds));
        } catch (MongoExecutionTimeoutException e) {
            throw new PreviewTimeoutException(timeoutSeconds);
        } catch (MongoException e) {
            if (e.getCode() == MEMORY_LIMIT_EXCEEDED) {
                throw new UnprocessableException("the preview needs more memory than MongoDB allows without writing "
                        + "temporary files on the source: narrow the rule (for example with windowLowerBound)");
            }
            throw new SourceUnavailableException(e);
        }
    }

    private static Double averageBytes(MongoCollection<Document> collection, int timeoutSeconds) {
        try {
            Document stats = collection.aggregate(List.of(new Document("$collStats",
                    new Document("storageStats", new Document())))).maxTime(timeoutSeconds, TimeUnit.SECONDS).first();
            Document storage = stats == null ? null : stats.get("storageStats", Document.class);
            Object average = storage == null ? null : storage.get("avgObjSize");
            return average instanceof Number n ? n.doubleValue() : null;
        } catch (MongoCommandException e) {
            return null; // no privilege or not supported: the estimate is optional, the counts are not
        }
    }
}

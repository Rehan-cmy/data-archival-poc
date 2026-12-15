package com.lifetrenz.darp.registry;

import com.mongodb.client.MongoDatabase;
import java.util.List;
import java.util.Set;
import org.bson.Document;
import org.springframework.stereotype.Component;

@Component
public class MongoConnectionTester implements ConnectionTester {

    private static final Set<String> WRITE_ACTIONS = Set.of("insert", "update", "remove");

    private final SourceConnectionFactory factory;

    public MongoConnectionTester(SourceConnectionFactory factory) {
        this.factory = factory;
    }

    @Override
    public DatabaseType type() {
        return DatabaseType.MONGODB;
    }

    @Override
    public ConnectionTestResult test(ResolvedConnection c) {
        String version;
        String replicaSet;
        MongoDatabase db;
        try {
            db = factory.mongo(c).getDatabase(c.database());
            Document hello = db.runCommand(new Document("hello", 1));
            replicaSet = hello.getString("setName");
            version = db.runCommand(new Document("buildInfo", 1)).getString("version");
        } catch (RuntimeException e) {
            return ConnectionTestResult.unreachable(FailureReasons.describe(e));
        }
        try {
            Document status = db.runCommand(new Document("connectionStatus", 1).append("showPrivileges", true));
            Document authInfo = status.get("authInfo", Document.class);
            List<?> users = authInfo == null ? List.of() : authInfo.getList("authenticatedUsers", Object.class, List.of());
            if (users.isEmpty()) {
                return new ConnectionTestResult(true, version, replicaSet, null,
                        "no authenticated user, so privileges are unknown");
            }
            return new ConnectionTestResult(true, version, replicaSet, hasWriteAction(authInfo), null);
        } catch (RuntimeException e) {
            return new ConnectionTestResult(true, version, replicaSet, null,
                    "could not determine write privileges (" + FailureReasons.describe(e) + ")");
        }
    }

    private static boolean hasWriteAction(Document authInfo) {
        for (Document privilege : authInfo.getList("authenticatedUserPrivileges", Document.class, List.of())) {
            for (String action : privilege.getList("actions", String.class, List.of())) {
                if (WRITE_ACTIONS.contains(action)) {
                    return true;
                }
            }
        }
        return false;
    }
}

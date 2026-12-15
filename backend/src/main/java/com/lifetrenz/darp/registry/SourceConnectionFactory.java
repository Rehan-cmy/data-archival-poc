package com.lifetrenz.darp.registry;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Pools for the connections in the registry: Hikari (max 2, read-only unless the role is
 * RESTORE_TARGET) per PostgreSQL connection, one MongoClient per URI.
 */
@Component
public class SourceConnectionFactory implements DisposableBean {

    private static final int MAX_POOL_SIZE = 2;

    private final int timeoutMs;
    private final Map<String, HikariDataSource> pools = new ConcurrentHashMap<>();
    private final Map<String, MongoClient> clients = new ConcurrentHashMap<>();

    @Autowired
    public SourceConnectionFactory(DarpProperties props) {
        this(props.connectionTimeoutMs());
    }

    public SourceConnectionFactory(int timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public DataSource postgres(ResolvedConnection c) {
        String key = c.id() + ":" + java.util.Objects.hash(c.url(), c.username(), c.password(), c.role());
        return pools.computeIfAbsent(key, k -> {
            HikariConfig cfg = new HikariConfig();
            cfg.setJdbcUrl(c.url());
            cfg.setUsername(c.username());
            cfg.setPassword(c.password());
            cfg.setMaximumPoolSize(MAX_POOL_SIZE);
            cfg.setMinimumIdle(0);
            boolean readOnly = c.role() != DatabaseRole.RESTORE_TARGET;
            cfg.setReadOnly(readOnly);
            if (readOnly) {
                // pgjdbc only enforces read-only inside explicit transactions by default; "always" makes the
                // whole session read-only, so autocommit statements cannot write either.
                cfg.addDataSourceProperty("readOnlyMode", "always");
            }
            cfg.setConnectionTimeout(Math.max(250, timeoutMs));
            cfg.setInitializationFailTimeout(-1);
            cfg.setPoolName("darp-" + c.name());
            return new HikariDataSource(cfg);
        });
    }

    public MongoClient mongo(ResolvedConnection c) {
        return clients.computeIfAbsent(c.uri(), uri -> MongoClients.create(MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString(uri))
                .applyToClusterSettings(b -> b.serverSelectionTimeout(timeoutMs, TimeUnit.MILLISECONDS))
                .applyToSocketSettings(b -> b.connectTimeout(timeoutMs, TimeUnit.MILLISECONDS))
                .build()));
    }

    public void close() {
        pools.values().forEach(HikariDataSource::close);
        pools.clear();
        clients.values().forEach(MongoClient::close);
        clients.clear();
    }

    @Override
    public void destroy() {
        close();
    }
}

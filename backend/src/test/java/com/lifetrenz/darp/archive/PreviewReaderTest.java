package com.lifetrenz.darp.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lifetrenz.darp.catalog.MongoSchemaIntrospector;
import com.lifetrenz.darp.catalog.PgSchemaIntrospector;
import com.lifetrenz.darp.catalog.SourceTimeoutException;
import com.lifetrenz.darp.eligibility.CutoffCalculator;
import com.lifetrenz.darp.eligibility.DateField;
import com.lifetrenz.darp.eligibility.DateFieldType;
import com.lifetrenz.darp.eligibility.EligibilityRule;
import com.lifetrenz.darp.eligibility.ObjectShape;
import com.lifetrenz.darp.eligibility.Ownership;
import com.lifetrenz.darp.eligibility.ResolvedRule;
import com.lifetrenz.darp.eligibility.Retention;
import com.lifetrenz.darp.eligibility.RuleDefinition;
import com.lifetrenz.darp.eligibility.Scope;
import com.lifetrenz.darp.org.UnprocessableException;
import com.lifetrenz.darp.registry.DatabaseRole;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ReadLimit;
import com.lifetrenz.darp.registry.ResolvedConnection;
import com.lifetrenz.darp.registry.SourceConnectionFactory;
import com.lifetrenz.darp.registry.SourceDeadline;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.event.CommandListener;
import com.mongodb.event.CommandStartedEvent;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.bson.BsonDocument;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * The real preview readers and introspectors on throwaway databases: month bucketing across zones, and every limit
 * (query timeout, overall deadline with a real cancel, socket timeout, Mongo maxTime and memory).
 */
@Testcontainers
class PreviewReaderTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static final GenericContainer<?> MONGO = new GenericContainer<>(DockerImageName.parse("mongo:7"))
            .withCommand("mongod", "--bind_ip_all", "--setParameter", "enableTestCommands=1").withExposedPorts(27017);

    static SourceConnectionFactory factory;
    static ResolvedConnection pg;
    static ResolvedConnection mongo;

    @BeforeAll
    static void seed() throws Exception {
        factory = new SourceConnectionFactory(5000);
        String url = PG.getJdbcUrl().replace("localhost", "127.0.0.1");
        pg = new ResolvedConnection(1, "pg", DatabaseRole.SOURCE, DatabaseType.POSTGRESQL, url, PG.getUsername(),
                PG.getPassword(), null, null);
        String uri = "mongodb://127.0.0.1:" + MONGO.getMappedPort(27017) + "/";
        mongo = new ResolvedConnection(2, "mongo", DatabaseRole.SOURCE, DatabaseType.MONGODB, null, null, null, uri, "t");
        try (Connection c = DriverManager.getConnection(url, PG.getUsername(), PG.getPassword());
             Statement s = c.createStatement()) {
            s.execute("CREATE TABLE t (id bigint primary key, business_id bigint, d date, ts timestamp, tz timestamptz)");
            // 20:30 UTC on 31 January is already 1 February in Kolkata (UTC+05:30)
            s.execute("INSERT INTO t VALUES "
                    + "(1, 11, '2020-01-31', '2020-01-31 20:30', '2020-01-31 20:30+00'), "
                    + "(2, 11, '2020-02-01', '2020-01-31 10:00', '2020-01-31 10:00+00'), "
                    + "(3, NULL, '2020-03-01', '2020-03-01 10:00', '2020-03-01 10:00+00')");
        }
        try (MongoClient client = MongoClients.create(uri)) {
            client.getDatabase("t").getCollection("t").insertMany(List.of(
                    new Document("businessId", 11).append("at", Date.from(Instant.parse("2020-01-31T20:30:00Z"))),
                    new Document("businessId", 11L).append("at", Date.from(Instant.parse("2020-01-31T10:00:00Z"))),
                    new Document("at", Date.from(Instant.parse("2020-03-01T10:00:00Z")))));
        }
    }

    @AfterAll
    static void close() {
        factory.close();
    }

    private static Map<String, Object> column(String name, String udt) {
        return Map.of("name", name, "udt", udt);
    }

    private static final Map<String, Object> TABLE = Map.of("kind", "POSTGRESQL", "schema", "public", "name", "t",
            "columns", List.of(column("id", "int8"), column("business_id", "int8"), column("d", "date"),
                    column("ts", "timestamp"), column("tz", "timestamptz")), "primaryKey", List.of("id"));

    private static ResolvedRule rule(Map<String, Object> definition, String businessField, DateField field) {
        return EligibilityRule.create(ObjectShape.fromSnapshot(definition), new RuleDefinition(
                        new Ownership(null, businessField, null), new Scope(null, 11L, null), field,
                        new Retention(1, Retention.Unit.YEARS), ZoneId.of("Asia/Kolkata"), null, List.of()))
                .resolve(new CutoffCalculator(Clock.systemUTC()));
    }

    private static List<String> months(PreviewReader.Data data) {
        return data.months().stream().map(m -> m.month() + "=" + m.count()).toList();
    }

    private static PreviewReader.Data readPg(DateField field) {
        return new PgPreviewReader(factory).read(pg, rule(TABLE, "business_id", field), new ReadLimit(10));
    }

    @Test
    void aZoneLessTimestampIsBucketedFromItsStoredZoneIntoTheCutoffZone() {
        PreviewReader.Data utc = readPg(new DateField("ts", DateFieldType.TIMESTAMP, ZoneOffset.UTC));
        assertThat(months(utc)).containsExactly("2020-01=1", "2020-02=1");
        assertThat(utc.unresolved()).isEqualTo(1);
        assertThat(utc.months().get(1).newest()).isEqualTo(Instant.parse("2020-01-31T20:30:00Z"));

        PreviewReader.Data local = readPg(new DateField("ts", DateFieldType.TIMESTAMP, ZoneId.of("Asia/Kolkata")));
        assertThat(months(local)).containsExactly("2020-01=2");
    }

    @Test
    void anInstantIsBucketedInTheCutoffZoneAndADateIsNeverShifted() {
        assertThat(months(readPg(new DateField("tz", DateFieldType.INSTANT, null))))
                .containsExactly("2020-01=1", "2020-02=1");
        PreviewReader.Data dates = readPg(new DateField("d", DateFieldType.DATE, null));
        assertThat(months(dates)).containsExactly("2020-01=1", "2020-02=1");
        assertThat(dates.months().get(0).oldest()).isEqualTo(LocalDate.of(2020, 1, 31));
    }

    @Test
    void aBlockedPostgresQueryIsCancelledAfterTheTimeout() throws Exception {
        try (Connection locker = DriverManager.getConnection(pg.url(), pg.username(), pg.password());
             Statement s = locker.createStatement()) {
            locker.setAutoCommit(false);
            s.execute("LOCK TABLE t IN ACCESS EXCLUSIVE MODE");
            ResolvedRule r = rule(TABLE, "business_id", new DateField("d", DateFieldType.DATE, null));

            long start = System.nanoTime();
            assertThatThrownBy(() -> new PgPreviewReader(factory).read(pg, r, new ReadLimit(1)))
                    .isInstanceOf(PreviewTimeoutException.class);
            assertThat(System.nanoTime() - start).isLessThan(20_000_000_000L);
            locker.rollback();
        }
    }

    private static ResolvedRule dateRule() {
        return rule(TABLE, "business_id", new DateField("d", DateFieldType.DATE, null));
    }

    private static ResolvedRule mongoRule() {
        Map<String, Object> collection = Map.of("kind", "MONGODB", "name", "t", "paths", List.of(
                Map.of("path", "businessId", "types", List.of("int", "long")),
                Map.of("path", "at", "types", List.of("date"))));
        return rule(collection, "businessId", new DateField("at", DateFieldType.INSTANT, null));
    }

    private static Connection admin() throws Exception {
        return DriverManager.getConnection(pg.url(), pg.username(), pg.password());
    }

    /** No backend of this database is left waiting for a lock: the blocked statements were really cancelled. */
    private static void assertNothingIsStillWaiting() throws Exception {
        try (Connection c = admin(); Statement s = c.createStatement()) {
            int waiting = -1;
            for (int i = 0; i < 60 && waiting != 0; i++) {
                try (ResultSet rs = s.executeQuery("SELECT count(*) FROM pg_stat_activity "
                        + "WHERE datname = current_database() AND wait_event_type = 'Lock'")) {
                    rs.next();
                    waiting = rs.getInt(1);
                }
                if (waiting != 0) {
                    Thread.sleep(100);
                }
            }
            assertThat(waiting).isZero();
        }
    }

    @Test
    void theOverallDeadlineCancelsABlockedQueryAndTheNextPreviewWorks() throws Exception {
        try (ClosingDeadline deadline = new ClosingDeadline(); Connection locker = admin();
             Statement s = locker.createStatement()) {
            locker.setAutoCommit(false);
            s.execute("LOCK TABLE t IN ACCESS EXCLUSIVE MODE");
            // three times with a pool of two: a connection that was not released would be missed
            for (int i = 0; i < 3; i++) {
                ReadLimit limit = new ReadLimit(60);
                assertThatThrownBy(() -> deadline.call(limit, 2,
                        () -> new PgPreviewReader(factory).read(pg, dateRule(), limit)))
                        .isInstanceOf(SourceDeadline.Exceeded.class);
                assertNothingIsStillWaiting();
            }
            locker.rollback();

            ReadLimit limit = new ReadLimit(10);
            PreviewReader.Data after = deadline.call(limit, 15,
                    () -> new PgPreviewReader(factory).read(pg, dateRule(), limit));
            assertThat(after.unresolved()).isEqualTo(1);
        }
    }

    /** SourceDeadline is closed by Spring in the application; here by try-with-resources. */
    private static final class ClosingDeadline extends SourceDeadline implements AutoCloseable {
        @Override
        public void close() {
            destroy();
        }
    }

    /** A factory whose statements containing {@code marker} run for eight seconds on the server. */
    private static SourceConnectionFactory slowing(String marker) {
        return new SourceConnectionFactory(5000) {
            @Override
            public DataSource postgres(ResolvedConnection c) {
                DataSource real = super.postgres(c);
                return proxy(DataSource.class, real, (method, args) -> {
                    Object result = method.invoke(real, args);
                    if (!(result instanceof Connection connection)) {
                        return result;
                    }
                    return proxy(Connection.class, connection, (m, a) -> {
                        if (m.getName().equals("prepareStatement") && ((String) a[0]).contains(marker)) {
                            a[0] = "SELECT q.*, pg_sleep(8) FROM (" + a[0] + ") q";
                        }
                        return m.invoke(connection, a);
                    });
                });
            }
        };
    }

    private interface Call {
        Object apply(Method method, Object[] args) throws Throwable;
    }

    private static <T> T proxy(Class<T> type, T target, Call call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, method, args) -> {
            try {
                return call.apply(method, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }));
    }

    private static void assertQueryTimeoutOn(String marker) {
        SourceConnectionFactory slow = slowing(marker);
        try {
            assertThatThrownBy(() -> new PgPreviewReader(slow).read(pg, dateRule(), new ReadLimit(1)))
                    .isInstanceOf(PreviewTimeoutException.class);
        } finally {
            slow.close();
        }
    }

    @Test
    void theUnresolvedCountHasAQueryTimeout() {
        assertQueryTimeoutOn("SELECT count(*) FROM");
    }

    @Test
    void theSizeQueryHasAQueryTimeout() {
        assertQueryTimeoutOn("pg_table_size");
    }

    @Test
    void aSourcePoolHasAConnectTimeoutAndGivesUpOnASilentRead() throws Exception {
        SourceConnectionFactory quick = new SourceConnectionFactory(5000, 2);
        try {
            HikariDataSource pool = (HikariDataSource) quick.postgres(pg);
            assertThat(pool.getDataSourceProperties().getProperty("connectTimeout")).isEqualTo("5");
            try (Connection c = pool.getConnection(); Statement s = c.createStatement()) {
                long start = System.nanoTime();
                assertThatThrownBy(() -> s.execute("SELECT pg_sleep(10)")).isInstanceOf(SQLException.class);
                assertThat(System.nanoTime() - start).isLessThan(8_000_000_000L);
            }
        } finally {
            quick.close();
        }
    }

    // ---- the activation schema read

    @Test
    void theSchemaReadHasAQueryTimeoutAndADeadlineThatCancels() throws Exception {
        PgSchemaIntrospector introspector = new PgSchemaIntrospector(factory);
        try (ClosingDeadline deadline = new ClosingDeadline(); Connection locker = admin();
             Statement s = locker.createStatement()) {
            locker.setAutoCommit(false);
            s.execute("LOCK TABLE pg_catalog.pg_constraint IN ACCESS EXCLUSIVE MODE");

            assertThatThrownBy(() -> introspector.introspect(pg, "t", new ReadLimit(1)))
                    .isInstanceOf(SourceTimeoutException.class);

            ReadLimit limit = new ReadLimit(60);
            assertThatThrownBy(() -> deadline.call(limit, 2, () -> introspector.introspect(pg, "t", limit)))
                    .isInstanceOf(SourceDeadline.Exceeded.class);
            assertNothingIsStillWaiting();
            locker.rollback();
        }
        assertThat(introspector.introspect(pg, "t", new ReadLimit(10))).isPresent();
    }

    // ---- MongoDB limits

    /** A factory that records every command sent to the server. */
    private static SourceConnectionFactory recording(List<BsonDocument> commands, MongoClient[] opened) {
        return new SourceConnectionFactory(5000) {
            @Override
            public MongoClient mongo(ResolvedConnection c) {
                opened[0] = MongoClients.create(MongoClientSettings.builder()
                        .applyConnectionString(new ConnectionString(c.uri()))
                        .addCommandListener(new CommandListener() {
                            @Override
                            public void commandStarted(CommandStartedEvent event) {
                                commands.add(event.getCommand().clone());
                            }
                        }).build());
                return opened[0];
            }
        };
    }

    private static List<BsonDocument> named(List<BsonDocument> commands, String... names) {
        return commands.stream().filter(c -> List.of(names).contains(c.getFirstKey())).toList();
    }

    @Test
    void everyMongoReadCarriesAMaxTimeAndUsesNoDisk() {
        List<BsonDocument> commands = new CopyOnWriteArrayList<>();
        MongoClient[] opened = new MongoClient[1];

        new MongoPreviewReader(recording(commands, opened)).read(mongo, mongoRule(), new ReadLimit(10));
        opened[0].close();
        // months, unresolved (countDocuments is an aggregate) and $collStats
        assertThat(named(commands, "aggregate")).hasSize(3)
                .allSatisfy(c -> assertThat(c.getNumber("maxTimeMS").longValue()).isEqualTo(10_000));
        assertThat(named(commands, "aggregate").get(0).getBoolean("allowDiskUse").getValue()).isFalse();

        commands.clear();
        new MongoSchemaIntrospector(recording(commands, opened)).introspect(mongo, "t", new ReadLimit(10));
        opened[0].close();
        assertThat(named(commands, "listCollections", "find", "listIndexes")).hasSize(3)
                .allSatisfy(c -> assertThat(c.getNumber("maxTimeMS").longValue()).isEqualTo(10_000));
    }

    private static void admin(Document command) {
        try (MongoClient client = MongoClients.create(mongo.uri())) {
            client.getDatabase("admin").runCommand(command);
        }
    }

    @Test
    void aMongoReadPastItsMaxTimeIsATimeout() {
        admin(new Document("configureFailPoint", "maxTimeAlwaysTimeOut").append("mode", "alwaysOn"));
        try {
            assertThatThrownBy(() -> new MongoPreviewReader(factory).read(mongo, mongoRule(), new ReadLimit(10)))
                    .isInstanceOf(PreviewTimeoutException.class);
            assertThatThrownBy(() -> new MongoSchemaIntrospector(factory).introspect(mongo, "t", new ReadLimit(10)))
                    .isInstanceOf(SourceTimeoutException.class);
        } finally {
            admin(new Document("configureFailPoint", "maxTimeAlwaysTimeOut").append("mode", "off"));
        }
    }

    @Test
    void aPreviewOverTheMongoMemoryLimitIsRefusedWithAClearMessage() {
        Document small = new Document("setParameter", 1).append("internalQueryFrameworkControl", "forceClassicEngine")
                .append("internalDocumentSourceGroupMaxMemoryBytes", 1);
        admin(small);
        try {
            assertThatThrownBy(() -> new MongoPreviewReader(factory).read(mongo, mongoRule(), new ReadLimit(10)))
                    .isInstanceOf(UnprocessableException.class).hasMessageContaining("more memory than MongoDB allows");
        } finally {
            admin(new Document("setParameter", 1).append("internalQueryFrameworkControl", "trySbeEngine")
                    .append("internalDocumentSourceGroupMaxMemoryBytes", 100 * 1024 * 1024));
        }
    }

    @Test
    void mongoBucketsInTheCutoffZoneAndCountsTheMissingOwnerAsUnresolved() {
        PreviewReader.Data data = new MongoPreviewReader(factory).read(mongo, mongoRule(), new ReadLimit(10));

        assertThat(months(data)).containsExactly("2020-01=1", "2020-02=1");
        assertThat(data.unresolved()).isEqualTo(1);
        assertThat(data.months().get(0).oldest()).isEqualTo(Instant.parse("2020-01-31T10:00:00Z"));
        assertThat(data.averageRecordBytes()).isPositive();
    }
}

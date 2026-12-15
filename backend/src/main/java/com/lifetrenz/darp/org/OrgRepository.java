package com.lifetrenz.darp.org;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Metadata-DB access for the org tables and sync runs. All SQL is fixed text with bound parameters. */
@Repository
public class OrgRepository {

    private static final TypeReference<Map<String, OrgViews.EntityCounts>> COUNTS = new TypeReference<>() { };

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public OrgRepository(DataSource dataSource, ObjectMapper json) {
        this.jdbc = JdbcClient.create(dataSource);
        this.json = json;
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    // ---- runs

    /** Inserts a RUNNING run. Throws DuplicateKeyException when one is already running for the environment. */
    public long startRun(long environmentId, Instant now) {
        return jdbc.sql("INSERT INTO org_sync_run (environment_id, status, started_at) VALUES (:e, 'RUNNING', :t) RETURNING id")
                .param("e", environmentId).param("t", ts(now)).query(Long.class).single();
    }

    public Optional<Long> runningRunId(long environmentId) {
        return jdbc.sql("SELECT id FROM org_sync_run WHERE environment_id = :e AND status = 'RUNNING'")
                .param("e", environmentId).query(Long.class).optional();
    }

    public void finishRun(long runId, String status, Map<String, OrgViews.EntityCounts> counts, int orphans,
                          String error, Instant now) {
        jdbc.sql("UPDATE org_sync_run SET status = :s, finished_at = :t, counts = CAST(:c AS jsonb), orphans = :o, error = :err WHERE id = :id")
                .param("s", status).param("t", ts(now)).param("c", counts == null ? null : toJson(counts))
                .param("o", orphans).param("err", error).param("id", runId).update();
    }

    public int abandonRunning(String message, Instant now) {
        return jdbc.sql("UPDATE org_sync_run SET status = 'FAILED', finished_at = :t, error = :m WHERE status = 'RUNNING'")
                .param("t", ts(now)).param("m", message).update();
    }

    public Optional<OrgViews.RunView> run(long id) {
        return runs("WHERE id = :id", Map.of("id", id), 1).stream().findFirst();
    }

    public List<OrgViews.RunView> runsOf(long environmentId, int limit) {
        return runs("WHERE environment_id = :id", Map.of("id", environmentId), limit);
    }

    public Optional<Instant> lastSuccessfulSync(long environmentId) {
        return jdbc.sql("SELECT max(finished_at) FROM org_sync_run WHERE environment_id = :e AND status = 'SUCCEEDED'")
                .param("e", environmentId).query((rs, n) -> Optional.ofNullable(rs.getObject(1, OffsetDateTime.class)))
                .single().map(OffsetDateTime::toInstant);
    }

    private List<OrgViews.RunView> runs(String where, Map<String, Object> params, int limit) {
        return jdbc.sql("SELECT id, environment_id, status, started_at, finished_at, counts::text AS counts, orphans, error "
                        + "FROM org_sync_run " + where + " ORDER BY started_at DESC, id DESC LIMIT :limit")
                .params(params).param("limit", limit)
                .query((rs, n) -> {
                    Map<String, OrgViews.EntityCounts> counts = rs.getString("counts") == null ? null : fromJson(rs.getString("counts"));
                    int total = counts == null ? 0 : counts.values().stream().mapToInt(OrgViews.EntityCounts::changes).sum();
                    OffsetDateTime finished = rs.getObject("finished_at", OffsetDateTime.class);
                    return new OrgViews.RunView(rs.getLong("id"), rs.getLong("environment_id"), rs.getString("status"),
                            rs.getObject("started_at", OffsetDateTime.class).toInstant(),
                            finished == null ? null : finished.toInstant(), counts, total, rs.getInt("orphans"), rs.getString("error"));
                }).list();
    }

    // ---- reads (existing rows of one environment, keyed by id)

    public Map<Long, OrgRows.CustomerRow> customers(long env) {
        return byId(jdbc.sql("SELECT id, name, active FROM org_customer WHERE environment_id = :e").param("e", env)
                .query((rs, n) -> new OrgRows.CustomerRow(rs.getLong("id"), rs.getString("name"), rs.getBoolean("active"))).list());
    }

    public Map<Long, OrgRows.BusinessRow> businesses(long env) {
        return byId(jdbc.sql("SELECT id, name, identifier, active, customer_id FROM org_business WHERE environment_id = :e").param("e", env)
                .query((rs, n) -> new OrgRows.BusinessRow(rs.getLong("id"), rs.getString("name"), rs.getString("identifier"),
                        rs.getBoolean("active"), rs.getObject("customer_id", Long.class))).list());
    }

    public Map<Long, OrgRows.RegionRow> regions(long env) {
        return byId(jdbc.sql("SELECT id, name, code, active FROM org_region WHERE environment_id = :e").param("e", env)
                .query((rs, n) -> new OrgRows.RegionRow(rs.getLong("id"), rs.getString("name"), rs.getString("code"),
                        rs.getBoolean("active"))).list());
    }

    public Map<Long, OrgRows.SiteRow> sites(long env) {
        return byId(jdbc.sql("SELECT id, name, aliasname, active, business_id, region_id, time_zone, is_lab, is_external_clinic "
                        + "FROM org_site WHERE environment_id = :e").param("e", env)
                .query((rs, n) -> new OrgRows.SiteRow(rs.getLong("id"), rs.getString("name"), rs.getString("aliasname"),
                        rs.getBoolean("active"), rs.getObject("business_id", Long.class), rs.getObject("region_id", Long.class),
                        rs.getString("time_zone"), rs.getBoolean("is_lab"), rs.getBoolean("is_external_clinic"))).list());
    }

    private static <T extends OrgRows.Row> Map<Long, T> byId(List<T> rows) {
        Map<Long, T> map = new LinkedHashMap<>();
        rows.forEach(r -> map.put(r.id(), r));
        return map;
    }

    // ---- writes

    public void insertCustomer(long env, OrgRows.CustomerRow r, Instant now) {
        jdbc.sql("INSERT INTO org_customer (environment_id, id, name, active, first_seen_at, updated_at) VALUES (:e, :id, :name, :active, :t, :t)")
                .param("e", env).param("id", r.id()).param("name", r.name()).param("active", r.active()).param("t", ts(now)).update();
    }

    public void updateCustomer(long env, OrgRows.CustomerRow r, Instant now) {
        jdbc.sql("UPDATE org_customer SET name = :name, active = :active, updated_at = :t WHERE environment_id = :e AND id = :id")
                .param("e", env).param("id", r.id()).param("name", r.name()).param("active", r.active()).param("t", ts(now)).update();
    }

    public void insertBusiness(long env, OrgRows.BusinessRow r, Instant now) {
        jdbc.sql("INSERT INTO org_business (environment_id, id, name, identifier, active, customer_id, first_seen_at, updated_at) "
                        + "VALUES (:e, :id, :name, :identifier, :active, :cid, :t, :t)")
                .param("e", env).param("id", r.id()).param("name", r.name()).param("identifier", r.identifier())
                .param("active", r.active()).param("cid", r.customerId()).param("t", ts(now)).update();
    }

    public void updateBusiness(long env, OrgRows.BusinessRow r, Instant now) {
        jdbc.sql("UPDATE org_business SET name = :name, identifier = :identifier, active = :active, customer_id = :cid, updated_at = :t "
                        + "WHERE environment_id = :e AND id = :id")
                .param("e", env).param("id", r.id()).param("name", r.name()).param("identifier", r.identifier())
                .param("active", r.active()).param("cid", r.customerId()).param("t", ts(now)).update();
    }

    public void insertRegion(long env, OrgRows.RegionRow r, Instant now) {
        jdbc.sql("INSERT INTO org_region (environment_id, id, name, code, active, first_seen_at, updated_at) VALUES (:e, :id, :name, :code, :active, :t, :t)")
                .param("e", env).param("id", r.id()).param("name", r.name()).param("code", r.code()).param("active", r.active())
                .param("t", ts(now)).update();
    }

    public void updateRegion(long env, OrgRows.RegionRow r, Instant now) {
        jdbc.sql("UPDATE org_region SET name = :name, code = :code, active = :active, updated_at = :t WHERE environment_id = :e AND id = :id")
                .param("e", env).param("id", r.id()).param("name", r.name()).param("code", r.code()).param("active", r.active())
                .param("t", ts(now)).update();
    }

    public void insertSite(long env, OrgRows.SiteRow r, Instant now) {
        jdbc.sql("INSERT INTO org_site (environment_id, id, name, aliasname, active, business_id, region_id, time_zone, is_lab, "
                        + "is_external_clinic, first_seen_at, updated_at) VALUES (:e, :id, :name, :alias, :active, :bid, :rid, :tz, :lab, :ext, :t, :t)")
                .param("e", env).param("id", r.id()).param("name", r.name()).param("alias", r.aliasname()).param("active", r.active())
                .param("bid", r.businessId()).param("rid", r.regionId()).param("tz", r.timeZone()).param("lab", r.isLab())
                .param("ext", r.isExternalClinic()).param("t", ts(now)).update();
    }

    public void updateSite(long env, OrgRows.SiteRow r, Instant now) {
        jdbc.sql("UPDATE org_site SET name = :name, aliasname = :alias, active = :active, business_id = :bid, region_id = :rid, "
                        + "time_zone = :tz, is_lab = :lab, is_external_clinic = :ext, updated_at = :t WHERE environment_id = :e AND id = :id")
                .param("e", env).param("id", r.id()).param("name", r.name()).param("alias", r.aliasname()).param("active", r.active())
                .param("bid", r.businessId()).param("rid", r.regionId()).param("tz", r.timeZone()).param("lab", r.isLab())
                .param("ext", r.isExternalClinic()).param("t", ts(now)).update();
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise sync counts", e);
        }
    }

    private Map<String, OrgViews.EntityCounts> fromJson(String text) {
        try {
            return json.readValue(text, COUNTS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read sync counts", e);
        }
    }
}

# PROGRESS

## Cards
- [x] T01 Scaffold — backend (Spring Boot 3.3.13, 127.0.0.1:8095, health UP without DB), UI (Vite 5, 1 test), scripts, hygiene files; 1 backend + 1 UI test ran; not committed (user said no commits)
- [ ] T02 Fixtures — PARTIAL (not ticked). Built: compose (4 containers), Mongo keyfile + rs0 (127.0.0.1:57017), users, core schema + org seed, ipd/ipd_restore tables plan 5.3 defines as `id bigint PK only`, api_audit_log seed, up/down/reset/doctor. MISSING (needs 00-research-findings.md section 2 / real ipd-service CLAUDE.md): see 'T02 partial' below
- [x] T03 Registry + connection test — registry tables, YAML loader, start-up upsert, pools, 4 endpoints, canWrite per user rules; 27 tests ran, 0 skipped (10 on Testcontainers PG16 + Mongo 7); live checks against the compose fixtures done after T02-partial: sources false, targets true, darp_writer_test true; not committed
- [x] T04 Org sync — V2__org.sql, CoreDbOrgSource (REGN only), diff/upsert with change counts, deactivate-never-delete, POST org-sync, GET org-sync-runs, GET org-tree, 409/422/502; `mvnw verify` 52 tests ran, 0 failed, 0 skipped (incl. Docker ones); P-AC-03 run live against the compose fixtures (2/2/4, site 112 NO_REGION, 113 NO_TIME_ZONE, non-REGN ignored, 2nd sync 0 changes); two reviews, 1 fix round; not committed
- [ ] T05 Catalog
- [ ] T06 Eligibility + translators
- [ ] T07 Configs + preview
- [ ] T08 Storage + codecs
- [ ] T09 Writers
- [ ] T10 archiveJob
- [ ] T11 Verification
- [ ] T12 Restore dry run
- [ ] T13 Restore execute
- [ ] T14 Scheduler
- [ ] T15 Explorer + dashboard APIs
- [x] T16 UI shell — nav, api client, 6 components, polling, proxy, Playwright smoke; 22 UI tests + 1 e2e + 1 backend test ran; schema.d.ts empty until endpoints exist; not committed
- [ ] T17 UI: connections, orgs, objects
- [ ] T18 UI: config wizard
- [ ] T19 UI: executions
- [ ] T20 UI: archive explorer
- [ ] T21 UI: restore center
- [ ] T22 Recovery suite
- [ ] T23 Acceptance
- [ ] T24 README

## Handoff
Goal: build the data archival POC card by card (D:\data-archival-poc\plan.md).
Where things stand: T01, T16, T03, T04 ticked. Nothing committed (user said no commits). T03 report: base = untracked tree, head = same. Changed: backend\pom.xml (+jdbc, flyway, postgresql, mongodb-driver-sync, jackson-yaml, springdoc; test: testcontainers 1.21.4), src\main\java\com\lifetrenz\darp\{registry,web}, db\migration V1__core.sql + V1_1__batch_schema.sql, application.yml, config\connections.yml, .env.example (+LOCAL_META_PG_PASSWORD). Tests: `mvnw verify` = 27 run, 0 failed, 0 skipped. ipd-writer-test added (assumption to confirm with the plan's author) with LOCAL_WRITER_TEST_PG_PASSWORD. Bug found by the new test: Hikari setReadOnly(true) did NOT stop autocommit writes (pgjdbc readOnlyMode=transaction default); fixed with readOnlyMode=always on every non-RESTORE_TARGET PG pool, and a test now proves an INSERT through a writable account's source pool is rejected.
Review fixes applied: Mongo container wait, 127.0.0.1 in test URLs, currentSchema darp, literal passwords inside url/uri rejected, pool cache key includes credentials, sync runs before the web server accepts requests, CRLF removed from pom.xml and application.yml, unused testcontainers-mongodb removed. Bug found by the Docker run: a text block dropped a space in RegistryRepository (fixed).
Live T03 checks against the T02 fixtures were run after T02-partial (all 6 connections as expected, see 'T02 partial'). The card's zstd-jni dependency-tree line is T09's (zstd is not a dependency yet).
Notes: the T02 compose creates meta DB `darp`, user `darp` on 127.0.0.1:55432 (password LOCAL_META_PG_PASSWORD). The backend needs that DB to start (scripts\up.sh first). Start with `java -jar backend\target\darp.jar` from the repo root (darp.base-dir defaults to the working directory); from backend\ pass --darp.base-dir=..
Commands: set JAVA_HOME=C:\Program Files\Java\jdk-21.0.12.1; backend .\mvnw.cmd verify (Docker must be running); ui: npm run lint; npm test; npm run build.
T04 changed: backend\\src\\main\\java\\com\\lifetrenz\\darp\\{org,TimeConfiguration,registry\\ConnectionResolver,web\\OrgController,web\\ApiExceptionHandler}, db\\migration\\V2__org.sql, tests under org\\. Live check: start scripts\\up.sh, java -jar backend\\target\\darp.jar, POST /api/v1/environments/{id}/org-sync twice.
Next step: finish T02 once 00-research-findings.md section 2 / the real ipd-service CLAUDE.md are available (see 'T02 partial'); rerun `npm run api:gen` (backend on 8095) so schema.d.ts has the T03 endpoints.

## T02 partial (what is built and exactly what is missing)
Built and checked (run.ps1 reset.sh and up.sh both exit 0; T03 live checks all as expected):
- docker-compose.yml (project `darp`, 4 containers darp-meta-pg 55432, darp-source-pg 55433 with pg_stat_statements, darp-target-pg 55434, darp-mongo 57017; named volumes; only ./fixtures bind-mounted read-only).
- Mongo: keyfile generated in a volume, replica set rs0 with member 127.0.0.1:57017, users darp_root (admin, setup only), darp_reader (read on LTHS-IPD-CLINICAL), darp_restorer (readWrite on LTHS-IPD-CLINICAL-RESTORE). api_audit_log seed per 5.4: 100,000 docs (missing siteId 29.1%, customerBusinessId Int32 50.1%/Int64 49.9%, 1.04% missing customer/business, responseBody 61.0%, 6 docs over 900 KB incl. 1 over 14 MB, 730-day span), 5 indexes on both DBs, restore collection empty.
- Postgres: roles darp_reader, darp_writer_test (source cluster), darp_restorer (target), metadata DB darp / user darp, container admin darp_admin (source/target, its login uses the cluster's own LOCAL_*_PG_PASSWORD variable; used only by the scripts through the container socket). core schema + seed per 5.2 (customers 1,2; businesses 11,21; REGN 501,502 + one CITY row; sites 111,112 no region,113 no time zone,211).
- ipd and ipd_restore contain ONLY discount_transaction, sales_order_item, return_order_item (plan 5.3: "id bigint PK only"; bigserial so the id sequence is owned). Grants: reader SELECT only (INSERT denied on PG and Mongo), writer_test INSERT on ipd only, restorer SELECT/INSERT + sequences on ipd_restore.
- scripts: doctor.sh (docker, 4 fixture ports free or ours, 2 app ports warn only, 5 .env variables by name, 10 GB free on repo drive and Docker drive), up.sh (seeds only if marker absent), down.sh, reset.sh.
MISSING:
1. Tables activity_audit (41 columns, check constraints on activity_type/operation_status, index idx_activity_audit_tenant_ts), activity_audit_change (13 columns, FK audit_id), discount_item_transaction (22 columns, FKs to the three small tables) in `ipd` AND `ipd_restore`. Column lists are in 00-research-findings.md section 2, not available. Nothing invented.
2. All seed rows for those tables: 200,000 activity_audit (distribution in 5.3), ~0.45/row activity_audit_change, 2,000,000 discount_item_transaction (SEED_DIT_ROWS, option for 12M), 50 edge rows (Arabic/Devanagari/emoji, empty vs null, 1 MB request_body, microsecond timestamps, midnight values).
3. Done-when "psql_src counts match 5.3" cannot be checked until 1 and 2 exist. The other Done-when items are met: reset.sh completes, ~29% Mongo docs lack siteId, darp_reader INSERT fails on PG and Mongo, darp_restorer can INSERT into ipd_restore, Mongo reachable from the host with the replicaSet=rs0 URI.
4. SEED_DIT_ROWS is not implemented yet (no table to apply it to).
Assumptions made (not in plan.md): column types in core (bigint ids, text, boolean); time zone Asia/Dubai for sites 112 and 211; synthetic names; Mongo `_class` value synthetic; customerId stored Int32, siteId Int32, patientId Int64; business split 11:70% / 21:29% / 1% missing (same as the PG pattern); doctor checks 4 fixture ports + 2 app ports (plan says "five ports"); the discount_* small tables get grants only for the roles listed.
Added after review (fix round 1): scripts\check-fixtures.sh (counts, permission denials, grants; prints no credentials; positive checks use has_*_privilege so no sequence values are consumed); seed markers moved out of the source databases (Mongo marker in `admin`, no PG marker table); Mongo seed drops a half-seeded collection before reseeding; healthchecks over TCP; .env read line by line (never executed); mongosh shim in tools.sh authenticates and sets MSYS_NO_PATHCONV; all compose calls use -p darp; darp_admin refused over TCP (pg_hba reject, socket only); darp_writer_test has INSERT only (plus sequence USAGE), no SELECT; `postgres` database closed to PUBLIC.
Known limitations / questions for the plan's author: (a) plan 3.1 uses ONE variable per cluster, so darp_reader shares LOCAL_SOURCE_PG_PASSWORD with the darp_admin container superuser (blocked over TCP, so not usable from the host) and in Mongo darp_root, darp_reader and darp_restorer all use LOCAL_MONGO_PASSWORD: a host client holding the reader/restorer credential could log in as Mongo root. Separate variables would fix it. (b) POSTGRES_PASSWORD is visible in `docker inspect` of the fixture containers (local-only fixtures). (c) mongod runs as root because the plan's keyfile command bypasses the entrypoint's gosu. (d) pg_stat_statements is preloaded as the plan says but CREATE EXTENSION is not run (not asked). (e) darp_writer_test's grants went slightly beyond INSERT only (sequence USAGE, needed for bigserial inserts). (f) doctor.sh checks 4 fixture ports + 2 app ports and 5 .env variables (plan text: five ports, three variables).
Found and fixed while doing T02: Spring's default MongoClient connected to localhost:27017 (the developer's own Mongo) because mongodb-driver-sync was on the classpath; MongoAutoConfiguration is now excluded and a test pins it. During one backend run before this fix, the app held a monitor connection to appointment-mongo-local (no queries issued, nothing written).
Note: rolled-back test INSERTs still consume sequence values; ipd and ipd_restore sequences were reset to 1 after checking.

## T03 assumptions (recorded before coding; plan.md leaves these open)
Schema (Flyway V1__core.sql, schema `darp`; ids are bigint identity; every table has created_at/updated_at timestamptz):
- environment(id, code UNIQUE, name, active).
- database_conn(id, environment_id FK, name, role CHECK in CORE_ORG|SOURCE|RESTORE_TARGET, type CHECK in POSTGRESQL|MONGODB, options jsonb, active, UNIQUE(environment_id,name)). options holds url/username (PG) or uri/database (Mongo) exactly as written in YAML. The `password` key is never stored; a Mongo uri keeps its `${VAR}` placeholder text, never a resolved value.
- storage_location(id, name UNIQUE, root text, active). Global (not per environment), as in the YAML. root stored as written; the absolute path is computed at run time.
- Upsert: rows missing from YAML are set active=false, never deleted. Unknown role/type or a missing `${VAR}` fails start-up with a message naming the variable and the environment/database (never a value).
- Batch: V1_1__batch_schema.sql creates schema `batch` and Spring Batch 5.1 tables there (DDL taken from the spring-batch-core jar's schema-postgresql.sql, prefixed `batch.`). Spring Batch itself is not added as a dependency yet (T10 does that, with table-prefix `batch.`).
Config and paths:
- `darp.base-dir` (default `.`, the repo root when started by scripts) locates `config/connections.yml` and `.env`. Relative storage roots resolve against it.
- Meta DB: jdbc:postgresql://127.0.0.1:55432/darp, user `darp`, password from env var LOCAL_META_PG_PASSWORD (System env first, then .env). T02 compose must create that database and user. Properties darp.meta.url / darp.meta.username override.
- Storage root: created if missing, then probed writable (temp file created and removed); failure aborts start-up. Warn if the absolute root is over 100 characters.
API:
- GET /api/v1/environments -> [{id, code, name, active}]; GET /api/v1/environments/{id}/databases -> [{id, environmentId, name, role, type, active, options}] where options show url/username/database and a Mongo uri with its user-info replaced by `***`; GET /api/v1/storage-locations -> [{id, name, root, absolutePath, active}]; POST /api/v1/databases/{id}/test -> {reachable, serverVersion, replicaSet, canWrite, reason}.
- Errors: RFC 7807 problem details; 404 for unknown id; unexpected errors give a generic 500 with no exception text.
canWrite (user decision): PG true if INSERT/UPDATE/DELETE/TRUNCATE on any table outside pg_catalog, information_schema, pg_toast*, pg_temp*, OR CREATE on the database or on any non-system schema. Mongo true if the user's privileges include insert, update or remove. When the server is unreachable or the password variable is unset, the result is reachable=false, canWrite=null, reason set (never false). Reasons never contain passwords or connection strings.
Pools: source PG Hikari max 2, read-only unless role is RESTORE_TARGET; one MongoClient per URI.
darp_writer_test (user asked): section 3.1 has 5 connections and none uses darp_writer_test, but card T03's Done-when needs canWrite=true for it. ADDED (user approved) but ASSUMPTION TO CONFIRM WITH THE PLAN'S AUTHOR: a 6th connection `ipd-writer-test` (role SOURCE, POSTGRESQL, 127.0.0.1:55433/ipd, user darp_writer_test, password ${LOCAL_WRITER_TEST_PG_PASSWORD}) plus that variable in .env.example, created by T02. Role SOURCE means T07 activation rejects it, which is the intended negative case, and the app still opens it read-only (tests prove the pool rejects writes). Test-only entry; needs LOCAL_WRITER_TEST_PG_PASSWORD (5th variable in .env.example) and T02 must create darp_writer_test with INSERT on ipd.

## T04 assumptions (recorded before coding; every item: assumption: confirm with the plan's author)
User decisions (not assumptions): a row missing from the source becomes inactive, never deleted, and reactivates if it reappears; no cascade from business to sites; a site shows "no region" unless its region_id points to a real REGN row, and when the site's region text differs from the master name_en the master name wins; a second sync of the same environment while one runs returns 409 with a clear message; a sync is all or nothing in one transaction, a failed run is recorded as FAILED with the error text and leaves no partial org data.
Plan inconsistency to note (plan.md not edited): P-AC-02 says "the 5 YAML connections" but connections.yml now has 6 (ipd-writer-test added in T03).
Tables (Flyway V2__org.sql, schema darp; assumption: confirm with the plan's author):
- org_customer(environment_id, id, name, active, first_seen_at, updated_at), PK (environment_id, id). org_business(+ identifier, customer_id). org_region(+ code; from system_master REGN only, name = name_en). org_site(+ aliasname, business_id, region_id, time_zone, is_lab, is_external_clinic). No FKs between org tables (orphans are allowed). The source's duplicated customer_name / customer_business_name and the site's own `region` text are not copied (parents and the master region are the source of names).
- org_sync_run(id, environment_id, status RUNNING|SUCCEEDED|FAILED, started_at, finished_at, counts jsonb, orphans, error). Partial unique index: one RUNNING run per environment (this is what produces the 409).
Rules (assumption: confirm with the plan's author):
- Org ids are scoped per environment: key = (environment_id, source id).
- active = present in the last successful sync AND the source's own active flag is true (NULL counts as false). A row missing from the source is deactivated (active=false, other columns kept). A source active=false row is stored with active=false.
- Change kinds per entity: inserted, updated (any column change), deactivated (active true->false, for any reason), reactivated (false->true), unchanged. totalChanges = everything except unchanged. A second sync with no source change must give totalChanges 0. updated_at only moves on a change.
- A region resolves only when site.region_id points to an ACTIVE org_region row; an inactive or missing region gives "no region". Region name shown = master name_en.
- Tags are computed on read, never stored: NO_REGION, NO_TIME_ZONE (time_zone NULL or blank; the string is stored and returned exactly as read, never trimmed or shifted, and not validated), INACTIVE (any node).
- Orphans: a business whose customer id is not in the source snapshot, or a site whose business id is not, is stored, left out of the tree, and counted in the run's `orphans`.
- Reads of the core DB use one REPEATABLE READ read-only transaction so the four tables are consistent; only CoreDbOrgSource touches the core tables (a test fails if another class mentions them).
- The environment's single active CORE_ORG connection is used; none or several gives 422. A core DB that is unreachable or has an unset password variable gives a FAILED run and HTTP 502 with the reason (never a secret).
- Sync is synchronous. POST returns the run summary (200). Run list: newest first, ?limit default 20, max 100. Start-up marks any RUNNING run as FAILED ("abandoned: backend restarted") so a crash cannot block the environment forever.
- GET /environments/{id}/org-tree: customers -> businesses -> sites in id order, inactive nodes included with the INACTIVE tag, region shown as site attributes (regionId, regionName), never synced gives an empty tree; unknown environment gives 404.
- Unexpected exceptions in a failed run are stored as class name plus a short message from our own code; driver and SQL errors are reduced to the reason strings used by T03.

Added after the T04 reviews (assumption: confirm with the plan's author):
- A failure response is HTTP 502 ProblemDetail with the reason and a `runId` property (not the run summary). A duplicate id in the source fails the run (FAILED, 502, nothing written). `?limit` below 1 is clamped to 1, above 100 to 100.
- A NULL active / is_lab / is_external_clinic in the core DB is read as false (NULL active = inactive).
- A run is always closed: any Throwable in the data phase marks it FAILED. If the metadata DB is down at that moment the run stays RUNNING until the next backend start (recovery), which also blocks a new sync (409) until then.
- Known limits, accepted for a single-node POC: start-up recovery marks EVERY RUNNING run FAILED (not safe with two backend instances); the core pool has no query/socket timeout, so a hung core query keeps the run RUNNING (409) until restart; "orphans" counts source rows whose parent is absent from the source snapshot, while the tree still shows rows whose parent is stored but inactive; if bookkeeping fails after the data committed, the API returns 500 though the data is saved.
- Tests: OrgDiffTest (6, no Docker) covers inactive-new row, duplicate id, missing row, already-inactive, reactivate/deactivate, update. Not covered: `?limit` clamp, startup hook wiring (recovery is called directly).

## Blocked
(none)

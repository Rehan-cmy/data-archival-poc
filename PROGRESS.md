# PROGRESS

## Cards
- [x] T01 Scaffold — backend (Spring Boot 3.3.13, 127.0.0.1:8095, health UP without DB), UI (Vite 5, 1 test), scripts, hygiene files; 1 backend + 1 UI test ran; not committed (user said no commits)
- [ ] T02 Fixtures
- [x] T03 Registry + connection test — registry tables, YAML loader, start-up upsert, pools, 4 endpoints, canWrite per user rules; 27 tests ran, 0 skipped (10 on Testcontainers PG16 + Mongo 7); compose check against fixtures and darp_writer_test still open (needs T02); not committed
- [ ] T04 Org sync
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
Where things stand: T01, T16, T03 ticked. Nothing committed (user said no commits). T03 report: base = untracked tree, head = same. Changed: backend\pom.xml (+jdbc, flyway, postgresql, mongodb-driver-sync, jackson-yaml, springdoc; test: testcontainers 1.21.4), src\main\java\com\lifetrenz\darp\{registry,web}, db\migration V1__core.sql + V1_1__batch_schema.sql, application.yml, config\connections.yml, .env.example (+LOCAL_META_PG_PASSWORD). Tests: `mvnw verify` = 27 run, 0 failed, 0 skipped. ipd-writer-test added (assumption to confirm with the plan's author) with LOCAL_WRITER_TEST_PG_PASSWORD. Bug found by the new test: Hikari setReadOnly(true) did NOT stop autocommit writes (pgjdbc readOnlyMode=transaction default); fixed with readOnlyMode=always on every non-RESTORE_TARGET PG pool, and a test now proves an INSERT through a writable account's source pool is rejected.
Review fixes applied: Mongo container wait, 127.0.0.1 in test URLs, currentSchema darp, literal passwords inside url/uri rejected, pool cache key includes credentials, sync runs before the web server accepts requests, CRLF removed from pom.xml and application.yml, unused testcontainers-mongodb removed. Bug found by the Docker run: a text block dropped a space in RegistryRepository (fixed).
Not proven yet (need T02 fixtures): connection test against each compose fixture, and canWrite=true for the real darp_writer_test account (ipd-writer-test is now in connections.yml; T02 must create the user and the 5th env variable value). The card's zstd-jni dependency-tree line is T09's (zstd is not a dependency yet).
Notes: the T02 compose must create meta DB `darp`, user `darp` on 127.0.0.1:55432 (password LOCAL_META_PG_PASSWORD). The backend now needs that DB to start. Start with `java -jar backend\target\darp.jar` from the repo root (darp.base-dir defaults to the working directory); from backend\ pass --darp.base-dir=..
Commands: set JAVA_HOME=C:\Program Files\Java\jdk-21.0.12.1; backend .\mvnw.cmd verify (Docker must be running); ui: npm run lint; npm test; npm run build.
Next step: T02 fixtures (needs 00-research-findings.md section 2 and the real ipd-service CLAUDE.md), then rerun `npm run api:gen` so schema.d.ts has the T03 endpoints.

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

## Blocked
(none)

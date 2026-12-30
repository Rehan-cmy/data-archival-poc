# Data Archival POC — Windows Execution Plan (`plan.md`)

Self-contained, Windows-native version of the POC plan. It merges `04-development-plan.md` (task cards, acceptance criteria), `04-development-plan-windows.md` (Windows changes) and the day-by-day schedule. If this file conflicts with the Mac-based original, **this file wins**.

Reference docs (read only the sections a card names, if available): `00-research-findings.md`, `02-BRD.md`, `03-technical-design.md`, `05-testing-strategy.md`.

---

## 0. What we are going to do (plain language)

**The problem.** Hospital databases keep growing because old records (audit logs, discount transactions, API logs) pile up forever. They slow things down and cost storage, but cannot just be thrown away.

**What we are building.** A small tool, running only on your Windows laptop, that:
1. **Archives** old records into compressed files on disk (it only reads the database, it never deletes or changes anything).
2. **Verifies** the files are complete and untouched (counts, checksums, scope and rule checks).
3. **Restores** records from the files back into a separate, empty database when someone needs them, and proves they match the originals exactly.

You control it from a web page: pick what to archive, preview how many records match, click Run, watch it finish, and later restore.

**What it runs against.** Fake test data in Docker containers on your laptop: two Postgres tables (`activity_audit` with its child table, and `discount_item_transaction`) and one Mongo collection (`api_audit_log`), plus a small copy of the organisation structure (customer → business → site). Real v2qa is touched only at the very end, read-only, and only with credentials you give us.

**What we will do, in order**
| Step | What happens | Cards |
|---|---|---|
| A. Set up | Create the project folder and the empty backend and web app; start Docker | T01 |
| B. Test data | Build the Docker databases and fill them with 200,000 audit rows, 2 million discount rows and 100,000 Mongo documents, including awkward edge cases | T02 |
| C. Foundations | Connect to the databases, copy the organisation structure, learn each table's shape | T03–T05 |
| D. Rules | Turn "records older than 180 days for business 11" into the right query for Postgres and Mongo, and show a preview count | T06–T07 |
| E. Archiving | Write the compressed files, run the archive job, verify the result | T08–T11 |
| F. Restoring | Dry run first (it shows what would happen and blocks problems), then restore and verify | T12–T13 |
| G. Extras | Daily/weekly schedule, a screen to find archives and look up a single record | T14–T15, T20 |
| H. Web screens | Pages for connections, organisations, configurations, runs, archives and restores | T16–T21 |
| I. Prove it | Crash the backend at ten different points and confirm it resumes with no duplicates; run all 17 acceptance checks; write the README | T22–T24 |
| J. Optional trial | Find out whether Velox makes searching archived data faster. Approved by the project lead on 17 Dec 2026 | T25 |

**How we work.** One card at a time. For each card we write a failing test first, make it pass, run the full build, then run two independent reviews (one for coding standards, one against the card's requirements). A card is ticked only when its *Done when* checks pass. If a check fails twice we stop and write `BLOCKED` instead of guessing. Progress and handoff notes live in `PROGRESS.md`, so a fresh session can pick up where the last one stopped.

**When it is finished you will have**
- A project at `D:\data-archival-poc` that starts with one command per part (Docker, backend, web page).
- Archives on disk that pass `sha256sum -c` and `zstd -t`.
- A working restore into a separate database, with every record proven identical.
- An `acceptance-report.md` showing the 17 checks, and a README that a stranger can follow.

**What it will not do (on purpose).** No login or roles, no deleting source data, no cloud storage, no encryption, no multi-user setup. It proves the idea works; those come later.

**Time.** About 15 working days at conservative sizing (about 11–12 if cards finish early). Details in §8.

---

## 1. Goal and scope

A **proof of concept** that one person runs locally on Windows: configure archive jobs in a web UI, archive old records to verified files, and restore them on demand.

| Source | Engine | Database (v2qa name) | POC objects |
|---|---|---|---|
| ipd-service | PostgreSQL | `LT_QAIPDBillDB` | `activity_audit` (+ child `activity_audit_change`), `discount_item_transaction` |
| ipd-clinical-service | MongoDB | `LTHS-IPD-CLINICAL` | `api_audit_log` |

Organisation dropdowns (customer → business → site, optional region) come from the environment's core-service database.

**In scope:** connections (from YAML), org sync, schema catalog, archive configurations with preview, archive run, verification, restore (dry run + execute + post-verify), resume after crash, scheduler, explorer, dashboard.

**Out of scope (POC):** login, roles, approvals, audit log, secrets manager, S3, encryption, Parquet, multi-user/HA, deletion of source data, clinical polymorphic collections.

## 2. Rules for the executing agent

1. One task card at a time, in dependency order (§9). A card is done only when every *Done when* check passes. Tick it in `PROGRESS.md` (one line of notes + commit hash if a commit was requested).
2. **Never write to a source database.** Archive code uses read-only connections. Only the restore module writes, and only to a `RESTORE_TARGET` connection (or the source if the config explicitly allows it).
3. **Never modify any HIMS repository** (`D:\Hybrid-Workspace\**` repos, core-service, ipd-service, ipd-clinical-service). The POC lives in its own repo (§3).
4. Build and test **only against local Docker fixtures**. v2qa is used only in task T23 with read-only credentials the user supplies. Never commit credentials, never log record content, never copy real rows into fixtures, commits or notes. Never print passwords, tokens, connection URIs with passwords, or process command lines.
5. Keep the build green after every card: `.\mvnw.cmd -q verify` (backend) and `npm run lint && npm test && npm run build` (UI).
6. If a *Done when* check still fails after **two** fix attempts: stop, write `BLOCKED: <card> — <what failed, what you tried>` in `PROGRESS.md`, hand back. Do not widen scope.
7. No `TODO`, stubs or mocked production paths in a card marked done (tests may use fakes).
8. At most 3 parallel agents, one per lane (Backend / UI / Fixtures-tests). Two agents never edit the same module.
9. **Git:** commit only when the user asks. No `Co-Authored-By` or other trailers in commit messages. Never push.
10. **Follow the per-card loop in §2.1** (test first, full suite once, two fresh reviews, report, `PROGRESS.md`). §6.1 gives each card's first red test, repo rules and review focus.
11. **Context budget:** stop starting new work at 40% of the model's context window; write the handoff section of `PROGRESS.md` (§2.1) and end the session with `HANDOFF: PROGRESS.md#<card>`. A fresh session resumes from it.
12. **Anything a tool can check belongs in a check, not in prose** (lint rule, script, test). When a review finds a mechanical violation, add the check.

### 2.1 Method adopted from `lths-sandbox`

Source: the factory conventions in `git.lifetrenz.com/novel/his-ehr/lths-sandbox` (`AGENTS.md`, `.agent/agents/*`, `CODING_STANDARDS.md`). We adopt the **method** only. `lths-sandbox` is a read-only reference: nothing in it is modified, imported or cloned for the POC, and the POC is a standalone repo outside the org's branching SOP (no `V2-QA`/`development` flow, no `release-flow`, no MRs unless the user asks). If the user later clones `lths-sandbox` and `lths-mgmt`, the roles below map to its agents (`tdd-implementer`, `standards-reviewer`, `spec-reviewer`, `app-runner`).

| Role (sandbox name) | In the POC |
|---|---|
| Orchestrator | The main session: picks the next card from §9, hands one card at a time to an implementer, verifies the report, updates `PROGRESS.md` |
| `tdd-implementer` | One clean session per card: reads the card, §2–§5 and only the sections it names. Never reads the standards checklist in §2.2 while building |
| `standards-reviewer` | Fresh review of the card's diff against §2.2 and the target project's own conventions |
| `spec-reviewer` | Fresh review of the card's diff against the card's *Build* and *Done when* text and the acceptance IDs it covers (missing, unasked-for, wrong) |
| `app-runner` | `scripts\up.sh`, `java -jar …`, `npm run dev`, always following this plan's own commands |

**Per-card loop**
1. **Start:** read `PROGRESS.md` (latest handoff first). Record the base: the last commit hash, or if the user has not allowed commits, the list of changed files so far. Ask once whether the user wants a local checkpoint commit per card (recommended); never commit without a yes.
2. **Seams:** write down the seams the card is tested through (§6.1, column 2) before the first test. Needing a seam not listed means stop and report it as a plan question.
3. **Red → green:** one failing test at a seam, confirm it fails for the expected reason, write only enough code to pass, repeat. Never write all tests first. Refactoring is not in this loop; it comes back as review findings.
4. **Full suite once** at the end (backend `.\mvnw.cmd -q verify`, UI `npm run lint && npm test && npm run build`), plus the card's *Done when* commands.
5. **Review:** two fresh, independent passes (standards, then spec; as parallel subagents when the user allows subagents, otherwise two clean sessions or two separate passes). Findings go back to one implementer pass; at most **2 fix rounds**, then `BLOCKED` (rule 6).
6. **Report** (also pasted into `PROGRESS.md`): card, base and head, files changed, test command, **number of tests that ran** (0 means nothing was tested), anything not done and why.
7. **Tick** the card in `PROGRESS.md`.

**`PROGRESS.md` shape**
```
## Cards            (25 checkboxes: [ ] Tnn name — notes — commit)
## Handoff          (rewritten at 40% context or end of day)
Goal · Where things stand · Files involved · What changed · What failed and why · Next step
## Blocked          (BLOCKED: <card> — <what failed, what was tried>)
```
Write the handoff for a session that remembers nothing: absolute paths, commands, decisions with reasons, what is uncommitted.

### 2.2 Standards applied (review checklist; from `CODING_STANDARDS.md`, adapted)

- **Time:** an Instant is stored and compared in UTC; a calendar date is never shifted by a zone; every `Clock`/`ZoneId` is explicit. Cut-off arithmetic uses the configuration's zone, never the machine's.
- **Type fidelity:** archived values keep the source's exact stored type. Money-like integers stay integers (no float or double anywhere on the path); Int32 vs Int64 and decimal scale survive encode → decode → encode with an identical hash.
- **Contracts (correction rule):** where an input may arrive in an old and a correct form (for example Int32/Int64 `customerBusinessId`), accept both and convert to the correct one; tests cover both forms.
- **Runtime safety:** (1) after any dependency change, run `.\mvnw.cmd dependency:tree -Dincludes=<groupId>` and quote it; flag the same library family twice on the runtime classpath; (2) at least one test boots the **real Spring context** with real auto-configuration and Testcontainers (not only unit or slice tests); (3) nothing at start-up changes JVM-global state (`Security.addProvider`, `System.setProperty`, default `TimeZone`/`Locale`, static singletons); time zone and encoding come from JVM arguments.
- **Data ownership:** a service never reads another service's database in product code. The POC reads the core DB for organisations as a **documented POC exception** limited to `CoreDbOrgSource` (T04) behind a port, so it can be replaced.
- **Seams:** external effects (process, file system, clock, network, database connection) go through injectable interfaces. Tests use fakes, plus **one real but safe integration test per seam**.
- **Test quality:** no implementation-coupled tests (no mocking internal collaborators, private methods, or asserting on the database instead of the interface); no tautological assertions (expected values come from the card, a fixture or a worked example, never recomputed with the code under test).
- **Secrets:** no credentials in code, tests, fixtures, logs or `PROGRESS.md`; enforced by `scripts/check-no-secrets.sh` (T01), run before every card is ticked.
- **Domain terms:** use the vocabulary of `00-research-findings.md` and the BRD for names in code and tests.
- **Target project's own docs win:** before relying on a real service's column list or behaviour (T02, T23), read that service's own `CLAUDE.md`/`README.md` (for example `ipd-service`); some apparent oddities are recorded constraints.

## 3. Fixed technical choices

| Item | Value |
|---|---|
| Repo | `D:\data-archival-poc` (new standalone git repo, branch `main`, not inside any HIMS repo) |
| Layout | `backend\` (Maven, single module), `ui\` (Vite), `fixtures\`, `config\`, `scripts\`, `docker-compose.yml`, `PROGRESS.md`, `README.md`, `.env`, `.env.example`, `.gitattributes`, `.editorconfig` |
| Backend | Java 21 (installed: 21.0.12), Maven wrapper (`mvnw.cmd`; Maven itself is not installed), Spring Boot 3.3.x, Spring Batch 5.1.x, Flyway, Jackson, HikariCP, springdoc |
| Libraries | `org.postgresql:postgresql`, `org.mongodb:mongodb-driver-sync` 5.x, `com.github.luben:zstd-jni`, Testcontainers (postgresql, mongodb), ArchUnit, JUnit 5, AssertJ, jqwik |
| Base package | `com.lifetrenz.darp` (no `security`, no `audit` packages) |
| Metadata DB | PostgreSQL 16, schemas `darp` (Flyway) and `batch` (Spring Batch tables) |
| UI | Node ≥ 20 (installed: 24), React 18, TypeScript 5 strict, Vite 5, TanStack Query 5, React Router 6, React Hook Form + Zod, Tailwind + shadcn/ui, `openapi-typescript` + `openapi-fetch`, Vitest + Testing Library, Playwright |
| API | `/api/v1`, OpenAPI at `/v3/api-docs`, problem-details errors |
| Ports (all `127.0.0.1`) | backend 8095, UI 5175, metadata PG 55432, source PG 55433, restore-target PG 55434, Mongo 57017 (replica set `rs0`). Verified free and outside Windows reserved ranges |
| Archive root | `.\data\archive` (git-ignored) |
| Format | JSONL + Zstd level 6; PG typed convention `darp-pg-v1`; Mongo Canonical Extended JSON v2 |
| Defaults | extract batch 5,000; part 250,000 records / 512 MB; restore batch 1,000; max selected ids 10,000 |

### 3.1 `config\connections.yml`

```yaml
storage:
  - name: local-default
    root: ./data/archive
environments:
  - code: local
    name: Local fixtures
    databases:
      - { name: core,                 role: CORE_ORG,       type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:55433/core",        username: darp_reader,   password: "${LOCAL_SOURCE_PG_PASSWORD}" }
      - { name: ipd-service,          role: SOURCE,         type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:55433/ipd",         username: darp_reader,   password: "${LOCAL_SOURCE_PG_PASSWORD}" }
      - { name: ipd-clinical,         role: SOURCE,         type: MONGODB,    uri: "mongodb://darp_reader:${LOCAL_MONGO_PASSWORD}@127.0.0.1:57017/?replicaSet=rs0&authSource=admin",   database: LTHS-IPD-CLINICAL }
      - { name: ipd-restore,          role: RESTORE_TARGET, type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:55434/ipd_restore", username: darp_restorer, password: "${LOCAL_TARGET_PG_PASSWORD}" }
      - { name: ipd-clinical-restore, role: RESTORE_TARGET, type: MONGODB,    uri: "mongodb://darp_restorer:${LOCAL_MONGO_PASSWORD}@127.0.0.1:57017/?replicaSet=rs0&authSource=admin", database: LTHS-IPD-CLINICAL-RESTORE }
```

At start-up the backend upserts these into `environment`, `database_conn`, `storage_location` (keyed by environment code + database name). Passwords are resolved at connect time and never persisted or logged.

## 4. Windows environment

### 4.1 Measured baseline (this machine)

| Item | State | Action |
|---|---|---|
| Java 21.0.12, Node 24, Git, Docker CLI | present | none (set `JAVA_HOME` for `mvnw.cmd`) |
| Docker daemon | **not running** | start Docker Desktop (WSL2 backend), wait for `docker info` |
| Maven | not installed | use `mvnw.cmd` |
| `psql`, `mongosh`, `jq`, `zstd` | not installed | run in containers (§4.3); optional `winget install` |
| `bash` on PATH | WSL (`system32\bash.exe`) | **never use bare `bash`**; use Git Bash `C:\Program Files\Git\bin\bash.exe` |
| PowerShell | Windows PowerShell 5.1 | no `&&`; never use `>` to write data files (UTF-16/BOM) |
| RAM / disk | 15.9 GB; D: 16.5 GB free, C: 180 GB free | default seed only on D:; see §6 T02 |
| Long paths | disabled | keep paths short; `git config core.longpaths true` |
| Global `core.autocrlf` | `true` | repo-level `.gitattributes` forces LF (§4.2) |

### 4.2 Repo hygiene (done in T01)

`.gitattributes`:
```
* text=auto
*.sh text eol=lf
*.sql text eol=lf
*.js text eol=lf
*.yml text eol=lf
*.yaml text eol=lf
*.json text eol=lf
*.jsonl text eol=lf
*.sha256 text eol=lf
*.md text eol=lf
mvnw text eol=lf
*.cmd text eol=crlf
*.ps1 text eol=crlf
*.zst binary
```
Repo git config: `core.autocrlf=false`, `core.longpaths=true`. `.editorconfig`: `end_of_line = lf`. `.gitignore`: `data/`, `.env`, `target/`, `node_modules/`, `*.log`, `backend.pid`.

### 4.3 Shell and tool policy

- Automation scripts are bash (`*.sh`) and run **only in Git Bash**. Each starts with `#!/usr/bin/env bash`, `set -euo pipefail`, `export MSYS_NO_PATHCONV=1`, and `source scripts/lib/tools.sh`.
- PowerShell entry point `scripts\run.ps1`:
  ```powershell
  param([Parameter(Mandatory)][string]$Script, [Parameter(ValueFromRemainingArguments)]$Rest)
  $env:MSYS_NO_PATHCONV = '1'
  & 'C:\Program Files\Git\bin\bash.exe' -lc "cd '$PSScriptRoot/..' && ./scripts/$Script $Rest"
  exit $LASTEXITCODE
  ```
  Usage: `powershell -ExecutionPolicy Bypass -File scripts\run.ps1 up.sh`
- `scripts/lib/tools.sh` shims (container names `darp-meta-pg`, `darp-source-pg`, `darp-target-pg`, `darp-mongo`):

  | Command | Implementation |
  |---|---|
  | `psql_src`, `psql_tgt`, `psql_meta` | `docker exec -i <container> psql …` |
  | `mongosh` | `docker exec -i darp-mongo mongosh --quiet …` |
  | `jq` | host `jq` if present, else `docker run --rm -i ghcr.io/jqlang/jq:latest` |
  | `zstd -t` | host `zstd` if present, else Alpine container with `apk add zstd`; tests use the Java `ArchiveCheck` class |
  | `sha256sum -c` | Git Bash built-in |
  | `curl` | `curl.exe` (never the PowerShell alias) |
- `package.json` scripts must run in `cmd.exe`: no `VAR=x cmd` (use `cross-env`), no `rm -rf` (use `rimraf`).
- Always `127.0.0.1`, never `localhost` (Windows resolves it to `::1` first).
- Backend and tests run with `-Duser.timezone=UTC -Dfile.encoding=UTF-8`.

### 4.4 Windows code rules (backend)

**`LocalArchiveStorage` (T08)**
- Temp file in the **same directory** as the final file. Publish with `Files.move(tmp, dest)` **without** `ATOMIC_MOVE` (on Windows `ATOMIC_MOVE` silently overwrites; plain move throws `FileAlreadyExistsException`). Test: publishing twice fails and keeps the first file.
- `FileChannel.force(true)` for files. Directory fsync is skipped on Windows (opening a directory throws `AccessDeniedException`); document that durability relies on the NTFS journal.
- POSIX permissions (0700/0600) are skipped when the `posix` attribute view is unavailable; their tests use `assumeTrue(posix)`.
- Close every stream before move/delete. Retry publish 3× (50/150/400 ms) on `AccessDeniedException` / sharing violation (antivirus). `deleteTemp` clears read-only first.
- Keys: lower-case `[a-z0-9._=-]` segments, max 120 chars. Reject `..`, empty segments, `\`, `:`, `*?"<>|`, trailing dot/space, and reserved names `CON PRN AUX NUL COM1–9 LPT1–9`. Compare `toRealPath()` of root and resolved path.
- Execution folders use short ids (`exec=000123`) so total path stays well under 260 characters. Warn at start-up if the absolute archive root exceeds 100 characters.

**Files written (T08/T09)**
- JSONL, sidecars, manifest, `checksums.sha256`: UTF-8, no BOM, **LF only** (write `'\n'`, never `System.lineSeparator()`).
- `checksums.sha256` line: `<64 hex>␣␣<relative/posix/path>` so `sha256sum -c` passes. A unit test fails if any output contains a stray `\r`.

**Connections (T03)**
- `${VAR}` resolves from `System.getenv`, then from a small `DotEnvReader` reading `D:\data-archival-poc\.env`. Values are never logged or persisted.
- Mongo replica set must advertise `127.0.0.1:57017` (container runs `mongod --port 57017`, published `57017:57017`), otherwise the driver cannot reconnect from Windows after discovery.

**Processes (T10, T22)**
- Kill points call `Runtime.halt(137)` (works on Windows). The backend writes its PID to `data\backend.pid` at start-up. External kill: `taskkill //F //PID <pid>` (double slash in Git Bash).
- Scripts and kill tests start `java -jar backend\target\darp.jar`, never `mvnw spring-boot:run` (killing the wrapper leaves the JVM alive).

**Time zones (T06, T14)**
- Containers and backend run in UTC; every `Clock`/`ZoneId` is explicit. DST tests use `Europe/London` and `America/New_York` (`Asia/Dubai` has no DST).

## 5. Fixtures (built in T02)

### 5.1 Docker layout
- Services `darp-meta-pg` (55432), `darp-source-pg` (55433; DBs `core` and `ipd`; `pg_stat_statements` via `command: ["postgres","-c","shared_preload_libraries=pg_stat_statements"]`), `darp-target-pg` (55434; `ipd_restore`), `darp-mongo` (57017).
- **Named volumes for data. No bind mounts for data directories.** Only `./fixtures:/fixtures:ro` is bind-mounted.
- **Mongo keyfile:** generated in the container entrypoint into a named volume (NTFS cannot hold the required 400 permission):
  ```yaml
  command: >
    bash -c "[ -f /keyfile/key ] || (openssl rand -base64 756 > /keyfile/key);
             chmod 400 /keyfile/key; chown mongodb:mongodb /keyfile/key;
             exec mongod --replSet rs0 --port 57017 --bind_ip_all --keyFile /keyfile/key"
  ```
  `00-init-rs.js` runs after start with member host `127.0.0.1:57017`, then `10-users.js`.
- `docker compose up -d --wait` with healthchecks. `up.sh` seeds only if the seed marker is absent. `reset.sh` drops volumes and reseeds. `doctor.sh` pre-flight: `docker info`, five ports free (`netstat -ano`), `.env` has the three password variables, ≥ 10 GB free on the repo drive and Docker's drive (prints pass/fail, never values).

### 5.2 Core (org) schema — DB `core`
| Table | Columns |
|---|---|
| `customer` | `id bigint PK`, `name`, `active boolean` |
| `customer_business` | `id PK`, `name`, `identifier`, `active`, `customer_id`, `customer_name` |
| `system_master` | `id PK`, `name_en`, `identifier_code`, `type_identifier`, `active` |
| `customer_business_site` | `id PK`, `name`, `aliasname`, `active`, `customer_business_id`, `customer_business_name`, `region_id NULL`, `region NULL`, `time_zone NULL`, `is_lab`, `is_external_clinic` |

Seed: customers 1, 2; businesses 11 (cust 1), 21 (cust 2); regions 501, 502 (`type_identifier='REGN'`) plus one non-REGN master row (must be ignored); sites 111 (region 501, tz `Asia/Dubai`), 112 (**no region**), 113 (region 502, **no time zone**), 211 (region 501).

### 5.3 ipd schema — DB `ipd`
- `activity_audit` (41 columns, `id bigint` PK with sequence, `activity_timestamp timestamp NOT NULL`, check constraints on `activity_type` and `operation_status`, nullable `customer_id`/`customer_business_id`/`site_id`, index `idx_activity_audit_tenant_ts (customer_business_id, activity_timestamp DESC, id DESC)`).
- `activity_audit_change` (13 columns; `audit_id NOT NULL` FK → `activity_audit(id)`).
- `discount_item_transaction` (22 columns; FKs to `discount_transaction`, `sales_order_item`, `return_order_item`, which exist as `id bigint PK` only).
- Every table's `id` default is `nextval('<table>_id_seq')` with the sequence owned by the column (so `pg_get_serial_sequence` works).
- Column lists come from `00-research-findings.md` §2. If the user provides v2qa read-only access, column **metadata only** (`information_schema.columns`) may be read; never row data.

Seed (`generate_series`, `setseed(0.42)`):
| Table | Rows | Distribution |
|---|---|---|
| `activity_audit` | 200,000 | timestamps uniform over last 24 months; business 11: 70%, 21: 29%, 1% null customer+business; site 111/112/113 for 11, 211 for 21, 18% null site; status SUCCESS 90 / FAILED 8 / PARTIAL 2 |
| `activity_audit_change` | ~0.45 per audit row | `audit_id` references existing ids |
| `discount_item_transaction` | 2,000,000 (`SEED_DIT_ROWS`) | `created_date` over 24 months; scope columns populated |
| Edge rows (`activity_audit`) | 50 | Arabic/Devanagari/emoji, empty vs null strings, 1 MB `request_body`, microsecond timestamps, exact-midnight values |

`ipd_restore` on target PG: same DDL, no rows, sequences start at 1 (exercises sequence check BR-34).

**Sizing on this machine:** default 2M rows ≈ 1–1.5 GB. The 12M option needs ≈ 6 GB plus archive output and a restore copy; enable only after confirming ≥ 40 GB free on the drive hosting Docker's disk image (C:).

### 5.4 Mongo — replica set `rs0`
- `LTHS-IPD-CLINICAL.api_audit_log`: 100,000 docs shaped like v2qa (`_class`, `action`, `customerId`, `customerBusinessId`, `siteId` missing on 29%, `durationMs`, `endpoint`, `httpMethod`, `module`, `mpi`, `patientId`, `patientName` synthetic, `performedBy`, `requestBody`, `requestParams`, `responseBody` on 61%, `responseStatus`, `success`, `timestamp` Date over 24 months). 1% missing `customerId`/`customerBusinessId`. `customerBusinessId` is Int32 on 50% / Int64 on 50%. 5 docs ≈ 1 MB and 1 doc ≈ 15 MB, **built inside the seed JS** (`'x'.repeat(n)`).
- Indexes: `{timestamp:1}`, `{customerBusinessId:1, timestamp:-1}`, `{module:1}`, `{patientId:1}`.
- `LTHS-IPD-CLINICAL-RESTORE.api_audit_log`: empty, same indexes.

### 5.5 Database users
- `darp_reader`: SELECT only on `core`, `ipd`; Mongo `read` on `LTHS-IPD-CLINICAL`.
- `darp_restorer`: SELECT/INSERT on `ipd_restore` tables + sequence USAGE/SELECT; Mongo `readWrite` on `LTHS-IPD-CLINICAL-RESTORE`.
- `darp_writer_test`: INSERT on `ipd` (used only to prove writable-account detection, FR-03).

## 6. Task cards

Lanes: **B** backend, **U** UI, **F** fixtures/tests. Sizes: S ≤ 2 h, M ≤ 1 day, L ≤ 2 days.

| ID | Lane | Size | Deps | Build | Done when |
|---|---|---|---|---|---|
| **T01** Scaffold | B+U | S | — | Repo at `D:\data-archival-poc`; backend app bound to `127.0.0.1:8095`; Vite app (Tailwind, shadcn, ESLint, Vitest); `.gitattributes`, `.editorconfig`, `.gitignore`, repo git config; `scripts\run.ps1`, `scripts\lib\tools.sh`; `.env.example` (names only); `PROGRESS.md` in the shape of §2.1 (25 unchecked cards, Handoff, Blocked sections); `scripts/check-no-secrets.sh` (fails on password-like literals, `.env` tracked, or URIs with embedded passwords) | `.\mvnw.cmd -q verify` passes; `npm run lint && npm test && npm run build` passes; `GET http://127.0.0.1:8095/actuator/health` → UP |
| **T02** Fixtures | F | L | T01 | §5 in full; `doctor.sh`, `up.sh`, `down.sh`, `reset.sh` | `run.ps1 reset.sh` completes; `psql_src` counts match §5.3; ≈ 29% of Mongo docs lack `siteId`; `darp_reader` INSERT fails on PG and Mongo; `darp_restorer` can INSERT into `ipd_restore`; Mongo reachable from the host with the `replicaSet=rs0` URI |
| **T03** Registry + connection test | B | M | T01 (T02 for integration) | Flyway `V1__core.sql` (`environment`, `database_conn` with role/type/name/options jsonb and no secret column, `storage_location`); `batch` schema script; YAML loader (env substitution, `DotEnvReader`, fatal clear error on missing variable); start-up upsert; `SourceConnectionFactory` (Hikari max 2 read-only per PG; one `MongoClient` per URI); `POST /api/v1/databases/{id}/test` → `{reachable, serverVersion, replicaSet, canWrite}` (PG via `has_table_privilege`/`has_database_privilege`; Mongo via `connectionStatus` `showPrivileges`); `GET /environments`, `/environments/{id}/databases`, `/storage-locations`; problem-details handler; storage path must exist and be writable | Testcontainers tests pass (missing env var fails start-up; writable account detected); against compose, test on each fixture connection returns `canWrite` false for sources, true for targets and `darp_writer_test` |
| **T04** Org sync | B | M | T03, T02 | `V2__org.sql`; `CoreDbOrgSource` (system_master filtered `type_identifier='REGN'`); upsert with change counts; deactivate never deletes; `POST /environments/{id}/org-sync`, `GET …/org-sync-runs`, `GET …/org-tree` | P-AC-03 via API; second sync returns all-zero changes |
| **T05** Catalog | B | M | T03 | `V3__catalog.sql` (`data_object`, `schema_snapshot`, `object_relation`); PG introspection (columns, PK, FKs from `pg_constraint`, `reltuples`); Mongo introspection (`$sample` 500 → paths, BSON types, presence %, indexes); fingerprint = SHA-256 of canonical JSON; endpoints for available objects, register (rejects composite/no PK), schema refresh (new version only if fingerprint changes), schema, list; child relations auto-created from FKs | Registering the 4 objects succeeds; `activity_audit_change → activity_audit` relation exists; refresh without change keeps version 1 |
| **T06** Eligibility + translators | B | M | T05 | Pure-Java model (ownership fields, scope, date field/type, retention DAYS/MONTHS/YEARS, cut-off zone, window lower bound, conditions EQ/NE/IN/NOT_IN/IS_NULL/IS_NOT_NULL/LT/LE/GT/GE, type validation); `CutoffCalculator` (DST-safe, month-end); `PgPredicateTranslator` (parameterised, identifiers from snapshot only); `MongoFilterTranslator` (`$in [Int32, Int64]` for numeric scope); in-memory `RecordPredicate`; predicate text renderer | jqwik (≥ 200 tries): SQL result == in-memory evaluator == Mongo result; boundaries: exactly at cut-off excluded, at lower bound included, DST day (explicit DST zones), 31 Mar − 1 month |
| **T07** Configs + preview | B | M | T06, T04 | `V4__config.sql` (trigger blocks edits of activated versions); create/update draft, activate (source `canWrite=false`, business/site active, schema fingerprint equals live), deactivate, new version, schedule toggle, hold; `POST /archive-configs/{id}/preview` → `{eligible, unresolvedScope, oldest, newest, estimatedBytes, predicateText, histogramByMonth}`; warnings for mutable date fields and retention < 30 days | P-AC-04 and P-AC-05 via API (integration test computes expected counts with independent SQL / `countDocuments`) |
| **T08** Storage + codecs | B | M | T03 | `ArchiveStorage` + `LocalArchiveStorage` per §4.4; `PgRowCodec` (type table; unsupported type → exception naming it); `MongoDocCodec` (Canonical EJSON v2); `RecordHasher` (SHA-256 of canonical bytes); decode path | Storage contract suite (publish-twice-fails, reserved-name rejected, no CR in output); codec round-trip matrix; hash stable across encode→decode→encode |
| **T09** Writers | B | S | T08 | `PartWriter` (zstd, SHA-256 of compressed bytes, roll by records/bytes, never splits a record); `SidecarWriter` (`{"id","h","n"}`); `ManifestBuilder` (no record content); `checksums.sha256` writer; key builder `env=/cust=/biz=/site=/obj=/exec=` | Unit tests: output passes `zstd -t` (container or `ArchiveCheck`) and `sha256sum -c` in Git Bash |
| **T10** archiveJob | B | L | T07, T09 | `V5__execution.sql` (partial unique index one active run per config; `execution`, `execution_object`, `archive_part` incl. `PUBLISHING`, `manifest`, `state_transition`, `execution_error`); state machine; dispatcher (`SKIP LOCKED`, max 2 jobs, 1 per source DB); Spring Batch `archiveJob` (`prepare`, `extract` with keyset readers and child objects via `fk = ANY(parentIds)`, two-phase publish, cancel check between batches, `manifest`); abandoned-job reconciler; `POST /archive-configs/{id}/runs` (`Idempotency-Key`), executions list/detail/parts/transitions/errors, cancel, resume; PID file | Each fixture config reaches `EXTRACTED` with files on disk; double Run now → one execution; cancel → `CANCELLED`; resume after forced failure gives identical sidecar ids to a clean run |
| **T11** Verification | B | M | T10 | `V6__verification.sql`; mandatory checks `FILES_PRESENT`, `CHECKSUMS`, `DECOMPRESS_PARSE`, `COUNTS`, `IDENTITY_SET`, `SCOPE_MATCH`, `ELIGIBILITY_MATCH`; reported `SOURCE_COMPARE`, `COMPLETENESS`; report JSON in `reports\`; `verify` + `publish` steps (`_FINALIZED`, `ARCHIVED_VERIFIED` / `VERIFICATION_FAILED`); `verifyJob`; verify/verifications/manifest endpoints | P-AC-06…10 as integration tests. When T11 is done, start T25 (Velox) or ask the user whether to do it next. |
| **T12** Restore dry run | B | L | T11 | `V7__restore.sql`; id resolver (FULL / SELECTED ≤ 10,000 / site filter); PG inspector (columns/types/nullability/defaults, missing FK parents, sequence `last_value` vs max id → block); Mongo inspector (unique indexes, `_class` warning); identical/different by hash; dry-run job + `input_digest`; restore endpoints | Dry runs produce the blocking/non-blocking outcomes of P-AC-12 (sequence block) and P-AC-13 (FAIL_ON_CONFLICT block) plus schema/dependency cases |
| **T13** Restore execute | B | M | T12 | `PgRestoreWriter` (explicit columns, batch insert, `ON CONFLICT (id) DO NOTHING` for `SKIP_EXISTING`), `MongoRestoreWriter` (`insertMany` unordered, E11000 handling); `restoreJob` parent-before-child, per-batch checkpoint, resume, cancel; precondition: latest dry run, same digest, ≤ 24 h, not blocking; `allowRestoreToSource` flag; post-verify | P-AC-12, 13, 14 as integration tests |
| **T14** Scheduler | B | S | T10 | Poller every 30 s with injectable `Clock`; `SKIP LOCKED` claim; `next_run_at` for DAILY/WEEKLY/MONTHLY/CRON in the schedule's zone; missed runs collapse to one; skip reasons stored | P-AC-15 with fixed clock; two scheduler instances create exactly one execution |
| **T15** Explorer + dashboard APIs | B | S | T11 | `GET /archives` (filters, paged), `GET /archives/locate` (part, line, hash — no content), `GET /dashboard/summary` | API tests against T11 archives |
| **T16** UI shell | U | M | T01 | Left nav (Dashboard, Connections, Organisations, Data objects, Configurations, Executions, Archives, Restores); `npm run api:gen` from `http://127.0.0.1:8095/v3/api-docs` into committed `src\api\schema.d.ts`; `openapi-fetch` + TanStack Query hooks; `DataTable`, `StatusChip`, `StageTimeline`, `ConfirmDialog`, `ErrorAlert`, `EmptyState`; polling 3 s → 15 s; Vite `server.host=127.0.0.1`, port 5175 `strictPort`, proxy `/api` and `/v3` to `http://127.0.0.1:8095` | Lint/test/build green; Playwright smoke opens every nav item |
| **T17** UI: connections, orgs, objects | U | M | T16, T04, T05 | Connections (read-only list, Test button with reachable/version/replica set/**can write** badges); Organisations (sync, tree with "no region" / "no time zone" / inactive tags); Data objects (available, register, schema viewer, relations, refresh) | Playwright: sync → 4 sites with expected tags; register the 4 objects |
| **T18** UI: config wizard | U | L | T16, T07 | Config list (status, schedule toggle, hold, last/next run, Run now); 6-step wizard (Source, Scope, Eligibility with `ConditionBuilder`, Destination, Schedule, Preview); Save draft / Activate / New version; Zod mirrors API | Playwright creates the `activity_audit` and `api_audit_log` configs; preview counts equal API values |
| **T19** UI: executions | U | M | T16, T10 (T11 for checks) | List with filters; detail with stage timeline, counters, parts, verification checks, drift counts, errors; Cancel / Resume / Re-verify with confirm | Playwright: Run now → `ARCHIVED_VERIFIED`; Re-verify creates a second verification run |
| **T20** UI: archive explorer | U | S | T16, T15 | Filters, grid, detail with manifest viewer, parts, verification history, restores; "Find a record by id" | Playwright: filter business 11 → archive visible; locate id → part/line shown |
| **T21** UI: restore center | U | M | T16, T13 | Wizard: archive → mode (FULL/SELECTED, textarea or upload with count) → target (same-environment `RESTORE_TARGET`, plus source only if allowed) → conflict strategy → dry run → report (blocking items red) → confirm → progress → report; history | Playwright: P-AC-13 flow |
| **T22** Recovery suite | F | M | T11, T13 | Kill points K1–K10 (`darp.test.kill-point=K2` → `Runtime.halt(137)`); `kill-points.sh` loop (start jar, run, die, restart, resume, assert invariants via API and files) | All kill points green in one run; P-AC-11 covered |
| **T23** Acceptance | F | M | T13, T14, T21, T22 | `scripts/acceptance.sh` for P-AC-01…16 (curl.exe, jq, psql_*, mongosh, zstd, sha256sum) → pass/fail table + `acceptance-report.md` (LF). Then `config\connections.v2qa.example.yml` (no secrets); user supplies read-only v2qa creds and an isolated restore target; agent runs P-AC-04…06 and P-AC-12 (isolated target only), records counts only in `PROGRESS.md`. **Stop and ask** if creds are missing or the target is not isolated | Fixture acceptance all PASS; v2qa results recorded or explicitly deferred by the user |
| **T24** README | F | S | T23 | Prerequisites (Docker Desktop WSL2, Java 21, Node ≥ 20, Git for Windows), `.env` setup, start commands in PowerShell and Git Bash, POC walkthrough, adding an environment, troubleshooting (daemon not running, port in use via `netstat -ano`, CRLF in `.sh`, Mongo "cannot resolve host", MAX_PATH, verification failed, resume, restore blocked by sequence), POC limits | Fresh clone in a clean directory reaches P-AC-06 following only the README |
| **T25** Velox search trial | F | M | T11 | **Status: APPROVED** by the project lead on 17 Dec 2026. Velox means Meta's open-source query engine. Goal: find out whether Velox makes searching archived data faster. Steps: make a Parquet copy of one verified archive; run Presto with Velox in Docker; run 3 or 4 real searches; compare results and speed with reading the archive files directly, and with DuckDB. Rules: the `.jsonl.zst` files stay the only real archive; never use the Parquet copy for verification or restore; use test data only; do not change T08 to T11 code or the archive format | A short report shows matching results, speeds, setup effort and a clear yes/no recommendation |

### 6.1 Execution playbook per card (how each card is run with the method in §2.1)

For every card: run the per-card loop (§2.1), review against §2.2, and prove it with the card's *Done when*. Columns below add what is specific to the card.

| Card | Seams tested through; first red test | Repo rules applied (§2.2) | Review focus (standards ∥ spec) | Proof and report extras |
|---|---|---|---|---|
| **T01** | No TDD (scaffold). Seams: Spring context start; Vitest smoke. First test: context loads and `/actuator/health` is UP | Secrets check as a script; LF endings via `.gitattributes`; test-JVM flags | Standards: no secrets, no CRLF, DB auto-config exclusion documented. Spec: every §3 / §4.2 file exists | health output, `git status` clean of CRLF, `scripts/check-no-secrets.sh` passes |
| **T02** | Seams: `psql_src`/`mongosh` against the running containers. First test (script): `darp_reader` INSERT is denied | Read the real `ipd-service` `CLAUDE.md` before column lists; no row data from v2qa; edge rows exactly as §5.3 | Standards: no passwords in compose or logs, named volumes. Spec: every count and edge case in §5 | counts printed (no data), reader-denied output |
| **T03** | Seams: `ConnectionTester` (REST), `SourceConnectionFactory`, `EnvSource`. First test: YAML with a missing env var fails start-up with a clear message | Runtime safety (real-context test with Testcontainers; `dependency:tree` for `postgresql`, `mongodb-driver`, `zstd-jni`); no password in logs | Standards: password never logged or persisted; only `connections.yml` and `.env` read. Spec: `canWrite` results per fixture connection | test count, dependency-tree excerpt, `curl.exe` outputs |
| **T04** | Seam: `OrgSource` port with a fake plus one real integration test on `CoreDbOrgSource`. First test: non-REGN `system_master` row ignored | Data-ownership exception documented and isolated; `time_zone` kept as a string (never shifted) | Standards: exception confined to the one class. Spec: P-AC-03 counts and tags | org-tree JSON counts, second sync all zero |
| **T05** | Seam: `SchemaIntrospector` (PG, Mongo). First test: fingerprint unchanged on refresh | Type fidelity (column types recorded exactly); no cross-DB reads | Standards: identifiers only from snapshots. Spec: 4 objects register, relation exists, version stays 1 | introspection results for the 4 objects |
| **T06** | Seams: `CutoffCalculator`, `PgPredicateTranslator`, `MongoFilterTranslator`, `RecordPredicate`. First test: a row exactly at the cut-off is excluded | Time rules (explicit zones, DST zones `Europe/London`, `America/New_York`); correction rule for Int32/Int64 (`$in`) | Standards: parameterised SQL, no string-built identifiers from input. Spec: boundary list in the card and ≥ 200 property tries | property-test seed and try count |
| **T07** | Seam: `POST /archive-configs/{id}/preview` over REST. First test: preview eligible count equals independent SQL for business 11 | Real-context test; OpenAPI shows the new endpoints; DB trigger blocks edits of activated versions (a check, not prose) | Standards: no write path to sources. Spec: P-AC-04 and P-AC-05 | SQL/Mongo count vs preview output |
| **T08** | Seams: `ArchiveStorage` contract suite (reusable for other backends), `PgRowCodec`, `MongoDocCodec`, `RecordHasher`. First test: publish twice fails and keeps the first file | Type fidelity (hash stable encode→decode→encode); Windows rules in §4.4 | Standards: path guard, no overwrite, close-before-move. Spec: codec matrix cases from `05-testing-strategy.md` §2.1 | contract suite and matrix counts |
| **T09** | Seams: `PartWriter`, `SidecarWriter`, `ManifestBuilder`, checksums writer. First test: a written part passes `ArchiveCheck` and `sha256sum -c` | LF-only output test (no stray `\r`) | Standards: no record content in the manifest. Spec: layout `env=/cust=/biz=/site=/obj=/exec=` | `sha256sum -c` and `ArchiveCheck` output |
| **T10** | Seams: execution REST API, `ExtractReader` (PG, Mongo), `ArchiveStorage`, `Clock`. First test: double Run now with one `Idempotency-Key` gives one execution | Real-context boot test; no JVM-global state at start-up (reconciler is a no-op when nothing is abandoned); read-only source connections | Standards: sources never written, keyset reads, cancel check between batches. Spec: cancel → `CANCELLED`; resume gives identical sidecar ids | clean-run vs resumed-run id-set diff |
| **T11** | Seams: verification API and each check class. First test: a flipped byte makes `CHECKSUMS` fail naming the file | Test quality (expected counts from independent queries, not the code under test) | Standards: mandatory vs reported checks separated. Spec: P-AC-06…10 | verification report JSON (counts only) |
| **T12** | Seams: restore REST API, `TargetInspector` (PG, Mongo), `IdResolver`. First test: dry run blocks when the sequence is behind max archived id | Type fidelity; target inspector never writes; `input_digest` stable | Standards: dry run has no side effects. Spec: P-AC-12 sequence block, P-AC-13 `FAIL_ON_CONFLICT` block | dry-run report (sections and counts only) |
| **T13** | Seams: restore execute API, `PgRestoreWriter`, `MongoRestoreWriter`. First test: `SKIP_EXISTING` with 20 identical rows gives 80 inserted / 20 skipped | Writes only to a `RESTORE_TARGET` (or source only with the explicit flag); parent-before-child; post-verify hashes | Standards: precondition (same digest, ≤ 24 h, not blocking) enforced server-side. Spec: P-AC-12, 13, 14 | post-verify result and counts |
| **T14** | Seam: `Scheduler` with a fixed `Clock`. First test: a daily config fires at its zone-local time | Time rules; missed runs collapse to one | Standards: no real clock in logic. Spec: skip reasons stored; two instances create one execution | test with fixed clock |
| **T15** | Seams: archives, locate, dashboard REST. First test: locate returns part and line, never content | Secrets and PHI-like content never returned | Standards: pagination and filters server-side. Spec: card's endpoints and filters | API responses (metadata only) |
| **T16** | Seams: generated API client, `DataTable`, `ErrorAlert`. First test: `ErrorAlert` renders a problem-details error | Generated types committed (LF); no hand-edited generated file | Standards: no `any`, strict TypeScript, 127.0.0.1 only. Spec: every nav item has an empty state | Playwright smoke across nav |
| **T17** | Seams: pages through the API client (Testing Library) plus Playwright. First test: Connections page shows "can write" warning | Tags for missing region/time zone come from API values, never recomputed in UI | Standards: server state in TanStack Query. Spec: P-AC-02, P-AC-03 | Playwright run output |
| **T18** | Seams: wizard steps and `ConditionBuilder`. First test: operator list depends on field type | Zod schemas mirror API validation; preview values come from the API | Standards: no logic duplicated from the backend. Spec: 6 steps, preview matches API | preview counts UI vs API |
| **T19** | Seams: execution pages via API client. First test: timeline renders the stages of an execution | Polling helper (3 s → 15 s) tested with fake timers | Standards: confirm dialogs on cancel/resume/re-verify. Spec: checks table columns | Playwright run to `ARCHIVED_VERIFIED` |
| **T20** | Seams: explorer pages. First test: filter by business 11 narrows the grid | Locate shows location only, no record content | Standards: no content leakage. Spec: manifest viewer, locate | Playwright run |
| **T21** | Seams: restore wizard. First test: blocking items render red and disable Execute | Execute precondition mirrored from the server, never trusted client-side | Standards: only same-environment targets listed. Spec: P-AC-13 through the UI | Playwright run |
| **T22** | Seam: named kill points via test property. First test: K1 halt then resume yields the same id set | Windows process rules (PID file, `taskkill`, jar start); invariants (a)–(e) from `05-testing-strategy.md` §3 | Standards: kill points inert unless the test property is set. Spec: K1–K10 all covered | kill-point table with pass/fail |
| **T23** | Seam: `acceptance.sh` against the running stack. First check: P-AC-01 | Read-only credentials only; counts only in `PROGRESS.md`; read the target service's own `CLAUDE.md` first; stop if the restore target is not isolated | Standards: no record content in the report. Spec: every P-AC row accounted for | `acceptance-report.md` |
| **T24** | Seam: a clean directory. First check: follow the README verbatim | Troubleshooting entries come from problems actually hit during the build | Standards: no secrets in README. Spec: reaches P-AC-06 with no extra steps | transcript summary |
| **T25** | Seam: a Parquet copy of one verified archive queried by Presto+Velox, direct file reads and DuckDB. First check: the same search returns identical results on all three | Test data only; Parquet copy is never used for verification or restore; `.jsonl.zst` stays the only real archive; no change to T08–T11 code or the archive format | Standards: nothing outside the trial folder changed. Spec: report with matching results, speeds, setup effort, yes/no | trial report |

## 7. Acceptance criteria (definition of "POC works")

| ID | Check |
|---|---|
| P-AC-01 | Compose + backend + UI start with one command each; UI opens with no login (Playwright smoke) |
| P-AC-02 | Connections page lists the 5 YAML connections; sources show read-only, targets writable; `darp_writer_test` is flagged "can write" and cannot be a source |
| P-AC-03 | Org sync for `local`: 2 customers / 2 businesses / 4 sites; site 112 "no region", 113 "no time zone"; non-REGN row ignored; re-sync 0 changes |
| P-AC-04 | `activity_audit`, business 11, retention 180 days: preview eligible and unresolved counts equal independent SQL |
| P-AC-05 | Same for Mongo `api_audit_log`, business 11, site 111; docs without `siteId` counted unresolved; Int32 and Int64 both matched |
| P-AC-06 | Run now → `ARCHIVED_VERIFIED`; parts, sidecars, `manifest.json`, `checksums.sha256`, `_FINALIZED` on disk; `sha256sum -c` and `zstd -t` pass |
| P-AC-07 | Child `activity_audit_change` rows of archived parents are archived; counts equal SQL |
| P-AC-08 | Second run archives only the next window; union of runs = SQL eligible set |
| P-AC-09 | One tampered byte → Re-verify → `VERIFICATION_FAILED` naming the file |
| P-AC-10 | 10 archived source rows updated → Re-verify → 10 `CHANGED_SINCE_ARCHIVE`, status stays verified |
| P-AC-11 | Backend killed mid-extraction → restart → Resume → same id set as a clean run, no duplicates |
| P-AC-12 | FULL restore into `ipd_restore`: dry run blocks on sequence → after `setval` passes → execute → post-verify `VERIFIED`; children after parents |
| P-AC-13 | SELECTED restore of 100 ids with 20 existing: `SKIP_EXISTING` → 80 inserted / 20 skipped; `FAIL_ON_CONFLICT` dry run is blocking |
| P-AC-14 | Mongo FULL restore → `VERIFIED`; Int32/Int64, Date, ObjectId preserved |
| P-AC-15 | Schedule fires at its time (fixed `Clock`); disabled/on-hold skipped with reason |
| P-AC-16 | Source DB logs show zero INSERT/UPDATE/DELETE from `darp_reader` (`pg_stat_statements` / Mongo profiler) |
| P-AC-17 | P-AC-04…06 and 12 against v2qa with user-supplied read-only creds (T23; evidence = counts only) |

Windows notes for the checks: tamper with `printf '\x00' \| dd of=<file> bs=1 seek=100 conv=notrunc` in Git Bash; kill with PID file + `taskkill`; "fixture admin" SQL through `psql_src` / `psql_tgt`; write `acceptance-report.md` from bash (`cat > file`), never PowerShell `>`.

## 8. Day-by-day schedule (15 working days, conservative; ≈ 11–12 if cards finish under cap)

| Day | Backend | UI | Fixtures / tests | End-of-day check |
|---|---|---|---|---|
| 0 (user, 1–2 h) | | | Start Docker Desktop; create `D:\data-archival-poc`; copy `.env.example` to `.env` with 3 local passwords | `docker info` works |
| 1 | **T01** (am), start **T03** | start **T16** | start **T02** | build green; `/actuator/health` UP |
| 2 | finish **T03** | finish **T16** | finish **T02** | `doctor.sh` green; sources read-only in connection test |
| 3 | **T04** | idle | **T08** (2nd backend agent) | org counts 2/2/4; re-sync 0 changes |
| 4 | **T05** | idle | finish **T08**, **T09** | 4 objects registered; codec matrix green |
| 5 | **T06** | **T17** | finish **T09** | property tests (≥ 200 tries) green |
| 6 | **T07** | finish **T17** | idle | preview counts equal independent counts |
| 7 | **T10** day 1 | **T18** day 1 | | |
| 8 | **T10** day 2 | **T18** day 2 | | run reaches `EXTRACTED`; wizard preview matches API |
| 9 | **T11** | **T19** | **T14** | runs reach `ARCHIVED_VERIFIED`; tamper detected |
| 10 | **T12** day 1 | **T20** | **T15** | |
| 11 | **T12** day 2 | idle | | dry run blocks on sequence and conflicts |
| 12 | **T13** | idle | | full and selected restores verify |
| 13 | fixes | **T21** | **T22** | K1–K10 pass |
| 14 | | | **T23** on fixtures (user supplies v2qa creds) | 17 checks pass on fixtures |
| 15 | | | **T23** v2qa run, **T24**, buffer | clean-directory README run reaches P-AC-06 |

Backend is the critical lane (Days 1–13). Highest-risk days: 4–6 (T05/T06/T08) and 7–8 (T10). Allow 1–2 h per day for the user to review each end-of-day check. Each card now includes its two review passes (§2.1 step 5), already inside the card sizes; a card that cannot converge within 40% of the context budget is mis-cut: split it or hand it back with a handoff, do not push on.

## 9. Dependency order (critical path in bold)

`T01 → T02`; `T01 → T03 → T04`; `T03 → T05 → T06 → T07`; `T03 → T08 → T09`; `T07 + T09 → T10 → T11 → T12 → T13`; `T10 → T14`; `T11 → T15`; `T01 → T16 → T17/T18/T19`; `T15 → T20`; `T13 → T21`; `T11 + T13 → T22`; `T13 + T14 + T21 + T22 → T23 → T24`; `T11 → T25` (approved, off the critical path).

**Critical path: T01 → T03 → T05 → T06 → T07 → T10 → T11 → T12 → T13 → T22 → T23 → T24** (≈ 12.5 agent-days at card caps).

## 10. One-time pre-flight (user)

1. Start **Docker Desktop**; confirm WSL2 backend; wait until `docker info` succeeds.
2. `mkdir D:\data-archival-poc; cd D:\data-archival-poc; git init -b main`.
3. Create `.env` from `.env.example` with `LOCAL_SOURCE_PG_PASSWORD`, `LOCAL_TARGET_PG_PASSWORD`, `LOCAL_MONGO_PASSWORD` (local-only values you choose).
4. Optional: `winget install jqlang.jq Meta.Zstandard MongoDB.Shell` (otherwise containers are used).
5. Provide v2qa read-only credentials and an isolated restore target only when T23 asks.

## 11. Quick command reference (Windows)

| Action | PowerShell | Git Bash |
|---|---|---|
| Start infrastructure | `powershell -ExecutionPolicy Bypass -File scripts\run.ps1 up.sh` | `./scripts/up.sh` |
| Reset fixtures | `… run.ps1 reset.sh` | `./scripts/reset.sh` |
| Pre-flight check | `… run.ps1 doctor.sh` | `./scripts/doctor.sh` |
| Backend build + test | `cd backend; .\mvnw.cmd -q verify` | `cd backend && ./mvnw -q verify` |
| Backend run | `java -jar backend\target\darp.jar` | `java -jar backend/target/darp.jar` |
| UI dev server | `cd ui; npm run dev` | `cd ui && npm run dev` |
| UI checks | `cd ui; npm run lint; npm test; npm run build` | `npm run lint && npm test && npm run build` |
| Regenerate API client | `cd ui; npm run api:gen` (backend running) | same |
| Acceptance | `… run.ps1 acceptance.sh` | `./scripts/acceptance.sh` |
| Recovery suite | `… run.ps1 kill-points.sh` | `./scripts/kill-points.sh` |

## 12. Deliberately left for later

Login and roles, audit log, approval workflow, secrets manager, S3, encryption, multi-instance workers, archive units and cross-object eligibility, clinical polymorphic collections, deletion. The backend keeps seams for them; none of the POC shortcuts (YAML connections, no auth) are baked into domain code.

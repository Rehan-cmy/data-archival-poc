# PROGRESS

## Cards
- [x] T01 Scaffold — backend (Spring Boot 3.3.13, 127.0.0.1:8095, health UP without DB), UI (Vite 5, 1 test), scripts, hygiene files; 1 backend + 1 UI test ran; not committed (user said no commits)
- [ ] T02 Fixtures
- [ ] T03 Registry + connection test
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
Where things stand: T01 and T16 done and ticked. Nothing committed (user said no commits). T16 report: base = untracked tree (no commits), head = same; changed: ui\src\{api,components,hooks,pages}, nav.ts, Layout.tsx, App.tsx, main.tsx, ui\e2e, playwright.config.ts, vite.config.ts (proxy, test exclude), eslint/tsconfig, package.json (api:gen, e2e), backend\pom.xml (+springdoc-openapi-starter-webmvc-ui 2.6.0, tree checked), .gitattributes (*.ts/tsx/css LF), .gitignore. Tests: UI 22 passed, Playwright 1 passed (Edge channel), backend 1 passed.
Decisions: schema.d.ts generated from a temporary backend on port 8096 (port 8095 was held by a pre-existing JVM, PID 8544, that I did not touch; it locked backend\target\darp.jar until it exited; plain `mvnw verify` then passed, 1 test). schema.d.ts is empty (no endpoints yet): rerun `npm run api:gen` (backend on 8095) after T03/T04/T05 add controllers. usePolledQuery is untested and unused until T17.
Commands: set JAVA_HOME=C:\Program Files\Java\jdk-21.0.12.1; backend .\mvnw.cmd -q verify ; ui: npm run lint; npm test; npm run build; npx playwright test (starts vite on 5175).
What failed and why: Playwright bundled Chromium missing (fixed with channel msedge); jsdom import.meta.url not file: (fixed). Reviews: 2 fresh passes, 1 fix round.
Next step: user creates .env and starts Docker Desktop, then T02/T03.

## Blocked
(none)

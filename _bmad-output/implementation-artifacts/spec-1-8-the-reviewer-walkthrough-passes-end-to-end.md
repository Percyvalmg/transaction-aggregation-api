---
title: 'Story 1.8: The reviewer walkthrough passes end to end'
type: 'feature'
created: '2026-11-17'
status: 'in-progress'
route: 'dispatch'
baseline_commit: '4edc3ffc42b4dcd520a1839368d692ef55830e6c'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-1-context.md'
  - '{project-root}/_bmad-output/planning-artifacts/epics.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Nothing proves the README walkthrough works: `e2e-tests` only probes health, no test fetches a host-issued token and uses it in-network, nothing checks the fixture ids agree across realm, registry and mock, and the spine's compose open question, start-up timings and restart-on-existing-volumes are unrecorded.

**Approach:** Grow `e2e-tests` into the walkthrough suite (token via host Keycloak → `GET /transactions`, pipeline arrival with no request, four-way customer-id check), run it in CI against the stack started with a generator-off override, rewrite the README run section around the three commands, and record the compose outcome, cold/warm timings and a restart check.

## Boundaries & Constraints

**Always:**
- Story 1.8 of `epics.md` (lines 776-819) is the acceptance source; every criterion applies.
- The suite runs only under `-Pe2e` against an already running stack; it reads host ports and passwords the way `SmokeIT` does (env, then root `.env`, then compose default). It never starts or stops containers.
- Token: password grant on `http://localhost:${KEYCLOAK_PORT}/realms/txagg/protocol/openid-connect/token`, client `txagg-cli`, demo user, password `KEYCLOAK_DEMO_PASSWORD`. `GET /transactions` on `localhost:${QUERY_API_PORT}`.
- Four-way check compares exact id sets: fixture (`contracts` jar on the test classpath), realm users' `customer_id` (Keycloak admin REST, `admin` / `KEYCLOAK_ADMIN_PASSWORD`, realm `master`, client `admin-cli`), `ingestion.customer_registry` (`docker compose exec -T postgres psql`, read-only `select`), mock (new read-only `GET /admin/customers` on `mock-sources`, listing the customers its store holds data for). Fails naming the source that differs.
- `compose.e2e.yaml` only sets `TXAGG_MOCK_GENERATOR_ENABLED: "false"` on `mock-sources`, so mock counts are fixed while the suite runs.
- README run section: start command, token `curl`, `GET /transactions` `curl`, both host ports (8180, 8080) named; memory Docker needs; expected first-build time; `docker compose down -v` resets all data. Every command copy-pasteable as written.
- Outcome of the spine's compose open question (PostgreSQL 18 volume path, start-up order, host-issued token accepted in-network) recorded in `ARCHITECTURE-SPINE.md` Open Questions and in this spec, with any compose change made.
- Logs and test output carry no token or password.

**Never:**
- No change to `query-api`, `ingestion-service` main code, the realm file's users or mappers, or the event/projection path. No categorisation assertions (Epic 3). No sync endpoint (Epic 6). No push to `main`, no force push.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Walkthrough | stack up; token for `demo-spaza` | 200, ≥1 item, every item `PENDING`, `category` null, no foreign rows (count per user = mock count for that customer, eventually) | poll up to 120 s |
| Pipeline with no request | fresh volume; generator off | each demo customer's API count reaches mock `totalElements` | poll up to 120 s, fail naming customer |
| Id drift | realm/registry/mock set ≠ fixture | test fails naming the differing source and ids | N/A |
| Wrong password / Keycloak down | token call | test fails with status, no secret in message | N/A |
| Unknown customer on mock | `GET /admin/customers` | only fixture ids that hold data | N/A |

**Decisions (human, 2026-11-17):**
- Restart persistence, option B: Kafka gets a named volume; Apicurio Registry moves to SQL storage in PostgreSQL (own `registry` role and schema from the init script, password `REGISTRY_DB_PASSWORD` from `.env`, `:?` required); Keycloak keeps its data on a named volume so `--import-realm` meets an existing realm on restart. Existing dev volumes need one `docker compose down -v` (README says so). README's "only PostgreSQL has a volume" text is replaced.
- Spec stays whole (~2,600 tokens).
- Work on branch `story/1-8-the-reviewer-walkthrough-passes-end-to-end` cut from `main`; at the end push, watch the Actions run with `gh`, open a PR to `main` (as 1.6, 1.7).

</frozen-after-approval>

## Code Map

- `e2e-tests/pom.xml` -- add test deps: `contracts` (fixture), Jackson (`tools.jackson` via BOM). Failsafe skipped unless `-Pe2e` (`e2e.skip`).
- `e2e-tests/.../SmokeIT.java` -- reuse `readDotEnv`/port lookup; extract into a shared `Stack` helper (ports, passwords, HTTP).
- `contracts/src/main/resources/fixtures/demo-customers.json` -- three ids; `ingestion-service/.../demo/R__Seed_demo_customers.java` -- registry seed (`ingestion.customer_registry`).
- `infra/keycloak/txagg-realm.json` -- users `demo-spaza`, `demo-salon`, `demo-courier`; `customer_id` admin-only (admin API can read it).
- `mock-sources/.../card/CardMock.java`, `CardTransactionStore.java`, `fixture/DemoCustomers.java`, `admin/EmitController.java` -- store holds per-customer lists; add `admin/CustomersController` beside emit. Tests: `mock-sources/src/test/.../admin/`.
- `compose.yaml` -- mock generator env already `${TXAGG_MOCK_GENERATOR_ENABLED:-true}`; postgres volume `/var/lib/postgresql`; keycloak `start-dev --import-realm`, `KC_HOSTNAME`.
- `.github/workflows/ci.yml:84-98` -- "Start the stack" / "End-to-end tests"; switch to `-f compose.yaml -f compose.e2e.yaml`, time it, then `down` (no `-v`), `up --wait` timed, smoke again.
- `README.md` -- current "Start" section has no token/API call.
- `_bmad-output/planning-artifacts/architecture/.../ARCHITECTURE-SPINE.md:347` -- Open Questions table row 1.
- `infra/postgres/01-roles-and-schemas.sh` -- add `registry` role/schema, `REGISTRY_DB_PASSWORD` required. Every IT that mounts it (`IngestionDatabase`, `QueryDatabase`, categoriser `PlatformIT` and any other `withCopyFileToContainer`/env of the init script) must pass `REGISTRY_DB_PASSWORD`, or the container fails to init. CI "Passwords have no default" picks the new variable up from `.env.example` by itself.
- Apicurio 3 SQL storage: `APICURIO_STORAGE_KIND=sql`, `APICURIO_STORAGE_SQL_KIND=postgresql`, `APICURIO_DATASOURCE_URL/USERNAME/PASSWORD` (confirm names with context7); registry then `depends_on` postgres healthy. ITs keep the in-memory registry.
- Kafka: `KAFKA_LOG_DIRS` onto a named volume (confirm the image's writable data dir and that restart skips re-format). Keycloak `start-dev` H2 lives under `/opt/keycloak/data/h2`; volume there must be writable by uid 1000 (fallback: `KC_DB=postgres` on its own role/schema).
- Known issue to record (deferred-work 1.4): after a mock restart the card cursor is ahead and regenerated records reuse ids, so new mock records are not ingested until the mock passes the old count.

## Tasks & Acceptance

**Execution:**
- [ ] `mock-sources/.../admin/CustomersController.java` + test -- `GET /admin/customers` → `{"customers":["<uuid>",...]}` from the store -- AC 3
- [ ] `compose.e2e.yaml` -- generator off -- AC 2
- [ ] `infra/postgres/01-roles-and-schemas.sh`, `compose.yaml`, `.env.example`, IT database helpers -- registry role/schema + SQL storage, Kafka and Keycloak volumes, `REGISTRY_DB_PASSWORD` -- AC 8
- [ ] `e2e-tests/pom.xml`, `Stack.java` (shared env/ports/HTTP), `SmokeIT` refactor -- AC 1-3
- [ ] `e2e-tests/.../WalkthroughIT.java` -- token per demo user via host Keycloak; `GET /transactions` 200, all `PENDING`, null category; counts reach mock `totalElements` within 120 s -- AC 1-2
- [ ] `e2e-tests/.../DemoCustomersIT.java` -- four-way id-set equality -- AC 3
- [ ] `.github/workflows/ci.yml` -- start with override, record `up` seconds, e2e, then `down` + timed `up --wait` + `SmokeIT` -- AC 6-8
- [ ] `README.md` -- run section (start, token, list), memory, first-build time, ports, reset with `down -v`, e2e command with override -- AC 4, 7-8
- [ ] `ARCHITECTURE-SPINE.md` Open Questions -- compose outcome -- AC 5
- [ ] `deferred-work.md` -- close/annotate items this story settles -- housekeeping

**Acceptance Criteria:**
- Given `docker compose -f compose.yaml -f compose.e2e.yaml up --wait` on an empty volume, when `./mvnw -B -Pe2e -pl e2e-tests verify` runs, then every suite passes.
- Given the README run section, when its commands are pasted in order, then the last returns 200 with `PENDING` items.
- Given the CI run, when it completes, then cold and warm `up` times are in its log and copied into Implementation Notes.

## Design Notes

- Generator off keeps "API count = mock `totalElements`" exact; start-up records alone prove the no-request pipeline.
- `psql` through `docker compose exec` avoids publishing PostgreSQL on the host; the project name comes from `compose.yaml` (`name: txagg`), so it works from `e2e-tests/`.
- Cold time on CI = "Images" + "Start the stack" step durations (runner has no image cache); warm = second timed `up` after `down`.

## Verification

**Commands** (with `JAVA_HOME` set to Temurin 25):
- `./mvnw -B -pl mock-sources -am verify` -- expected: pass
- `docker compose down -v && docker compose -f compose.yaml -f compose.e2e.yaml up --build --wait` then `./mvnw -B -Pe2e -pl e2e-tests -am verify` -- expected: all e2e pass
- `docker compose down && time docker compose up --wait` -- expected: every service healthy; topic, realm and registry schema survive (`TransactionIngested` subject still listed; realm import log says it skipped the existing realm)
- `docker compose build && ./mvnw -B verify` -- expected: every module passes with the new init-script variable
- README commands by hand -- expected: 200, own rows, `PENDING`
- `scripts/sonar-check.sh`; gitleaks -- expected: clean

## Implementation Notes

**Compose open question (AC 5), closed 2026-11-17.** Recorded in `ARCHITECTURE-SPINE.md` Open Questions.
- PostgreSQL 18 volume path: `/var/lib/postgresql` works; data lands in `/var/lib/postgresql/18/docker`; restart on the existing volume skips the init script, Flyway reruns as no-op.
- Start-up order: `depends_on: service_healthy` suffices; `up --wait` returns all nine healthy, restart count 0 everywhere.
- Host-issued token: `iss` = `http://localhost:8180/realms/txagg`; `query-api` (keys via `http://keycloak:8080`) accepts it — `WalkthroughIT` asserts both.
- Compose changes: `kafka-data` volume (`KAFKA_LOG_DIRS=/var/lib/kafka/data`, image tolerates "already formatted"); `keycloak-data` volume at `/opt/keycloak/data` (realm import logs "Realm 'txagg' already exists. Import skipped"); registry on SQL storage (`APICURIO_STORAGE_KIND=sql`, role/schema `registry`, `REGISTRY_DB_PASSWORD` required, `depends_on` postgres healthy); `compose.e2e.yaml` (generator off).

**Restart check (local, 2026-11-17):** `docker compose down && docker compose up --wait` → all healthy in 27 s; topic `txagg.transaction.ingested.v1`, subject `txagg.transaction.ingested.v1-value` and realm survive. CI repeats this in "Restart on existing volumes" + SmokeIT.

**Start-up times.**
- Local (Apple silicon, 12 CPU, 8 GB Docker, images and Maven cache warm): fresh volume `up --build --wait` 47 s; `up --wait` on fresh volume 31 s; warm restart 27 s.
- CI (GitHub Actions `ubuntu-latest`, run 44087490481, 2026-11-17): **cold 235 s** = Images 65 s (no image or BuildKit cache) + Start the stack 170 s (includes pulling the backing images) — target 10 min met. **Warm 123 s** (`down`, then `up --wait` on existing volumes) — target 2 min missed by 3 s. Keycloak is last both times (warm: started +0 s, healthy +122 s; every other service healthy by +112 s): `start-dev` re-augments on every start, competing for the runner's CPUs with five JVMs. Follow-up if the 2-minute target matters: a pre-built Keycloak image started with `start --optimized`.

**Known issue (deferred-work 1.4), recorded in README:** after a mock restart the card cursor is ahead and regenerated records reuse ids, so new mock records are not ingested until the mock passes the old count. `down -v` avoids it.

**Deviations:** e2e command is `./mvnw -B -Pe2e -pl e2e-tests -am verify` (README, CI): `-am` builds `contracts`, whose fixture the suite reads; without it `contracts` must already be installed in `~/.m2`. `PlatformIT`s now also assert the `registry` schema owner and that each service role cannot touch it.

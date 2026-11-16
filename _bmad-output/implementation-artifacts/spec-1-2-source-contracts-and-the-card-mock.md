---
title: 'Story 1.2: Source contracts and the card mock'
type: 'feature'
created: '2026-11-16'
status: 'done'
route: 'dispatch'
review_loop_iteration: 0
baseline_commit: 'b5b165a91233c4c25c0ed745ea746ce317363d8f'
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-1-context.md'
  - '{project-root}/_bmad-output/planning-artifacts/epics.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** `contracts` is empty and `mock-sources` serves only health. No source API is fixed, so an adapter and its mock could each invent a different one, and nothing produces card data for the pipeline.

**Approach:** Write the four source OpenAPI descriptions and the demo customer fixture in `contracts`. Make `mock-sources` implement the `CARD` description from in-memory, deterministic, synthetic data, with an admin emit endpoint and a background generator, and prove conformance by a test that validates real responses against the description.

## Boundaries & Constraints

**Always:**
- Story 1.2 of `epics.md` (lines 420-476) is the acceptance source, including its source table; every criterion applies.
- The four descriptions differ pairwise in path, payload shape, pagination and customer parameter. Each states arrival order and transaction ids unique across all customers of that source.
- The fixture is the only definition of the three demo customer ids (lower-case UUIDs). Mock code and tests read it; no id literal anywhere else under `contracts/src` or `mock-sources/src`.
- Card data: synthetic, fixture customers only, no full card number in any field, ids from one sequence shared by all customers, `mcc` a four-character string that keeps leading zeros.
- Arrival order is append-only: a record never moves or disappears, so page-number pagination is stable.
- Time comes from an injected `Clock`. Money is integer minor units or `BigDecimal`; no `float` or `double`.
- Every new `txagg.*` property is an environment variable documented in `.env.example`.
- Logs carry only source, customer id and transaction id.

**Never:**
- No EFT, cash-voucher or POS endpoint, no latency or failure injection (Epic 2). No ingestion adapter, port, table, Avro schema, topic, taxonomy file or Keycloak realm.
- No database or Kafka in `mock-sources`. No authentication on the mock.
- No Java API in `contracts`: resource files only.
- No `compose.e2e.yaml` yet (Story 1.8). No push to `main`, no force push.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Card page | demo customer, `page=0`, `size=N` | `200`; first N of that customer's records in arrival order, with page metadata | N/A |
| Defaults | no `page`, no `size` | `page` 0, `size` 50 | N/A |
| Past the end | `page` beyond the last | `200`, empty list, valid body | N/A |
| Unknown customer | well-formed UUID not in the fixture | `200`, empty list, totals zero | N/A |
| Bad request | missing or malformed customer id, `page<0`, `size<1`, `size>200` | `400` | error body the description defines; never repeats the sent value |
| Emit | `CARD`, demo customer, `count=n` | `n` records appended at the end of arrival order; response lists their ids | N/A |
| Emit late arrival | as above plus a past `transactedAt` | records carry that time and are still appended last | N/A |
| Emit refused | source unknown or not implemented, customer not in fixture, `count<1` or `>1000` | nothing appended | `400` with a reason |

**Decisions (human, 2026-11-16):**
- Work happens on branch `story/1-2-source-contracts-and-the-card-mock`. The branch is pushed to `origin` at the end and the Actions run is watched with `gh`. No pull request is opened.
- `mock-sources` is published on `127.0.0.1:${MOCK_SOURCES_PORT:-8082}`, documented in `.env.example` and the README port table.
- The spec stays whole at about 2,600 tokens, above the 1,600 guideline.

</frozen-after-approval>

## Code Map

- `contracts/pom.xml` -- empty jar module with `skipIfEmpty=false`; description says "Empty until Story 1.2". Add resources and test dependencies only.
- `mock-sources/pom.xml` -- already depends on `contracts`, `spring-boot-starter-webmvc`, actuator, opentelemetry. Boot 4 uses Jackson 3 (`tools.jackson.*`).
- `mock-sources/src/main/java/com/percyvalmasuku/txagg/mocks/MockSourcesApplication.java`, `config/ActuatorExposureFilter.java` -- keep; the filter must not affect the new paths.
- `mock-sources/src/main/resources/application.yaml` -- `${txagg.*}` placeholder style to follow.
- `mock-sources/src/test/.../MockSourcesApplicationTest.java` -- test style (`RANDOM_PORT`, `java.net.http`, OTLP export off); it must keep passing with the generator off.
- `compose.yaml` lines 162-173 -- `mock-sources` service, no ports yet; copy the `127.0.0.1:${VAR:-default}:8080` form of `query-api` (line 225).
- `.env.example` -- reference block of application variables; last line says what `mock-sources` reads.
- `pom.xml` -- managed versions live in `<properties>` and `dependencyManagement`; surefire runs `*Test`, failsafe `*IT`.
- `Dockerfile` -- builds with `-Dmaven.test.skip=true`; no change expected.
- `_bmad-output/specs/spec-transaction-aggregation-api/category-taxonomy.md` -- illustrative signals: MCC 4814 telecoms, 5541 and 5542 fuel, wholesaler, hardware and repair codes, airline, hotel and restaurant codes. Story 3.2 uses `0742` for the leading-zero case.
- `ARCHITECTURE-SPINE.md` AD-12 (line 154) -- rule text for the descriptions.
- Local tools: set `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home`; read library versions from `repo1.maven.org`.

## Tasks & Acceptance

**Execution:**
- [x] `contracts/src/main/resources/sources/{card,eft,cash-voucher,pos}.openapi.yaml` -- one OpenAPI 3.0.3 description each, following the epics table: path, customer parameter, pagination, payload schema, amount and direction, timestamp zone, error body, arrival-order and id-uniqueness statements, an example -- the contract both sides test against
- [x] `contracts/src/main/resources/fixtures/demo-customers.json` -- three demo customers: lower-case UUID and a synthetic display name -- single source of ids
- [x] `contracts/pom.xml`, `pom.xml` -- test-scope OpenAPI parser, managed version; update the module description
- [x] `contracts/src/test/.../SourceDescriptionsTest.java`, `DemoCustomerFixtureTest.java` -- each description parses without error; paths, pagination parameters, record field sets and customer parameters differ pairwise; each states order and uniqueness; fixture holds three distinct lower-case UUIDs
- [x] `mock-sources/src/main/java/.../mocks/` packages `fixture`, `card`, `admin`, `generator`, `config` -- fixture loader; append-only in-memory card store behind a lock; seeded record factory (property `txagg.mock.seed`); initial data per demo customer; card controller per the description; `POST /admin/emit`; scheduled generator (`txagg.mock.generator.enabled` default `true`, `txagg.mock.generator.interval` default `20s`); `Clock` bean
- [x] `mock-sources/src/main/resources/application.yaml`, `.env.example`, `compose.yaml` -- bind and document the three properties; publish the host port from `MOCK_SOURCES_PORT`
- [x] `mock-sources/pom.xml`, `mock-sources/src/test/.../CardContractTest.java` -- over HTTP on a random port, validate every card response (pages, empty, `400`) against `sources/card.openapi.yaml` read from the `contracts` jar with an OpenAPI response validator
- [x] `mock-sources/src/test/.../CardMockTest.java`, `AdminEmitTest.java`, `GeneratorTest.java`, `NoIdLiteralTest.java` -- the I/O matrix; paging to the end returns each record once in order, for several page sizes; customers disjoint and ids unique; no field matches a 12-19 digit number; MCCs span at least four taxonomy categories and include one with a leading zero; same seed gives the same records; generator appends when on with a short interval and nothing when off; no fixture id literal in sources
- [x] `README.md` -- port table row for `mock-sources`; one short paragraph: what the mock serves, the emit endpoint, the generator and its switch

**Acceptance Criteria:**
- Given the `contracts` jar, when its resources are listed, then the four descriptions and the fixture are on the classpath under `sources/` and `fixtures/`.
- Given the card description is changed so a required field is renamed, when `CardContractTest` runs, then it fails.
- Given compose is up with defaults, when a minute passes, then the card record count for a demo customer has grown without any request.
- Given `./mvnw -B verify`, when it runs, then all modules pass, with the generator off in every test except the one that tests it.

## Implementation Notes

## Spec Change Log

## Review Triage Log

Iteration 0 (blind-hunter BH, edge-case-hunter EC, verification-gap VG):

| # | Finding | Verdict | Route | Evidence |
|---|---------|---------|-------|----------|
| 1 | BH: `TXAGG_MOCK_*` never reach the container | medium | patch | `compose.yaml` mock-sources env is only `*jvm-environment` (JAVA_OPTS, profile, OTLP endpoint); README tells users `TXAGG_MOCK_GENERATOR_ENABLED=false` switches it off, which does nothing under compose. |
| 2 | VG: shipped generator defaults (on, 20s) untested | medium | patch | Pre-verified gap: every test sets `txagg.mock.generator.enabled` itself; flipping the yaml default or `matchIfMissing` passes all tests. |
| 3 | VG: `mock-sources` host port not probed by `SmokeIT` | medium | patch | Pre-verified gap: `SmokeIT` `@CsvSource` and `defaultPort` cover only query-api and ingestion-service. |
| 4 | BH+EC: README says the seed makes data reproducible; seed `transactedAt` follows start-up clock | low | patch | `CardMock.seed` uses `clock.instant()`; Design Notes intend this, README wording overstates. Direct wording correction. |
| 5 | BH+EC: EFT `amount` and POS `signedAmount` patterns admit zero though prose says positive / never zero | low | patch | `^[0-9]+(\.[0-9]{1,2})?$` matches `0.00`; `^-?[0-9]+\.[0-9]{2}$` matches `-0.00`. Direct pattern correction. |
| 6 | BH+EC: `DemoCustomerFixtureTest` uses Jackson 2 only via swagger-parser transitive | low | patch | `contracts/pom.xml` declares no Jackson; import is `com.fasterxml.jackson.databind`. Direct dependency declaration. |
| 7 | EC: `emittedRecordsConform` ignores the emit status | low | patch | Failed emit would leave the test validating seed records only. One-line assertion. |
| 8 | BH: cash-voucher `value` JSON number with `multipleOf: 0.01` may trip float-based validators | maybe-false | defer | Epics table fixes "decimal number"; whether the Atlassian validator rejects e.g. `19.99` under `multipleOf` is unchecked until the CASH_VOUCHER mock exists (Story 2.2). |
| 9 | BH: seed data never arrives out of `transactedAt` order | low | reject | Spec puts late arrival on `/admin/emit` (matrix row); adding it to seed adds logic. |
| 10 | BH: examples of EFT/CASH_VOUCHER/POS not validated against own schemas | low | reject | No wrong example shown; Epic 2 conformance tests cover them; fix adds test machinery. |
| 11 | BH: mock accepts upper-case UUIDs though contract says lower-case | low | reject | Leniency harms no client; fix adds branches. |
| 12 | BH: shared Spring context makes emits leak across test classes (1000 records → slow size=1 paging) | low | reject | Tests are count-independent and pass; cost is ~1s; fix adds context restarts. |
| 13 | BH+EC: `NoIdLiteralTest` depends on module working dir; scans only two modules | low | reject | Maven and IntelliJ Maven runs use module dir; scope matches the spec's rule (`contracts/src`, `mock-sources/src`). |
| 14 | BH+EC: no store-wide cap; emit log lists up to 1000 ids | low | reject | Local unauthenticated mock, generator adds 3 records/20s; cap adds guards. Log fields stay within source/customer/transaction id. |
| 15 | BH+EC: `count` coerced from `"3"` / `1.9` | low | reject | Admin test endpoint; matrix bounds still enforced; fix adds mapper config. |
| 16 | BH+EC: 415/405/406 bodies lack `reason`/`CardError` | low | reject | Matrix covers JSON requests only; fix adds handlers for unlikely misuse. |
| 17 | BH: POS paging ambiguous at exact page end | false | reject | Description: link present "when more sales follow", absent link "is the current end" — settles the exact-end case. |
| 18 | EC: `transactedAt` beyond year 9999 | low | reject | Only via deliberate absurd input; fix adds guard. |
| 19 | EC: future `transactedAt` accepted | false | reject | Nothing in spec or contract forbids it. |
| 20 | EC: duplicate `SourceEmitter` for one source shadows silently | false | reject | Only `CardMock` implements it; no reachable duplicate. |
| 21 | EC: partial append if factory throws mid-loop | false | reject | `CardRecordFactory.create` has no throwing path for valid sequence. |
| 22 | EC: malformed fixture entry gives bare UUID error | false | reject | Loud start-up failure is correct; fixture test guards format. |
| 23 | EC: duplicate fixture ids double records | false | reject | `DemoCustomerFixtureTest` asserts distinct ids. |
| 24 | EC: null `generator` block NPEs | false | reject | `application.yaml` always binds it; loud failure otherwise. |
| 25 | EC: tiny interval busy-loops | low | reject | Operator config choice; guard adds complexity. |

## Design Notes

- Card shape, to be fixed in the description: `GET /card/transactions?customerId=&page=&size=` returns `{content, page, size, totalElements, totalPages}`; a record has `transactionId`, `amountMinor` (integer), `currency`, `type`, `transactedAt` (ISO 8601, `Z`), `merchantName`, `mcc`, `maskedCard` (`XXXX-XXXX-XXXX-1234`, so Story 1.4 has a real mapping to `****1234`).
- The other three vary the customer parameter as well: a path segment for `EFT` and `POS`, a differently named query parameter for `CASH_VOUCHER`; `POS` returns a bare array, since its paging is in the `Link` header.
- A record is a pure function of seed, source and global sequence number, so restarts and tests reproduce it. Seed data times are offsets back from the `Clock` at start-up.
- Include one MCC with no likely mapping, so Epic 3 has an `UNCATEGORISED` card case.
- OpenAPI 3.0.3, not 3.1, because response validators support it more widely. The implementer picks the validator and confirms it runs beside Jackson 3.

## Verification

**Commands** (with `JAVA_HOME` set to Temurin 25):
- `./mvnw -B verify` -- expected: all modules pass
- `docker compose up --build --wait`, then `curl` on `localhost:8082` against `/card/transactions` and `/admin/emit` -- expected: conforming page; emitted records appear last; the count grows by itself within a minute
- `./mvnw -B -Pe2e -pl e2e-tests verify` -- expected: smoke test still passes
- gitleaks as in Story 1.1 -- expected: no leaks
- `gh run watch` after pushing the story branch -- expected: workflow green

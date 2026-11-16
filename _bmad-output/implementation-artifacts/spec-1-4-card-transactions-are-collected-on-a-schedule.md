---
title: 'Story 1.4: Card transactions are collected on a schedule'
type: 'feature'
created: '2026-11-16'
status: 'done'
route: 'dispatch'
baseline_commit: '2b5ec3deed2b891430047928e676a9fe6ff44720'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-1-context.md'
  - '{project-root}/_bmad-output/planning-artifacts/epics.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** The unit of work of Story 1.3 exists but nothing calls it and no real source is wired, so no card transaction ever reaches `ingestion.canonical_transaction`.

**Approach:** Add the card adapter (`TransactionSource` over HTTP to `mock-sources`, own client and timeouts), a poll of every registered customer for every wired source, and a scheduler that triggers it every `txagg.ingestion.poll-interval`; prove it with a contract test against the packaged `mock-sources` image and an IT that stores card transactions with no request made.

## Boundaries & Constraints

**Always:**
- Story 1.4 of `epics.md` (lines 556-593) is the acceptance source; every criterion applies.
- `TransactionSource`, `SourcePage`, `IngestionStore`, `FetchSourceForCustomer`, `UnitOutcome` stay byte-for-byte unchanged.
- Adapter in `adapter.out.source.card`, its own `RestClient` on a `JdkClientHttpRequestFactory` with its own connect and response timeouts (the spiked mechanism).
- Mapping: `amountMinor` → decimal text scaled by the currency's default fraction digits; `PURCHASE`→`DEBIT`, `REFUND`→`CREDIT`, else null; `transactedAt` text as given (no local zone); `merchantName`→`description`; `mcc` as given; `XXXX-XXXX-XXXX-1234`→`****1234`. Every validity rule stays in `CanonicalCandidate.normalise`.
- Records are read one JSON node at a time: a record with a missing or wrong-typed field becomes a candidate that `normalise` rejects; it never fails the page. A non-2xx status, unreadable body, timeout or unreadable cursor fails the fetch (unit `FAILED`, cursor unchanged).
- Cursor `<page>:<position>` exactly as the port's javadoc says, with a fixed page size constant.
- Poll: for each registered customer, for each wired source, run the unit; one failing unit never stops the others.
- Scheduler: fixed delay `txagg.ingestion.poll-interval` (default `30s`); bean absent when `txagg.ingestion.scheduler.enabled=false` (default `true`).
- Logs carry only `source`, `customerId`, `transactionId`; no URL with query string, no response body.
- New `txagg.*` properties are environment variables in `.env.example` and passed through `compose.yaml`.

**Never:**
- No circuit breaker, bulkhead, retry or Resilience4j (Epic 2); no other source adapter.
- No outbox, Kafka producer, topic or Avro (Story 1.5); no REST endpoint on `ingestion-service`.
- No stub or WireMock standing in for the mock in the contract test.
- No change to `mock-sources` or `contracts` behaviour.
- No push to `main`, no force push.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| First poll | demo customers, 25 seed records each, empty store | 75 `CARD` rows, cursors `0:25` | N/A |
| New records | 2 emitted after a poll | next poll stores exactly 2; earlier rows untouched | N/A |
| Page boundary | records exactly fill a page | cursor `<page+1>:0`, next fetch reads the following page | N/A |
| Bad record | one record with `amountMinor: "x"` or no `type` | others stored, one rejected, cursor past it | log: source, customerId, transactionId |
| Slow mock | response later than response timeout | fetch fails within timeout + margin | unit `FAILED`, cursor unchanged |
| Mock down / 500 | connection refused or 5xx | unit `FAILED`, cursor unchanged | next poll retries |
| Bad cursor | stored cursor not `<int>:<int>` | unit `FAILED` | cursor unchanged |

**Decisions (human, 2026-11-16):**
- The packaged mock image comes from the preceding `docker compose build` step (the story's fallback), not from inside Maven. `CardSourceContractIT` fails with "run `docker compose build mock-sources` first" when the image is missing; the result is recorded in Implementation Notes. Contract tests run in the integration step; the CI step is renamed accordingly and the placeholder removed.
- Work happens on branch `story/1-4-card-transactions-are-collected-on-a-schedule`, cut from `main`. At the end the branch is pushed to `origin`, the Actions run is watched with `gh`, and a pull request to `main` is opened.
- The spec stays whole at about 2,600 tokens, above the 1,600 guideline.

</frozen-after-approval>

## Code Map

- `.../ingestion/application/{TransactionSource,SourcePage,FetchSourceForCustomer,IngestionStore,UnitOutcome}.java` -- frozen; `IngestionStore.registeredCustomers()` lists who to poll; `run` throws `IllegalArgumentException` for an unwired source, so the poll iterates only wired sources.
- `.../ingestion/domain/CanonicalCandidate.java` -- target of mapping; record fields `(sourceTxnId, amount, currency, direction, transactedAt, localZone, description, mcc, maskedCardRef)`.
- `.../ingestion/config/IngestionConfig.java` -- wires the use case from `ObjectProvider<TransactionSource>`; add poll, scheduler (`@EnableScheduling`, `@ConditionalOnProperty`) and card adapter beans here.
- `.../ingestion/config/IngestionProperties.java` + `config/IngestionPropertiesTest.java` -- record with `cursorLease`; extend with poll interval, scheduler flag, card settings; update the test.
- `contracts/src/main/resources/sources/card.openapi.yaml` -- `GET /card/transactions?customerId&page&size` (size 1-200), body `{content[], page, size, totalElements, totalPages}`.
- `mock-sources/.../admin/EmitController.java` -- `POST /admin/emit {source, customerId, count, transactedAt?}` for "new records" tests; `txagg.mock.generator.enabled=false` switches the generator off; 25 seed records per demo customer (`CardMock.SEED_RECORDS_PER_CUSTOMER`).
- `ingestion-service/src/test/.../IngestionDatabase.java` -- `properties()` feeds every IT context (`SharedDatabaseContext`, `MigrationsIT`); add `txagg.ingestion.scheduler.enabled=false` there. `fresh()` for a test needing the demo seed alone.
- `.../PlatformIT.java` -- own properties; disable scheduler there too.
- `.../FetchSourceForCustomerIT.java:103` -- `theWiredUseCaseHasNoAdapterYet` becomes false; rewrite to assert the card adapter is wired.
- `.../ComposeFile.java` -- `image("mock-sources")` gives `txagg/mock-sources:local`.
- `.../ArchitectureTest.java` -- must pass; `adapter.out`/`adapter.in` may use Spring Web and `contracts`; no system clock outside `config`.
- `compose.yaml` `ingestion-service` block; `.env.example` reference block; `.github/workflows/ci.yml` "Contract tests" placeholder step; `README.md` lines 60-70 build order.
- `spring-boot-starter-test` brings Awaitility; JDK `com.sun.net.httpserver.HttpServer` serves canned/slow responses in unit tests.

## Tasks & Acceptance

**Execution:**
- [x] `.../adapter/out/source/card/CardTransactionSource.java` -- `TransactionSource` for `CARD`: cursor parse/format, GET with `customerId`, `page`, `size`, per-node mapping to `CanonicalCandidate`, next cursor per port javadoc -- the adapter
- [x] `.../adapter/out/source/card/CardSourceSettings.java` (or nested in properties) -- base URL, connect timeout, response timeout; `RestClient` built per adapter -- isolation per source
- [x] `.../application/PollRegisteredCustomers.java` -- iterates customers × wired sources, calls the unit, catches any runtime exception per unit, returns totals; registry read failure is logged and ends the round -- one poll round
- [x] `.../adapter/in/scheduler/PollScheduler.java` -- `@Scheduled(fixedDelayString = "${txagg.ingestion.poll-interval}")` calling the poll -- the trigger
- [x] `.../config/IngestionConfig.java`, `IngestionProperties.java` -- `poll-interval` (`30s`), `scheduler.enabled` (`true`), `card.base-url` (`http://mock-sources:8080`), `card.connect-timeout` (`2s`), `card.response-timeout` (`5s`); positive-duration validation -- configuration
- [x] `application.yaml`, `.env.example`, `compose.yaml` -- defaults, docs, `${TXAGG_…:-default}` pass-through -- AD-15
- [x] `IngestionDatabase.java`, `PlatformIT.java`, `FetchSourceForCustomerIT.java`, `IngestionPropertiesTest.java` -- scheduler off in existing ITs, wired-adapter assertion, new property bindings -- keep suite green
- [x] `.../adapter/out/source/card/CardTransactionSourceTest.java` -- local `HttpServer`: mapping of each field, `0742` kept, minor units → `459.99`, bad record rejected not thrown, cursor progression (partial, full, past end), 5xx/garbled body throw, slow response fails within timeout -- unit
- [x] `.../application/PollRegisteredCustomersTest.java` -- in-memory store and fakes: every customer × source run, one failing/throwing unit does not stop the rest; with a slow-failing source the cursor is unchanged -- unit
- [x] `ingestion-service/src/test/.../CardSourceContractIT.java` -- packaged `txagg/mock-sources:local` via Testcontainers (generator off): every demo customer read to the end, all 25 normalise accepted, `maskedCardRef` matches `****dddd`; emit 3 → next fetches from the stored cursor return exactly those 3 -- AC 6
- [x] `ingestion-service/src/test/.../ScheduledCardIngestionIT.java` -- fresh DB, demo profile, mock container, scheduler on with `poll-interval=1s`: Awaitility until 75 `CARD` rows; emit 2 → until 77, ids of the first 75 unchanged; no HTTP call made to the service -- AC 3, 4
- [x] `.github/workflows/ci.yml`, `README.md` -- "Integration and contract tests" step, placeholder removed; README notes the image must be built first -- AC 6

**Acceptance Criteria:**
- Given `docker compose build` then `./mvnw -B verify`, when it runs, then all modules pass including the new unit tests, ITs, `CardSourceContractIT` and `ArchitectureTest`, and `git diff main -- ingestion-service/src/main/java/**/application/{TransactionSource,SourcePage,IngestionStore,FetchSourceForCustomer,UnitOutcome}.java` is empty.
- Given compose is up with defaults, when 40 s pass, then `ingestion.canonical_transaction` holds `CARD` rows for each of the three fixture customers and every `masked_card_ref` matches `^\*{4}[0-9]{4}$`.

## Spec Change Log

## Review Triage Log

Iteration 0 (blind, edge-case, verification-gap layers):

| # | Layer | Finding | Verdict | Evidence | Route |
|---|-------|---------|---------|----------|-------|
| 1 | verif | Redirect-not-followed rule untested | low | 302 test has no `Location`; `Redirect.NORMAL` would still pass it, a real redirect would be ingested | patch |
| 2 | blind | Poll logs only exception class name | low | Same deliberate NFR5 rule as Story 1.3 triage #15/#30; frozen unit logs the same way | reject |
| 3 | blind | Source reset/shrink silently skips records | medium (unverified) | Contract says append-only; only a `mock-sources` restart (in-memory, re-seeded) breaks it, then cursor `0:27` over 25 records skips 2. Pre-existing mock design | defer |
| 4 | blind | No backoff/breaker for unreachable source | low | Frozen intent excludes circuit breaker and Resilience4j (Epic 2) | reject |
| 5 | blind+edge | Poll interval read raw by `@Scheduled`, not from validated properties | low | Both parse the same string; `IngestionProperties` still fails startup on a bad value; IT ran with `1s` | reject |
| 6 | blind | No poll metrics | low | Not in intent; fix adds surface | reject |
| 7 | blind | `Round` omits duplicates | low | Cosmetic; per-unit line has them | reject |
| 8 | blind | Page roll-over never exercised against the real mock | medium | `CardSourceContractIT` stays on page 0; the `page*size` offset assumption is checked only against the hand-written fake | patch |
| 9 | blind | Poll's NFR5 log claim untested | low | No output capture in `PollRegisteredCustomersTest`; Always-constraint unguarded | patch |
| 10 | blind | Shutdown mid-round leaves leases | low | Lease expiry (2m) recovers; unit releases in `finally` | reject |
| 11 | blind | Base URL validated in two places | low | Bad URL still fails startup at bean creation | reject |
| 12 | blind | Body read without size cap | low | Trusted in-network source; fix adds complexity | reject |
| 13 | blind | Timing-sensitive tests may flake | low | 1 s slack over a 500 ms timeout; port reuse race not observed | reject |
| 14 | edge | Source capping page size below 100 sticks cursor on page 0 | low | Contract fixes max 200; guard adds a branch | reject |
| 15 | edge | Page 999999999 overflows cursor regex | low | Unreachable (10^11 records per customer) | reject |
| 16 | edge | Interrupt mid-round runs remaining units | low | Shutdown-only noise | reject |
| 17 | edge | `Error` ends the round | low | Errors are meant to propagate | reject |
| 18 | edge | `scheduler.enabled=on/yes/1` binds true but `havingValue="true"` does not match | low | Spring's boolean conversion accepts them; direct fix is `@ConditionalOnBooleanProperty` (in Boot 4.1.2) | patch |
| 19 | edge | `getSimpleName()` empty for anonymous exceptions | low | Same pattern as Story 1.3; no anonymous exception in play | reject |
| 20 | blind | Redirect/response shape not validated against the description | false | `mock-sources` `CardContractTest` validates every response against `card.openapi.yaml` | reject |

## Design Notes

```java
// cursor "<page>:<position>", PAGE_SIZE fixed (changing it would misread stored cursors)
content = GET page; if (content.size() <= position) return SourcePage.empty();
next = content.size() == PAGE_SIZE ? (page + 1) + ":0" : page + ":" + content.size();
return SourcePage.of(map(content.subList(position, size)), next);
```
Page size: 100 (half the max: few requests, small bodies). Unknown currency: fraction digits 0, so `normalise` rejects on currency, not amount. Sources are polled in sequence in this story; independent per-source executions arrive with Epic 2's second adapter. A unit's outcome is logged at INFO only when it stored, rejected or failed; quiet polls log at DEBUG.

## Verification

**Commands** (with `JAVA_HOME` set to Temurin 25):
- `docker compose build && ./mvnw -B verify` -- expected: all modules pass
- `docker compose up --build --wait`; after 40 s `docker compose exec postgres psql -U txagg_admin -d txagg -c "select customer_id, count(*) from ingestion.canonical_transaction where source='CARD' group by 1"` -- expected: three customers, ≥ 25 each
- `./mvnw -B -Pe2e -pl e2e-tests verify` -- expected: smoke passes
- gitleaks as in Story 1.1 -- expected: no leaks

## Implementation Notes

- **Contract test and the packaged image (AC 6 fallback):** the spine's fallback is used. `CardSourceContractIT` and `ScheduledCardIngestionIT` start `txagg/mock-sources:local` (name read from `compose.yaml`) via Testcontainers with the generator off; the image comes from the preceding `docker compose build` step, not from Maven. When the image is missing the test fails with "run `docker compose build mock-sources` first". Result: passes locally after `docker compose build`; CI step renamed "Integration and contract tests", placeholder removed.
- **Settings:** `IngestionProperties` gains `poll-interval`, `scheduler.enabled` (`@DefaultValue("true")`) and nested `card`; config maps `card` to the adapter's own `CardSourceSettings`, so `adapter.out` never imports `config`.
- **Status handling:** the adapter fails on any non-2xx, 3xx included (redirects are not followed), with a message naming the status only.
- **Mapping of wrong-typed optional fields:** a non-string `mcc` or `maskedCard` is passed on as its JSON text so `normalise` rejects it; a missing one stays null (both are nullable canonically), so a record lacking only `mcc` or `maskedCard` is accepted.
- **Test contexts:** `IngestionDatabase.properties()` turns the scheduler off. `SpringApplicationBuilder.properties()` sets default properties, which `application.yaml` overrides, so `MigrationsIT` and `ScheduledCardIngestionIT` now pass the properties as command-line arguments (`IngestionDatabase.arguments`).
- **Verification (2026-11-16):** `docker compose build && ./mvnw -B verify`: all modules green (ingestion-service 167 unit, 89 IT). Frozen port/use-case files: `git diff main` empty. Compose up with defaults: 25 `CARD` rows for each of the three demo customers within the first poll, growing with the mock generator (26 each 30 s later); every `masked_card_ref` matches `^\*{4}[0-9]{4}$`; logs show no URL or card reference. `-Pe2e` smoke: 6/6 pass. gitleaks `detect`: no leaks; changed files scanned with `dir`: no leaks.
- **Not done here:** commit, push, Actions run and PR (Decision 2) are left to the caller.

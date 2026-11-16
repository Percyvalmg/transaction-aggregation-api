---
title: 'Story 1.3: Source records are stored once each, whatever the source'
type: 'feature'
created: '2026-11-16'
status: 'done'
route: 'dispatch'
baseline_commit: '2c440dd61e1fee579281e11ba551e08d63e6416d'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-1-context.md'
  - '{project-root}/_bmad-output/planning-artifacts/epics.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** `ingestion-service` has no tables, port or use case, so nothing can store a source record, and no rule yet stops duplicates, stalled cursors or two units racing on one cursor.

**Approach:** Add the `ingestion` migrations, the domain model and normalisation, the `TransactionSource` port and the one use case "fetch one source for one customer from its cursor" with a leased cursor and a per-page transaction, proven with four in-memory fake sources (one per pagination scheme of Story 1.2) against real PostgreSQL.

## Boundaries & Constraints

**Always:**
- Story 1.3 of `epics.md` (lines 478-554) is the acceptance source; every criterion applies.
- Uniqueness on `(source, source_txn_id)`, insert `ON CONFLICT DO NOTHING`; the UUID is generated at first insert and never changes; rows are never updated.
- Per page, rows and cursor advance (and lease extension) commit in one local transaction. Empty page: nothing written, cursor unchanged, outcome success. Fetch failure: cursor unchanged, outcome failure. The lease is cleared when the unit ends, success or failure.
- Claim = insert-if-absent then one conditional `UPDATE` where `locked_until` is null or `< now`; now from the injected `Clock`; lease `txagg.ingestion.cursor-lease` (default `2m`).
- Rejected records (no id, zero/negative amount, more than four decimal places, unknown ISO 4217 currency, unreadable timestamp, missing direction or description, malformed `mcc` or `maskedCardRef`) are skipped and counted per source; the page's other records are stored and the cursor advances.
- Logs carry only `source`, `customerId`, `transactionId` (the source's id for rejected records).
- `domain`/`application` obey the existing ArchUnit rules; JDBC (`JdbcClient`) only in `adapter.out.persistence`.
- New `txagg.*` properties are environment variables, documented in `.env.example` and passed through `compose.yaml`.

**Never:**
- No real adapter, HTTP client, scheduler, outbox, Kafka producer, Avro schema or topic (Stories 1.4-1.5).
- No table besides `customer_registry`, `source_cursor`, `canonical_transaction`. No demo data in core migrations.
- No customer id literal outside the `contracts` fixture.
- No push to `main`, no force push.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Re-ingest | same fake data, unit run 3x (cursor reset between runs) | one row per `(source, source_txn_id)`, same ids | N/A |
| Same id, two sources | `CARD` and `EFT` both issue `T-1` | two rows | N/A |
| Late arrival | record with earlier `transactedAt` appended after a run | stored on next run; cursor only advances | N/A |
| Bad record in page | one invalid among valid | valid stored, one rejected, cursor past page | log: source + source txn id |
| Lease held | second unit while first holds lease | claim updates 0 rows, second does not run | outcome `NOT_CLAIMED` |
| Lease expired | crashed unit, clock past `locked_until` | next unit claims and runs | N/A |
| Failure before commit | store fails mid-page | neither rows nor cursor advance | lease cleared, outcome `FAILED` |

**Decisions (human, 2026-11-16):**
- Work happens on branch `story/1-3-source-records-are-stored-once-each-whatever-the-source`, cut from `main` after PR #2. At the end the branch is pushed to `origin`, the Actions run is watched with `gh`, and a pull request to `main` is opened.
- The spec stays whole at about 2,400 tokens, above the 1,600 guideline.

</frozen-after-approval>

## Code Map

- `ingestion-service/pom.xml` -- has jdbc, flyway, postgresql, kafka, testcontainers; description says "Skeleton until Story 1.3" (update).
- `ingestion-service/src/main/resources/application.yaml` -- datasource `currentSchema=ingestion`, Flyway on schema `ingestion`; add `txagg.ingestion.cursor-lease` binding. Add `application-demo.yaml` for the extra Flyway location.
- `ingestion-service/src/main/resources/db/migration/.gitkeep` -- replace with `V1__…sql`.
- `.../ingestion/config/ClockConfig.java` -- the `Clock` bean; reuse.
- `.../ingestion/{domain,application,adapter/out}/package-info.java` -- layer packages exist and are empty.
- `ingestion-service/src/test/.../ArchitectureRules.java`, `ArchitectureTest.java` -- must keep passing; application may use Spring stereotypes, not JDBC/Kafka/Web; `contracts` usable only from adapters/config; no system clock outside `config`.
- `ingestion-service/src/test/.../PlatformIT.java`, `ComposeFile.java` -- pattern for Testcontainers PostgreSQL with the compose image, init script and per-run password; copy it for new ITs (no Kafka needed beyond what context startup requires — reuse the same `KafkaContainer` setup if the context needs it).
- `contracts/src/main/resources/fixtures/demo-customers.json` -- `customers[].customerId`; the demo seed reads it from the classpath with Jackson 3 (`tools.jackson.*`).
- `contracts/src/main/resources/sources/*.openapi.yaml` -- the four pagination schemes the fakes mimic.
- `compose.yaml` lines 180-198 (`ingestion-service`), `x-jvm-environment` sets `SPRING_PROFILES_ACTIVE: demo`; follow the mock's `${TXAGG_…:-default}` pass-through.
- `.env.example` lines 34-54 -- reference block of application variables.
- Local tools: `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home`.

## Tasks & Acceptance

**Execution:**
- [x] `ingestion-service/src/main/resources/db/migration/V1__ingestion_store.sql` -- `customer_registry(customer_id uuid pk, registered_at timestamptz)`, `source_cursor(source, customer_id, cursor text null, locked_until timestamptz null, lease_holder uuid null, pk(source, customer_id))`, `canonical_transaction(id uuid pk, source, source_txn_id, customer_id, amount numeric(19,4) check > 0, currency char(3), direction check in CREDIT/DEBIT, transacted_at timestamptz, description, mcc char(4) null, masked_card_ref null, ingested_at, unique(source, source_txn_id))` -- schema of AD-2/AD-3
- [x] `.../ingestion/adapter/out/persistence/demo/R__Seed_demo_customers.java` + `application-demo.yaml` -- Flyway Java repeatable migration in an extra location active only under `demo`, inserting fixture ids `ON CONFLICT DO NOTHING`, checksum from fixture content -- fixture stays the only id source
- [x] `.../ingestion/domain/` -- `Source` enum, `Direction`, `CanonicalTransaction`, `CanonicalCandidate` normaliser returning stored-or-rejected with reason -- normalisation rules in one place
- [x] `.../ingestion/application/` -- `TransactionSource` port, `SourcePage(candidates, nextCursor)`, `IngestionStore` port (claim, storePage, release, registered customers), `FetchSourceForCustomer` use case returning `UnitOutcome(status, stored, duplicates, rejected, pages)` -- the single unit of work
- [x] `.../ingestion/adapter/out/persistence/JdbcIngestionStore.java` -- `JdbcClient` implementation; `storePage` transactional: insert rows, then compare-and-set cursor and extend lease guarded by `lease_holder`; zero rows updated → throw to roll back -- one local transaction per page
- [x] `.../ingestion/config/IngestionConfig.java`, `IngestionProperties` -- bind `txagg.ingestion.cursor-lease`, wire use case with all `TransactionSource` beans (none yet)
- [x] `application.yaml`, `.env.example`, `compose.yaml`, `ingestion-service/pom.xml` -- property, docs, pass-through, description
- [x] `ingestion-service/src/test/.../domain/CanonicalCandidateTest.java` -- every rejection reason, 4-decimal limit, `mcc` `0742` kept, UTC conversion
- [x] `ingestion-service/src/test/.../application/fakes/` -- four fakes: page-number+position (`CARD`), opaque token (`EFT`), sequence (`CASH_VOUCHER`), after-id (`POS`); append-only, can fail on demand
- [x] `FetchSourceForCustomerTest.java` -- use case with an in-memory store: loops to empty page, failure ends `FAILED` with release, rejected counted
- [x] `IngestionStoreIT.java`, `FetchSourceForCustomerIT.java`, `MigrationsIT.java` -- real PostgreSQL: the I/O matrix with each fake, lease claim/second claim/expiry with a mutable test clock, rollback when the cursor CAS fails, exact table set, demo profile seeds 3 fixture ids, no profile leaves registry empty, log lines (captured output) carry no description or card ref

**Acceptance Criteria:**
- Given `./mvnw -B verify`, when it runs, then all modules pass including the new unit tests, ITs and `ArchitectureTest`.
- Given compose is up with defaults, when I query `ingestion.customer_registry` as the admin, then it holds exactly the three fixture ids and the three tables exist.
- Given the port `TransactionSource`, when the four fakes are written, then none required a change to it.

## Implementation Notes

- The Flyway Java repeatable migration is found inside the Boot jar (compose run 2026-11-16: history shows `Seed demo customers`, type `JDBC`); the `@Profile("demo")` bean fallback was not needed.
- `CanonicalCandidate` carries amount as decimal text and the timestamp as text plus an optional zone (ISO 8601 with offset, local date-time in that zone, or epoch milliseconds), so every parse and rejection happens in `normalise`. Extra reasons beyond the story's list: `UNREADABLE_AMOUNT`, `AMOUNT_TOO_LARGE` (more than 15 integer digits would overflow `numeric(19,4)` and stall the cursor).
- Rejection and failure log lines carry only `source`, `customerId`, `transactionId` as key-value fields; the rejection reason and the exception message are not logged (the exception's simple class name is in the message).
- A source that returns records without moving its cursor fails the unit instead of looping.
- Review fixes: `MALFORMED_TRANSACTION_ID` (NUL or over 255 chars), `MALFORMED_DESCRIPTION` (NUL), instants outside the `timestamptz` range rejected and kept to the microsecond; a failing claim ends `FAILED`. Flyway `ignore-migration-patterns: *:future, repeatable:missing` so a database seeded under `demo` still starts without the profile (proven failing without it in `MigrationsIT`).
- Mid-page store failure is injected in ITs with a superuser-installed trigger (`FailingInsert`), removed after each test.

## Spec Change Log

## Review Triage Log

Iteration 0 (blind, edge-case, verification-gap layers):

| # | Layer | Finding | Verdict | Evidence | Route |
|---|-------|---------|---------|----------|-------|
| 1 | verif | Default lease test never reads `application.yaml` | low | `IngestionPropertiesTest` feeds its own `2m`; wired context never asserted | patch |
| 2 | verif | Failure-path log never checked for leaked text | medium | No test captures output on store/fetch failure; NFR5 unprotected there | patch |
| 3 | verif | Swallowed release failure untested | low | In-memory store release cannot fail; removing the catch passes all tests | patch |
| 4 | verif | CHECK constraints not asserted | low | `MigrationsIT` checks only `p`/`u` constraint types | patch |
| 5 | verif | Demo seed tested only from exploded classes, not Boot jar | medium (unverified) | Compose check is manual; e2e smoke ignores registry | defer |
| 6 | blind | Demo-migrated DB fails Flyway validate when started without `demo` | medium | Applied repeatable `Seed demo customers` is unresolved without the demo location; default ignore patterns only cover `*:future` | patch |
| 7 | blind | Digit-only timestamps (epoch seconds, `20261116`) read as 1970 millis | low | Only `CASH_VOUCHER` sends digits and its adapter owns that; fix adds a plausibility guard | reject |
| 8 | blind | `Currency.getInstance` accepts `XXX`/`XTS`/metals | low | They are ISO 4217 codes; exclusion list is added complexity, sources never send them | reject |
| 9 | blind+edge | Poison record (NUL in text, overlong id, instant outside `timestamptz` range) passes normalisation, PostgreSQL rejects it, page fails every run | medium | `text`/btree/`timestamptz` limits not mirrored in `normalise`; cursor stalls, the defect the story exists to stop | patch |
| 10 | blind | Untrimmed `sourceTxnId` gives two rows | low | Adapters own mapping; trimming changes identity rules | reject |
| 11 | blind | `transactedAt` keeps nanos, `timestamptz` stores micros | low | In-memory vs stored instant can differ; fix is a one-call truncation | patch |
| 12 | blind | No FK from cursor/transaction to `customer_registry` | low | No named harm in this story; FKs add fixture coupling | reject |
| 13 | blind+edge | Cursor cycle or endless non-empty pages loop forever | low | Needs a buggy adapter; A→A already caught; budget adds config | reject |
| 14 | blind | Rejections not metered, reason not logged | low | Spec limits log fields; metrics belong with the scheduler (1.4) | reject |
| 15 | blind | Failures leave no diagnostic trail | low | Deliberate under the log-field rule; distinct statuses not required | reject |
| 16 | blind | One insert per row | low | Perf only at page sizes in play; batch rewrite is not a direct correction | reject |
| 17 | blind | `CanonicalTransaction` constructor bypasses normalise; numeric rounds | low | Only producer is `normalise`; constraint-test part merged into #4 | reject |
| 18 | blind | `theWiredUseCaseHasNoAdapterYet` only asserts non-null | low | Name claims more than it checks; trivial fix | patch |
| 19 | blind | Spec status vs sprint-status mismatch | false | Sprint status is synced at presentation, by the workflow | reject |
| 20 | blind | Lease default `2m` repeated in compose fallback | false | `${TXAGG_…:-default}` is the mandated compose pattern; test part is #1 | reject |
| 21 | blind | Seed checksum ignores code changes; removed fixture ids stay | low | Javadoc states rows are kept; no current harm | reject |
| 22 | edge | `store.claim` throwing escapes `run` instead of `FAILED` | low | Claim is outside the try; DB blip surfaces as exception to the 1.4 scheduler | patch |
| 23 | edge | Local time in DST gap/overlap shifted silently | low | Only zone used is Africa/Johannesburg, no DST | reject |
| 24 | edge | Same `source_txn_id` for two customers of one source dropped as duplicate | false | Key `(source, source_txn_id)` is frozen intent | reject |
| 25 | edge | Blank `nextCursor` accepted | low | Adapter bug only; guard is added complexity | reject |
| 26 | edge | Huge lease overflows `plus` | low | Misconfiguration only | reject |
| 27 | edge | Fixture entry without `customerId` gives opaque error | low | Fixture is in-repo and tested | reject |
| 28 | edge | `FailingInsert` leaks function if trigger creation fails | low | Test-only, never observed | reject |
| 29 | edge | `FakeSource.fetchPage` copies list unsynchronised | low | No concurrent test uses it | reject |
| 30 | edge | Failure log message embeds exception class name | low | Class name is not source data; fields unchanged | reject |

## Design Notes

Port (unchanged through 1.4):
```java
public interface TransactionSource {
    Source source();
    SourcePage fetchPage(UUID customerId, Optional<String> cursor); // empty candidates = caught up
}
```
The use case claims, then loops: fetch from current cursor; empty page → stop; else normalise, `storePage(prev, next, rows)`, continue. It always releases.

Cursor mapping of the four schemes (the story's record note):
- `CARD` (page number): cursor `<page>:<position>`; adapter fetches `page`, drops the first `position` records; next = `page+1:0` when the page was full, else `page:<count>`. Append-only order keeps page numbers stable.
- `EFT` (opaque token): cursor is the `next` token verbatim; absent → no `after`.
- `CASH_VOUCHER` (sequence): cursor is `lastSeq` as decimal text; absent → `sinceSeq=0`.
- `POS` (Link header): cursor is the last `saleId` read; absent → no `startingAfter`; no `rel="next"` just means the next fetch may be empty.

`lease_holder` (a UUID per unit) lets extension and release touch only the unit's own lease, so a unit that outlived its lease cannot clear a successor's. Repeatable Java migration avoids version clashes with later core migrations. If Flyway cannot scan the class inside the Boot jar, fall back to a `@Profile("demo")` `JavaMigration` bean and record it.

## Verification

**Commands** (with `JAVA_HOME` set to Temurin 25):
- `./mvnw -B verify` -- expected: all modules pass
- `docker compose up --build --wait`, then `docker compose exec postgres psql -U txagg_admin -d txagg -c '\dt ingestion.*' -c 'select * from ingestion.customer_registry'` -- expected: three tables plus Flyway history; three fixture ids
- `./mvnw -B -Pe2e -pl e2e-tests verify` -- expected: smoke test still passes
- gitleaks as in Story 1.1 -- expected: no leaks

---
title: 'Story 1.6: Ingested transactions appear in the read model'
type: 'feature'
created: '2026-11-17'
status: 'done'
route: 'dispatch'
baseline_commit: 'c759257909b0d70624845ee3d6770027f9bd644e'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-1-context.md'
  - '{project-root}/_bmad-output/planning-artifacts/epics.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** `TransactionIngested` events reach Kafka but nothing reads them, so a customer's transactions exist nowhere `query-api` can serve them from.

**Approach:** Give `query-api` a `read_transaction` table, a Kafka listener in group `txagg.query` that maps each event and hands it to one "apply transition" use case (lock row, before → after, one DB transaction), a single business-date function, and an error handler that dead-letters only undeserialisable/invalid records and retries infrastructure failures forever.

## Boundaries & Constraints

**Always:**
- Story 1.6 of `epics.md` (lines 653-700) is the acceptance source; every criterion applies. AD-6 (row absent → insert `PENDING`; row present → no change) and AD-9 (lock row, before/after, one transaction) govern the use case.
- `V1__read_model.sql` creates only `read_transaction`: `transaction_id uuid pk`, `customer_id uuid`, `source`, `source_txn_id`, `amount numeric(19,4)`, `currency char(3)`, `direction`, `transacted_at timestamptz`, `business_date date`, `description`, `mcc` null, `masked_card_ref` null, `category_code` null, `categorisation_status` (check `PENDING|CATEGORISED|OVERRIDDEN`), `ruleset_version integer` null; check constraints mirror ingestion's (`amount > 0`, source/direction symbols, `PENDING` ⇔ no category).
- One use case `ApplyTransition` in `application` is the only writer of `read_transaction`; it takes a transition `Optional<ReadTransaction> before → Optional<ReadTransaction> after`, locks the row (`select … for update`), writes only when after ≠ before, all in one transaction. The ingested handler is one such transition.
- `business_date` computed only by `domain` `BusinessDate.of(Instant, ZoneId)`, zone from `txagg.business-zone` (default `Africa/Johannesburg`); no SQL date math.
- Undeserialisable or invalid records → `txagg.transaction.ingested.v1.txagg.query.dlt` (declared by `query-api`, `txagg.kafka.partitions`, same partition as the source record); consumption continues. Database, registry or broker failures → exponential backoff, no attempt limit, partition held, nothing dead-lettered.
- Shared `txagg-kafka.properties` stays the only source of Kafka client keys; `query-api` overrides none (`SharedKafkaPropertiesTest` stays green). Group id is set on the listener, not as a shared key.
- New `txagg.*` properties are env vars in `.env.example` and passed through `compose.yaml`; logs carry only `transactionId`, `customerId`, `eventId`, `source`.
- ITs use compose images, the shared init script, registry with global `BACKWARD`, broker auto-create off.

**Never:**
- No REST endpoint, security, rollup, categorised-event handling or index for listing (1.7+); no second writer path; no table besides `read_transaction`.
- No change to `ingestion-service` or `categoriser-service` code; no push to `main`, no force push.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| New event | row absent | row inserted, `PENDING`, category/ruleset null | N/A |
| Redelivery | same `transactionId`, any `eventId` | row byte-for-byte unchanged | N/A |
| 23:30 UTC | `transactedAt` 2026-11-16T23:30Z | `business_date` 2026-11-17 | N/A |
| Raw garbage bytes | not Apicurio-framed | record on DLT with original bytes; next record applied | no retry |
| Invalid event | e.g. amount ≤ 0, bad UUID, currency not 3 letters, null value | record on DLT; next record applied | no retry |
| DB paused | 2 events, same key | none applied, none on DLT; after unpause both applied | backoff retry, partition held |
| Registry paused | event with uncached schema id | not on DLT; applied after unpause | backoff retry |
| Topic absent at start | auto-create off | liveness 200 throughout; events consumed once ingestion topic is created, no restart | N/A |

**Decisions (human, 2026-11-17):**
- Work happens on branch `story/1-6-ingested-transactions-appear-in-the-read-model`, cut from `main`; at the end it is pushed, the Actions run watched with `gh`, and a PR to `main` opened (as Story 1.5).
- The spec stays whole at about 2,700 tokens, above the 1,600 guideline.

</frozen-after-approval>

## Code Map

- `contracts/src/main/resources/txagg-kafka.properties` -- consumer value deserializer becomes `org.springframework.kafka.support.serializer.ErrorHandlingDeserializer` with `spring.kafka.consumer.properties.spring.deserializer.value.delegate.class=io.apicurio.registry.serde.avro.AvroKafkaDeserializer`; keeps the shared-file rule (no service override). Update `EventContractsTest` required keys.
- `query-api/src/main/java/.../QueryApiApplication.java` -- already sets `SERIALIZABLE_PACKAGES`; untouched.
- `query-api/.../config/KafkaHealthConfig.java`, `ClockConfig.java` -- keep; `ClockConfig` pattern.
- `query-api/src/main/resources/application.yaml` -- add `spring.kafka.admin.fail-fast: true` (as ingestion), `txagg.business-zone`; `db/migration/.gitkeep` → `V1__read_model.sql`.
- `ingestion-service/.../config/TopicProperties.java`, `IngestionConfig.java:75` (`NewTopic` via `TopicBuilder`), `IngestionPropertiesTest`/`TopicPropertiesTest` -- patterns to copy (AD-1: no shared code).
- `ingestion-service/.../adapter/out/persistence/JdbcIngestionStore.java:42` -- `TransactionTemplate` pattern; `application` may use Spring stereotypes/`@Transactional` (only JDBC/Kafka/Web banned there, see `ArchitectureRules.coreIsFreeOfInfrastructureLibraries`).
- `ingestion-service/src/main/resources/db/migration/V1__ingestion_store.sql` -- check-constraint style to mirror.
- `ingestion-service/src/test/.../OutboxRelayIT.java:72-131` -- PG/Kafka/registry container setup (`BACKWARD`, `KAFKA_AUTO_CREATE_TOPICS_ENABLE=false`, `registryUrl()`), Avro producer config to reuse in query ITs.
- `query-api/src/test/.../PlatformIT.java` -- PG setup with shared init script; stays green (needs `txagg.registry.url`; it stops Kafka last, listener must not break that).
- `query-api/src/test/.../ArchitectureRules.java` -- `adapter.in.kafka` must not touch `adapter.out` (only `rest` → `persistence` allowed); listener calls `application` only.
- `compose.yaml:237` query-api env; `.env.example:43-49` property docs.

## Tasks & Acceptance

**Execution:**
- [x] `contracts/.../txagg-kafka.properties`, `EventContractsTest.java` -- wrap value deserializer -- DLT for undeserialisable records
- [x] `query-api/.../db/migration/V1__read_model.sql` -- table per Always -- AC 1
- [x] `query-api/.../domain/{ReadTransaction,CategorisationStatus,BusinessDate}.java` -- immutable row record with validation (throws `IllegalArgumentException`), status enum, single date function -- AC business date
- [x] `query-api/.../application/{ApplyTransition,ReadModelStore,Transition}.java` -- use case + port (`lock(id)`, `insert`, `update`) + ingested transition (absent → `PENDING`, present → same) -- AC 2-4
- [x] `query-api/.../adapter/out/persistence/JdbcReadModelStore.java` -- `JdbcClient`, `for update`, `on conflict do nothing` -- AC 2-3
- [x] `query-api/.../adapter/in/kafka/{TransactionIngestedListener,IngestedEventMapper,InvalidEventException}.java` -- `@KafkaListener(topics=Topics.TRANSACTION_INGESTED, groupId="txagg.query")`; maps Avro → domain, invalid → `InvalidEventException` -- AC 2, 5
- [x] `query-api/.../config/{ReadModelConfig,ReadModelProperties,TopicProperties}.java` -- DLT `NewTopic`; `DefaultErrorHandler` with `DeadLetterPublishingRecoverer` (byte[] → `ByteArraySerializer`, Avro → `AvroKafkaSerializer`), `ExponentialBackOff` (1 s → 30 s, unlimited), only `DeserializationException` whose cause is not a registry/IO failure and `InvalidEventException` not retryable; `txagg.business-zone` validated `ZoneId` -- AC 5-6, 9
- [x] `application.yaml`, `.env.example`, `compose.yaml` -- `TXAGG_BUSINESS_ZONE`, `TXAGG_KAFKA_PARTITIONS` for query-api -- config
- [x] unit tests: `BusinessDateTest` (23:30Z → next day, DST-free zone, other zone), `ApplyTransitionTest` (in-memory store: absent/present/no-write), `IngestedEventMapperTest` (each invalid field), `ReadModelPropertiesTest`, `TopicPropertiesTest` -- matrix rows 1-3, 5
- [x] `query-api/src/test/.../ReadModelMigrationIT.java` -- only `read_transaction` (+ flyway history) in `query`; columns and checks -- AC 1
- [x] `query-api/src/test/.../ProjectionIT.java` -- test publishes Avro events itself: one row per transaction, amounts equal to 4 dp, redelivery unchanged, garbage + invalid on DLT (DLT partitions = 3) and consumption continues, DB pause, registry pause -- AC 2-3, 5-7
- [x] `query-api/src/test/.../LateTopicIT.java` -- start with topic absent, poll liveness while creating topic later, then publish and see row -- last AC
- [x] `query-api/src/test/.../ArchitectureRules.java`, `ArchitectureTest.java`, `archfixture/` -- new rule: no class outside `application` calls a `ReadModelStore` write method (implementor exempt); violating fixture in `adapter.in.kafka` -- AC 4

**Acceptance Criteria:**
- Given `docker compose build && ./mvnw -B verify`, when it runs, then every module passes.
- Given compose up with defaults, when 60 s pass, then `select count(*) from query.read_transaction` equals `select count(*) from ingestion.canonical_transaction`, every row `PENDING`, and the DLT is empty (proves `main` sets `SERIALIZABLE_PACKAGES` in the container).

## Spec Change Log

## Review Triage Log

Iteration 0 (blind, edge-case, verification-gap layers):

| # | Layer | Finding | Verdict | Evidence | Route |
|---|-------|---------|---------|----------|-------|
| 1 | verif | Retry wiring of `readModelErrorHandler` (classifications, back-off function, unlimited back-off) never runs in a test | medium | Pre-verified: pause ITs block rather than fail; `ListenerFailuresTest` never builds the handler; dropping `setClassifications` or bounding the back-off passes every test | patch |
| 2 | verif | Non-default `txagg.business-zone` never shown to reach the stored `business_date` | medium | Pre-verified: only the default zone is exercised past binding | defer |
| 3 | verif+blind+edge | Registry 401/403/408/429 classed as poison, dead-lettering good records | medium | `ListenerFailures.registryUnreachable` treats only status ≤0 or ≥500 as transient; these are auth, timeout or throttling, not record faults (AD-6) | patch |
| 4 | blind | Registry 404 after a registry restart dead-letters every uncached record | medium | Real: compose registry is in-memory, so ids vanish on restart while Kafka keeps records; root cause is the pre-existing registry storage gap (deferred in 1.1); treating 404 as retryable would hold genuinely unknown ids forever | defer |
| 5 | blind+edge | `DataIntegrityViolationException` (NUL, out-of-range time) retried forever | low | Unreachable from the sole producer: ingestion stored the same values in PostgreSQL `text`/`timestamptz` before publishing; fix adds a branch | reject |
| 6 | blind | No JDBC timeout: a hung DB call outlasts `max.poll.interval.ms` and rebalances | low | Real, but the outcome is a redelivery applied idempotently; fix adds driver/pool config | reject |
| 7 | blind | Held partition has no metric or health signal | low | Observability belongs to Epic 7; new surface | reject |
| 8 | blind+edge | DLT partition mismatch or failing DLT send loops recovery with no delay | medium | Real: `FixedBackOff(0,0)` for poison plus reset-on-recovery-failure re-recovers each poll; only reached by env drift or registry down during an invalid event; a paced fix needs design | defer |
| 9 | blind | DLT mixes raw and Avro values; invalid-event dead letters need the registry | low | Accepted in Design Notes; registry dependence is covered by #8 | reject |
| 10 | blind | Shared `ErrorHandlingDeserializer` makes a future categoriser listener skip bad records silently under the default handler | medium | Categoriser has no listener yet; Epic 3 must configure its handler | defer |
| 11 | blind | `JdbcReadModelStore.update` and `lock` round-trip never run against PostgreSQL | medium | Only the in-memory fake exercises them; Epic 3 relies on `update` | patch |
| 12 | blind | `TransactionIngestedListener` has no unit test | low | Behaviour covered end to end by `ProjectionIT` | reject |
| 13 | blind | Sub-microsecond `Instant` differs after persistence | false | Avro `timestamp-millis` delivers millisecond precision only | reject |
| 14 | blind | No unique `(source, source_txn_id)` in the read model | false | Ingestion fixes one `transaction_id` per natural key and every event for it carries that id | reject |
| 15 | blind | Dead-letter WARN lacks original topic, partition, offset | low | Direct correction: add the safe key-values | patch |
| 16 | blind | Outcome concatenated into the message, not a structured field | low | Direct correction: `addKeyValue("outcome", …)` | patch |
| 17 | blind | `ReadModelProperties` javadoc says region id; offsets are accepted | low | Direct correction of the doc | patch |
| 18 | blind | ProjectionIT does not integration-test the 404/4xx path | low | `ListenerFailuresTest` covers classification; shapes probed against the real image | reject |
| 19 | edge | 503 then 404 for one record keeps unlimited back-off | low | Same top-level exception class, so tracker state is kept; implausible registry sequence; fix adds state | reject |
| 20 | edge | Multi-node cause cycle loops `ListenerFailures` | low | Not produced by any library in the path; fix adds a guard | reject |
| 21 | edge | Any `io.netty`/`io.vertx` exception counted as network failure | low | A deterministic decode error is implausible from the registry; fix narrows types after probing | reject |
| 22 | edge | Claim: DB constraint violations retried, 4xx dead-lettered | medium | Grouped with #3 and #5 | patch (#3) |
| 23 | edge | Claim: non-network `IOException` dead-lettered contradicts spec | false | Spec says registry/IO failures *of reaching the registry*; a truncated value is a record fault (Implementation Notes) | reject |

## Design Notes

- Wrapping the delegate in the shared file (not in query-api code) keeps "every service imports, none overrides"; the categoriser needs the same wrapper in Epic 3.
- `ErrorHandlingDeserializer` turns a registry outage into a `DeserializationException`; the classifier must look at its cause (Apicurio/`IOException`/`ConnectException`) and retry those, else a registry blip would dead-letter good events (AD-6).
- The DLT is a dead end in this build (no consumer); mixed raw/Avro values there are acceptable.
- Backoff max 30 s stays below `max.poll.interval.ms` (5 min), so the held partition never triggers a rebalance.

## Verification

**Commands** (with `JAVA_HOME` set to Temurin 25):
- `docker compose build && ./mvnw -B verify` -- expected: all modules pass
- `docker compose up --build --wait`; after 60 s compare `query.read_transaction` and `ingestion.canonical_transaction` counts via `docker compose exec postgres psql`; `kafka-topics.sh --describe --topic txagg.transaction.ingested.v1.txagg.query.dlt` -- expected: counts equal, all `PENDING`, DLT 3 partitions, 0 records
- `./mvnw -B -Pe2e -pl e2e-tests verify` -- expected: smoke passes
- gitleaks as in Story 1.5 -- expected: no leaks

## Implementation Notes

- Apicurio 3.3.4 failure shapes, observed against the compose registry image: not framed → `IllegalStateException("Unknown magic byte!")`; empty value → `BufferUnderflowException`; truncated Avro → `UncheckedIOException(EOFException)`; unknown schema id → Kiota `ApiException` (`ProblemDetails`) status 404; registry unreachable → Netty `ConnectException`; registry paused → the Vert.x call blocks until unpause, then succeeds. `ListenerFailures` therefore retries only network/timeout causes and registry 5xx; a generic `IOException` (truncated value) and a 404 are poison.
- Classification: the handler treats every exception as retryable (`setClassifications(Map.of(), true)`) and a back-off function returns `FixedBackOff(0, 0)` for poison, so the decision is one predicate instead of spring-kafka's class list (which cannot inspect a `DeserializationException`'s cause).
- `ReadTransaction` carries `Source`/`Direction` as nested enums (no separate domain files). `ApplyTransition` takes `TransactionOperations` (unit test runs without a transaction); a lost insert race re-locks once.
- A paused database blocks the in-flight JDBC call (no socket timeout) rather than failing it; the outcome matches the matrix (nothing applied or dead-lettered, both applied after unpause), but the backoff path is exercised by unit-level classification, not by that IT.
- Dead-lettering logs one WARN with `customerId` (the record key) and the broken field name or failure class, never the value.

- **Review patches (iteration 0):** registry 401/403/408/429 retried (404 stays poison); `ReadModelConfigTest` drives the real error handler (mutations of classification and back-off each fail it); `ReadModelStoreIT` runs insert/lock/update against PostgreSQL; dead-letter WARN adds topic/partition/offset; listener logs `outcome` as a key-value; `ReadModelProperties` javadoc admits offsets.
- **Re-verification (2026-11-17, after patches):** `docker compose build && ./mvnw -B verify`: BUILD SUCCESS on every module (query-api 99 unit, 53 IT). Compose on a fresh project: `ingestion.canonical_transaction` 84 = `query.read_transaction` 84, 0 rows not `PENDING` or with a category, 0 business dates differing from the Johannesburg date; DLT 3 partitions, 0 records (closes the Story 1.5 deferred `SERIALIZABLE_PACKAGES`-in-`main` item for query-api by hand). `-Pe2e` SmokeIT 6/6. gitleaks v8.30.1 with `.gitleaks.toml` on every changed file: no leaks.

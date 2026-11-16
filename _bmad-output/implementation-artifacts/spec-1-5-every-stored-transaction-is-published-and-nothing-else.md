---
title: 'Story 1.5: Every stored transaction is published, and nothing else'
type: 'feature'
created: '2026-11-16'
status: 'done'
route: 'dispatch'
baseline_commit: '6197205e844ff8e1d2890551a6668c68c420b85f'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-1-context.md'
  - '{project-root}/_bmad-output/planning-artifacts/epics.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Card transactions are stored but never published, so no consumer can see them; publishing must never drift from what is stored.

**Approach:** Add the event contracts (Avro `CanonicalTransaction` + `TransactionIngested`, topic constant, shared Kafka properties file) to `contracts`; write one `outbox` row per newly inserted transaction in the page transaction; add a polling relay, the only Kafka producer, that sends a locked batch, waits for every ack and marks it published in one transaction; declare the topic from `ingestion-service`.

## Boundaries & Constraints

**Always:**
- Story 1.5 of `epics.md` (lines 595-651) is the acceptance source; every criterion applies.
- `TransactionSource`, `SourcePage`, `IngestionStore`, `FetchSourceForCustomer`, `UnitOutcome` signatures unchanged (javadoc may mention the outbox).
- Outbox row written in the same SQL transaction as its transaction row and the cursor advance; a duplicate (conflict) writes none; a rolled-back page leaves none.
- Relay: `select … for update of o skip locked order by o.id limit batch-size`, send all, wait for every ack within `txagg.outbox.send-timeout`, mark `published_at`, one transaction; any failure rolls back and rows stay pending. One batch per tick, fixed delay `txagg.outbox.relay-interval`.
- Record key = customer id lower-case UUID string; header `traceparent` = stored value (omitted when null); value Avro specific record, schema id in the value, artifact `txagg.transaction.ingested.v1-value`.
- Only `KafkaOutboxRelay` produces; ArchUnit enforces it with a violating fixture.
- Every service imports the shared file via `spring.config.import` and overrides none of its keys; a test per service proves it. Every service `main` and every test JVM (surefire + failsafe in the root pom) set `org.apache.avro.SERIALIZABLE_PACKAGES=com.percyvalmasuku.txagg.contracts.events`.
- New `txagg.*` properties are env vars in `.env.example` and passed through `compose.yaml`; logs carry only `transactionId`, `customerId`, `eventId`, `source`.

**Never:**
- No consumer, projection or read model (1.6); no categorised event; no Kafka transactions; no Debezium; no second relay style.
- No serialized payload stored in the outbox; no change to `canonical_transaction`.
- No push to `main`, no force push.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| New page | 3 new records | 3 transaction rows, 3 outbox rows, cursor moved, one commit | N/A |
| Re-fetch | same 3 again | 0 new outbox rows | N/A |
| Page fails mid-insert | `FailingInsert` on record 2 | no transaction, no outbox row, cursor unchanged | unit `FAILED` |
| Relay, 250 pending | batch-size 100 | tick publishes ids 1-100 only, in id order | N/A |
| Broker paused | pending rows | relay fails within send-timeout + margin, rows pending | log warn, next tick retries |
| Broker resumed | same rows | all published, `published_at` set | N/A |
| Ack then mark fails | trigger rejects `update outbox` | events on topic, rows pending; next tick resends same `eventId`s | at-least-once |
| No active span | store called outside a span | `traceparent` null, no header sent | N/A |

**Decisions (human, 2026-11-16):**
- `contracts` gains Java: generated Avro specific classes and a `Topics` constants class; it depends on Avro and the Apicurio serde so every service gets identical classes and serializers. Story 1.2's "resource files only" rule is lifted for these; the `contracts` pom description is updated.
- Work happens on branch `story/1-5-every-stored-transaction-is-published-and-nothing-else`, cut from `main`. At the end the branch is pushed to `origin`, the Actions run is watched with `gh`, and a pull request to `main` is opened.
- The spec stays whole at about 2,600 tokens, above the 1,600 guideline.

</frozen-after-approval>

## Code Map

- `ingestion-service/.../adapter/out/persistence/JdbcIngestionStore.java:98` -- `insert` becomes a CTE: `with t as (insert … on conflict do nothing returning id) insert into outbox … select … from t`; return value still counts inserted transactions. Constructor gains a traceparent supplier (keep a 2-arg constructor defaulting to none if tests build it directly).
- `.../resources/db/migration/V1__ingestion_store.sql` -- untouched; add `V2__outbox.sql`.
- `.../config/IngestionConfig.java` -- add `NewTopic`, relay, relay scheduler (`@ConditionalOnBooleanProperty txagg.outbox.relay.enabled`); `@EnableScheduling` already on the nested `SchedulerConfig`; move it so the relay scheduler works with the poll scheduler off.
- `.../config/IngestionProperties.java` -- pattern for validated records; add `OutboxProperties` (`txagg.outbox`) and `TopicProperties` (`txagg.kafka`: `partitions` 3, `replication-factor` 1; ignore other `txagg.kafka.*` keys).
- `.../config/KafkaHealthConfig.java` -- uses `Admin`; not a producer, stays.
- `.../adapter/in/scheduler/PollScheduler.java` -- pattern for `RelayScheduler`.
- `ingestion-service/src/test/.../IngestionDatabase.java:properties()` -- no Kafka in shared ITs: add `spring.kafka.admin.auto-create=false`, `txagg.outbox.relay.enabled=false`, `txagg.registry.url=http://localhost:9`.
- `.../SharedDatabaseContext.java` -- truncate must include `outbox`.
- `.../MigrationsIT.java:39,114` -- table list assertions gain `outbox`.
- `.../FailingInsert.java` -- trigger pattern; reuse for a failing `update outbox` trigger.
- `.../ArchitectureRules.java` + `archfixture/` -- add "only adapter.out.messaging produces" rule and a violating fixture.
- `categoriser-service`, `query-api` `application.yaml` + `*Application.java` -- import shared file, set Avro property; their `PlatformIT`s must stay green.
- `compose.yaml` -- registry in-network at `http://registry:8080/apis/registry/v3`; add `TXAGG_REGISTRY_URL` to all three services.
- SPIKE-01 lines 58-96 -- relay SQL and Apicurio settings (`apicurio.registry.url`, `auto-register=true`, `use-specific-avro-reader=true`); SPIKE-02 line 86 -- traceparent format.

## Tasks & Acceptance

**Execution:**
- [x] `contracts/pom.xml`, `contracts/src/main/avro/{CanonicalTransaction,TransactionIngested}.avsc` -- avro-maven-plugin 1.12.2 (`enableDecimalLogicalType`, `stringType=String`, imports order); fields per AD-5; `source`, `direction` Avro enums; `mcc`, `maskedCardRef` nullable default null; ids lower-case strings -- event schemas
- [x] `contracts/src/main/java/.../contracts/Topics.java`, `contracts/src/main/resources/txagg-kafka.properties` -- topic constant; shared Spring Kafka keys (String key serde, Apicurio Avro serde, `acks=all`, idempotence, `earliest`, registry url `${txagg.registry.url}`, auto-register, specific reader, schema id in payload) -- shared contract
- [x] `contracts/src/test/.../EventContractsTest.java` -- namespace, `decimal(19,4)`, `timestamp-millis`, topic name, required keys present -- AC 1
- [x] root `pom.xml` -- Avro/Apicurio versions; `SERIALIZABLE_PACKAGES` in surefire and failsafe -- test JVMs
- [x] three `*Application.java`, three `application.yaml` -- property set in `main`; `spring.config.import: classpath:txagg-kafka.properties` -- every service
- [x] three `.../SharedKafkaPropertiesTest.java` -- no key of the shared file in any `application*.yaml`; import present -- last AC
- [x] `ingestion-service/.../db/migration/V2__outbox.sql` -- `outbox(id identity pk, event_id uuid unique, transaction_id uuid fk, occurred_at, traceparent, published_at)` + partial index on pending -- outbox table only
- [x] `JdbcIngestionStore.java`, `adapter/out/persistence/Traceparent.java` -- CTE insert; traceparent from OTel `Span.current()` as `00-<trace>-<span>-<flags>`, null when invalid -- same transaction
- [x] `application/OutboxRelay.java`, `adapter/out/messaging/KafkaOutboxRelay.java`, `adapter/in/scheduler/RelayScheduler.java` -- port `int publishBatch()`; relay per Always; scheduler catches and logs failure type only -- relay
- [x] `config/IngestionConfig.java`, `OutboxProperties.java`, `TopicProperties.java`, `application.yaml`, `.env.example`, `compose.yaml` -- topic bean, relay wiring, defaults (`relay-interval` 1s, `batch-size` 100, `send-timeout` 10s, `relay.enabled` true, `partitions` 3, `replication-factor` 1) -- config
- [x] existing test helpers per Code Map; `ArchitectureRules`/fixture -- keep suite green, enforce sole producer
- [x] `.../adapter/out/messaging/IngestedEventMapperTest.java` (or relay unit test) -- row → Avro: amount scale 4, UTC millis, enums, nulls -- unit
- [x] `ingestion-service/src/test/.../OutboxStoreIT.java` -- matrix rows 1-3 and 8; traceparent stored inside a started OTel span -- AC 3
- [x] `ingestion-service/src/test/.../OutboxRelayIT.java` -- PG + Kafka + registry (compose images, `BACKWARD`): topic has 3 partitions; key, header, artifact `-value`; batch limit and order; broker pause/resume; restart publishes rows stored by a closed context and topic ids ⊆ stored ids; mark-failure resend with equal `eventId`; scheduled relay publishes without a manual call -- AC 2, 4-8

**Acceptance Criteria:**
- Given `docker compose build && ./mvnw -B verify`, when it runs, then every module passes, and the frozen port files differ from `main` only in javadoc.
- Given compose up with defaults, when 40 s pass, then `kafka-topics --describe` shows `txagg.transaction.ingested.v1` with 3 partitions, every `ingestion.outbox` row has `published_at` set, the registry lists `txagg.transaction.ingested.v1-value`, and the topic holds one record per stored transaction.

## Spec Change Log

## Review Triage Log

Iteration 0 (blind, edge-case, verification-gap layers):

| # | Layer | Finding | Verdict | Evidence | Route |
|---|-------|---------|---------|----------|-------|
| 1 | edge+blind | Send loop ignores the deadline; each `send` may block `max.block.ms`, so a batch can block batchSize × send-timeout | medium | `KafkaOutboxRelay.publishBatch` checks the deadline only in `awaitAll`; Kafka returns a failed future after each metadata wait, so the loop keeps going row by row | patch |
| 2 | verif | `max.block.ms` override never exercised (no cold-metadata test) | medium | Paused-broker IT sends once first, so metadata is cached; removing the override passes every test | patch (with 1) |
| 3 | edge | Abandoned in-flight sends pile up duplicates during an outage | low | Real: `delivery.timeout.ms` 120 s > send-timeout; duplicates are within documented at-least-once, consumers idempotent; fix couples request/delivery/linger timeouts | reject |
| 4 | edge+blind | One unmappable row stalls the relay forever | false | Every input is constrained at write: `source` and `direction` by check constraints matching the Avro symbols, `amount numeric(19,4)` always scale 4, schema fixed in `contracts`; no reachable row fails mapping | reject |
| 5 | edge+blind | Two relay instances reorder a customer's events | false | AD-4: one relay instance per service; compose runs one | reject |
| 6 | edge | `batch-size` > 32767 overflows bind parameters | low | Absurd config; fix changes SQL shape | reject |
| 7 | edge | Kafka unreachable at start: topic never created, relay fails until restart | medium | `KafkaAdmin` default not fail-fast and auto-create off at broker; compose `restart: unless-stopped` recovers only if start fails | patch |
| 8 | edge+blind | Raising `TXAGG_KAFKA_PARTITIONS` on an existing topic moves customer keys | low | `KafkaAdmin` adds partitions; direct fix is a doc line | patch |
| 9 | edge+blind | `main` overwrites an operator-set `SERIALIZABLE_PACKAGES` | low | No operator sets it; fix adds a branch | reject |
| 10 | edge | Null traceparent supplier NPEs late | low | Internal constructor, single caller | reject |
| 11 | edge | Shared-properties test NPEs without `compose.yaml` | low | Repo always has it | reject |
| 12 | blind | Transactions stored before V2 never get an outbox row | medium | Any database ingested under Story 1.4 (compose volume) keeps those rows unpublished, contradicting "every stored transaction is published" | patch |
| 13 | blind | No `unique (transaction_id)` / FK index on outbox | low | Only the CTE prevents two rows per transaction; a unique constraint is a direct correction and indexes the FK | patch |
| 14 | blind | Published outbox rows never purged | low | Grows unbounded over time; retention is a new job, not in intent | reject |
| 15 | blind | No relay metrics; WARN per second during outage drops cause | low | Not in intent; cause omitted by NFR5 log rule; fix adds surface | reject |
| 16 | blind | DB transaction held while waiting for acks | false | AD-4 requires lock, send, ack, mark in one transaction; bounded by send-timeout once #1 is fixed | reject |
| 17 | blind | `auto-register=true` for every service and environment | low | AD-5/SPIKE-01 setting; contracts stay the source; no non-dev environment exists | reject |
| 18 | blind | `SharedKafkaPropertiesTest` copied three times | false | AD-1: services share no code; repeated per service by design (as `ArchitectureTest`) | reject |
| 19 | blind | `EventContractsTest` asserts a build property; comment misplaced | low | Assertion is deliberate (test JVM must set it); comment cosmetic | reject |
| 20 | blind+verif | `OutboxProperties`/`TopicProperties` binding and validation untested | low | No test references them; `IngestionPropertiesTest` is the pattern | patch |
| 21 | blind | Missing unit tests for relay/scheduler/`Traceparent.of` | low | Relay paths covered by `OutboxRelayIT`; `Traceparent` by `OutboxStoreIT`; fakes add little | reject |
| 22 | verif | Scheduled poll path never shown to store a traceparent | medium | No main code opens a span; only hand-made spans in tests; `ScheduledCardIngestionIT` never reads `outbox.traceparent` | patch |
| 23 | verif | `outbox_traceparent_ck` not asserted | low | `MigrationsIT` filters out check constraints; direct fix | patch |
| 24 | verif | `SERIALIZABLE_PACKAGES` in `main` masked by surefire config | medium (unverified) | No consumer in this story; matters when categoriser/query consume | defer |
| 25 | verif | Scheduling pool size 2 unverified | low | Latency only; fix needs a slow-source IT with both schedulers | reject |

## Design Notes

- The outbox holds the event's identity (`event_id`, `occurred_at` = page `ingestedAt`, `traceparent`), not a payload: canonical transactions are immutable, so the relay joins them and builds the identical event every time.
- "Killed" is simulated: a context with the relay off stores and closes; a fresh context publishes. Ack-then-kill is a superuser trigger failing `update outbox`, removed for the next tick.
- The ingest span is the scheduled poll round's observation span; per-unit spans belong to Story 7.1.
- `send-timeout` bounds the wait for acks so a paused broker fails the tick instead of blocking for `delivery.timeout.ms`.

## Verification

**Commands** (with `JAVA_HOME` set to Temurin 25):
- `docker compose build && ./mvnw -B verify` -- expected: all modules pass
- `docker compose up --build --wait`; after 40 s: `docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --describe --topic txagg.transaction.ingested.v1`; `psql … -c "select count(*) filter (where published_at is null), count(*) from ingestion.outbox"`; `curl registry …/groups/default/artifacts` -- expected: 3 partitions, 0 pending, artifact present
- `./mvnw -B -Pe2e -pl e2e-tests verify` -- expected: smoke passes
- gitleaks as in Story 1.1 -- expected: no leaks

## Implementation Notes

- **Schema id in the value:** `apicurio.registry.headers.enabled=false` is in the shared file; `OutboxRelayIT` checks magic byte 0 and `traceparent` as the only header.
- **Registry artifacts:** auto-register also creates artifacts for the referenced types (`CanonicalTransaction`, `Direction`, `Source`) beside `txagg.transaction.ingested.v1-value`.
- **Traceparent flags:** OTel emits flags other than `01` (seen `03`), so the column check and tests accept any two hex digits.
- **Relay template:** a dedicated `KafkaTemplate` on Boot's producer factory with `max.block.ms` = `send-timeout`, so a metadata wait cannot outlast the batch timeout. Scheduling pool size 2 so a slow poll round never delays the relay.
- **Shared-file test:** each service's `SharedKafkaPropertiesTest` also asserts compose sets no `SPRING_KAFKA_*` variable on it.
- **Matrix row 8:** `OutboxRelayIT` asserts no `traceparent` header on records stored outside a span (added during step-03 audit).
- **Verification (2026-11-16):** `docker compose build && ./mvnw -B verify` green on all modules. Compose up 40 s: topic 3 partitions, outbox 0 pending of 78, 78 records on topic, registry lists `-value`. `-Pe2e` smoke passes. gitleaks: no hits in tracked files.
- **Second AC** (compose check) was run by hand; CI has no step for it.
- **Process note:** the implementation run pushed the branch to `origin` before any commit (points at `main`); commit was blocked and is left for delivery.
- **Review patches (iteration 0):** relay send loop checks the deadline and stops after a failed send (+ cold-metadata IT); `spring.kafka.admin.fail-fast: true`; V2 gains `unique (transaction_id)` and backfills one pending row per pre-existing transaction (+ `MigrationsIT` from `flyway.target=1`); CHECK constraint asserted; `OutboxPropertiesTest`, `TopicPropertiesTest`; `ScheduledCardIngestionIT` proves the real poll stores a traceparent on every row (scheduled-task observation supplies the span; no wiring needed); `.env.example` partition warning. V2's checksum changed: a local compose volume that ran the earlier V2 needs `docker compose down -v`.
- **Re-verification (2026-11-16, after patches):** `docker compose build && ./mvnw -B verify`: BUILD SUCCESS (ingestion-service 196 unit, 103 IT). Compose on a fresh project: topic 3 partitions, outbox 0 pending of 78, 78 with traceparent, 78 records on topic, registry lists `txagg.transaction.ingested.v1-value`. `-Pe2e` SmokeIT 6/6. gitleaks v8.30.1 with `.gitleaks.toml` on every changed file: no leaks.

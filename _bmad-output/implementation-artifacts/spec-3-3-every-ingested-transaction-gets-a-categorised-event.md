---
title: 'Story 3.3: Every ingested transaction gets a categorised event'
type: 'feature'
created: '2026-11-20'
status: 'done'
route: 'dispatch'
baseline_commit: '6ca4db20e44af59a13f0c5302dfdefc1d8ba52af'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-3-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Story 3.2 decides a category, but nothing consumes `TransactionIngested` in `categoriser-service` and no `TransactionCategorised` event exists, so the read model (3.4) has nothing to apply.

**Approach:** Add the `TransactionCategorised` Avro schema and topic constant to `contracts`. In `categoriser-service`, a listener in group `txagg.categoriser` validates each ingested event, runs the 3.2 chain, produces one categorised event keyed by customer id and waits for the acknowledgement before returning (offset committed only after it). The service declares the categorised topic and its dead-letter topic; poison records go to the DLT, infrastructure failures retry without limit.

## Boundaries & Constraints

**Always:**
- Story 3.3 of `epics.md` is the acceptance source; AD-4, AD-5, AD-6, AD-14, AD-15 govern.
- Event = `eventId`, `occurredAt` (timestamp-millis, from the injected `Clock`), `transaction` (`CanonicalTransaction`, the consumed object unmodified), `categoryCode` (string), `strategyId` (string), `rulesetVersion` (int). Codes only, no names.
- Shared Kafka properties imported, no key overridden. Value registered as `txagg.transaction.categorised.v1-value` by the shared serializer.
- `eventId` is deterministic: name-based UUID of the ingested `eventId` and `rulesetVersion`, so a redelivery re-emits the same id.
- Poison = undeserialisable (registry reachable) or invalid (null value, `eventId`/`transactionId`/`customerId` not lower-case UUIDs, no transaction). Everything else (registry unreachable, produce not acknowledged, timeout) retries with exponential backoff 1 s → 30 s, unlimited, holding the partition.
- Logs and metric tags: `transactionId`, `customerId`, `eventId`, `source`, category code; metric tag `strategy` only. Never the description, amount or card ref.
- No per-transaction state, no outbox, no database access per event (ruleset in memory since 3.2).
- Missing ingested topic at start-up: the container keeps polling, liveness stays up.

**Never:** No change to `query-api` or `ingestion-service`. No copy of query-api classes (Sonar new-code duplication < 3%): re-implement compactly. No trace continuation (Story 7.1). No ruleset reload. No `sprint-status.yaml` edit. No push, no PR.

## I/O & Edge-Case Matrix

| Scenario | Input | Expected |
|---|---|---|
| Mapped MCC | mcc `4814` | one event, `TELECOMS_AND_INTERNET`, `MCC`, key = customer id |
| Keyword | no mcc, "Mzansi Property \| Monthly RENT" | `RENT_AND_PREMISES`, `KEYWORD` |
| Nothing | no mcc, "Synthetic purchase" | `UNCATEGORISED`, `FALLBACK` |
| Redelivered | same event twice | same code, strategy, version and `eventId` |
| Garbage bytes / null value / bad UUID | — | DLT `txagg.transaction.ingested.v1.txagg.categoriser.dlt`, same partition; next record processed |
| Registry paused, uncached schema | — | held, nothing in DLT; processed when back |
| Categorised topic missing (produce never acked) | — | offset not committed, nothing in DLT; published once the topic exists |
| Database paused | — | still categorised (no DB per event) |

</frozen-after-approval>

## Code Map

- `contracts/src/main/avro/TransactionIngested.avsc`, `Topics.java`, `EventContractsTest.java` -- pattern for the new schema, constant, test.
- `query-api/.../config/ReadModelConfig.java`, `ListenerFailures.java`, `adapter/in/kafka/*` -- consumer + DLT + retry pattern (two DLT templates: bytes for undeserialisable, Avro for invalid; registry-unreachable check via kiota `ApiException` status, `TimeoutException`, java.net/netty/vertx). Re-implement, do not copy.
- `query-api/src/test/.../ProjectionIT.java`, `Messaging.java`, `LateTopicIT.java` -- IT shapes (registry pause with variant schema, DLT headers, liveness probe).
- `categoriser-service/.../config/CategorisationConfig.java` -- `CategorisationChain` bean; `domain/TransactionToCategorise(customerId, mcc, description)`.
- `categoriser-service/src/test/.../CategoriserDatabase.java`, `ComposeFile.java` -- reuse in the new IT.
- `compose.yaml` categoriser block -- add `TXAGG_KAFKA_PARTITIONS`/`REPLICATION_FACTOR` like query-api.

## Tasks & Acceptance

**Execution:**
- [x] `contracts/src/main/avro/TransactionCategorised.avsc`, `Topics.java`, `EventContractsTest.java` -- schema, `TRANSACTION_CATEGORISED`, tests
- [x] `categoriser-service/.../adapter/in/kafka/InvalidEventException.java`, `IngestedEvents.java` -- validate + map to `TransactionToCategorise`
- [x] `.../adapter/in/kafka/TransactionIngestedListener.java` -- categorise, build event, send and wait, count outcome, log ids
- [x] `.../config/KafkaTopicProperties.java`, `PoisonRecords.java`, `CategorisedEventsConfig.java` -- topics, templates, error handler
- [x] `categoriser-service/src/main/resources/application.yaml`, `compose.yaml`, `pom.xml` -- partitions, admin fail-fast, send timeout, description
- [x] unit tests: `IngestedEventsTest`, `TransactionIngestedListenerTest`, `PoisonRecordsTest`, `CategorisedEventsConfigTest`
- [x] `src/test/.../CategorisedEventIT.java` (+ small `Broker` helper) -- matrix rows end to end on compose images, late topic first

**Acceptance Criteria:**
- Given the service starts on a broker without auto-creation, when topics are listed, then the categorised topic and the categoriser DLT exist with the configured partitions.
- Given the IT's three events, when consumed, then three categorised events carry the expected codes, the third `UNCATEGORISED`, and the registry holds `txagg.transaction.categorised.v1-value`.

## Implementation Notes

- Implemented directly by the build agent (itself a delegated subagent), as in Stories 3.1 and 3.2; checkpoint 1 and step-05 approval taken as delegated by the caller. `sprint-status.yaml` not edited: `3-3-every-ingested-transaction-gets-a-categorised-event` should move to `review`.
- Branch merged (fast-forward) with the updated 3.2 branch (`6ca4db2`, brings Story 6.1 and `.sonarcloud.properties`) before implementation; `baseline_commit` is that merge.
- Names as built: `config/CategorisedEventsProperties` (the planned `KafkaTopicProperties`; `txagg.kafka.partitions`, `replication-factor`, `send-timeout`), no separate `Broker` IT helper (the IT holds its few helpers).
- Not copied from query-api: `PoisonRecords` walks causes as a stream with a pattern switch; DLT template chosen by a `ProducerRecord` resolver function (null or `byte[]` value → bytes template, else the shared Avro serializer); UUID check by regex. Same behaviour as `ListenerFailures`/`ReadModelConfig`, different code.
- Outcome metric added (cheap, deferred from 3.2): counter `txagg.categoriser.categorised`, tag `strategy` (MCC/KEYWORD/FALLBACK) only.
- `PlatformIT` and `RulesMigrationIT` set a dummy registry URL and `spring.kafka.listener.auto-startup=false` (and no topic auto-create in `RulesMigrationIT`, which has no broker); `CategoriserDatabase` gained `properties()` for the IT that starts the application itself.
- `compose.yaml` and `.env.example`: categoriser gets `TXAGG_KAFKA_PARTITIONS`/`REPLICATION_FACTOR` (and documents `TXAGG_KAFKA_SEND_TIMEOUT`). No change to `query-api` or `ingestion-service`.

## Spec Change Log

## Review Triage Log

| # | Finding (layer) | Verdict | Evidence / route |
|---|---|---|---|
| 1 | `TXAGG_KAFKA_SEND_TIMEOUT` documented but not passed by compose (blind, edge, gap) | low | Verified. Patched: compose passes it (default 30s). |
| 2 | Value of another schema (GenericRecord/other class) -> ClassCastException retried forever (edge, blind) | medium | Verified: listener cast before validation. Patched: `toCategorise(Object)` refuses a non-`TransactionIngested` value as invalid -> DLT; test added. |
| 3 | Cyclic cause chain hangs `PoisonRecords` (edge) | low | Real only for A->B->A chains; fix is a bound. Patched: `limit(32)`. |
| 4 | `send-timeout` bound to null -> NPE (edge) | low | Patched: null refused with the validation message; test case added. |
| 5 | Worst case 2x send-timeout + 30 s back-off near `max.poll.interval.ms` (blind, edge) | low | Verified: 2x2 min + 30 s = 270 s at the old cap. Patched: cap 1 min (worst 150 s), comment explains. |
| 6 | Same `eventId`, different `occurredAt` on redelivery (blind) | low | Real but intended: id identifies the categorisation, `occurredAt` the emission. Patched the avsc doc to say so. |
| 7 | Timed-out send may still land -> duplicate categorised events (blind, edge) | false | At-least-once by AD-4; duplicates carry the same `eventId` and are idempotent under AD-6 (3.4). |
| 8 | Registry-outage IT holds by hanging, never exercises classification; registry client has no timeout (gap) | medium | Verified from reviewer's bytecode reading and the same pattern in query-api `ProjectionIT`. Deferred (needs a supported client timeout or a connection-refusing IT); IT javadoc now states what it proves. |
| 9 | DLT recovery failure loops with zero back-off (edge) | medium | Verified: back-off function returns `FixedBackOff(0,0)` for poison every time. Pre-existing pattern shared with query-api; deferred. |
| 10 | Permanent produce failure (409 schema) stalls all partitions silently (edge) | medium | Holding the partition is AD-6's intent for non-record failures; the missing signal is deferred with metrics. |
| 11 | Any non-poison exception retried forever with no signal (blind) | low | `DefaultErrorHandler` logs each failed attempt ("Record in retry and not yet recovered"); metrics deferred (#10). |
| 12 | No dead-letter / retry metric (blind) | medium | Deferred to Epic 7 (same entry as #10). |
| 13 | DLT partition count can differ from the ingested topic's (blind) | low | Documented in `.env.example` (same variable, keep equal), as for query-api. Rejected. |
| 14 | Record key not checked against `customerId`; raw key logged for poison records (blind) | low | Sole producer keys by customer id (AD-5); query-api logs the key the same way. Rejected. |
| 15 | Kiota/Netty relied on transitively (blind) | low | Same as query-api's accepted `ListenerFailures`; tests pin the shapes. Rejected. |
| 16 | DLT template overrides a shared key (blind) | false | The rule and `SharedKafkaPropertiesTest` cover configuration files; a per-template override in code is query-api's accepted pattern. |
| 17 | No causation field in the event (blind) | false | AD-5 fixes the event's fields; the embedded `transactionId` links the two events. |
| 18 | No tracing across the hop (blind) | false | Trace continuation is Story 7.1 (spec Never). |
| 19 | Error handler without a unit test (blind) | low | Covered end to end by `CategorisedEventIT` tests 4, 6, 7. Rejected. |
| 20 | `IngestedEventsTest` lacks null transactionId/customerId (blind) | low | Same code path as the null `eventId` and invalid-string cases. Rejected. |
| 21 | IT: `readAll` gives up silently, deserializer never closed, timing-based liveness count, shared broker state (blind) | low | Consumer close closes its deserializer; callers await, so a partial read retries; test 7 is last by design and says so. Rejected. |
| 22 | Counter rebuilt per record (blind) | low | Micrometer returns the registered counter; negligible. Rejected. |

## Design Notes

The listener (inbound adapter) both calls the domain chain and produces: AD-4 makes the categoriser a stateless consume-produce step whose offset commits only after the produce acknowledgement, so the send belongs to handling the record; a port would have to carry the contracts type through `application`. The wait is `send(...).get(send-timeout)`; the template's `max.block.ms` is the same timeout (not a shared key), so an unacknowledged produce surfaces as a retryable failure well below `max.poll.interval.ms`. One error handler: DLT templates chosen per record by value type (bytes vs Avro) through `DeadLetterPublishingRecoverer`'s template-resolver function.

## Verification

**Commands:**
- `./mvnw -pl contracts,categoriser-service -am verify` -- BUILD SUCCESS
- `scripts/sonar-check.sh` -- 0 issues

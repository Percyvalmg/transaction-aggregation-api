---
id: SPIKE-01
title: Stack validation for outbox relay, event schema and adapter resilience
type: technical-spike
status: complete
date: 2026-11-16
informs: ARCHITECTURE-SPINE.md
---

# SPIKE-01 — Stack validation

## Why

Three architecture calls rested on assumptions that web research could not confirm for Spring Boot 4.1 and Java 25:

1. Resilience4j works on Spring Boot 4.1 and can isolate one source adapter from another.
2. A polling outbox relay keeps stored transactions and published events from drifting apart (CAP-5), and ingestion is idempotent (CAP-3).
3. Avro with a schema registry works on Spring Boot 4.1 and carries `BigDecimal` money intact.

The spike was time-boxed to one session. Its code was throwaway and is not in the repository.

## Method

One Spring Boot application with nine tests, run against real infrastructure started by Testcontainers.

| Component | Version |
|---|---|
| JDK | Temurin 25.0.2 |
| Spring Boot | 4.1.2 (manages Spring Framework 7.0.10, spring-kafka 4.1.2, kafka-clients 4.2.2, Jackson 3.1.7) |
| Resilience4j | 2.4.0 (`resilience4j-spring-boot4`) |
| Avro | 1.12.2 |
| Apicurio serializer | `apicurio-registry-avro-serde-kafka` 3.3.4 |
| Testcontainers | 2.0.5 |
| PostgreSQL image | `postgres:17-alpine` |
| Kafka image | `apache/kafka:4.1.0` (KRaft, single broker) |
| Registry image | `quay.io/apicurio/apicurio-registry:3.3.4` |

Versions were read from `repo1.maven.org` metadata on 2026-11-16. The `search.maven.org` index was months out of date and should not be used.

## Results

Nine of nine tests passed.

| # | Question | Test | Result |
|---|---|---|---|
| 1 | Does a client timeout fire? | Call a 3-second endpoint with a 500 ms read timeout | Failed fast, under 1.5 s |
| 2 | Does a circuit breaker open for one adapter only? | Five failures on `card`, then one call to `eft` | `card` rejected the sixth call; `eft` stayed closed |
| 3 | Does a bulkhead cap concurrency for one adapter only? | Two slow calls in flight on `pos` (limit 2), then a third, then one on `cash` | Third rejected; `cash` served |
| 4 | Does the Boot 4 starter work with annotations and properties? | `@CircuitBreaker(name = "card")` configured in `application.properties` | Opened after four failures; the `eft` instance stayed closed |
| 5 | Is ingestion idempotent? | Ingest the same source transaction three times | One transaction row, one outbox row |
| 6 | Does an event survive the registry round trip? | Ingest, relay, consume, read back the amount | `1234.50` arrived as `BigDecimal`; schema registered as `txn.ingested-value` |
| 7 | Is a redelivered event applied once? | Send the same event three times | Read-model row applied once |
| 8 | Can several relays run without publishing a row twice? | Four relay threads over 300 pending rows | 300 deliveries, none duplicated |
| 9 | Do store and publish stay together when the broker is down? | Pause the Kafka container, ingest, relay, unpause, relay | Ingest succeeded; relay failed and rolled back; row stayed pending; it published after the broker returned and was applied once |

## Techniques that worked

Ingestion, in one local transaction:

```sql
insert into txn (id, source, source_txn_id, customer_id, amount, currency)
values (?, ?, ?, ?, ?, 'ZAR')
on conflict (source, source_txn_id) do nothing;
-- only when a row was inserted:
insert into outbox (msg_key, payload) values (?, ?);
```

Relay, in one local transaction. It sends the batch, waits for every acknowledgement, then marks the rows. Any failure rolls the transaction back, so the rows stay pending.

```sql
select id, msg_key, payload from outbox
where published_at is null
order by id limit ?
for update skip locked;

update outbox set published_at = now() where id = ?;
```

Consumer, idempotent by event version:

```sql
insert into read_txn (id, customer_id, amount, version) values (?, ?, ?, ?)
on conflict (id) do update
  set amount = excluded.amount, version = excluded.version
  where read_txn.version < excluded.version;
```

Producer settings used: `acks=all`, `enable.idempotence=true`. The record key was the customer id.

Avro schema fragment for money, generated with `enableDecimalLogicalType=true`:

```json
{"name": "amount", "type": {"type": "bytes", "logicalType": "decimal", "precision": 18, "scale": 2}}
```

Apicurio serializer properties: `apicurio.registry.url` (ending in `/apis/registry/v3`), `apicurio.registry.auto-register=true` on the producer, and `apicurio.registry.use-specific-avro-reader=true` on the consumer.

## Surprises

- Avro 1.12.2 refuses generated event classes with a `SecurityException` unless their package is listed in the `org.apache.avro.SERIALIZABLE_PACKAGES` system property. Every service and test JVM must set it.
- `resilience4j-spring-boot4` 2.4.0 has been on Maven Central since 2026-03-14. Earlier web results suggested it was unreleased.
- Annotation-based Resilience4j needs `spring-boot-starter-aspectj`, the Boot 4 name for the AOP starter.
- Avro still uses Jackson 2. It sits alongside Boot 4's Jackson 3 without conflict.
- Testcontainers 2 renamed its modules (`testcontainers-postgresql`, `testcontainers-kafka`) and moved the container classes to `org.testcontainers.postgresql` and `org.testcontainers.kafka`.

## Not covered

- Confluent Schema Registry and its serializer. Only Apicurio was run.
- Debezium as the outbox relay.
- Per-customer event ordering when more than one relay runs. Concurrent batches can interleave one customer's events.
- A process kill between the Kafka acknowledgement and marking the outbox row. It produces a duplicate, which test 7 covers only indirectly.
- Avro schema evolution and compatibility rules.
- Trace propagation through the outbox.
- Spring Boot `@ServiceConnection`. The spike set connection properties directly.

## Decisions informed

| Decision | Outcome |
|---|---|
| Outbox relay | Polling publisher inside the owning service, one relay instance per service. Debezium is named as the production path. |
| Dedupe, key and idempotency | Unique `(source, source_txn_id)`; Kafka key is the customer id; consumers upsert guarded by event version. |
| Resilience library | Resilience4j 2.4.0 through the Boot 4 starter, one named instance per source. |
| Schema registry | Apicurio Registry 3.3.4 with the Apicurio Avro serializer. |

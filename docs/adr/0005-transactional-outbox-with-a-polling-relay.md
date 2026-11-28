# 0005. Transactional outbox with a polling relay

- Status: accepted
- Date: 2026-11-16

## Context

A stored transaction and its published event must not drift apart. Writing to the database and then sending to Kafka can lose the event if the process dies in between.

## Decision

`ingestion-service` writes each event to an `outbox` table in the same database transaction as the transaction row. A relay inside the service locks a batch with `FOR UPDATE SKIP LOCKED`, publishes it, waits for every acknowledgement, then marks the rows published; any failure rolls back and the rows stay pending. `ingestion-service` runs one relay instance.

A broker or registry outage fails the whole batch and is retried on the next run without limit. A failure specific to one row, such as a record the broker refuses, is counted on that row; after `txagg.outbox.max-attempts` (default 5) the row is parked (`failed_at` is set) and the relay stops selecting it, so it cannot block the rows behind it. A parked row is published again by clearing `attempts` and `failed_at` once its cause is fixed. Each row's `traceparent` names the span of the page store that wrote it; the relay publishes the row in a producer span that is a child of that span and sends its own span as the record header, so consumers join the transaction's trace. Delivery is at-least-once, so consumers are idempotent ([ADR 0006](0006-deduplication-event-key-and-idempotent-consumers.md)).

Tested: spikes on 2026-11-16 showed one trace continuing from ingest through the outbox to the consumer, and ingestion continuing with the broker paused, the failed publish rolling back, and the rows publishing once the broker returned.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Debezium change data capture with the outbox event router | The usual production answer: no relay code and log-order delivery. Rejected for this build because it adds Kafka Connect and connector configuration to the local stack and is hard to debug inside the time-box. It is the intended production path; the outbox table would not change. |
| Spring Modulith event externalisation | Little code. Rejected because it is designed for a modular monolith and its Kafka behaviour was not verified. |

## Consequences

- No extra infrastructure.
- Cost: a polling delay between store and publish.
- Cost: ordering across several relay instances is unproven, so only one runs.

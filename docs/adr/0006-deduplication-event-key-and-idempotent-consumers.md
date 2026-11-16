# 0006. Deduplication, event key and idempotent consumers

- Status: accepted
- Date: 2026-11-16

## Context

Sources are polled repeatedly and delivery is at-least-once, so the same record and the same event will both be seen more than once. The three services must agree on how duplicates are recognised.

## Decision

A canonical transaction is unique on `(source, source_txn_id)` and is inserted with `ON CONFLICT DO NOTHING`; at first insert it receives a UUID, which travels in every event. Every event is keyed by customer id, so one customer's events stay in order. Consumers reach the same state however often an event is delivered: an ingested event inserts only if the row is absent, and a categorised event is applied only if its ruleset version is not older than the stored one.

Tested: a spike on 2026-11-16 showed three ingests of one record leaving one row, and three deliveries of one event applied once.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Key events by transaction id | Spreads load evenly. Rejected because one customer's events would no longer be ordered. |
| A processed-events table in each consumer | Explicit record of what was handled. Rejected because conditional upserts give the same guarantee without another table. |

## Consequences

- Results from old categorisation rules cannot overwrite results from newer ones.
- Cost: sources must issue transaction ids that are unique across customers; the source API descriptions require it.

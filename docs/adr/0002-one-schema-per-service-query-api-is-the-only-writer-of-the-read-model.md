# 0002. One schema per service; query-api is the only writer of the read model

- Status: accepted
- Date: 2026-11-16

## Context

Three services use one PostgreSQL instance. Without a rule, the categoriser and `query-api` would both write the table that holds a transaction's category, and a customer's override could be overwritten.

## Decision

Each service has its own schema and database role and cannot read another's. The categoriser publishes its result as a second event, `transaction.categorised`, and `query-api` alone writes the read model, the rollups and the overrides. A transaction whose category a customer has overridden ignores later categorised events.

Tested: a spike on 2026-11-16 showed two roles each migrating their own schema with Flyway on PostgreSQL 18.7, and neither able to read the other's tables.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Categoriser writes the read model directly | Fewer moving parts, and it matched the first sketch of the pipeline. Rejected because two services would write one table, the override would race re-categorisation, and the services would be coupled by a shared schema. |

## Consequences

- One writer per table, so the override precedence rule lives in one place.
- The categorised events form a real stream that a future fraud or rules engine can consume.
- Cost: a second topic and a second projection in `query-api`.

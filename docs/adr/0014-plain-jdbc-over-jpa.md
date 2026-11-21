# 0014. Plain JDBC over JPA

- Status: accepted
- Date: 2026-11-16

## Context

All three services keep their state in PostgreSQL, and most of what they do there is not loading and saving objects. Ingestion inserts with `ON CONFLICT DO NOTHING`, claims a cursor with one conditional `UPDATE`, and the outbox relay locks a batch with `FOR UPDATE SKIP LOCKED`. `query-api` applies an event only when its ruleset version is not older than the stored one, locks a row, and moves amounts between daily rollups in the same database transaction. Lists use keyset pagination. Canonical transactions are immutable once inserted.

## Decision

Every service uses plain JDBC through Spring's `JdbcClient` (`spring-boot-starter-jdbc`), with SQL written by hand in the `adapter.out.persistence` package and rows mapped explicitly. No service uses JPA or Spring Data repositories. Flyway owns the schema.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| JPA with Hibernate (Spring Data JPA) | The most common choice in Spring services. Rejected because the core statements above would be native queries anyway, and the persistence context adds behaviour this design does not want: dirty checking and flush timing decide when SQL runs, and lazy loading can issue queries from a controller. Entity mapping buys nothing for immutable rows. |
| Spring Data JDBC | Repositories without a persistence context. Rejected because its aggregate model and save-by-id semantics do not fit conditional upserts and `SKIP LOCKED`; nearly every method would need a hand-written `@Query`, which is plain JDBC with more indirection. |
| jOOQ | Type-safe SQL. Rejected because it needs a code-generation step against a running schema in the build, one more tool to set up within an eleven-day build, for statements that are short and covered by integration tests. |

## Consequences

- Every statement that touches the database can be read in one package of each service, which matters for the concurrency rules: the lease, the outbox lock and the rollup change are each one visible SQL statement.
- The persistence adapters are tested against PostgreSQL 18.7 in containers, not against mocks or an in-memory database.
- Cost: row mapping is written by hand.
- Cost: a mistake in SQL text is found when the statement runs, not at compile time, so each query needs an integration test that executes it.

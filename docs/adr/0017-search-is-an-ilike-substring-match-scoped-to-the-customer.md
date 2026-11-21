# 0017. Search is an ILIKE substring match scoped to the customer

- Status: accepted, not built yet. Transaction search is Story 5.3, which has not been implemented; `GET /transactions` has no search parameter today. This record is the design that story will follow.
- Date: 2026-11-16

## Context

A customer should be able to find transactions by a fragment of their description, such as part of a merchant name or a payment reference. Descriptions are short, and one customer's transactions are a small part of the whole table. Every query in `query-api` is already filtered by the customer id from the token, and the transaction list has an index on `(customer_id, transacted_at desc, transaction_id desc)`.

## Decision

Search is a case-insensitive substring match on `description` with PostgreSQL's `ILIKE`, inside the same customer-scoped, keyset-paginated query as the other list filters. The search text, the query parameter `q`, is bound as a statement parameter, and `%` and `_` in it match literally. It must be 2 to 100 characters, and it never appears in a log line, span attribute or metric tag. No extra index is added in this build: the customer filter narrows the scan to one customer's rows first.

The production path is a `pg_trgm` GIN index on `description` (`gin_trgm_ops`), which PostgreSQL can use for the same `ILIKE` predicate without changing the query. Trigrams need at least three characters, so with the index the minimum length of `q` would rise from 2 to 3; a two-character search cannot use it.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| PostgreSQL full-text search (`tsvector`, `to_tsquery`) | Ranking and stemming. Rejected because it matches whole words, not fragments: a search for part of a reference or a merchant name would miss. Descriptions are not prose, so stemming adds little. |
| `pg_trgm` index from the start | Fast substring search at any volume. Deferred, not rejected: at demo volumes the customer filter already makes the scan small, and the index costs write time and storage on every insert into the read model. |
| A search engine such as OpenSearch | Rich search features. Rejected because it adds a service, a second copy of the read model and a consistency gap, for a feature one SQL predicate covers. |

## Consequences

- Search reuses the list's pagination, ordering, filters and tenancy, so a result can never include another customer's transaction.
- The API does not change when the trigram index is added.
- Cost: without the index, the query reads every one of the customer's rows that the other filters leave; this grows with the customer's history and is the reason the index is named as the production path.

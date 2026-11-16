# 0009. The taxonomy is a file, copied into each service by migration

- Status: accepted
- Date: 2026-11-16

## Context

The categoriser assigns category codes and `query-api` needs group and category names to display and to roll up totals. Under [ADR 0002](0002-one-schema-per-service-query-api-is-the-only-writer-of-the-read-model.md) neither can read the other's tables. The taxonomy is fixed by the specification.

## Decision

The taxonomy lives in one file in the `contracts` module. `categoriser-service` and `query-api` each seed their own table from it by migration, and each has a test that fails if its table differs from the file. Events carry the category code only.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Categoriser publishes the taxonomy on a compacted topic | Changes would flow without a release. Rejected because the taxonomy does not change at runtime, and it adds a topic and a projection that can fail. |
| Events carry category and group names | No taxonomy in `query-api`. Rejected because a renamed category would leave old transactions with the old name and split a customer's totals in two. |

## Consequences

- Category names are always available and consistent, with no runtime dependency between the services.
- Cost: a taxonomy change is a release of both services, with `query-api` first.

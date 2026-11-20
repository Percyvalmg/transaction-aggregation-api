# Epic 5 Context: Find and correct transactions

<!-- Compiled from planning artifacts. Edit freely. Regenerate with compile-epic-context if planning docs change. -->

## Goal

A customer can find the transactions they care about and correct what the system decided about them: fetch one transaction by id, filter the list by date, category, group, source, direction, status and amount, search it by text, and override a transaction's category. An override wins everywhere, in the transaction views and in every aggregate, and no later categorisation reverts it. Stories 5.1 to 5.3 are independent of each other and of Epic 4; if the schedule slips, 5.3 is cut first.

## Stories

- Story 5.1: A customer fetches one transaction
- Story 5.2: A customer filters their transactions
- Story 5.3: A customer searches their transactions
- Story 5.4: A customer overrides a category, and it sticks

## Requirements & Constraints

- Tenancy: a customer reads or modifies only their own transactions and overrides. The customer id comes only from the token's `customer_id` claim, never from path, query or body. Another customer's resource is answered `404`, indistinguishable from an unknown id.
- A single transaction fetched by id has the same shape as an item of the transaction list.
- Filters on the list combine freely and return exactly the matching transactions with stable cursor pagination; a cursor reused with different filters is refused. Invalid parameter values are `400` naming the parameter. Dates are inclusive business dates (`Africa/Johannesburg` by default); amount bounds are inclusive bounds on magnitude.
- Search: case-insensitive substring on `description` (`ILIKE`, scoped to the customer), `%` and `_` matched literally, `q` 2 to 100 characters. A trigram index is named in the docs as the production path. `q` never appears in logs, span attributes or metrics.
- Override: `PUT /transactions/{id}/category`, any taxonomy category (including `TRANSFERS` and `UNCATEGORISED`), allowed on `PENDING`; sets status `OVERRIDDEN`; no history, no removal in this build (named as future work). Unknown category is `422`; malformed body `400`.
- Errors are RFC 9457 problem details (`application/problem+json`), including `401` and `403`.
- No personal data (descriptions, names, account numbers, card references) in logs, span attributes or metric tags.
- Tests span unit tests, Testcontainers integration tests, API tests with signed test tokens, and the cross-service `e2e-tests` suite.

## Technical Decisions

- query-api alone owns the category a customer sees. Status is `PENDING`, `CATEGORISED` or `OVERRIDDEN`; `PENDING` is never reported as `UNCATEGORISED`; no event ever changes an `OVERRIDDEN` transaction.
- Read endpoints may call a query class in `adapter.out.persistence` directly; writes (the override) go through `application` and the transition use case: lock the row, compute the rollup change from before/after state, commit row and rollups in one database transaction; a no-op transition changes no rollup.
- Persistence is Spring `JdbcClient`. Migrations add only what a story needs (filter indexes start with `customer_id`; the override adds only `overridden_at`). Never edit an applied migration.
- No version in paths; JSON camel case. The committed `docs/openapi/query-api.json` must equal what springdoc generates.

## Cross-Story Dependencies

- 5.1 reuses the list endpoint's row mapping so item shapes cannot drift; 5.4 relies on `GET /transactions/{id}` to show the override.
- 5.2 and 5.3 extend the same list query; 5.3 combines with 5.2's filters and pagination.
- 5.4 depends on Epic 4's transition use case and rollups (AD-9) and on the query-api taxonomy copy from Epic 3.

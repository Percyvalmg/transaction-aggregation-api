# Epic 4 Context: Aggregates

<!-- Compiled from planning artifacts. Edit freely. Regenerate with compile-epic-context if planning docs change. -->

## Goal

A customer retrieves spend by category and group, spend by period and by source, and cash flow, with amounts awaiting categorisation shown separately and days defined by the Johannesburg business date. Aggregates must agree with the transaction list at all times, so they are kept as daily rollups that move in the same database transaction as the read-model row (not computed from the list on read). Epic 4 plus Story 7.3 is the submission line: it must ship.

## Stories

- Story 4.1: A customer retrieves their cash flow
- Story 4.2: A customer retrieves spend by category and group
- Story 4.3: A customer retrieves spend by period and by source
- Story 4.4: Aggregates match hand-computed totals

## Requirements & Constraints

- Common to every aggregate endpoint: `from` and `to` are required ISO dates, inclusive, read as business dates. `from` after `to`, a range longer than 366 days, a missing/malformed date or an unknown `granularity` is `400` problem details. A single-day range and a range of exactly 366 days are accepted.
- Granularity `day`, `week` (ISO week, Monday start) or `month` (calendar month). A period cut by the range carries its actual start and end dates. Series are dense: empty periods are returned with zeros. A week across 31 Dec / 1 Jan is one period.
- Every response is a list of currency blocks, each with its own totals; no cross-currency total and no conversion. Amounts are decimal strings (`BigDecimal`, `numeric(19,4)`, never floating point).
- Cash flow: inflow (credits), outflow (debits), net = inflow minus outflow; counts every transaction whatever its status or category, including `PENDING` and transfers.
- Spend: `DEBIT` amounts with status `CATEGORISED` or `OVERRIDDEN` whose category is not `excludedFromSpend` (only `TRANSFERS`). Awaiting categorisation = `PENDING` debit amount, reported beside spend, inside no category/group total. `UNCATEGORISED` counts toward spend. By-category lists only non-zero categories. Credits never in spend.
- Business date: `transactedAt` converted in `txagg.business-zone` (default `Africa/Johannesburg`); a 01:00 Johannesburg transaction counts toward that Johannesburg date. A late transaction for a past day changes that day's totals on the next read.
- Aggregate endpoints take no `source` filter. Tenancy from the token's `customer_id` claim only.

## Technical Decisions

- **Rollups move with the read model:** one table `daily_rollup` keyed by `(customer_id, business_date, currency, source, direction, category_code)`; pending amounts under a distinct pending marker that is not a category. Every transition of a read-model row (insert as `PENDING`, insert as `CATEGORISED`, `PENDING`→`CATEGORISED`, recategorisation, and later override) locks the row, computes the rollup delta from before/after state, and writes both in one DB transaction, through the single "apply transition" use case in `application`. A no-op transition (redelivery, lower ruleset) changes no rollup.
- `business_date` is computed by one function in query-api and stored on the read-model row (Story 1.6); rollup code never computes a date.
- Aggregate query classes live in `adapter.out.persistence`, called directly by read endpoints, and read `daily_rollup` only (joined to the taxonomy tables for groups and `excludedFromSpend`), never `read_transaction`.
- Layering is ArchUnit-enforced: `domain`/`application` import no Spring Web, Kafka, JDBC. Data access via `JdbcClient`. Flyway migrations per service schema; never edit an applied migration.
- API: no version in paths; `API-Version` header. JSON camel case. Errors RFC 9457. The committed `docs/openapi/query-api.json` must equal the springdoc output (checked by a test).
- Tests: unit `*Test` (no container), integration `*IT` (Testcontainers with compose images and the shared init script), API tests with signed test tokens. A reconciliation test generates event sequences (redeliveries, either order) and checks every rollup equals the sum over `read_transaction`.

## Cross-Story Dependencies

- 4.1 builds `daily_rollup`, its backfill migration, the rollup delta inside the transition use case, the reconciliation test, shared range/granularity validation and dense period generation. 4.2 and 4.3 reuse all of it.
- 4.3's three spend endpoints must agree with 4.2's `totalSpend` and `awaitingCategorisation` per currency.
- 4.4 proves the aggregates against hand-computed totals, end to end against compose, plus the OpenAPI and README aggregates section.
- Story 5.4 (override) goes through the same transition use case; its rollup change must flow into every aggregate, and the 4.1 reconciliation test is extended with overrides.

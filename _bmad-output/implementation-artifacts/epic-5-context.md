# Epic 5 Context: Find and correct transactions

<!-- Compiled from planning artifacts. Edit freely. Regenerate with compile-epic-context if planning docs change. -->

## Goal

A customer can find and correct their own transactions in `query-api`: fetch one by id, narrow the list with filters, search by text, and override a category. The override wins everywhere: in the list, in the single-transaction view, and in every aggregate. A later categorised event, first time or redelivered, never reverts it. Filtering, search and fetch-by-id are read-side work. The override is the epic's only write, and it has to keep the read model and the rollups in step inside one transaction. Stories 5.1 to 5.3 are independent of each other and of Epic 4. If the schedule slips, Story 5.3 (search) is cut first.

## Stories

- Story 5.1: A customer fetches one transaction
- Story 5.2: A customer filters their transactions
- Story 5.3: A customer searches their transactions
- Story 5.4: A customer overrides a category, and it sticks

## Requirements & Constraints

- **Fetch by id:** `GET /transactions/{id}` returns the same shape as a list item. Another customer's id gets the same `404` as an unknown id. A non-UUID id gets `400`.
- **Filters on `GET /transactions`:** `from`, `to`, `categoryCode`, `groupCode`, `source`, `direction`, `status`, `minAmount`, `maxAmount`, in any combination. A filtered request returns exactly the matching transactions in the usual order.
  - `from`/`to` are inclusive business dates compared with the stored `business_date` (Johannesburg).
  - Amount bounds are inclusive decimals on the magnitude.
  - `groupCode` matches categories in that group. A `categoryCode` from another group gives an empty list. `status=PENDING` with a `categoryCode` gives an empty list, not an error.
  - The following get `400` naming the parameter: unknown enum values, codes not in the taxonomy, a malformed date or amount, `from` after `to`, a negative bound, `minAmount` above `maxAmount`.
  - A cursor reused with different filters gets `400`. Paging under a filter returns every match exactly once.
- **Search:** `q` is a case-insensitive substring match on `description`, scoped to the customer, and combines with the filters. `%` and `_` are matched literally. Length must be 2 to 100 characters, otherwise `400`. `q` must never appear in logs, span attributes or metrics. The docs state the technique and name a trigram index as the production path.
- **Override:** `PUT /transactions/{id}/category` with a body `{categoryCode}`.
  - Success returns `200` with the transaction showing the new category, its group and status `OVERRIDDEN`.
  - Allowed on `PENDING`, `CATEGORISED` or an already `OVERRIDDEN` transaction. Any taxonomy code may be chosen, including `TRANSFERS` and `UNCATEGORISED`. Repeating the same category changes nothing and still returns `200`.
  - Error responses: a code not in the taxonomy gets `422` and leaves the transaction unchanged; a malformed or empty body gets `400`; another customer's id or an unknown id gets `404`.
  - A customer id in the body or query is ignored.
  - There is no override history and no way to remove an override. The README says so and gives a working call.
- **Override effect on aggregates:**
  - A debit moved between categories leaves the old category and group and joins the new ones. Cash flow is unchanged.
  - A `PENDING` debit that is overridden moves out of `awaitingCategorisation` into the chosen category.
  - An override to `TRANSFERS` puts the debit in no spend total.
- **All endpoints:** errors are RFC 9457 problem details, including `401` and `403`. The committed `docs/openapi/query-api.json` lists every endpoint, every filter with its allowed values, and the override's `200`, `400`, `404` and `422` responses.
- **Tests:**
  - API tests cover each filter alone, several combined, and pagination under a filter, against a seeded data set.
  - The Story 4.1 reconciliation test is extended with overrides and still shows every rollup equal to the sum over `read_transaction`.
  - An `e2e-tests` check overrides a demo transaction and sees the result in the list and in all four aggregate endpoints.

## Technical Decisions

- **Tenancy:** the customer id comes only from the token's `customer_id` claim. Every query and command filters by it, and another customer's resource is answered with `404`.
- **Category state has one owner:** query-api alone writes overrides. Status is `PENDING`, `CATEGORISED` or `OVERRIDDEN`, and `PENDING` is never shown as `UNCATEGORISED`. The override is stored on the `read_transaction` row. No override event is published, because nothing consumes one yet.
- **Projection rules:** a categorised event never changes an `OVERRIDDEN` row, whatever its `rulesetVersion`. If an override races a categorised event, the override wins in either order and the rollups still reconcile.
- **Transition use case:** the override goes through the same "apply transition" use case as the projection. It locks the row, computes the rollup change from the row's state before and after, and commits the row, `overridden_at` and the rollup change in one database transaction. A transition that changes nothing changes no rollup.
- **Rollups:** keyed by `(customer_id, business_date, currency, source, direction, category_code)`, with pending amounts under a pending marker. Group totals come from joining to the query-api taxonomy copy.
- **Migrations:** 5.2 adds only the indexes the filters need, each led by `customer_id`. 5.4 adds only the `overridden_at` column.
- **Layering:** read endpoints (fetch, filter, search) may call a query class in `adapter.out.persistence` directly. The override goes through `application`. `domain` and `application` import no Spring Web, JDBC or Kafka. ArchUnit enforces this.
- **Persistence:** plain JDBC with `JdbcClient`, no JPA. Money is `BigDecimal` and `numeric(19,4)`, sent as a decimal string in JSON.
- **API conventions:** no version in paths. The `API-Version` header defaults to `1`. Keyset pagination with `cursor` and `limit` (default 50, maximum 200), ordered by `transactedAt` then `id`, both descending. Problem `type` is `urn:txagg:problem:<code>`, with new codes listed in `docs/problem-types.md`. `detail` never repeats a value the caller sent.
- **Logging:** logs, span attributes and metric tags carry only ids, `source` and category codes. They never carry the description or the search text.
- **Tests:** unit tests end in `Test` and use no container. Integration tests end in `IT` and use Testcontainers with the compose images and the shared init script. API tests use signed test tokens.

## Cross-Story Dependencies

- 5.1 to 5.3 need only Epic 1's list endpoint and read model, plus Epic 3's taxonomy tables and statuses for category and group filters. 5.3 builds on 5.2's filter and cursor handling, so that `q` and the filters combine.
- 5.4 needs Epic 4's rollups and transition use case, its four aggregate endpoints, and its Story 4.1 reconciliation test. It also needs Epic 3's projection rule that leaves `OVERRIDDEN` rows alone. The override must name a code in query-api's taxonomy copy.

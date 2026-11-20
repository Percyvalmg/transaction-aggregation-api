---
title: 'Story 5.1: A customer fetches one transaction'
type: 'feature'
created: '2026-11-20'
status: 'done'
baseline_commit: 'f4fa8d25fcd62575b01ee91949ad2ca35bb74921'
route: 'dispatch'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-5-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** A customer can only see a transaction by paging through `GET /transactions`; there is no way to fetch one by id (FR40), and Story 5.4 needs that view to show an override.

**Approach:** Add `GET /transactions/{id}` to `query-api`, scoped to the token's `customer_id`, answering the same `TransactionView` an item of the list has, built by the same SQL and row mapping the list uses (extracted, not copied). Another customer's id and an unknown id give the same `not-found` problem; a malformed id gives `bad-request`.

## Boundaries & Constraints

**Always:** customer id from the token claim only (AD-10), filtered in SQL (`where customer_id = :customerId and transaction_id = :id`); the item shape is produced by `TransactionView.of` from a `TransactionRow` loaded with the list's select and mapper; every refusal is a problem with a listed `ProblemCode` whose title and detail never repeat the id sent; `version = "1"` like the other endpoints; committed `docs/openapi/query-api.json` regenerated.

**Never:** a migration (the primary key on `transaction_id` serves the lookup; V5 belongs to Story 4.1); touching `ApplyTransition`/`Transition`; restructuring `TransactionListQuery` or `TransactionsController.list` beyond swapping in the extracted select/mapper (Story 5.2 owns them); a `403` or any distinguishable answer for another customer's id; a new `ProblemCode`.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Own, categorised | token of A, id of A's `CATEGORISED` row | `200`, JSON equal to that row's item in `GET /transactions` | N/A |
| Own, pending | token of A, id of A's `PENDING` row | `200`, `category` and `group` null | N/A |
| Other customer | token of A, id of B's row | `404` `not-found`, body byte-identical to the unknown-id one | no hint of existence |
| Unknown | token of A, random UUID | `404` `not-found` | N/A |
| Upper-case UUID | token of A, own id upper-cased | `200`, `id` written lower-case | N/A |
| Not a UUID | `abc`, `1-1-1-1-1`, 37 chars | `400` `bad-request`, detail does not contain the value | N/A |
| No/invalid token | no `Authorization` | `401` `unauthenticated` | N/A |
| No claim | token without `customer_id` | `403` `forbidden` | N/A |

</frozen-after-approval>

## Code Map

- `query-api/.../adapter/out/persistence/TransactionListQuery.java` -- owns `SELECT` (read-model columns + category/group names, `where customer_id = :customerId`) and the `TransactionRow` mapping lambda; extract both, leave paging logic untouched.
- `query-api/.../adapter/out/persistence/JdbcReadModelStore.java` -- `COLUMNS` and `row(rs)`, reused by the extracted select.
- `query-api/.../adapter/out/persistence/TransactionRow.java`, `adapter/in/rest/TransactionView.java` -- the shape; reuse as is.
- `query-api/.../adapter/in/rest/TransactionsController.java` -- list endpoint; do not edit (5.2 conflict); pattern for annotations, `CurrentCustomer.of(jwt)`, `businessZone`.
- `query-api/.../adapter/in/rest/ApiExceptionHandler.java` -- `ErrorResponseException` (incl. `ResponseStatusException`) reaches `handleExceptionInternal` → `ProblemCode.forStatus`: 400 → `bad-request`, 404 → `not-found`. No change needed.
- `query-api/.../config/OpenApiConfig.java` -- global problem responses lack `404`; the new operation declares its own.
- `query-api/src/test/.../TransactionsApiIT.java` -- helpers to mirror (insert rows as admin, `assertProblem`); do not edit (5.2 conflict).
- `docs/problem-types.md` -- `not-found` and `bad-request` rows: mention the transaction id cases (one-line edits; 6.3 also edits this file).
- `README.md` -- walkthrough step 3: add fetching one transaction.

## Tasks & Acceptance

**Execution:**
- [x] `query-api/.../adapter/out/persistence/TransactionSelect.java` -- new package-private holder of the customer-scoped select and the `TransactionRow` mapper -- one definition for list and by-id.
- [x] `query-api/.../adapter/out/persistence/TransactionListQuery.java` -- use `TransactionSelect` -- no copy.
- [x] `query-api/.../adapter/out/persistence/TransactionByIdQuery.java` -- `Optional<TransactionRow> find(UUID customerId, UUID transactionId)` -- the by-id read (AD-13 query class).
- [x] `query-api/.../adapter/in/rest/TransactionController.java` -- `GET /transactions/{id}`: strict canonical UUID parse (case-insensitive) else `ResponseStatusException(BAD_REQUEST)`; empty → `ResponseStatusException(NOT_FOUND)`; else `TransactionView.of`; OpenAPI: `id` as string/uuid, `404` problem response.
- [x] `query-api/src/test/.../adapter/in/rest/TransactionControllerTest.java` -- unit test of the id parse edge cases.
- [x] `query-api/src/test/.../TransactionByIdApiIT.java` -- the matrix over HTTP with signed tokens, incl. list-item equality, identical 404 bodies, conformance to the committed description.
- [x] `docs/openapi/query-api.json` -- regenerate from `target/openapi/query-api.json`.
- [x] `docs/problem-types.md`, `README.md` -- as in Code Map.

**Acceptance Criteria:**
- Given the build, when `OpenApiDocumentIT` runs, then the committed description includes `GET /transactions/{id}` with `200` (`TransactionView`) and `404`.
- Given `ArchitectureTest`, when it runs, then the new classes satisfy the layering rules.

## Implementation Notes

- Implemented directly from the spec (no subagent). New: `TransactionSelect` (package-private select + `RowMapper`), `TransactionByIdQuery`, `TransactionController`, `TransactionControllerTest`, `TransactionByIdApiIT`. `TransactionListQuery` now aliases `TransactionSelect.OF_CUSTOMER` and uses `TransactionSelect.ROW`; its paging is untouched.
- 400/404 are `ResponseStatusException`s; `ApiExceptionHandler` maps them by status to `bad-request` / `not-found`, so no handler or `ProblemCode` change. The global `400` description already names `bad-request`; the operation adds its own `404`.
- No migration. `docs/openapi/query-api.json` regenerated from `target/openapi/query-api.json`.
- `./mvnw -pl query-api -am verify`: 137 ITs + unit tests green (TransactionByIdApiIT 9/9).

## Spec Change Log

## Review Triage Log

| # | Source | Finding | Verdict | Evidence / route |
|---|---|---|---|---|
| 1 | edge | `/transactions/` and `/transactions/{id}/` answer 404, not 400 | low | No id segment / trailing slash match no mapping, as `/transactions/` does for the list; rejected (rare, fix adds mappings). |
| 2 | edge + blind | README: empty `$ID` when no transaction yet hits `/transactions/` | low | Real on a fresh stack; patched with a `[ -n "$ID" ]` hint. |
| 3 | blind | README `sed` greedy grabs the last `"id"` | false | `limit=1` gives one item; nested `category`/`group` have no `id` key. |
| 4 | blind | `docs/openapi/query-api.json` missing from the diff | false | Excluded from the review diff on purpose; regenerated and in the commit; `OpenApiDocumentIT` passes. |
| 5 | blind | No explicit `400` response on `getTransaction` | low | The global `400` (customizer overwrites per-operation 400) already lists `bad-request`; rejected. |
| 6 | blind | Upper-case ids accepted, unlike the claim's lower-case rule | low | Frozen matrix row decides it; RFC 9562 text is case-insensitive; response id canonical. Rejected. |
| 7 | blind | Path id gets `bad-request`, query params `invalid-parameter` | low | Frozen intent: `invalid-parameter` is documented as query parameters. Rejected. |
| 8 | blind | `ResponseStatusException` infers the code from status | low | `forStatus` maps 404 and 4xx→`bad-request` correctly today; Story 5.4 (422) may want a dedicated exception. Rejected. |
| 9 | blind | Missing per-path tests (API-Version, 406, `%2F`, 503, precedence) | low | Global filters/handlers, tested on `/transactions` in `TransactionsApiIT`/`PlatformIT`. Rejected. |
| 10 | blind | IT insert SQL duplicates `TransactionsApiIT`'s | low | Real drift risk on schema change; extracting a fixture edits `TransactionsApiIT` (Story 5.2 in flight). Deferred. |
| 11 | blind | Conformance test name omits the 400 | low | Patched (renamed). |
| 12 | blind | `OF_CUSTOMER` append convention; `SELECT` alias | low | Javadoc states it; alias keeps the 5.2-shared diff to one line. Rejected. |
| 13 | blind | `not-found` row wording awkward | low | Patched. |
| 14 | blind | No unit test of controller with a stubbed query | low | IT covers every branch. Rejected. |
| 15 | verification-gap | No gaps | — | — |

## Design Notes

A separate controller and query class (not new methods on the list ones) keep Story 5.2's edits to the list free of merge conflicts; Story 5.4's `PUT /transactions/{id}/category` can live beside this `GET`. Strict parsing: Spring's `UUID` converter accepts `1-1-1-1-1`, which is not a UUID, so the path variable is a `String` documented as `format: uuid`, parsed with `UUID.fromString` and accepted only when its canonical form equals the input ignoring case.

## Verification

**Commands:**
- `./mvnw -pl query-api -am verify` -- expected: all unit and integration tests pass.
- `scripts/sonar-check.sh` -- expected: 0 issues on changed files.

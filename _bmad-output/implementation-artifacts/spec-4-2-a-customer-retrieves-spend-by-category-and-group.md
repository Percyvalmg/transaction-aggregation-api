---
title: 'Story 4.2: A customer retrieves spend by category and group'
type: 'feature'
created: '2026-11-21'
status: 'done'
route: 'dispatch'
baseline_commit: 'd32a1684baf75cc8d20f43463a2f53bebfb3199a'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-4-context.md'
  - '{project-root}/_bmad-output/implementation-artifacts/spec-4-1-a-customer-retrieves-their-cash-flow.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** A customer cannot see where their money goes: there is no spend total per category and category group.

**Approach:** `GET /aggregates/spend/by-category?from&to` reads 4.1's `daily_rollup` joined to the taxonomy (`category`, `category_group`) and answers one block per currency with `totalSpend`, `awaitingCategorisation` and the groups and categories with spend. The spend rule lives in one persistence class that Story 4.3 reuses.

## Boundaries & Constraints

**Always:**
- Story 4.2 of `epics.md` and the Epic 4 common decisions are the acceptance source; AD-8, AD-9, AD-13 govern.
- Spend = `DEBIT` rollups whose `category_code` is not `(pending)` and whose category is not `excluded_from_spend`; awaiting = `DEBIT` rollups under `(pending)`. Credits never count. Written once, in `SpendRollups` (SQL `from`/`where` and the two amount expressions), used by the query class here and by 4.3's.
- `from`, `to` required, validated by 4.1's `AggregateParameters.range`; no `granularity`; errors are the existing `invalid-parameter` problem (no new problem code).
- Response `{from, to, currencies:[{currency, totalSpend, awaitingCategorisation, groups:[{code, name, total, categories:[{code, name, total}]}]}]}`; currencies by code; a block exists for each currency with spend or awaiting in range; groups and categories in taxonomy display order (`position`), only those with non-zero spend; group total = sum of its categories, `totalSpend` = sum of groups; amounts are `DecimalStrings`.
- Query class reads `daily_rollup` joined to taxonomy, filtered by the token's customer; never `read_transaction`.

**Never:** No migration (none needed; V6, V8, V9 untouched). No edit of V1–V7. No change to the rollup writer (`ApplyTransition` stays the only writer). No by-period/by-source endpoints (4.3). No `source` filter. No edit of `sprint-status.yaml`.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected |
|---|---|---|
| Mixed debits | UTILITIES 10, RENT 5 (same group), STOCK 3 | group totals 15 and 3, `totalSpend` 18 |
| Transfers | DEBIT TRANSFERS 20 | in no category, group or total |
| Pending | DEBIT PENDING 7 | `awaitingCategorisation` 7, in no group |
| Uncategorised | DEBIT UNCATEGORISED 4 | group and category `UNCATEGORISED` 4, in `totalSpend` |
| Credits | CREDIT SALES 100 | absent |
| Pending then categorised | 7 PENDING → UTILITIES | awaiting −7, UTILITIES +7, `totalSpend` +7 |
| Pending then TRANSFERS | 7 PENDING → TRANSFERS | awaiting −7, `totalSpend` unchanged |
| Two currencies | ZAR and USD debits | two blocks, nothing added across |
| Only credits / transfers | no spend, no pending | no block |
| Bad params | missing/malformed date, from>to, 367 days | 400 `invalid-parameter` |

</frozen-after-approval>

## Code Map

- `query-api/.../adapter/in/rest/AggregateParameters.java` -- reuse `range`, `FROM`/`TO`; add `FROM_DESCRIPTION`/`TO_DESCRIPTION` constants used by both endpoints (no duplicated annotation text).
- `query-api/.../adapter/in/rest/AggregatesController.java` -- add `spendByCategory` (operation `getSpendByCategory`, `GET /aggregates/spend/by-category`, `version = "1"`); inject `SpendByCategoryQuery`.
- `query-api/.../adapter/out/persistence/SpendRollups.java` (new) -- the spend rule as SQL: `FROM_DEBITS` (rollups of the customer in range, `direction = 'DEBIT'`, left-joined to `category`, excluding `excluded_from_spend`), `SPEND`, `AWAITING` amount expressions, `bind(StatementSpec, customer, range)`.
- `query-api/.../adapter/out/persistence/SpendByCategoryQuery.java` (new) -- sum per currency and category with group, ordered by currency, group position, category position.
- `query-api/.../domain/CategorySpend.java`, `SpendByCategory.java` (new) -- row and per-currency bucketing into groups (like `CashFlow`).
- `query-api/.../adapter/in/rest/SpendByCategoryView`, `CurrencySpendView`, `GroupSpendView`, `CategorySpendView` (new); `config/OpenApiConfig.RESPONSE_SCHEMAS` add them.
- Tests: `SpendByCategoryTest` (domain), `AggregateQueriesTest` add `SpendRollups`, `SpendByCategoryQuery`; `SpendByCategoryApiIT` (matrix, tenancy, 400s, OpenAPI conformance).
- `docs/openapi/query-api.json` regenerate; README "Aggregates" section; `deferred-work.md` Story 4.2 section.

## Tasks & Acceptance

**Execution:**
- [x] `SpendRollups`, `SpendByCategoryQuery` -- shared spend rule, query
- [x] domain `CategorySpend`, `SpendByCategory` + unit test
- [x] controller endpoint, views, OpenApiConfig
- [x] `AggregateQueriesTest`, `SpendByCategoryApiIT`
- [x] OpenAPI regenerate, README, deferred-work

**Acceptance Criteria:**
- Given a valid token, when `GET /aggregates/spend/by-category`, then every row of the I/O matrix holds and another customer's rows never appear.
- Given the query class, when read, then group totals come from joining `daily_rollup` to `category`/`category_group` and it never reads `read_transaction`.

## Implementation Notes

- Implemented directly by the build agent (itself a delegated subagent), as in Story 4.1; checkpoint 1 and step-05 approval taken as delegated by the caller. `sprint-status.yaml` not edited: `4-2-a-customer-retrieves-spend-by-category-and-group` should move to `review`.
- No migration. Spend rule as built: `adapter.out.persistence.SpendRollups` -- `DEBITS` (from `daily_rollup r` left-joined to `category c` and `category_group g`, customer, range, `direction = 'DEBIT'`, `category_code = :pending or not c.excluded_from_spend`), `SPEND` / `AWAITING` (case expressions on `:pending`), `bind(statement, customerId, range)` (binds `RollupKey.PENDING`). Story 4.3's queries should select `sum(SPEND)`, `sum(AWAITING)` from `DEBITS` grouped by date or source, and join `AggregateQueriesTest.spendQueries`.
- `SpendByCategoryQuery.lines` returns `SpendByCategory.Line`s (the pending line has null codes); domain `SpendByCategory.of` builds blocks; `GroupSpend`/`CategorySpend` are nested records rather than separate files.
- `AggregateParameters.FROM_DESCRIPTION`/`TO_DESCRIPTION` shared by both endpoints.

## Spec Change Log

## Review Triage Log

| # | Finding (layer) | Verdict | Evidence / route |
|---|---|---|---|
| 1 | Display-order IT cannot fail: codes used sort alike by position and alphabetically (verification-gap, blind) | medium | Real. Patched: OPERATING before FINANCIAL, UTILITIES before TELECOMS_AND_INTERNET added. |
| 2 | Per-category exclusion (MOVEMENTS keeps CASH_WITHDRAWALS_AND_DEPOSITS) untested (blind) | medium | Real gap. Patched in the transfers IT. |
| 3 | A rollup category missing from `category` drops silently (blind) | false | Rollups come only from `read_transaction`, whose `category_code` has an FK to `category`; codes are never removed (V4, taxonomy file). |
| 4 | `Line` accepts category without group, NPE later (blind) | low | Unreachable from the query (group joined via `category.group_code`, not null). Rejected. |
| 5 | Public constructors accept inconsistent totals (blind) | low | Only `of` builds them in main code. Rejected. |
| 6 | `of` order contract implicit (blind) | low | Javadoc states lines' order is kept; SQL order now pinned by #1. Rejected. |
| 7 | No 403/406/version IT on the new path (blind) | low | Global handling, covered by `TransactionsApiIT` (as 4.1 #15). Rejected. |
| 8 | Last second of `to` never shown included (blind) | low | Patched: 30 Nov 21:59:59Z counts. |
| 9 | No IT for awaiting-only currency (blind) | low | Patched: EUR block with `0.00` spend and empty `groups`. |
| 10 | `AggregateQueriesTest` weakened by `containsAnyOf` (blind) | low | Real. Patched: rollup check per class; spend queries checked separately, incl. no `read_transaction`. |
| 11 | Spend-rule prose repeated in docs (blind) | low | Documentation wording; 4.3 dedupe will revisit. Rejected. |
| 12 | Javadoc `@param` gaps (blind) | low | Cosmetic. Rejected. |
| 13 | Edge-case hunter | -- | Returned no findings. |

## Verification

**Commands:**
- `./mvnw -pl query-api -am verify` -- full run: 253 ITs, only failures the expected OpenAPI mismatch (doc then regenerated); after review patches, `SpendByCategoryApiIT` (20), `OpenApiDocumentIT`, `CashFlowApiIT`, `AggregateQueriesTest`, `SpendByCategoryTest` pass
- `scripts/sonar-check.sh` -- run by the pre-push hook

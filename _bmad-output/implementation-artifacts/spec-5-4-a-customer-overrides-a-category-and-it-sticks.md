---
title: 'Story 5.4: A customer overrides a category, and it sticks'
type: 'feature'
created: '2026-11-21'
status: 'done'
route: 'dispatch'
baseline_commit: '360d8a3c7705cd88b3aaa3ebc7c3c2f2abe652b2'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-5-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** A customer cannot correct the category the rules gave a transaction (FR19), so their spend totals keep a wrong category, and nothing yet guarantees a customer's choice survives later categorisations (FR20).

**Approach:** `PUT /transactions/{id}/category` with `{"categoryCode": "..."}` builds a `Transition.overridden` and hands it to `ApplyTransition`, the one writer: the row is locked, becomes `OVERRIDDEN` with the code and `overridden_at`, and the rollup change between before and after is written in the same database transaction. V8 adds only `overridden_at`. The response is the transaction as `GET /transactions/{id}` shows it.

## Boundaries & Constraints

**Always:**
- Story 5.4 of `epics.md` and the Epic 5 decisions are the acceptance source; AD-6, AD-7, AD-9, AD-10, AD-13 govern.
- Customer from the token claim only; another customer's row and an unknown id give the same `404 not-found`; a customer id in body or query is ignored.
- Any taxonomy code, `TRANSFERS` and `UNCATEGORISED` included; allowed on `PENDING`, `CATEGORISED` and `OVERRIDDEN`. The rule-set version is kept.
- `overriddenAt` is set exactly when the status is `OVERRIDDEN` (domain invariant); it changes only when the category changes. Time from the injected `Clock`.
- A categorised event, first or redelivered, any `rulesetVersion`, leaves an `OVERRIDDEN` row and its rollups unchanged (already in `Transition.categorised`; proven here).
- Order of checks: id (`400 bad-request`), body (`400 bad-request`: malformed JSON, no body, missing/blank/non-string `categoryCode`), taxonomy (`422 unknown-category`, a new `ProblemCode`), then ownership (`404`).

**Never:** No edit of V1–V7; no V6; no column other than `overridden_at` (no constraint, no index); no override history or removal; no change to the list/by-id item shape; no rollup write outside `ApplyTransition`; no category code or description in logs beyond what the listener already logs.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected |
|---|---|---|
| Override categorised | own `CATEGORISED` UTILITIES debit, `INSURANCE` | `200`, INSURANCE/OPERATING, `OVERRIDDEN`; list and by-id equal; spend moves UTILITIES→INSURANCE, cash flow same |
| Override pending | own `PENDING` debit, `UTILITIES` | `200` `OVERRIDDEN`; amount leaves `awaitingCategorisation` |
| To TRANSFERS | debit → `TRANSFERS` | in no spend total |
| Again, other code | `OVERRIDDEN` A → B | B replaces A |
| Same code again | `OVERRIDDEN` A → A | `200`, row and `overridden_at` unchanged, no rollup write |
| Unknown code | `NOPE`, `utilities` | `422 unknown-category`, row unchanged |
| Bad body | none, `{}`, `{"categoryCode":""}`, `{"categoryCode":1}`, `not json` | `400 bad-request` |
| Other / unknown id | B's id, random UUID | identical `404 not-found`, B's row unchanged |
| Body customer | `{"categoryCode":…,"customerId":B}` on own id | own row changed only |
| Categorised after override | any version, redelivered | row and rollups unchanged |
| Race | override ∥ categorised, either order, concurrent | ends `OVERRIDDEN` with the override's code; rollups reconcile |

</frozen-after-approval>

## Code Map

- `query-api/.../domain/ReadTransaction.java` -- add `Instant overriddenAt` (last component; non-null iff `OVERRIDDEN`); `overridden(code, at)`. 9 constructor call sites (main: `JdbcReadModelStore.row`, `pending`, `categorised`; tests: `ReadModelStoreIT`, `ApplyTransitionTest`, `ReadTransactionTest`).
- `query-api/.../application/Transition.java` -- `overridden(transactionId, customerId, categoryCode, at)`: absent or other customer's row → unchanged; same code already `OVERRIDDEN` → unchanged.
- `query-api/.../adapter/out/persistence/JdbcReadModelStore.java` -- `overridden_at` in `COLUMNS`, insert, update, bind, row.
- `query-api/.../adapter/out/persistence/TaxonomyQuery.java` -- small `hasCategory(code)`.
- `query-api/.../adapter/in/rest/TransactionController.java` -- add PUT beside GET; reuse `parseId`, `TransactionByIdQuery` for the response/404; inject `ApplyTransition`, `TaxonomyQuery`, `Clock`.
- `query-api/.../adapter/in/rest/ProblemCode.java`, `ApiExceptionHandler.java` -- `UNKNOWN_CATEGORY` (422) + exception.
- `query-api/.../adapter/in/rest/CategoryOverrideRequest.java` -- request schema for the description; `422`/`415` declared on the override operation only (`OpenApiConfig` unchanged).
- `V8__transaction_overridden_at.sql` -- `alter table read_transaction add column overridden_at timestamptz`.
- Tests: `TransactionByIdApiIT` (style), `SpendByCategoryApiIT` (deferred override case), `RollupReconciliationIT` (`eventsOf` gains overrides; race test), `HandComputedAggregatesApiIT` + `hand-computed/` (deferred OVERRIDDEN rows), `ReadModelMigrationIT` (column + migration list), `ApplyTransitionTest`, `ReadTransactionTest`, `ProblemTypesDocTest` (doc rows), `OpenApiDocumentIT`.

## Tasks & Acceptance

**Execution:**
- [x] `V8__transaction_overridden_at.sql` -- the column only
- [x] domain `ReadTransaction.overriddenAt`/`overridden`, unit tests
- [x] `Transition.overridden`, `ApplyTransitionTest` cases (same-code no-op, other customer, absent, categorised after override)
- [x] persistence `overridden_at`; `TaxonomyQuery.hasCategory`
- [x] `TransactionController` PUT, `ProblemCode.UNKNOWN_CATEGORY`, handler, OpenAPI
- [x] `CategoryOverrideApiIT` -- the matrix over HTTP incl. aggregates, conformance to the committed description
- [x] `RollupReconciliationIT` -- overrides in generated sequences; race in both orders and concurrently ends `OVERRIDDEN`
- [x] `SpendByCategoryApiIT` override case; hand-computed rows T13 (UTILITIES→TRANSFERS) and T14 (PENDING→UTILITIES), expected files and `workings.txt` by hand
- [x] `docs/openapi/query-api.json`, `docs/problem-types.md`, README override section, `deferred-work.md`, `sprint-status.yaml`

**Acceptance Criteria:**
- Given V8, when it runs, then `read_transaction` gains only `overridden_at timestamptz null` and nothing else changes.
- Given any generated sequence of ingested, categorised and override transitions with redeliveries, applied in order or concurrently, then every rollup equals its read-model sum and every overridden transaction keeps the last override's code.
- Given `./mvnw -pl query-api -am verify`, then all tests pass; `scripts/sonar-check.sh` 0 issues.

## Implementation Notes

- Implemented directly by the build agent (itself a delegated subagent, holding the investigation); checkpoint 1 and step-05 approval delegated by the caller.
- `ReadTransaction` gained `overriddenAt` (last component) and `overridden(code, at)`; the invariant "set exactly when `OVERRIDDEN`" is in its constructor. `Transition.overridden(id, customer, code, at)` truncates to microseconds; absent row, another customer's row, or the same code already overridden → unchanged. The rule-set version is kept.
- `TransactionController` gained `PUT /transactions/{id}/category` (operation `overrideCategory`): body read as `JsonNode` so a non-string code is `400`, not coerced; `TaxonomyQuery.hasCategory` → `422 unknown-category` (new `ProblemCode.UNKNOWN_CATEGORY`, `UnknownCategoryException`); then `ApplyTransition`, then the by-id query answers `200`/`404`. One INFO log line: ids, code, outcome.
- V8 adds `overridden_at timestamptz` only; `ReadModelMigrationIT` pins column, migration list and the constraint list.
- `TransactionFiltersApiIT` seeds its raw-SQL `OVERRIDDEN` row with `overridden_at` (the mapper now refuses one without).
- Hand-computed set: `override` column; T13 (UTILITIES→TRANSFERS) and T14 (pending→UTILITIES), each followed by a rule set 2 categorisation; expected files and `workings.txt` reworked by hand.
- Verified: `./mvnw -pl query-api -am verify` (unit 344, IT 307), e2e suite 27/27 on a `story54-e2e` stack with shifted ports, README curl tried on that stack (200 `OVERRIDDEN`, `422` for `NOPE`).

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Evidence / route |
|---|---|---|---|---|
| 1 | blind | OpenAPI JSON and spec left out of the diff | false | Excluded on purpose (generated; `OpenApiDocumentIT` JSON-equals it); spec is the edge layer's claims file. Reject |
| 2 | blind | Response read outside the write's transaction; concurrent overrides of one row may answer with the other's code | low | Real only for one customer racing themselves; final state consistent. Reject |
| 3 | blind+edge | Code removed from taxonomy between check and write → FK 500 | false | Taxonomy codes are never removed (AD-8, `category-taxonomy.json`); `R taxonomy` only upserts. Reject |
| 4 | blind | 422 shadows 404 for a foreign id with a bad code; order undocumented | low | Real, no leak; direct doc correction. Patch: README states body is checked first |
| 5 | blind | `overriddenAt` not exposed by the API | false | Frozen boundary: item shape unchanged. README now says it is not shown. Reject |
| 6 | blind | Override to the rules' own code pins it; untested, undocumented | low | Real. Patch: `ApplyTransitionTest.choosingTheCategoryTheRulesGave…` + README sentence |
| 7 | blind | Concurrent overrides with different codes untested | low | Same locked path as tested races; last writer wins. Reject |
| 8 | blind | Re-override with same code keeps the first time, unstated | low | Patch: README "when that code was chosen" |
| 9 | blind | No operation-level 400 for body cases | low | Global 400 text names `bad-request`; same as 5.1. Reject |
| 10 | blind | No `maxLength`/pattern on `categoryCode` | low | Tomcat bounds the body; one indexed `exists`. Reject |
| 11 | blind | No log of overrides | low | Patch: INFO line with ids, code, outcome |
| 12 | blind | Any customer token may write; no e2e override | low | Intended (AD-10, no scopes); e2e gap already deferred. Reject |
| 13 | blind | Hand-computed harness depends on row order; race test asserts all rows | false | Order is the file's documented contract; table truncated per test. Reject (race test now also counts rows) |
| 14 | blind | No filter test on a use-case-overridden row | low | Filters read the same columns as seeded `OVERRIDDEN` rows. Reject |
| 15 | blind | DB check constraint deferred | low | Frozen: V8 adds the column only. Already deferred |
| 16 | edge | Pre-existing `OVERRIDDEN` rows get null `overridden_at` | false | No writer could produce `OVERRIDDEN` before 5.4 (`Transition.categorised` refuses it, ingested is `PENDING`). Reject |
| 17 | edge | Generated sequences never assert the final override code (spec AC) | medium | Real gap against the spec AC. Patch: sequential test tracks the last override sent while the row existed and asserts it per id |
| 18 | edge | Shuffled overrides before ingest are no-ops, weaker coverage | low | Patch folded into 17: asserts some overrides found their row |
| 19 | verification-gap | None | — | — |

## Design Notes

Ownership lives in the transition (a row of another customer is left as it was), so the write is one locked read; the controller then reads the row back with the customer-scoped by-id query, which answers the 404 for an unknown or foreign id and the 200 body otherwise. Rows are never deleted and their customer never changes, so the read-back cannot disagree with the transition's ownership check.

## Verification

**Commands:**
- `./mvnw -pl query-api -am verify` -- expected: BUILD SUCCESS
- `scripts/sonar-check.sh` -- expected: 0 issues

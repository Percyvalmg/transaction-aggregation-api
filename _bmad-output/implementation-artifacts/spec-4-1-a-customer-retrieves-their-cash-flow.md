---
title: 'Story 4.1: A customer retrieves their cash flow'
type: 'feature'
created: '2026-11-20'
status: 'done'
route: 'dispatch'
baseline_commit: 'f4fa8d25fcd62575b01ee91949ad2ca35bb74921'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-4-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** No aggregate exists. A customer cannot see inflow, outflow and net per period, and Stories 4.2/4.3/5.4 need daily rollups that always agree with the read model.

**Approach:** V5 creates `daily_rollup` and backfills it from `read_transaction`. `ApplyTransition` (the one writer) computes a rollup change from the row before/after and writes it in the same database transaction. `GET /aggregates/cash-flow` reads rollups only, buckets days into dense, range-clipped periods per currency.

## Boundaries & Constraints

**Always:**
- Story 4.1 of `epics.md` and the Epic 4 common decisions are the acceptance source; AD-9, AD-10, AD-13 govern.
- Rollup key `(customer_id, business_date, currency, source, direction, category_code)`; `PENDING` rows go under marker `(pending)` (not a taxonomy code format). Amount `numeric(19,4)`, check `>= 0`; a key whose amount reaches zero is deleted, so rollup rows exist exactly for keys with transactions.
- Rollup change = contribution(after) − contribution(before), computed in `domain`, no date computed (uses stored `business_date`). Applied only after a successful insert/update; `UNCHANGED` writes no rollup. Keys written in sorted order (no deadlock).
- Decisions: `from`, `to`, `granularity` all required; `granularity` is `day|week|month` (lower case); range length is the inclusive day count, max 366 (2026-01-01..2027-01-01 accepted, ..2027-01-02 refused). Errors are the existing `invalid-parameter` problem (no new problem code). Response `{from, to, granularity, currencies:[{currency, inflow, outflow, net, periods:[{start, end, inflow, outflow, net}]}]}`, currencies by code; only currencies with a transaction in range; amounts decimal strings, at least two decimals; net may be negative.
- Aggregate query class reads `daily_rollup` only, filtered by the token's customer.

**Never:** No edit of V1–V4. No migration number other than V5. No new table besides `daily_rollup`. No spend endpoints, override, `source` filter (4.2/4.3/5.4). No edit of `sprint-status.yaml`, `docs/problem-types.md`, e2e. No push or PR.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected |
|---|---|---|
| Ingest pending | no row; ingested DEBIT 10 | rollup `(pending)` DEBIT +10 |
| Categorise | PENDING → CATEGORISED UTILITIES | `(pending)` −10 (row deleted), UTILITIES +10 |
| Recategorise | UTILITIES v1 → INSURANCE v2 | UTILITIES −10, INSURANCE +10 |
| Same code, new version | UTILITIES v1 → UTILITIES v2 | row updated, no rollup change |
| Redelivery / lower version | any | UNCHANGED, no rollup write |
| Empty period | day with no rows | period with `0.00` |
| Week cut | from Wed to Tue+13 | [Wed–Sun], [Mon–Sun], [Mon–Tue] |
| Bad params | missing/malformed date, from>to, 367 days, `granularity=year` | 400 `invalid-parameter` |

</frozen-after-approval>

## Code Map

- `query-api/.../application/ApplyTransition.java` -- add `DailyRollupStore` dependency; after insert/update call `rollups.add(RollupChange.between(before, after))`.
- `query-api/.../application/DailyRollupStore.java` (new port) -- `add(RollupChange)`; only `ApplyTransition` calls it (extend `ArchitectureRules.onlyApplicationWritesTheReadModel` + fixture).
- `query-api/.../domain/` new: `RollupKey`, `RollupChange` (sorted signed deltas, zeros dropped), `Granularity`, `DateRange` (validation, `periods`), `Period`, `DailyTotal`, `CashFlow` (bucketing, totals, net).
- `query-api/.../adapter/out/persistence/JdbcDailyRollupStore.java` -- positive delta: upsert; negative: update returning amount, missing row → `IllegalStateException`, zero → delete. (A negative insert would trip the check even on conflict.)
- `query-api/.../adapter/out/persistence/CashFlowQuery.java` -- daily sums by currency/date/direction from `daily_rollup`.
- `query-api/.../adapter/in/rest/AggregatesController.java`, `CashFlowView` -- params, 400s via `InvalidParameterException`, view. Reuse `TransactionView.amount` formatting through a shared `DecimalStrings`.
- `query-api/.../config/ReadModelConfig.java` -- pass the rollup store to `ApplyTransition`.
- `V5__daily_rollup.sql` -- table, PK, checks, `lock table read_transaction in share mode`, backfill with `coalesce(category_code, '(pending)')`. Each literal < 3 times (plsql:S1192).
- Tests: `ApplyTransitionTest` (rollup calls), domain unit tests, `AggregateQueriesTest` (source reads `daily_rollup`, never `read_transaction`), `RollupReconciliationIT` (generated sequences, redeliveries, either order, also parallel), `DailyRollupMigrationIT` (backfill from V4 data), `ReadModelMigrationIT` (table and migration lists), `CashFlowApiIT`; `ApiContext.bean()`.
- `docs/openapi/query-api.json` -- regenerate; README new "Aggregates" section.

## Tasks & Acceptance

**Execution:**
- [x] `V5__daily_rollup.sql` -- table, backfill
- [x] domain rollup + period classes, unit tests
- [x] port, `ApplyTransition`, `JdbcDailyRollupStore`, config, arch rule
- [x] `CashFlowQuery`, controller, views
- [x] ITs: reconciliation, migration, API
- [x] OpenAPI regenerate, README section

**Acceptance Criteria:**
- Given any generated sequence of ingested/categorised events with redeliveries in any order (also applied concurrently), when applied, then every `daily_rollup` row equals the sum over `read_transaction` for its key and no key is missing.
- Given read_transaction rows before V5, when V5 runs, then rollups equal their sums and no other table is created.
- Given a valid token, when `GET /aggregates/cash-flow`, then each currency block has dense periods with inflow, outflow, net, counting every transaction including PENDING and TRANSFERS; another customer's rows never appear.

## Implementation Notes

- Implemented directly by the build agent (itself a delegated subagent), as in Stories 3.1 to 3.4; checkpoint 1 and step-05 approval taken as delegated by the caller. `sprint-status.yaml` not edited: `4-1-a-customer-retrieves-their-cash-flow` should move to `review`.
- Names as built: domain `RollupKey` (marker `RollupKey.PENDING`), `RollupChange.between(before, after)`, `DateRange` (`MAX_DAYS`, `periods`), `Granularity`, `Period`, `DailyTotal`, `CashFlow` (`Flow`, `PeriodFlow`); port `DailyRollupStore.add`; `JdbcDailyRollupStore`; `CashFlowQuery.dailyTotals`; REST `AggregatesController` (`GET /aggregates/cash-flow`, operation `getCashFlow`), `AggregateParameters` (shared `from`/`to`/`granularity` parsing for 4.2/4.3), `CashFlowView`/`CurrencyCashFlowView`/`PeriodCashFlowView`, `DecimalStrings` (moved out of `TransactionView.amount`).
- `ApplyTransition` writes the rollup change only after a successful insert or update and only when it is non-empty; a new rule-set version with the same category updates the row and writes no rollup.
- The write-rule ArchUnit test now also forbids `DailyRollupStore.add` outside `application` (fixture `ListenerWritesRollups`).
- Tests: `ApplyTransitionTest` (rollups via in-memory store that refuses negatives; `seed` helper keeps seeded rows in the rollups), `DateRangeTest`, `RollupChangeTest`, `CashFlowTest`, `AggregateQueriesTest`; ITs `RollupReconciliationIT` (10 seeds sequential + 200 transactions on 8 threads; mutation check: skipping the zero delete fails all 11), `DailyRollupMigrationIT` (Flyway to V4, rows, then V5), `CashFlowApiIT`, `ReadModelMigrationIT` lists updated. Test helpers: `QueryDatabase.startWithoutWebOrKafka`, `ApiContext.bean`, `ReadTransactions`.
- `docs/openapi/query-api.json` regenerated; README gains an "Aggregates" section.

## Spec Change Log

## Review Triage Log

| # | Finding (layer) | Verdict | Evidence / route |
|---|---|---|---|
| 1 | Extreme ISO years (`+999999999-12-31`, `-5000-01-01`) give 500 (edge) | medium | Real: ISO parse accepts them; PostgreSQL date range / `LocalDate.MAX.plusDays` fail. Patched: years outside 1..9999 are `invalid-parameter`; IT cases added. |
| 2 | `DateRange.periods` past `LocalDate.MAX` (edge) | low | Same root as 1; unreachable after the year bound. |
| 3 | Rolling upgrade: an old instance writes `read_transaction` after V5 commits, rollups drift, later loss fails forever (edge, blind) | medium | Real for a rolling deploy; single instance, stop-then-start today (as 6.2's V5). Deferred. |
| 4 | `seed` clears changes mid-test, hiding earlier writes (blind) | low | Real. Patched: assert empty before the seed. |
| 5 | Cash-flow schemas lack `required` (blind) | medium | Real: `OpenApiConfig.RESPONSE_SCHEMAS` sets it for listed views only. Patched: three views added; doc regenerated. |
| 6 | `docs/problem-types.md` `invalid-parameter` row lists only `limit`/`cursor` (blind) | low | Real; that doc is Story 6.3's in this parallel run. Deferred. |
| 7 | Reversed/too-long range blames `to` (blind) | false | The problem body is fixed per code and names no parameter; the exception message is never shown. |
| 8 | `daily_rollup` lacks enum/regex checks (blind) | low | Only writer is the validated domain path; adds literals and complexity. Rejected. |
| 9 | Loss on a missing rollup / rollback untested (blind, verification-gap) | medium | Real gap. Patched: `RollupReconciliationIT` deletes the rollup, applies a categorisation, asserts `IllegalStateException` and the row still `PENDING`. |
| 10 | `AggregateQueriesTest` relative path, text match (blind, gap-other) | low | Surefire runs from the module dir as `ComposeFile` relies on; text check is the direct form of the AC. Rejected. |
| 11 | `CashFlow.indexOf` linear scan (blind) | low | ≤366×~732 comparisons in memory; negligible. Rejected. |
| 12 | `DecimalStrings` lacks a unit test (blind) | low | Patched: `DecimalStringsTest` (negative, zero, exponent, max). |
| 13 | README overstates; zone change does not re-date rows (blind) | low | Patched wording. |
| 14 | `(pending)` literal in three places (blind) | low | Migration is immutable once applied; tie-in test adds little. Rejected. |
| 15 | No 403/406/version IT for the new path (blind) | low | Global security and version handling, covered by `TransactionsApiIT`. Rejected. |
| 16 | Cosmetics: long line, granularity example, double blank line (blind) | low | Blank line patched; rest rejected. |
| 18 | Rollup sum of numeric(19,4) amounts overflows numeric(19,4); the listener retries forever (verification run: `ProjectionIT` sends `999999999999999.9999` plus others for one key) | high | Real. Patched: `daily_rollup.amount` is `numeric(38,4)`; `RollupReconciliationIT` sums three maximum amounts. |
| 17 | Migration fixture never differs UTC vs business date (verification-gap) | medium | Real. Patched: one row at 23:30Z on the 16th with business date 17th. |

## Verification

**Commands:**
- `./mvnw -pl query-api -am verify` -- BUILD SUCCESS (contracts 31, query-api unit 244, IT 165)
- `scripts/sonar-check.sh` -- 0 issues, 0 hotspots on 43 changed files; new-code duplication 1.4%

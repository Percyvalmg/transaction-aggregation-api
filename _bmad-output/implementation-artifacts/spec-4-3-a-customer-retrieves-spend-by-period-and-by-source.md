---
title: 'Story 4.3: A customer retrieves spend by period and by source'
type: 'feature'
created: '2026-11-21'
status: 'done'
route: 'dispatch'
baseline_commit: 'd32a1684baf75cc8d20f43463a2f53bebfb3199a'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-4-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** A customer cannot see how much they spend over time or through which channel, and the figures must agree with 4.2's `totalSpend` and `awaitingCategorisation`.

**Approach:** `GET /aggregates/spend/by-period` and `GET /aggregates/spend/by-source` read one daily spend query over `daily_rollup` (joined to `category` for `excluded_from_spend`). The spend rule lives once, in that query; the domain buckets the daily rows into 4.1's dense, range-cut periods or per source.

## Boundaries & Constraints

**Always:**
- Story 4.3 of `epics.md` and the Epic 4 common decisions are the acceptance source; spend rules are Story 4.2's.
- Spend = `DEBIT` rollups whose category is neither `(pending)` nor `excluded_from_spend` (`TRANSFERS`); awaiting = `DEBIT` rollups under `(pending)`. `UNCATEGORISED` is spend. Credits never count.
- Reuse 4.1: `AggregateParameters` (range, granularity, `invalid-parameter` 400), `DateRange.periods`, `Period`, `DecimalStrings`. Period bucketing shared with `CashFlow`, not copied.
- A currency block exists when the range holds spend or pending debits in it. By-period lists every period (zeros); by-source lists only sources with spend or awaiting, in enum order (`CARD, EFT, CASH_VOUCHER, POS`).
- Responses: by-period `{from, to, granularity, currencies:[{currency, totalSpend, awaitingCategorisation, periods:[{start, end, spend, awaitingCategorisation}]}]}`; by-source `{from, to, currencies:[{currency, totalSpend, awaitingCategorisation, sources:[{source, spend, awaitingCategorisation}]}]}`.
- Query classes read `daily_rollup` only (plus the taxonomy `category` table), never `read_transaction`.

**Never:** No migration. No edit of V1–V7, `sprint-status.yaml`, Story 4.2's by-category endpoint. No new problem type. No `source` filter.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected |
|---|---|---|
| Spend rule | debits UTILITIES 10, UNCATEGORISED 5, TRANSFERS 7, pending 3; credit 100 | totalSpend 15.00, awaiting 3.00 |
| Pending then categorised | pending 4 → GROCERIES | awaiting −4, spend +4 |
| Empty period | day with no debits | period at `0.00`/`0.00` |
| Week across year end | 2026-12-28..2027-01-10, week | [12-28..01-03], [01-04..01-10] |
| Only credits / transfers in a currency | — | no block |
| Bad params | as 4.1, plus `granularity=year` (by-period) | 400 `invalid-parameter` |

</frozen-after-approval>

## Code Map

- `query-api/.../adapter/out/persistence/SpendQuery.java` (new) -- the spend rule (`SPENDING_DEBITS` from/join/where, `SPEND`/`AWAITING` sums, pending marker bound from `RollupKey.PENDING`); `dailySpend(customer, range)` → `List<DailySpend>` per currency, date, source. 4.2 reuses the rule constants.
- `query-api/.../domain/` new: `DailySpend`, `Spend` (spend + awaiting, `plus`, `ZERO`), `SpendByPeriod.of(range, granularity, daily)`, `SpendBySource.of(daily)`; `PeriodSums` (per-currency bucketing into periods) extracted from `CashFlow.of`.
- `query-api/.../adapter/in/rest/SpendController.java` -- both endpoints; views `SpendByPeriodView`, `CurrencySpendByPeriodView`, `PeriodSpendView`, `SpendBySourceView`, `CurrencySpendBySourceView`, `SourceSpendView`.
- `config/OpenApiConfig.RESPONSE_SCHEMAS` -- add the six views.
- Tests: domain unit tests, `AggregateQueriesTest` lists `SpendQuery`, `SpendApiIT` (rules, dense periods, week/month cuts, year-end week, sources, agreement of totals, tenancy, 400s, OpenAPI conformance).
- Docs: `docs/openapi/query-api.json` regenerate, README Aggregates section, `deferred-work.md` Story 4.3 section.

## Tasks & Acceptance

**Execution:**
- [x] domain classes + `PeriodSums` refactor of `CashFlow`, unit tests
- [x] `SpendQuery`, `SpendController`, views, OpenAPI schemas
- [x] `SpendApiIT`, `AggregateQueriesTest`
- [x] OpenAPI regenerate, README, deferred-work

**Acceptance Criteria:**
- Given debits of every kind in two currencies, when both endpoints are called for the same range, then per currency the sum of period spend, the sum of source spend and `totalSpend` are equal, and so are the awaiting figures.
- Given a pending debit later categorised, when read before and after, then its amount moves from awaiting to spend (unless `TRANSFERS`, where it leaves both).

## Implementation Notes

- Implemented directly by the build agent (itself a delegated subagent); checkpoint 1 and step-05 approval taken as delegated by the caller. `sprint-status.yaml` not edited.
- Spend rule, once: `SpendQuery.SPENDING_DEBITS` (from `daily_rollup r` left join `category c`, customer, range, `direction = :debit`, `c.excluded_from_spend is not true`), `SpendQuery.SPEND` / `SpendQuery.AWAITING` (filtered sums on `:pending`), `SpendQuery.bindRule(statement, customer, range)`. The pending marker joins to no category, so the one predicate keeps both spend and awaiting rows. `read_transaction.category_code` references `category`, so every rollup code is in the taxonomy.
- One query (`SpendQuery.dailySpend`, per currency, date, source) serves both endpoints, so they cannot disagree.
- `PeriodSums` (with `Daily`, implemented by `DailyTotal` and `DailySpend`) now does the dense period bucketing for `CashFlow` and `SpendByPeriod`.
- REST: `SpendController` (`getSpendByPeriod`, `getSpendBySource`), separate from `AggregatesController` so Story 4.2's edits do not collide; parameter descriptions shared as `AggregateParameters.*_DESCRIPTION`.
- No migration.

## Spec Change Log

## Review Triage Log

| # | Finding (layer) | Verdict | Evidence / route |
|---|---|---|---|
| 1 | OpenAPI doc missing from the diff (blind) | false | Left out of the review diff on purpose; committed, checked by `OpenApiDocumentIT`. |
| 2 | problem-types says by-source refuses an unknown granularity (blind) | low | Real. Patched wording. |
| 3 | Unknown category codes count as spend (blind) | false | `read_transaction.category_code` has an FK to `category`; rollups come only from read-model rows. |
| 4 | `SpendBySource.of` does not check the range (blind) | low | The query filters the range; rejected (adds a parameter for an unreachable case). |
| 5 | By-source fetches per-day rows (blind) | low | At most 366 × 4 rows per currency; sharing one query is what keeps the endpoints in agreement. Rejected. |
| 6 | Transfers-only currency untested (blind) | low | Patched: GBP transfer-only debit in `SpendApiIT`, no block. |
| 7 | Matrix year-end row not run as written (blind) | low | Patched: `SpendByPeriodTest.aRangeOfWholeWeeksAcrossTheYearEndHasTwoPeriods`. |
| 8 | Spec bookkeeping (blind) | low | Done here. |
| 9 | Agreement with 4.2 deferred (blind) | medium | Real; 4.2 is a parallel branch. Deferred (already in `deferred-work.md`). |
| 10 | Missing-parameter cases lopsided (blind) | low | Patched: more 400 cases. |
| 11 | Conformance test sends granularity to by-source (blind) | low | Patched. |
| 12 | Inner records unguarded (blind) | low | Built only from guarded values; rejected. |
| 13 | Out-of-range message changed, no `PeriodSums` test (blind) | low | Message is never shown; behaviour covered by `CashFlowTest`/`SpendByPeriodTest`. Rejected. |
| 14 | Duplicated literals (allowable values, zone) (blind) | low | Same pattern as 4.1's views; rejected. |
| 15 | README hides no-block difference from cash flow (blind) | low | Patched sentence. |
| 16 | `Source.valueOf` on unchecked `daily_rollup.source` (edge) | low | Only writer is `ApplyTransition` from the enum (4.1 row 8); rejected. |

## Verification

**Commands:**
- `./mvnw -pl query-api -am verify` -- BUILD SUCCESS (contracts 31, query-api unit 319, IT 253 incl. `SpendApiIT` 21)
- `scripts/sonar-check.sh` -- run by the pre-push hook

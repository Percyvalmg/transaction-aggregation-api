---
title: 'Story 4.3: A customer retrieves spend by period and by source'
type: 'feature'
created: '2026-11-21'
status: 'in-review'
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
- [ ] domain classes + `PeriodSums` refactor of `CashFlow`, unit tests
- [ ] `SpendQuery`, `SpendController`, views, OpenAPI schemas
- [ ] `SpendApiIT`, `AggregateQueriesTest`
- [ ] OpenAPI regenerate, README, deferred-work

**Acceptance Criteria:**
- Given debits of every kind in two currencies, when both endpoints are called for the same range, then per currency the sum of period spend, the sum of source spend and `totalSpend` are equal, and so are the awaiting figures.
- Given a pending debit later categorised, when read before and after, then its amount moves from awaiting to spend (unless `TRANSFERS`, where it leaves both).

## Implementation Notes

## Spec Change Log

## Review Triage Log

## Verification

**Commands:**
- `./mvnw -pl query-api -am verify` -- BUILD SUCCESS
- `scripts/sonar-check.sh` -- 0 issues

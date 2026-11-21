---
title: 'Story 4.4: Aggregates match hand-computed totals'
type: 'feature'
created: '2026-11-21'
status: 'done'
route: 'dispatch'
baseline_commit: 'a18b6c411dfc095bafdfa9e895872cb9a50f37fc'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-4-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** The four aggregate endpoints are tested piecewise against small inline figures; nothing checks a realistic data set against totals worked out independently of the code, nor checks on the running stack that the aggregates agree with the transaction list.

**Approach:** One API test seeds a fixed data set (test resource) for one customer through the transition use case and compares every figure of all four endpoints with hand-written expected responses (test resources) to four decimal places, including a late arrival. One e2e test on the compose stack reconciles the aggregates of a demo customer with its listed transactions per currency. The OpenAPI description and README aggregates section are completed per the ACs.

## Boundaries & Constraints

**Always:**
- Story 4.4 of `epics.md` is the acceptance source; spend rules as in 4.2/4.3 (`SpendQuery`).
- Expected totals are written by hand in `query-api/src/test/resources/hand-computed/`, never produced by the code under test. Amounts compared with `BigDecimal` at scale 4.
- Data set: debits and credits, all four sources, ZAR and USD, `TRANSFERS` (debit and credit), `PENDING` debits and a pending credit, `UNCATEGORISED`, a transaction at 01:00 Johannesburg (23:00 UTC the day before), one at 23:59:59 Johannesburg, a range crossing a week and a month boundary, amounts with four decimals, and one late arrival for an already-read day.
- Reuse existing helpers (`ApiContext`, `QueryDatabase`, `TestTokens`, `ReadTransactions`; e2e `Stack`, `Keycloak`, `Await`, `WalkthroughIT.allTransactions`) rather than copying them.
- E2E runs under `-Pe2e` against a stack started with `compose.e2e.yaml`, as CI does; it must tolerate categorisation still moving (retry until two list reads around the aggregate reads agree).

**Never:** No migration, no production behaviour change beyond OpenAPI description text. No edit of V1–V7. Never `docker compose down` on a stack this work did not start.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected |
|---|---|---|
| 01:00 Johannesburg | ZAR debit 88.8800 at 2026-10-31T23:00Z | counted on 2026-11-01 in cash flow and spend by day |
| Late arrival | 10-30 read (out 1449.9900), then ZAR debit 10.0101 at 2026-10-30T20:30Z | 10-30 out 1460.0001 on next read |
| Transfers | ZAR debit 500 TRANSFERS, ZAR credit 1000 TRANSFERS, USD debit 30 TRANSFERS | in cash flow; in no spend figure |
| Pending | ZAR debit 42.42, USD debit 7.6544, ZAR credit 60 | debits are `awaitingCategorisation`; the credit is only cash flow |
| E2E identity | demo customer, same range | per currency: inflow = Σ listed credits, outflow = Σ listed debits, totalSpend + Σ listed TRANSFERS debits + awaiting = Σ listed debits |

</frozen-after-approval>

## Code Map

- `query-api/src/test/java/.../query/SpendApiIT.java`, `CashFlowApiIT.java` -- pattern: `QueryDatabase.fresh()`, `TestTokens.start()`, `ApiContext.start`, `ApplyTransition` bean, `Transition.ingested`/`categorised`. Do not change.
- `query-api/src/test/java/.../query/ReadTransactions.java` -- `pending(customer, source, currency, direction, amount, at)`; reuse.
- `query-api/src/test/java/.../query/OpenApiDocumentIT.java` -- add an aggregates assertion beside `listsEveryFilterWithItsAllowedValues`.
- `query-api/src/main/java/.../query/config/OpenApiConfig.java:62` -- info description names only transactions and taxonomy; add aggregates.
- Response shapes: cash flow `{from,to,granularity,currencies:[{currency,inflow,outflow,net,periods:[{start,end,inflow,outflow,net}]}]}`; by-category `{from,to,currencies:[{currency,totalSpend,awaitingCategorisation,groups:[{code,name,total,categories:[{code,name,total}]}]}]}`; by-period/by-source as spec 4.3. Currencies alphabetical.
- Taxonomy: `contracts/src/main/resources/taxonomy/category-taxonomy.json` (display order, names).
- `e2e-tests/src/test/java/.../e2e/` -- `Stack.queryApi()` (port from `QUERY_API_PORT`), `Keycloak.userToken`, `Await.until`, `WalkthroughIT.allTransactions` (no filter; add a ranged variant beside it).
- `GET /transactions` takes `from`/`to` business-date filters.

## Tasks & Acceptance

**Execution:**
- [x] `query-api/src/test/resources/hand-computed/` -- `transactions.csv` (data set), `workings.txt` (hand arithmetic), expected JSON per endpoint/granularity plus `before-late/` -- the hand-computed oracle.
- [x] `query-api/src/test/java/.../query/HandComputedAggregatesApiIT.java` -- seed, compare each endpoint to its expected file at scale 4, late arrival, plus an assertion that the data set covers every AC item.
- [x] `OpenApiConfig` + `OpenApiDocumentIT` + `docs/openapi/query-api.json` -- info description names aggregates; test the four paths, their parameters and the awaiting/transfers statements.
- [x] `e2e-tests/.../AggregatesMatchTransactionsIT.java` -- reconcile list and aggregates for the demo customers.
- [x] README aggregates section, `deferred-work.md` (Story 4.4 section, close resolved 4.x items), `sprint-status.yaml`.

**Acceptance Criteria:**
- Given the data set, when the API test calls each endpoint, then every figure equals the hand-computed one to four decimal places, before and after the late arrival.
- Given the compose stack, when the e2e test runs, then the E2E identity row holds per currency for each demo customer.

## Implementation Notes

- Implemented directly by the build agent (itself a delegated subagent); checkpoint 1 and step-05 approval taken as delegated by the caller.
- Expected totals were added up by hand (`hand-computed/workings.txt`) before the test first ran; it passed first time, so the hand check found no bug. A mutation check (one expected amount off by 0.0001) fails with the JSON path of the figure.
- `HandComputedAggregatesApiIT` compares whole responses: same property sets, same array order, decimal strings at four places (expected exactly four, actual rounded HALF_UP), everything else equal. Cash flow and spend by period at day, week and month; by category and by source once. Before the late arrival, cash flow and spend by period for 2026-10-30 alone.
- `AggregatesMatchTransactionsIT` (e2e) takes a range from the listed transactions' business dates (clipped to 366 days), lists with `from`/`to`, reads all four aggregates, lists again; it counts only when both lists agree on id, status and category, and `Await.until` retries for up to 3 minutes. `WalkthroughIT.allTransactions(token, filters)` added beside the unfiltered one.
- OpenAPI: only `info.description` changed (names aggregates, transfers excluded from spend, awaiting reported separately); `OpenApiDocumentIT.documentsTheFourAggregateEndpointsWithTheirParametersAndSpendRules` added.
- The e2e suite ran on its own compose project (`COMPOSE_PROJECT_NAME=story44-e2e`, host ports 18080–18180, `COMPOSE_FILE=compose.yaml:compose.e2e.yaml`), so `CategoriserOutageE2EIT`'s `docker compose stop/start` also hit only that project.
- No migration.

## Spec Change Log

## Review Triage Log

| # | Finding (layer) | Verdict | Evidence / route |
|---|---|---|---|
| 1 | No rows outside the range (blind) | low | Real. Patched: X01 (10-29 23:59:59 local) and X02 (11-03 00:00 local) in the CSV, in no expected figure; self-check asserts both. |
| 2 | 4dp rounding hides precision bugs (blind) | false | Amounts are `numeric(19,4)`; the API cannot return more than four places. The AC asks for four places. |
| 3 | One customer only (blind) | low | Tenancy is covered by `CashFlowApiIT`/`SpendApiIT`/`SpendByCategoryApiIT`; rejected. |
| 4 | Business zone not pinned (blind) | false | Business dates are computed by `ReadTransactions.pending` with `JOHANNESBURG` explicitly and stored; aggregate reads never convert a zone. |
| 5 | Self-check misses pending credit, transfer credit (blind) | low | Patched: both asserted. |
| 6 | Late arrival read through two endpoints only (blind, edge) | low | AC is about a day's totals (daily cash flow and spend); by-category/by-source read the same rollups and are compared after it. Rejected. |
| 7 | E2E spend currencies unchecked (blind) | low | Patched: each spend endpoint's currencies are a subset of the listed ones. |
| 8 | E2E no internal sums (blind) | low | Internal sums covered by `SpendApiIT`/`SpendByCategoryApiIT`; rejected. |
| 9 | E2E range assumes the offset (blind) | false | `TransactionView` formats `transactedAt` at the business-zone offset (documented on the field). |
| 10 | E2E `Await` fails at once on stale aggregate (blind) | false | `Await.until` catches `AssertionError` and retries until the deadline. |
| 11 | OpenAPI info description untested (blind) | false | `committedDescriptionIsTheGeneratedOne` pins the whole document. |
| 12 | CSV parsing fragile (blind, edge) | low | Patched: exactly nine columns or a message naming the line. |
| 13 | `epic-4: done` with 4.x items open (blind) | false | Open items are Story 5.4's; caller asked for `epic-4: done`. |
| 14 | Another excluded-from-spend category (edge) | low | Taxonomy has only `TRANSFERS`; epic context names it as the only one. Rejected. |
| 15 | Empty expected array passes a JSON null (edge) | low | Patched: actual must be an array. |
| — | verification-gap layer | — | No gaps. |

## Verification

**Commands:**
- `./mvnw -pl query-api -am verify` -- BUILD SUCCESS (contracts 31, query-api unit 326, IT 278)
- own compose project + `./mvnw -Pe2e -pl e2e-tests -am verify -DskipUnitTests=true` -- BUILD SUCCESS (27 incl. `AggregatesMatchTransactionsIT` 3)
- After review patches: `HandComputedAggregatesApiIT`, `OpenApiDocumentIT`, `AggregatesMatchTransactionsIT` rerun -- pass

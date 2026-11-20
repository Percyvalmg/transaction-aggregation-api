---
title: 'Story 3.5: A categoriser outage delays categories, not visibility'
type: 'feature'
created: '2026-11-20'
status: 'done'
route: 'dispatch'
baseline_commit: '70c23d78f46b056864d5dfefcde940963238b857'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-3-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Stories 3.1 to 3.4 categorise transactions end to end, but nothing proves against the live stack that a stopped categoriser only delays categories (transactions still listed as `PENDING`, never `UNCATEGORISED`) and that it catches up by itself, nor that the demo data shows several categories, groups and the fallback. The README has no categorisation section.

**Approach:** New `e2e-tests` checks run against the compose stack: one stops `categoriser-service` with `docker compose stop`, emits records for all four sources through the mock, sees them listed `PENDING`, starts the container and sees each become `CATEGORISED` exactly once; one groups each demo customer's categorised transactions by category and group. A README "Categorisation" section explains the three statuses and the stop/start demonstration with commands verified as written. Mock data and rules change only if the demo-data check fails (rules by a new migration that raises `ruleset_version`).

## Boundaries & Constraints

**Always:**
- Story 3.5 of `epics.md` is the acceptance source; AD-15 governs (the API never waits on categorisation).
- The outage test always restarts `categoriser-service` when it ends, pass or fail, and is `@Isolated` (it stops a container every class shares).
- Its records are told apart by a `transactedAt` no other run uses, like `SourceIsolationE2EIT`.
- Polling helpers are shared, not copied (SonarCloud new-code duplication < 3%): extract `SourceIsolationE2EIT`'s `awaitTrue` and the emit call into a helper both classes use.
- Earlier e2e classes (`WalkthroughIT`, `SourceIsolationE2EIT`, `AllSourcesIT`, `DemoCustomersIT`, `SmokeIT`) stay green with categorisation live.
- README commands are run and work as written against the default stack (`docker compose up`).

**Never:** No change to `ingestion-service` (Story 6.2 runs in parallel) or to compose host ports. No edit of applied migrations. No `sprint-status.yaml` edit. No push or PR.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected |
|---|---|---|
| Outage | categoriser stopped; 2 records emitted per source | all 8 listed, `PENDING`, `category` and `group` null, none `UNCATEGORISED` |
| Recovery | categoriser started, no other step | all 8 `CATEGORISED` with category and group; each id once |
| Demo data | each demo customer after start-up | categorised items span ≥ 2 categories and ≥ 2 groups; each source has one not `UNCATEGORISED`; ≥ 1 `UNCATEGORISED` |
| Test fails mid-outage | assertion error while stopped | `@AfterEach` starts the categoriser |

</frozen-after-approval>

## Code Map

- `e2e-tests/.../SourceIsolationE2EIT.java` -- source of `awaitTrue` (deadline poll, tolerates probe failures) and the `/admin/emit` call; switch it to the shared helper.
- `e2e-tests/.../Stack.java` -- `compose(...)` runs `docker compose` from the repo root (60 s timeout); use for `stop`/`start categoriser-service`.
- `e2e-tests/.../WalkthroughIT.java` -- `allTransactions(token)` pages the list; reuse.
- `e2e-tests/.../Keycloak.java` -- `userToken`, `claims`.
- Mock data (already categorisable, verify live): card MCCs incl. `5945` → `UNCATEGORISED`; EFT references → payroll, rent, tax, transfers, utilities, insurance, loan, income; cash vouchers → `CASH_WITHDRAWALS_AND_DEPOSITS`; POS → sales revenue, bank fees, refund → `UNCATEGORISED`. 25 seed records per customer per source.
- `categoriser-service/.../db/migration/V2__rules.sql` -- applied; a rules change would be `V3__…` (triggers raise the version).
- `README.md` -- new `## Categorisation` section after "Stop, restart and reset"; the e2e paragraph in "Build and test" says the suite never stops a container -- correct that sentence only.

## Tasks & Acceptance

**Execution:**
- [x] `e2e-tests/.../Await.java` (new) -- shared `until(description, deadline, condition)` from `SourceIsolationE2EIT`
- [x] `e2e-tests/.../MockSources.java` (new) -- shared `emit(source, customerId, count, transactedAt)`
- [x] `e2e-tests/.../SourceIsolationE2EIT.java` -- use both helpers
- [x] `e2e-tests/.../CategoriserOutageE2EIT.java` (new) -- outage and recovery test
- [x] `e2e-tests/.../DemoCategoriesIT.java` (new) -- demo-data grouping, parameterised over the three demo users
- [x] mock-sources / `V3__…sql` -- only if the demo-data check fails live (not needed: it passed on the existing data)
- [x] `README.md` -- categorisation section; e2e paragraph sentence

**Acceptance Criteria:**
- Given a stack started with `compose.yaml` + `compose.e2e.yaml` on empty volumes, when `./mvnw -B -Pe2e -pl e2e-tests -am verify` runs, then every e2e class passes, including the two new ones.
- Given the README categorisation section, when its commands are run against `docker compose up`, then the described statuses are observed.

## Implementation Notes

- Implemented directly by the build agent (itself a delegated subagent), as in Stories 3.1 to 3.4; checkpoint 1 and step-05 approval taken as delegated by the caller. `sprint-status.yaml` not edited: `3-5-a-categoriser-outage-delays-categories-not-visibility` should move to `review` (Epic 3 then complete pending merge of 3.3 to 3.5).
- No mock-data or rules change: on fresh volumes every demo customer's categorised transactions already span many categories and groups, every source has a non-`UNCATEGORISED` one, and card MCC `5945` (and POS refunds) give the fallback. `ruleset_version` stays 1.
- Helpers `Await` and `MockSources` extracted from `SourceIsolationE2EIT`; the outage test stops/starts `categoriser-service` through `Stack.compose`, always restarting it in `@AfterEach`. Outage test runs ~17 s (categoriser restart and catch-up).
- README: new "Categorisation" section (statuses table, PENDING vs UNCATEGORISED, stop/emit/start commands run verbatim against `docker compose up`: PENDING while stopped, CATEGORISED ~60 s after start); "Build and test" e2e paragraph corrected (the suite now stops one container).
- The compose stack running at start was 46 h old from the main checkout (same project name `txagg`); it was replaced by this worktree's stack (`down -v`).

## Spec Change Log

## Review Triage Log

| # | Finding (layer) | Verdict | Evidence / route |
|---|---|---|---|
| 1 | `Stack` Javadoc says nothing stops a container (blind, edge) | low | Real. Patched. |
| 2 | `compose start` returns before categoriser is ready; next class may start early (blind, edge) | low | On the passing path the test already waited for categorisation, so it is up; on failure later classes poll 2–3 min. Rejected. |
| 3 | "Exactly once" only checks listed ids, not single categorisation (blind, edge) | false | AD-6 dedups by end state; a redelivered event leaves the row unchanged and the API exposes no event count. The observable guarantee is one listed row per id, asserted. |
| 4 | `rulesetVersion` never asserted (blind) | false | `GET /transactions` does not expose it; covered by query-api ITs. |
| 5 | Outage test does not prove the container stopped (blind) | low | `compose stop` failure already fails the test; cheap check added: `compose ps --status running` excludes the service. Patched. |
| 6 | `Await` final probe unprotected / interrupt not checked (blind, edge) | low | Moved unchanged from `SourceIsolationE2EIT`; negligible. Rejected. |
| 7 | `@Isolated` inconsistent with isolation test (blind) | false | `SourceIsolationE2EIT` is `@Isolated` already. |
| 8 | `SOURCES` hard-codes POS beside `FAILED` (blind) | low | Same literal; no harm today. Rejected. |
| 9 | Emit JSON by concatenation (blind) | low | Pre-existing, controlled inputs. Rejected. |
| 10 | Demo users hard-coded, not from fixture (blind) | low | Fixture holds ids, not usernames; same pattern as `WalkthroughIT`. Rejected. |
| 11 | Javadoc claim about emits unverified (blind) | low | Emits use the same record factories by construction. Rejected. |
| 12 | README timing (`sleep`, `limit=5`) fragile (blind, edge) | low | Run verbatim: PENDING then CATEGORISED as described; text says generator records may appear. Rejected. |
| 13 | README customerId not tied to demo-spaza (blind) | low | Comment says "for demo-spaza". Rejected. |
| 14 | Recovered category not checked for correctness (blind) | low | Rule correctness covered by categoriser tests; AC asks for a category. Rejected. |
| 15 | Exact-size wait times out with misleading message on duplicates (edge) | low | Patched to `>=`; following `hasSize`/duplicate checks report precisely. |
| 16 | `allMatch` vacuous on empty list (edge) | false | Wait runs after 8 records were listed; rows never disappear, and `hasSize` follows. |
| 17 | Null `transactedAt` would throw parse error (edge) | false | Required, non-null field of every item. |
| 18 | `SEVERAL` counted the fallback (edge) | low | Real. Patched: more than 3 categories including `UNCATEGORISED`. |
| 19 | README "UNCATEGORISED card transaction" not verified as card (edge) | low | True of the data (MCC 5945 in each customer's card seed); test checks the AC. Rejected. |

## Verification

**Commands:**
- `docker compose down -v && docker compose -f compose.yaml -f compose.e2e.yaml up -d --wait --build` -- healthy
- `./mvnw -B -Pe2e -pl e2e-tests -am verify` -- BUILD SUCCESS, all e2e classes green
- `scripts/sonar-check.sh` -- 0 issues

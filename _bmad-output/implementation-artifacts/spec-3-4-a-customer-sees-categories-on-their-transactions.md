---
title: 'Story 3.4: A customer sees categories on their transactions'
type: 'feature'
created: '2026-11-20'
status: 'done'
route: 'dispatch'
baseline_commit: 'b7d528cab9eb41e499d517e3258066e6ce7acfe6'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-3-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Story 3.3 publishes `TransactionCategorised`, but `query-api` does not consume it, so every transaction stays `PENDING` with no category in `GET /transactions`.

**Approach:** A second listener in `query-api` (group `txagg.query`) maps and validates the categorised event and applies it through the one `ApplyTransition` use case as a new `Transition.categorised`, following AD-6's table. `GET /transactions` joins the taxonomy copy to show category and group codes and display names. The categorised DLT is declared by `query-api` and shares the existing error handler.

## Boundaries & Constraints

**Always:**
- Story 3.4 of `epics.md` is the acceptance source; AD-6, AD-7, AD-8, AD-9 govern.
- AD-6 table: row absent → insert from the embedded `CanonicalTransaction` with category, `CATEGORISED`, `rulesetVersion`; row `OVERRIDDEN` → unchanged; otherwise apply only when event `rulesetVersion` ≥ stored (stored null counts as lower). Row-present application changes only category, status and ruleset version. Dedup is by end state, never by `eventId` or `occurredAt`.
- Ingested then categorised and categorised then ingested give an identical row.
- The listener only maps, validates and calls `ApplyTransition` (no store write; ArchUnit enforces). Epic 4 adds rollups in `ApplyTransition` alone.
- Poison (undeserialisable with registry reachable, null value, value of another type, invalid UUIDs/fields, malformed category code, `rulesetVersion` < 1) → `txagg.transaction.categorised.v1.txagg.query.dlt`, same partition, declared by query-api. Everything else retries without limit.
- Logs: ids, `source`, category code, outcome only.
- `PENDING` shows null category and group, never `UNCATEGORISED`.
- No duplication between the two consumers: shared mapping and one error handler whose DLT name derives from the record's topic.

**Never:** No edit of applied migrations (V1–V3). No change to `contracts`, categoriser or ingestion. No `GET /transactions/{id}`, override or rollup (Epics 4/5). No `sprint-status.yaml` edit. No push or PR.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected |
|---|---|---|
| Categorise pending | row PENDING; event v1 `UTILITIES` | `CATEGORISED`, `UTILITIES`, v1 |
| Categorised first | no row; event | row from embedded transaction, `CATEGORISED`; later ingested → unchanged |
| Lower version | stored v3; event v2 | unchanged |
| Equal/higher version | stored v2; event v2 other code / v3 | applied |
| Redelivery | same event twice | same row, second `UNCHANGED` |
| Overridden | row `OVERRIDDEN` (unit only) | unchanged, any version |
| Unknown but well-formed code | not in taxonomy copy | FK refuses; retried (held) like any database failure |
| Poison | garbage bytes, null value, bad UUID, `rulesetVersion` 0, code `groceries` | categorised DLT; next record applied |

</frozen-after-approval>

## Code Map

- `query-api/.../application/Transition.java` -- add `categorised(ReadTransaction arrived)` beside `ingested`.
- `query-api/.../application/ApplyTransition.java` -- unchanged; the one writer (lock → before/after → write if differs).
- `query-api/.../domain/ReadTransaction.java` -- add `categorised(code, version)` copy; invariants: category code upper snake, `rulesetVersion` > 0, `CATEGORISED` needs a version.
- `query-api/.../adapter/in/kafka/IngestedEventMapper.java` → rename `EventMapper` with `ingested(Object, zone)` and `categorised(Object, zone)` sharing the canonical mapping; refuse non-matching value types.
- `query-api/.../adapter/in/kafka/TransactionIngestedListener.java` + new `TransactionCategorisedListener` -- tiny; shared log helper.
- `query-api/.../config/ReadModelConfig.java` -- second listener bean, categorised DLT `NewTopic`; `deadLetterPartition` uses `consumed.topic() + ".txagg.query.dlt"`.
- `query-api/.../adapter/out/persistence/TransactionListQuery.java` -- left join `category`/`category_group`; returns rows with names.
- `query-api/.../adapter/in/rest/TransactionView.java`, `CategoryView.java`, `TransactionsController.java` -- fill category and group.
- `query-api/src/main/resources/db/migration/V4__categorised_read_model.sql` -- FK `category_code` → `category(code)`; `ruleset_version > 0`; `CATEGORISED` needs a version. Each status literal at most once.
- Tests to extend: `ApplyTransitionTest`, `IngestedEventMapperTest` (rename), `TransactionViewTest`, `ReadModelMigrationIT` (migration list, `GROCERIES` → real code), `ReadModelStoreIT`, `TransactionsApiIT`, `ProjectionIT` pattern, `Messaging` (categorised topic + event helper).
- `docs/openapi/query-api.json` -- regenerate if descriptions change (`OpenApiDocumentIT` compares).

## Tasks & Acceptance

**Execution:**
- [x] `domain/ReadTransaction.java`, `application/Transition.java` -- categorised transition and invariants -- AD-6/AD-7
- [x] `adapter/in/kafka/EventMapper.java`, listeners -- map/validate both events, shared code
- [x] `config/ReadModelConfig.java` -- listener bean, DLT topic, topic-derived DLT
- [x] `V4__categorised_read_model.sql` -- constraints
- [x] `TransactionListQuery`, `TransactionView`, `TransactionsController` -- names in the list
- [x] unit tests: `TransitionTest`/`ApplyTransitionTest` (matrix incl. OVERRIDDEN, either order identical), `EventMapperTest`, `TransactionViewTest`, `ReadModelConfigTest`
- [x] ITs: `CategorisedProjectionIT` (both orders, lower version, redelivery, DLT), `TransactionsApiIT` (categorised + UNCATEGORISED + PENDING), migration IT updates
- [x] `docs/openapi/query-api.json` -- regenerate

**Acceptance Criteria:**
- Given a categorised row, when `GET /transactions`, then `categorisationStatus` `CATEGORISED`, `category {code,name}`, `group {code,name}` from the taxonomy copy; an unmatched one shows `UNCATEGORISED` / group `UNCATEGORISED`.
- Given query-api starts on a broker without auto-creation, then `txagg.transaction.categorised.v1.txagg.query.dlt` exists with the configured partitions.

## Implementation Notes

- Implemented directly by the build agent (itself a delegated subagent), as in Stories 3.1 to 3.3; checkpoint 1 and step-05 approval taken as delegated by the caller. `sprint-status.yaml` not edited: `3-4-a-customer-sees-categories-on-their-transactions` should move to `review`.
- Base moved mid-build: fast-forwarded to `origin/story/3-3-…` `b7d528c` (categoriser `@Qualifier`); `baseline_commit` is that commit. No new `KafkaTemplate` injection point added; the existing one (`readModelErrorHandler`) is unchanged (SonarCloud java:S9352 is a cross-service false positive, marked in SonarCloud).
- Names as built: one `ReadModelListener` (renamed from `TransactionIngestedListener`) with two `@KafkaListener` methods (container ids `txagg.query`, `txagg.query.categorised`; group `txagg.query`) sharing one apply-and-log method; `EventMapper` (renamed from `IngestedEventMapper`) maps both events through one canonical mapping and refuses a value of the wrong type; `TransactionRow` (persistence) carries the names. One error handler for both; the DLT name is derived from the record's topic.
- `ReadTransaction.categorised(code, version)` plus invariants (upper-snake code, version > 0, `CATEGORISED` needs a version), mirrored by `V4__categorised_read_model.sql` (FK to `category`, two checks; `'CATEGORISED'` appears once).
- Outside query-api, as the behaviour change requires: `e2e-tests` `WalkthroughIT` (no longer pins `PENDING`; now waits for at least one `CATEGORISED` item with codes and names) and README step 3 (describes both statuses).

## Spec Change Log

## Review Triage Log

| # | Finding (layer) | Verdict | Evidence / route |
|---|---|---|---|
| 1 | e2e walkthrough no longer proves categorisation (gap, blind) | medium | Verified: new assertion accepted all-PENDING. Patched: first walkthrough test waits for a `CATEGORISED` item; codes and names asserted. |
| 2 | No IT for the FK hold path (blind) | low | Real (unit test only classified the exception). Patched: `CategorisedProjectionIT` holds an unknown code (no row, no DLT), inserts the category, sees it applied. |
| 3 | Unknown code holds the partition with no signal (blind) | medium | Real by design (Design Notes); `DefaultErrorHandler` logs each retry. Deferred with the existing Epic 7 metrics item. |
| 4 | DLT partition count may be below the source's (edge, blind) | medium | Pre-existing pattern of both services (`.env.example` says keep equal); now also applies to the categorised DLT. Deferred. |
| 5 | Log lacks `rulesetVersion` (blind) | low | Patched: logged. |
| 6 | OpenAPI wording reads `UNCATEGORISED` as a status; stray comma (blind) | low | Patched wording; doc regenerated. |
| 7 | Javadoc reflow / missing `CATEGORISED_ID` doc (blind) | low | Patched. |
| 8 | `EventMapperTest` does not assert categorised `eventId` (blind) | low | Patched. |
| 9 | REST view imports persistence `TransactionRow` (blind) | false | AD-13 / epic context: read endpoints call query classes in `adapter.out.persistence` directly; ArchUnit allows it. |
| 10 | Two containers share group `txagg.query` (blind) | false | Group fixed by the epic (`txagg.query`) and the DLT name `<topic>.<group>.dlt`; cross-topic rebalance accepted. |
| 11 | `TransactionRow` invariant 500s a page on a missing name (blind) | false | FK `read_transaction_category_fk` and `category.group_code` FK guarantee both joins. |
| 12 | Unqualified columns beside the join (blind) | low | No collision today; fix touches the shared `COLUMNS` constant. Rejected. |
| 13 | `strategyId`/`occurredAt` not stored (blind) | false | AD-6/AD-7 define the row; no AC asks for them. |
| 14 | IT hardcodes DLT names (blind) | false | Deliberate black-box check of the contracted names. |

## Design Notes

Unknown-but-well-formed category codes: both services seed from the same file and codes are never removed, so an unknown code means version skew (categoriser on a newer taxonomy). A foreign key makes it a database failure, retried and holding the partition until query-api has the code, rather than dead-lettering a valid categorisation or showing a nameless category. The FK also guarantees Epic 4's taxonomy join.

## Verification

**Commands:**
- `./mvnw -pl query-api -am verify` -- BUILD SUCCESS
- `scripts/sonar-check.sh` -- 0 issues

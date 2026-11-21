---
title: 'Story 5.2: A customer filters their transactions'
type: 'feature'
created: '2026-11-20'
status: 'done'
route: 'dispatch'
baseline_commit: 'f4fa8d25fcd62575b01ee91949ad2ca35bb74921'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-5-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** `GET /transactions` lists every transaction of the customer; it cannot be narrowed by date, category, group, source, direction, status or amount (FR22).

**Approach:** Optional query parameters `from`, `to`, `categoryCode`, `groupCode`, `source`, `direction`, `status`, `minAmount`, `maxAmount`, bound to one parameter record, validated in the REST adapter and applied by `TransactionListQuery` as bind-parameter predicates in one static SQL text. The cursor carries a fingerprint of the filters so it cannot be reused with others. V7 adds the indexes the selective filters need.

## Boundaries & Constraints

**Always:**
- Story 5.2 of `epics.md` is the acceptance source; AD-10 (tenancy), AD-13 (read endpoints call the query class) govern.
- Every filter is optional; all given filters AND together; order and keyset pagination unchanged.
- `from`/`to`: `YYYY-MM-DD`, inclusive, compared with stored `business_date`. Amount bounds: `^\d{1,15}(\.\d{1,4})?$` (non-negative, fits `numeric(19,4)`), inclusive, on `amount` (stored positive = magnitude).
- `categoryCode`/`groupCode` must exist in the taxonomy copy; `source`, `direction`, `status` must be the exact upper-case enum names.
- Every refusal is `400 invalid-parameter` with an extra `parameter` member naming the parameter (a name the API defines, never a value sent). `from` after `to` names `from`; `minAmount` above `maxAmount` names `minAmount`; an empty value is malformed.
- Cursor = `transactedAt|id|fingerprint`, fingerprint = first 8 bytes (hex) of SHA-256 over the canonical form of the parsed filters (amounts normalised). Mismatch → `400` naming `cursor`. The canonical form must let Story 5.3 add `q`.
- SQL is a constant text; filters bind typed nulls; nothing is concatenated at runtime.
- Amount and group filters are separable: each is one record component, one parse step, one predicate.

**Never:** No edit of V1–V4; no V5/V6 (owned by other stories); no touch of `ApplyTransition`/`Transition`; no new `ProblemCode`; no `GET /transactions/{id}`, search or override; no `sprint-status.yaml` edit; no `docker compose` commands (Testcontainers ITs are fine); no git commit, push or PR.

## I/O & Edge-Case Matrix

| Scenario | Input | Expected |
|---|---|---|
| One filter | `source=EFT` | only EFT rows of the token's customer, usual order |
| Combined | `direction=DEBIT&minAmount=100&from=…&to=…` | rows satisfying all |
| Date boundary | row at 2026-11-09T23:30Z (01:30 SAST, business date 11-10), `from=to=2026-11-10` | included |
| Group vs category | `groupCode=OPERATING&categoryCode=<other group's code>` | `200` empty |
| Pending + category | `status=PENDING&categoryCode=RENT_AND_PREMISES` | `200` empty |
| Paging under a filter | 7 matches, `limit=3` | 3,3,1, each once |
| Cursor, other filters | cursor of `source=CARD` sent with `source=EFT` or none | `400`, `parameter: cursor` |
| Invalid | `source=card`, `categoryCode=NOPE`, `groupCode=NOPE`, `from=2026-13-01`, `from=`, `minAmount=-1`, `minAmount=1e3`, `from>to`, `min>max` | `400`, `parameter` names it |
| Tenancy | another customer's matching rows | not returned |

</frozen-after-approval>

## Code Map

- `query-api/.../adapter/in/rest/TransactionsController.java` -- add `@ParameterObject TransactionFilterParams`; pass parsed filter to query; fingerprint into cursor. Keep row mapping untouched (Story 5.1 may extract it).
- `query-api/.../adapter/in/rest/PageCursor.java` -- add `filters` fingerprint component; `decode(cursor, expectedFingerprint)`.
- `query-api/.../adapter/in/rest/InvalidParameterException.java` -- expose `parameter()`.
- `query-api/.../adapter/in/rest/ApiExceptionHandler.java`, `Problems.java` -- add `parameter` member to invalid-parameter problems (also Spring's type mismatch for `limit`).
- `query-api/.../adapter/out/persistence/TransactionListQuery.java` -- add `Filter` record; constant SQL with `(:x is null or …)` predicates, typed params.
- `query-api/.../adapter/out/persistence/TaxonomyQuery.java` -- reuse `groups()` to validate codes (small, one query only when a code is given).
- `query-api/.../config/OpenApiConfig.java` -- `Problem` schema gains optional `parameter`.
- `query-api/src/main/resources/db/migration/V7__transaction_filter_indexes.sql` -- new.
- Tests: `TransactionsApiIT` (style, helpers), `ReadModelMigrationIT` (lists indexes and migrations exactly), `PageCursorTest`, `ApiExceptionHandlerTest`, `OpenApiDocumentIT` (regenerates `docs/openapi/query-api.json`).

## Tasks & Acceptance

**Execution:**
- [x] `query-api/.../adapter/out/persistence/TransactionListQuery.java` -- `Filter` record + constant filtered SQL -- the query
- [x] `query-api/.../adapter/in/rest/TransactionFilterParams.java` -- record of raw strings with OpenAPI schemas (enums, patterns, formats); `filter(TaxonomyQuery)` parses/validates; `fingerprint()` -- validation and cursor binding
- [x] `query-api/.../adapter/in/rest/{TransactionsController,PageCursor,InvalidParameterException,ApiExceptionHandler,Problems}.java` -- wire filters, cursor fingerprint, `parameter` member
- [x] `query-api/.../config/OpenApiConfig.java` -- `parameter` on `Problem`
- [x] `V7__transaction_filter_indexes.sql` -- `(customer_id, business_date)` and `(customer_id, category_code, transacted_at desc, transaction_id desc)`
- [x] Tests: new `TransactionFiltersApiIT` (seeded set: each filter alone, combined, pagination under a filter, cursor/filter mismatch, every invalid case, tenancy, conformance to the committed description); `PageCursorTest`, `TransactionFilterParamsTest` (unit: parsing, fingerprint stability), `ApiExceptionHandlerTest`; update `ReadModelMigrationIT` index/migration lists
- [x] `docs/openapi/query-api.json` (regenerate), `docs/problem-types.md` (invalid-parameter row mentions `parameter` and filters), `README.md` (short filtering section)

**Acceptance Criteria:**
- Given the OpenAPI description, when the build runs, then `listTransactions` lists every filter with its allowed values (enum, pattern or format).
- Given V7, when it runs, then it adds only the two indexes, each led by `customer_id`.
- Given the full build, when `./mvnw verify` runs for `query-api`, then all tests pass and `scripts/sonar-check.sh` reports 0 issues.

## Implementation Notes

- Filters bind to `TransactionFilterParams` (`@ParameterObject`, raw strings); an `@InitBinder` turns off Spring 7's header binding so only the query string filters. `fingerprint` is static over the parsed `Filter`; enums by `name()`.
- SQL: `cast(:x as T) is null or …` per filter, typed binds, one constant text; `list(customerId, filter, after, limit)` replaced the old overload.
- Problems carry an optional `parameter` member (also for Spring's type mismatch on `limit`); no new `ProblemCode`.
- V7 adds `(customer_id, business_date)` and `(customer_id, category_code, transacted_at desc, transaction_id desc)`.
- Local Sonar gate shows `new_coverage 0.0` (no coverage report imported locally); issues 0, new duplication 1.08%.

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Evidence | Route |
|---|---|---|---|---|---|
| 1 | blind | OpenAPI JSON missing from diff | false | Excluded from the review diff on purpose (generated); in the tree and JSON-equal-checked by `OpenApiDocumentIT` | reject |
| 2 | blind | Pre-change two-part cursors now refused | low | Real; a client paging across the deploy gets one `400 cursor` and restarts; no production clients | defer |
| 3 | blind | No guard that every `Filter` component is fingerprinted | medium | Hand-listed components; 5.3's `q` could be forgotten silently | patch (test over record components) |
| 4 | blind | Generic plans may skip V7 indexes | maybe-false (medium if true) | Depends on plan_cache_mode choice after 5 executions; settle with EXPLAIN after >5 runs | defer |
| 5 | blind | Taxonomy read per request with a code | low | Small table, one query; caching adds state | reject |
| 6 | blind | Taxonomy read before cheap checks | low | Real; trivial reorder | patch |
| 7 | blind | Unknown parameters ignored | false | Pre-existing, deliberate (Story 1.7 ignores `customerId`) | reject |
| 8 | blind | Leak check only on `detail` | low | `title` fixed per code; `instance` is the path without query | reject |
| 9 | blind | One parameterised cursor test covers two cases; filtered→unfiltered untested | false | The `''` row sends a filtered cursor with no filters | reject |
| 10 | blind | OpenAPI filter checks weak | false | `OpenApiDocumentIT` JSON-equals the committed file, which pins each schema | reject |
| 11 | blind | Repeated parameters untested | low | Spring joins with a comma → refused; rare | reject |
| 12 | blind | Enums fingerprinted with `toString()` | low | Real, direct correction to `name()` | patch |
| 13 | blind | Spec not updated | false | Spec status/tasks updated by the orchestrator; `TaxonomyQuery` is listed as reused, not changed | reject |
| 14 | blind+edge | Docs say `parameter` always present; absent for Spring validation exceptions | low | Real prose mismatch; direct correction | patch |
| 15 | blind | `Filter.NONE` test-only; missing-param branch unreachable | low | Harmless | reject |
| 16 | edge | Spring 7 binds request headers into the `@ParameterObject` record (`Source`, `Status`, `To` …), filtering or refusing, and breaking cursor fingerprints | medium | `ExtendedServletRequestDataBinder` header binding in spring-webmvc 7.0.10 | patch (`@InitBinder` header predicate off + IT) |
| 17 | verification-gap | none | — | No gaps | — |

## Design Notes

Indexes: source, direction, status and amount are low-selectivity or range-wide per customer and are filtered during the existing keyset index scan; a business-date range and a category are selective, so they get indexes, the category one in keyset order so a category page is a pure index range scan. Group filters through the join to `category`.

Catch-all predicates (`:x is null or col = :x`) keep the SQL constant (Sonar S2077, no runtime SQL); with custom plans PostgreSQL folds the nulls.

## Verification

**Commands:**
- `./mvnw -pl query-api -am verify` -- expected: BUILD SUCCESS
- `JAVA_HOME=$(/usr/libexec/java_home -v 25) scripts/sonar-check.sh` -- expected: 0 issues

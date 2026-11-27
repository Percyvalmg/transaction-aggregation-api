---
title: 'Story 5.3: A customer searches their transactions'
type: 'feature'
created: '2026-11-27'
status: 'done'
route: 'dispatch'
baseline_commit: '078cbb52ebd5e8f403894d39ba09924c144d0d57'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-5-context.md'
  - '{project-root}/docs/adr/0017-search-is-an-ilike-substring-match-scoped-to-the-customer.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** `GET /transactions` cannot find a transaction by a word from its description (FR23); the README lists this as the CAP-8 shortfall.

**Approach:** Optional `q` on `GET /transactions`, a case-insensitive substring match on `description` with `ILIKE` (ADR 0017), added as one more component of Story 5.2's `Filter`: validated in `TransactionFilterParams`, one more catch-all predicate in `TransactionListQuery`'s constant SQL, and part of the cursor fingerprint. No migration.

## Boundaries & Constraints

**Always:**
- Story 5.3 of `epics.md` is the acceptance source; AD-10 (tenancy), AD-13, AD-14 (no personal data in telemetry) and ADR 0017 govern.
- `q` combines with every Story 5.2 filter; order, keyset pagination and tenancy unchanged.
- `q` is 2 to 100 characters, counted in Unicode code points; empty, shorter or longer is `400 invalid-parameter` with `parameter: q`. No trimming: the text is matched as sent.
- `%`, `_` and `\` in `q` match literally: escaped in Java, bound as one parameter, SQL `ilike … escape '\'`.
- `q` joins the cursor fingerprint (appended only when given, so every existing fingerprint is unchanged); a cursor reused with another or no `q` is `400` naming `cursor`.
- `q` never reaches a log line, span attribute, observation key value or metric tag.

**Never:** No migration or index (the `pg_trgm` index stays the documented production path); no edit of applied migrations; no new `ProblemCode`; no change to the item shape; no `sprint-status.yaml` edit; no `docker compose` commands; no git commit, push or PR.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|---|---|---|---|
| Match, any case | descriptions `Woolworths Rosebank`, `WOOLWORTHS FOOD`; `q=woolWorths` | both, newest first | N/A |
| Substring | `q=bank` | rows whose description contains `bank` anywhere | N/A |
| Literal wildcards | descriptions `50% off`, `500 off`, `ref_1`, `ref21`; `q=0%`, `q=f_1` | only `50% off`; only `ref_1` | N/A |
| With filters | `q=eft&direction=DEBIT&from=…` | rows satisfying all | N/A |
| Paging | 5 matches, `limit=2` | 2,2,1, each once | N/A |
| Cursor, other `q` | cursor of `q=ab` sent with `q=cd` or no `q` | refused | `400`, `parameter: cursor` |
| Bounds | `q=a`, `q=`, 101 chars | refused | `400`, `parameter: q` |
| Bounds ok | 2 chars, 100 chars, 2 non-ASCII code points | `200` | N/A |
| Tenancy | another customer's matching row | not returned | N/A |

</frozen-after-approval>

## Code Map

- `query-api/.../adapter/in/rest/TransactionFilterParams.java` -- add `q` component (`@Parameter`, `minLength 2`, `maxLength 100`); parse in `filter()` (no DB read); `append(canonical, "q", …)` last in `fingerprint()`.
- `query-api/.../adapter/out/persistence/TransactionListQuery.java` -- `Filter` gains `String search` (last component; `NONE` updated); predicate `(cast(:search as text) is null or description ilike cast(:search as text) escape '\')`; bind the escaped `%…%` pattern as `Types.VARCHAR`. Escape helper lives here (persistence concern).
- `query-api/.../adapter/in/rest/TransactionsController.java` -- no change expected (passes `Filter` through); verify.
- `query-api/src/test/.../adapter/in/rest/TransactionFilterParamsTest.java` -- update `Filter` constructors; its record-component fingerprint guard must cover `search`.
- `query-api/src/test/.../TransactionFiltersApiIT.java` -- style and seeding helpers to copy (`QueryDatabase.fresh()`, `TestTokens`, `ApiContext`, OpenAPI validator).
- `query-api/src/test/.../ApiContext.java` -- holds the Spring context; use it to reach `ObservationRegistry` and `MeterRegistry` in the telemetry test.
- `query-api/src/test/.../OpenApiDocumentIT.java` -- regenerates/compares `docs/openapi/query-api.json`.
- Docs: `docs/adr/0017-…md` (status → built), `docs/adr/README.md` (line 5 and table row 0017 "not built yet"), `docs/c4/container.md:58`, `docs/production.md:120-127` ("is designed as"), `README.md` (known limitations "Text search", CAP-8 row, filtering section gains `q`), `docs/problem-types.md` (invalid-parameter row lists `q`).

## Tasks & Acceptance

**Execution:**
- [x] `TransactionListQuery.java` -- `search` component, escaped `ILIKE` predicate -- the query
- [x] `TransactionFilterParams.java` -- `q` param, length check, fingerprint -- validation and cursor binding
- [x] Tests: new `TransactionSearchApiIT` (every I/O matrix row, conformance to the committed description; a telemetry check that registers an `ObservationHandler` capturing every observation's name, contextual name and key values, captures stdout/stderr, serves searches with a distinctive `q`, then asserts `q` is absent from all of them and from every meter id/tag of the `MeterRegistry`); `TransactionFilterParamsTest` (parsing, code-point bounds, fingerprint unchanged for no `q`, differs per `q`); unit test of the escape helper
- [x] `docs/openapi/query-api.json` -- regenerate
- [x] Docs listed in the Code Map -- search described as built, technique and `pg_trgm` production path stated, CAP-8 met

**Acceptance Criteria:**
- Given the OpenAPI description, when the build runs, then `listTransactions` lists `q` with `minLength 2` and `maxLength 100`.
- Given the change, when the migrations are listed, then there is no new migration.
- Given the full build, when `./mvnw -pl query-api -am verify` runs, then all tests pass and `scripts/sonar-check.sh` reports 0 issues.

## Implementation Notes

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Evidence | Route |
|---|---|---|---|---|---|
| 1 | edge+blind | NUL (U+0000) in `q` passes the bounds; PostgreSQL rejects 0x00 in text → 500 | medium | `search()` checks only the code-point count; pgJDBC raises on a NUL byte | patch |
| 2 | blind | Docs/OpenAPI say "characters", the check counts code points; problem-types wording redundant | low | README, problem-types and `@Parameter` text vs `codePointCount` | patch |
| 3 | edge+blind | Accent sensitivity and locale-dependent case folding undocumented | low | `ILIKE` folds by LC_CTYPE; `cafe` ≠ `Café`; nothing states it | patch |
| 4 | blind | "Never logged" overclaims: `q` is in the URL, so proxy/LB access logs can record it | low | Only in-process logs/observations/meters are covered | patch |
| 5 | edge | No statement timeout; rare-match `q` scans all of the customer's rows | medium | No `query-timeout` on `JdbcClient`; cost accepted by ADR 0017 at demo volumes | defer |
| 6 | blind | Trigram index may not serve the OR-null predicate under a generic plan | maybe-false (medium if true) | Settle with `EXPLAIN` after >5 executions with the index | defer |
| 7 | edge+blind | Repeated `q` joined with a comma and searched | low | Pre-existing for every filter (5.2 triage row 11 rejected the same) | reject |
| 8 | edge | NFC/NFD forms of the same text do not match | low | Rare in source data; fix adds normalisation on both sides | reject |
| 9 | blind | README curl example not exercised by `WalkthroughIT` | low | Other filter examples are not either; adding an e2e step is new surface | reject |
| 10 | blind | `docs/openapi/query-api.json` missing from the review diff | false | Left out of the diff on purpose (generated); `OpenApiDocumentIT` pins it to springdoc's output | reject |
| 11 | blind | Whitespace-only `q` accepted | false | The frozen intent says no trimming, matched as sent | reject |
| 12 | blind | No HTTP test for an unsearched cursor sent with `q` added | low | Same fingerprint path as the tested direction; unit test covers distinct fingerprints | reject |
| 13 | blind | SQL bind logging at DEBUG/TRACE would write the pattern | low | Those loggers are off in every profile | reject |
| 14 | verification-gap | none | — | No gaps | — |

## Design Notes

Escaping: `pattern = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"`. The SQL text stays constant (Sonar S2077). Spring MVC's server observation records the URI template and path, not the query string; the telemetry test proves it rather than assuming.

## Verification

**Commands:**
- `./mvnw -pl query-api -am verify` -- expected: BUILD SUCCESS
- `JAVA_HOME=$(/usr/libexec/java_home -v 25) scripts/sonar-check.sh` -- expected: 0 issues

---
title: 'Story 6.2: One sync at a time, with a cooldown'
type: 'feature'
created: '2026-11-20'
status: 'done'
baseline_commit: '07aaf034c4f955366e2d1bb95326d1f0e6bb4488'
route: 'dispatch'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-6-context.md'
  - '{project-root}/_bmad-output/implementation-artifacts/spec-6-1-a-customer-requests-a-sync-and-follows-it.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Every `POST /syncs` creates a new sync, so repeated or concurrent requests from one customer start competing syncs that contend for the same cursors and flood the sources (deferred from 6.1).

**Approach:** Admit a sync in one conditional `INSERT` on `sync_job` backed by a new unique partial index (one `IN_PROGRESS` per customer). A refused insert is answered from the customer's latest sync: the one in flight (`202`, its `Location`) or, inside `txagg.sync.cooldown` after a `COMPLETE`/`PARTIAL` end, `429` with `Retry-After`.

## Boundaries & Constraints

**Always:**
- Story 6.2 of `epics.md` is the acceptance source; every criterion applies.
- New migration `V5__…sql`; `V4__sync.sql` is untouched. Before building the index it fails all but the newest `IN_PROGRESS` sync per customer (a 6.1 database may hold several), as a restart does. No string literal 3+ times in the file (plsql:S1192).
- No application lock (`synchronized`, `SELECT … FOR UPDATE`, advisory lock). The index is the only guard against two in-flight syncs; the cooldown check sits in the same `INSERT` statement.
- "Last sync" = in-flight one, else the one that ended last (`completed_at desc nulls first`). Cooldown applies when it ended `COMPLETE`/`PARTIAL` and `completedAt + cooldown > now`; `FAILED` starts none. `now` from the injected `Clock`.
- `Retry-After` = whole seconds, rounded up, at least 1. Body: problem `urn:txagg:problem:too-many-requests`, status 429, fixed title/detail.
- `txagg.sync.cooldown` default `60s` in `application.yaml`, `TXAGG_SYNC_COOLDOWN` in compose and `.env.example`; zero allowed (no cooldown), negative refused.
- A request answered with the in-flight sync returns the same body shape as a created one; nothing is dispatched.

**Never:**
- No change to `query-api`, `categoriser-service`, `contracts`, `sprint-status.yaml`, relay or lease behaviour.
- No `docs/problem-types.md`, `docs/openapi`, README sync section or e2e test (Story 6.3): query-api's `ProblemTypesDocTest` requires the doc to equal query-api's enum, so listing `too-many-requests` there now would break it.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| First request | no sync | 202, new sync | N/A |
| In flight | my sync `IN_PROGRESS` | 202 + its `Location`; no row | N/A |
| Burst | N concurrent POSTs, none in flight | exactly one sync; every 202 has its `Location` | losers re-read |
| Other customer | their sync in flight | mine created | N/A |
| Cooldown | last ended COMPLETE/PARTIAL 10.2 s ago, cooldown 60 s | 429, `Retry-After: 50`, no row | N/A |
| Cooldown over | Clock past `completedAt + cooldown` | 202, new sync | N/A |
| After FAILED | last ended FAILED just now | 202, new sync | N/A |
| Ends meanwhile | requests race the sync's completion | each gets the in-flight sync or 429; never a second sync | refused insert re-reads |
| Unsettled | refused, then latest neither in flight nor cooling (ended FAILED meanwhile) | retry admission, max 3 attempts | then `IllegalStateException` → 500 |

</frozen-after-approval>

## Code Map

- `ingestion-service/.../application/RequestSync.java` -- admission loop; constructor gains `Duration cooldown`.
- `.../application/SyncStore.java` -- `create(Sync)` → `boolean create(Sync, Instant endedAfter)`; add `Optional<Sync> latest(UUID)`.
- `.../adapter/out/persistence/JdbcSyncStore.java` -- conditional insert with `on conflict (customer_id) where status = 'IN_PROGRESS' do nothing`; shared "latest" SQL fragment.
- `.../domain/Sync.java` -- `cooldownEndsAt(Duration)`: present for COMPLETE/PARTIAL.
- `.../adapter/in/rest/{ProblemCode,ApiExceptionHandler,SyncController}.java` -- `TOO_MANY_REQUESTS`; `Retry-After`; describe the rules.
- `.../config/{SyncProperties,SyncConfig}.java`, `application.yaml`, `compose.yaml`, `.env.example` -- the property.
- Tests: `fakes/InMemorySyncStore` (implement the same rule via the domain), `RunSyncSourceTest`/`SyncWorkersTest` (`create` → `put`), `SyncStoreIT`, `MigrationsIT` (versions list, V5 test), `SyncApiIT` (cooldown `0s` for existing tests; second instance for 429, as the key-set test does).

## Tasks & Acceptance

**Execution:**
- [x] `.../db/migration/V5__one_sync_in_flight.sql` -- fail superseded in-flight syncs, unique partial index, latest-per-customer index.
- [x] `domain/Sync.java`, `application/{SyncStore,RequestSync,SyncCoolingDownException}.java` -- admission rule.
- [x] `JdbcSyncStore.java` -- conditional insert, `latest`.
- [x] REST: `ProblemCode`, `ApiExceptionHandler`, `SyncController` -- 429 + `Retry-After`.
- [x] Config: `SyncProperties`, `SyncConfig`, `application.yaml`, compose, `.env.example`.
- [x] Tests: `RequestSyncTest`, `SyncTest`, `SyncPropertiesTest` (binds packaged yaml), `ApiExceptionHandlerTest`, new `SyncAdmissionIT` (real DB, MutableClock: in-flight, burst, other customer, cooldown, Clock-passed, FAILED, completion race, index refuses a 2nd row), `MigrationsIT`, `SyncApiIT`.
- [x] `deferred-work.md` -- close 6.1's dedup/rate-limit entry; add 6.2 review deferrals.

**Acceptance Criteria:**
- Given `./mvnw -pl ingestion-service -am verify`, then all unit and integration tests pass, including ArchUnit.

## Implementation Notes

- Implemented by the build agent directly (no separate implementation subagent), as in 6.1: it already held the investigation context.
- The port method is `last(UUID)` (not `latest`): the in-flight sync, else the one that ended last (`completed_at desc nulls first`). The admission `INSERT` and `last` share one SQL fragment (`LAST_OF_CUSTOMER`) so they cannot disagree on which sync is last.
- `SELECT_SYNCS` became a left join so a job without source rows is still read; otherwise the insert refused it while `last` returned empty and the request ended in 500 (found by review; the SyncApiIT cooldown test failed on it).
- `SyncApiIT` runs with `txagg.sync.cooldown=0s` because its tests reuse four demo customers; the 429 path is checked on a second instance with `60s`, sharing the helper with the key-set test.
- `SyncPropertiesTest` binds the packaged `application.yaml` for the cooldown default rather than a hand-copied map.

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Route / evidence |
|---|---|---|---|---|
| 1 | edge | Seeded sync without source rows: insert refuses, `last()` (inner join) empty, 3 retries, 500 | high | patch: left join in `SELECT_SYNCS`; `SyncAdmissionIT.aLastSyncWithoutSourceRows…`; first verify run failed exactly here |
| 2 | edge, blind | Retries exhausted → `IllegalStateException` → 500 | low | rejected: needs the last sync to end FAILED between steps three times running; unreachable in practice, fix adds a code path |
| 3 | edge, blind | App clocks of different instances skew cooldown / `Retry-After` | medium | defer: single instance today (as 6.1 #1); fix is DB `now()` or a cap |
| 4 | edge | Huge `txagg.sync.cooldown` overflows timestamps | low | rejected: operator misconfiguration; adding a max bound is new policy |
| 5 | edge, blind | V5 on a rolling deploy: a 6.1 instance can insert a duplicate between statements or after | medium | defer: single instance; stop-then-migrate is the deploy model today |
| 6 | edge | `truncate` of sync tables in shared-context IT | false | SyncStoreIT does the same; failsafe runs classes sequentially |
| 7 | edge | deferred-work.md not in diff | false | diff excluded `_bmad-output`; file is updated |
| 8 | edge | Spec says `latest`, code `last` | low | rejected (spec-only); noted above |
| 9 | blind | No `@ApiResponse` 429 / in-flight in OpenAPI | low | rejected: committed OpenAPI with 429 is Story 6.3's AC |
| 10 | blind | In-flight status code not asserted | false | `SyncApiIT.location()` asserts 202 on every in-flight answer |
| 11 | blind | `too-many-requests` not in `docs/problem-types.md` | low | rejected: query-api's `ProblemTypesDocTest` forbids codes outside its enum; Story 6.3 makes the doc shared (Design Notes) |
| 12 | blind | Generic code, sync-only detail | low | patch: detail made generic |
| 13 | blind | `theLastSyncToEndDecides…` passes without testing the rule | low | patch: earlier COMPLETE moved inside the cooldown |
| 14 | blind | "No lock is taken" inaccurate; exception message; needless `transient` | low | patch: Javadoc names the index wait; message reworded; `transient` removed |
| 15 | blind | 429 does not reference the sync that caused it | low | rejected: not required; adds surface |
| 16 | blind | Cooldown IT leaves rows; second context cost | low | rejected: random customer, no interference |
| 17 | blind | Proxy-based fake store matches method names as strings | low | rejected: test-only; rename fails the test loudly |
| 18 | blind | In-memory `last` lacks id tie-break | low | rejected: ties need identical instants; no test depends on it |
| 19 | verification-gap | `on conflict do nothing` only exercised by timing-dependent tests | medium | patch: deterministic test with an uncommitted insert on a second connection (`SyncAdmissionIT.aRequestThatMeetsAnotherOnesUncommittedSync…`) |

## Design Notes

Decisions taken without a human (delegated run): the 429 problem code is `too-many-requests`, defined in ingestion's `ProblemCode` only; listing it in `docs/problem-types.md` waits for Story 6.3, which makes that doc shared by both services. `ProblemCode.forStatus` stays identical to query-api's. Residual race: a sync inserted *and* completed by other requests between this statement's snapshot and its index check could be missed by the cooldown predicate; that needs a whole sync lifecycle inside one statement and is accepted.

## Verification

**Commands:**
- `./mvnw -pl ingestion-service -am verify` -- expected: BUILD SUCCESS
- `scripts/sonar-check.sh` -- expected: 0 issues

---
title: 'Story 6.3: Sync is proven end to end, with one token for two services'
type: 'feature'
created: '2026-11-20'
status: 'done'
baseline_commit: 'f4fa8d25fcd62575b01ee91949ad2ca35bb74921'
route: 'dispatch'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-6-context.md'
  - '{project-root}/_bmad-output/implementation-artifacts/spec-6-2-one-sync-at-a-time-with-a-cooldown.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Sync works inside `ingestion-service`'s ITs, but nothing proves against the running stack that one Keycloak token serves both services, that both refuse bad tokens identically, or that a sync's transactions reach `GET /transactions`. `too-many-requests` is missing from `docs/problem-types.md` (query-api's test forbids it) and ingestion has no committed OpenAPI description or README section.

**Approach:** Make `docs/problem-types.md` cover both services with a per-row "Served by" column that each service's test checks against its own enum; commit `docs/openapi/ingestion-service.json` checked by `SyncApiIT`; add a README sync section; add an e2e class that drives one token through both services, compares their refusals, and runs a COMPLETE and a PARTIAL sync.

## Boundaries & Constraints

**Always:**
- Story 6.3 of `epics.md` is the acceptance source.
- query-api changes only in `ProblemTypesDocTest` (row filter by the "Served by" column), nothing else.
- e2e reuses `Stack`, `Await`, `MockSources`, `Keycloak`, `WalkthroughIT.allTransactions`, `Prometheus`; new HTTP helpers go into `Stack` (ingestion URL, POST with headers).
- Sync cooldown for e2e set in `compose.e2e.yaml` (`TXAGG_SYNC_COOLDOWN: 0s`), never in `compose.yaml`.
- The e2e class is `@Isolated` and heals POS in `@AfterEach`; it leaves no Keycloak user behind (created/deleted by fixed username, deleted again before creating).
- Refusal comparison: same status, `Content-Type` `application/problem+json`, same body field names, same `type`, `title`, `detail` (only `instance` may differ).

**Never:**
- No migration, no change to `query-api` main code, `categoriser-service`, `contracts`, relay/lease/sync behaviour, or `sprint-status.yaml`.
- No README edits outside the new sync section.
- No e2e wait on wall-clock longer than the existing 2-minute deadlines.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| One token | demo user token | query-api `GET /transactions` 200; ingestion `POST /syncs` 202 | N/A |
| No token | none | both 401 `unauthenticated`, identical bodies | N/A |
| Wrong audience | txagg realm `admin-cli` token | both 401 `unauthenticated` | N/A |
| No `customer_id` | temp realm user via `txagg-cli` | both 403 `forbidden` | user deleted in `finally` |
| Expired | `exp` 1 h ago | 401 `unauthenticated` (each service's IT; Keycloak tokens last 15 min with 60 s skew) | N/A |
| COMPLETE | emit 2 per source, POST, poll | `COMPLETE`, emitted records listed by query-api | N/A |
| PARTIAL | POS `errorRate:1`, emit, POST | `PARTIAL`; POS `FAILED` with a `failureReason`; other three `DONE` and listed | heal POS after |

</frozen-after-approval>

## Code Map

- `docs/problem-types.md` -- add "Served by" column and `too-many-requests` (429, ingestion-service).
- `query-api/src/test/.../adapter/in/rest/ProblemTypesDocTest.java` -- ROW regex captures the column; keep rows naming `query-api`.
- `ingestion-service/src/test/.../adapter/in/rest/ProblemTypesDocTest.java` (new) -- rows naming `ingestion-service` equal its `ProblemCode`; every row names a service.
- `ingestion-service/.../adapter/in/rest/{SyncController,ProblemCode}.java` -- `@ApiResponse`s: 202 (created or in flight, `Location`), 429 (`Retry-After`), 403, 404; Javadoc.
- `ingestion-service/.../config/OpenApiConfig.java` -- `Problem` schema and shared refusals (400/401/403/406/500/503), written unlike query-api's (CPD).
- `ingestion-service/src/test/.../SyncApiIT.java` -- committed description equals generated (writes `target/openapi/ingestion-service.json` on diff); API-Version header and responses present; expired and wrong-audience tokens 401.
- `docs/openapi/ingestion-service.json` (new, generated).
- `.github/workflows/ci.yml` -- API tests step also runs `ingestion-service` (`SyncApiIT` was excluded from every CI step).
- `compose.e2e.yaml` -- `TXAGG_SYNC_COOLDOWN: 0s`.
- `e2e-tests/.../Stack.java` -- `ingestionService()`, `post(url, headers)`.
- `e2e-tests/.../SyncE2EIT.java` (new) -- the matrix rows above except Expired.
- `README.md` -- new "## Sync on demand" section.

## Tasks & Acceptance

**Execution:**
- [x] doc + both `ProblemTypesDocTest`s
- [x] OpenAPI responses, `SyncApiIT` checks, generated JSON committed
- [x] CI API step; `compose.e2e.yaml`
- [x] `Stack` helpers, `SyncE2EIT`
- [x] README sync section
- [x] `deferred-work.md` -- 6.3 review deferrals

**Acceptance Criteria:**
- Given `./mvnw -pl query-api,ingestion-service -am verify`, then all pass.
- Given the stack up with `compose.e2e.yaml`, when `./mvnw -pl e2e-tests -Pe2e verify` runs, then every e2e test passes.

## Implementation Notes

- Implemented by the build agent directly (no separate implementation subagent), as in 6.1 and 6.2: it already held the investigation context.
- 401/403 from the security handlers carry no `instance`; the e2e comparison drops `instance` where present and compares the rest of the body.
- The e2e stack ran under its own compose project (`COMPOSE_PROJECT_NAME` in the local `.env`) so it started on fresh volumes without touching another agent's stack's volumes.
- `SyncApiIT` was in no CI step (`*ApiIT` excluded from the integration step, API step only `query-api`); the API step now also runs `ingestion-service`.

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Route / evidence |
|---|---|---|---|---|
| 1 | blind, edge | POS breaker wait only at the end of a passing PARTIAL test; COMPLETE test can meet POS open after an earlier class | medium | patch: heal + await breaker closed in `@BeforeEach` and `@AfterEach` |
| 2 | verif-gap, blind | "Same title/detail in both services" checked only for 401/403 | medium | patch: e2e compares 404, 400 (API-Version 2), 405, 406 bodies too (all four verified identical live first) |
| 3 | edge | `allSatisfy` passes on an empty `sources` | low | patch: `hasSize(4)` |
| 4 | edge | missing/blank status counts as ended | low | patch: wait for a terminal status |
| 5 | blind | 401 comparison ignores `WWW-Authenticate` | low | patch: compared in `assertSameProblem` |
| 6 | blind | intro list of token refusals incomplete; `invalid-parameter` row unexplained for ingestion | low | patch: doc wording |
| 7 | blind | Problem schema example is `too-many-requests` | low | patch: `unauthenticated` |
| 8 | blind | README "follow" comment shows one call; README claims the sync's records | low | patch: wording |
| 9 | blind | e2e cannot prove the sync (not the 5 s poll) fetched the records | low | defer: AC only asks for the records listed; `SyncApiIT` proves no-poll ingestion |
| 10 | blind | deferred-work not updated, spec status | false | done in this pass (diff taken mid-step) |
| 11 | blind, edge | query-api doc filter drops misspelt/malformed rows silently | false | a dropped row makes the enum equality fail in at least one service's test (each code is served by one) |
| 12 | blind | ingestion doc test lacks query-api's "no spelt type" check | low | rejected: no such literal exists; adds code |
| 13 | blind | `refuse` shares one `Content` object and overwrites declared error content | low | rejected: serialised once; overwriting is the intent (annotations declare no content) |
| 14 | blind | 5 master-realm token grants per forbidden test | low | rejected: test-only, ~1 s |
| 15 | blind | root lookup repeated in ingestion `ProblemTypesDocTest` | low | rejected: `ComposeFile` is in another package; 4 lines |
| 16 | blind | spec's two e2e commands differ | low | rejected: spec-only |
| 17 | blind | OpenAPI checks thin | false | `theCommittedDescriptionIsTheGeneratedOne` pins the whole JSON |
| 18 | edge | 202 without Location / no `parameters` give unclear failures | low | rejected: failure still fails loudly |
| 19 | (build) | ECS log lines with `syncId` dropped (duplicate MDC + key-value) | medium | defer: pre-existing since 6.1 |
| 20 | (design) | expired token not compared in one e2e request | low | defer: Keycloak 15-min tokens + 60 s skew; per-service ITs |

## Design Notes

Decisions taken without a human (delegated run): expired tokens are proven per service in ITs, not e2e, since Keycloak can only issue 15-minute tokens and both services allow 60 s skew; wrong audience uses the realm's built-in `admin-cli` client, which carries neither the `txagg-api` audience nor `customer_id`. e2e cooldown is 0 s so reruns and the two sync tests do not meet `429`; the 429 itself is proven in `SyncApiIT`.

## Verification

**Commands:**
- `./mvnw -pl query-api,ingestion-service -am verify` -- expected: BUILD SUCCESS
- `docker compose -f compose.yaml -f compose.e2e.yaml up -d --wait --build && ./mvnw -pl e2e-tests -am -Pe2e verify` -- expected: BUILD SUCCESS
- `scripts/sonar-check.sh` -- expected: 0 issues

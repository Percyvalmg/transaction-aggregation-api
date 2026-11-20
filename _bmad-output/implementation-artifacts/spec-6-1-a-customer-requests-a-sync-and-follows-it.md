---
title: 'Story 6.1: A customer requests a sync and follows it'
type: 'feature'
created: '2026-11-20'
status: 'done'
baseline_commit: '6ec6f4c62e2936353f2d03392331d7fee8c8c066'
route: 'dispatch'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-6-context.md'
  - '{project-root}/docs/adr/0003-the-sync-api-lives-in-ingestion-service.md'
  - '{project-root}/docs/adr/0013-api-version-in-a-request-header.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** A customer can only wait for the next scheduled poll; `ingestion-service` has no API, no token check and no notion of a sync.

**Approach:** Make `ingestion-service` an OAuth2 resource server mirroring `query-api` (copied entry point, denied handler, problem bodies, API versioning, public Swagger UI), add `sync_job`/`sync_source_status`, and serve `POST /syncs` and `GET /syncs/{id}`. A sync runs the existing `FetchSourceForCustomer` unit once per source on its own thread, retrying a claimed cursor, and becomes `COMPLETE`/`PARTIAL` once the relay has published past the highest outbox id its `DONE` sources wrote.

## Boundaries & Constraints

**Always:**
- Story 6.1 of `epics.md` is the acceptance source; every criterion applies.
- One code path: the sync calls `FetchSourceForCustomer.run(source, customerId)`; a `NOT_CLAIMED` outcome is retried every `txagg.sync.claim-retry-interval` (default 1s) until `txagg.sync.source-wait` (default 30s) passes → `FAILED`/`TIMEOUT`. Deadline measured with the injected `Clock`.
- `UnitOutcome` gains the unit's highest outbox id and its failure cause; `IngestionStore.storePage` returns inserted count plus highest outbox id. Polling behaviour unchanged.
- `failureReason`: breaker/bulkhead refusal anywhere in the cause chain → `REJECTED`; HTTP connect/response timeout (adapters now throw `SourceTimeoutException`, still transient) → `TIMEOUT`; anything else → `SOURCE_UNAVAILABLE`. One classifier in `adapter.out.source`, behind an `application` port; the metrics adapter reuses it.
- Overall status: any source `IN_PROGRESS` → `IN_PROGRESS`; all `FAILED` → `FAILED` at once; else `COMPLETE` (no `FAILED`) or `PARTIAL` once no outbox row with id ≤ max(`DONE` sources' highest id) is pending and unparked. A periodic completion check (`txagg.sync.completion-check-interval`, default 1s) sets it with `completed_at` from the `Clock`.
- On start-up, before the web server serves, every `IN_PROGRESS` sync and its `IN_PROGRESS` sources become `FAILED` (sources with no `failureReason`: none of the three codes is true).
- Customer from `customer_id` claim only; not in `customer_registry` → `403 forbidden` problem, nothing created. Unknown, other customer's or non-UUID id → `404 not-found`. No token → `401`.
- Response: `{id, status, requestedAt, completedAt, sources:[{source, status, failureReason}]}`, nulls written, times ISO 8601 at `txagg.business-zone` (default `Africa/Johannesburg`). `POST` answers `202`, `Location: /syncs/{id}`, same body.
- Problem codes and bodies identical to `query-api`'s (copied enum); no new code, so `docs/problem-types.md` stays valid.
- Logs and spans of a sync carry only `syncId`, `customerId`, `source` (MDC + observation keys).

**Never:**
- No change to `query-api`, `categoriser-service`, `contracts`, `sprint-status.yaml`, the relay's behaviour, or the cursor lease rules.
- No unique index on in-flight syncs, no cooldown, no `429` (Story 6.2); no committed `docs/openapi` ingestion description, README sync section or e2e test (Story 6.3).
- No customer registration on demand; no `GET /syncs` list; no clean-up of sync rows.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Happy | registered token, `POST /syncs` | 202 + Location, all sources `IN_PROGRESS`; later all `DONE`, then `COMPLETE` after relay | N/A |
| One source fails | POS `failNext` | POS `FAILED` `SOURCE_UNAVAILABLE`, others `DONE`, overall `PARTIAL` | N/A |
| Breaker open / bulkhead full | refusal | source `FAILED` `REJECTED` | N/A |
| Response timeout | source hangs | source `FAILED` `TIMEOUT`; others not delayed | N/A |
| Cursor held | lease held by another unit | source `IN_PROGRESS` while retrying; then own unit's outcome | `FAILED` `TIMEOUT` after source-wait |
| All fail | every source fails | `FAILED` without waiting for the relay | N/A |
| Unpublished rows | all `DONE`, rows pending | `IN_PROGRESS` until relay passes highest id | parked rows count as passed |
| Unregistered | token customer not in registry | 403 problem, no row | N/A |
| Foreign/unknown id | other customer's or random id, or `abc` | 404 problem | N/A |
| Restart | sync `IN_PROGRESS` at kill | sync and unfinished sources `FAILED` | N/A |

</frozen-after-approval>

## Code Map

- `ingestion-service/.../application/FetchSourceForCustomer.java`, `UnitOutcome.java`, `IngestionStore.java` -- the one unit; outcome gains `lastOutboxId`, `failure`; `storePage` returns `StoredPage`.
- `.../adapter/out/persistence/JdbcIngestionStore.java` -- insert CTE `returning id`; fakes in `test/.../application/fakes/InMemoryIngestionStore.java` and `*StoreIT`/`OutboxRelayIT` call sites.
- `.../adapter/out/source/{card,eft,cashvoucher,pos}/*TransactionSource.java`, `SourceFailures.java` -- `RestClientException` catch → timeout-aware exception.
- `.../adapter/out/metrics/MicrometerIngestionMetrics.java` -- `outcomeOf` delegates to the classifier.
- `.../config/IngestionConfig.java` -- wiring pattern (beans, conditional schedulers); `application.yaml` (`spring.task.scheduling.pool.size: 1` → 2).
- `query-api/.../config/SecurityConfig.java`, `adapter/in/rest/{Problems,ProblemCode,ApiExceptionHandler,ProblemErrorController,CurrentCustomer}.java`, `config/OpenApiConfig.java`, `application.yaml` (`spring.security…`, `spring.mvc.apiversion…`, `springdoc`) -- copy into ingestion (read-only here).
- `query-api/src/test/.../TestTokens.java`, `ApiContext.java` -- copy pattern for ingestion API IT.
- `ingestion-service/src/test/.../IngestionDatabase.java` -- add unused `txagg.auth.*` so every context binds; `MigrationsIT.TABLES` gains the two tables.
- `compose.yaml`, `.env.example` -- ingestion gets `TXAGG_AUTH_*`, `TXAGG_SYNC_*`, `TXAGG_BUSINESS_ZONE`.

## Tasks & Acceptance

**Execution:**
- [x] `ingestion-service/pom.xml` -- add resource-server and springdoc starters.
- [x] `.../db/migration/V4__sync.sql` -- `sync_job`, `sync_source_status` with checks; partial index on in-progress jobs.
- [x] `.../domain/{SyncStatus,SourceSyncStatus,SyncFailureReason,SyncSource,Sync}.java` -- states and the overall-status rule.
- [x] `.../application/{SyncStore,SyncDispatcher,FailureReasons,RequestSync,FindSync,RunSyncSource,CompleteSyncs,CustomerNotRegisteredException,StoredPage}.java` -- use cases and ports; extend `UnitOutcome`, `IngestionStore`, `FetchSourceForCustomer`.
- [x] `.../adapter/out/persistence/JdbcSyncStore.java`, `JdbcIngestionStore.java` -- JDBC.
- [x] `.../adapter/out/source/{SourceTimeoutException,SourceFailureReasons}.java` + four adapters + `SourceFailures` -- timeout and classification.
- [x] `.../adapter/in/scheduler/{SyncWorkers,SyncCompletionScheduler}.java` -- virtual-thread per source with observation + MDC; periodic completion.
- [x] `.../adapter/in/rest/{SyncController,SyncView,CurrentCustomer,Problems,ProblemCode,ApiExceptionHandler,ProblemErrorController}.java`; `.../config/{SecurityConfig,OpenApiConfig,SyncConfig,SyncProperties}.java`; `application.yaml` -- API, security, wiring, start-up recovery.
- [x] Tests: unit (`RunSyncSourceTest`, `RequestSyncTest`, `CompleteSyncsTest`, `SyncTest`, `SourceFailureReasonsTest`, `SyncViewTest`, adapter timeout tests, updated fakes), `SyncStoreIT`, `SyncApiIT` (scheduler off, relay on with Kafka + registry, demo profile, mock image), `MigrationsIT`, `PlatformIT` props.
- [x] `compose.yaml`, `.env.example` -- variables.

**Acceptance Criteria:**
- Given the IT with the scheduler off, when records are emitted, `POST /syncs` is called and the sync reaches `COMPLETE`, then the new transactions are stored and their outbox rows published.
- Given `ingestion-service` security config, then it matches `query-api`'s properties, handlers and public paths, and `/swagger-ui.html` and `/v3/api-docs` answer without a token.
- Given `./mvnw verify` on ingestion-service, then every unit and integration test passes, including ArchUnit.

## Implementation Notes

- Implemented by the build agent directly (no separate implementation subagent): it already held the investigation context.
- `UnitOutcome` gained `lastOutboxId` and `failure`; `IngestionStore.storePage` returns `StoredPage`. Polling ignores both, so the on-demand path and the poll path still run the one `FetchSourceForCustomer`.
- Adapter read timeouts now raise `SourceTimeoutException`, so a sync can report `TIMEOUT`; `MicrometerIngestionMetrics` classifies with the same `SourceFailureReasons.classify`.
- `txagg.sync.recovery.enabled` (default true) exists only so `MigrationsIT` can start the service at a Flyway target before V4.
- A `DONE` source records at least the highest outbox id of its customer and source at the moment it ends, so rows a scheduled poll stored just before the sync's own unit ran also hold the sync until published.
- Test counts at verify: contracts 25, ingestion-service 412 unit + 156 IT, all green.

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Route / evidence |
|---|---|---|---|---|
| 1 | blind, edge, gap | Restart recovery fails every IN_PROGRESS sync, including another replica's | medium | defer: single ingestion instance in compose today; multi-instance needs an owner or lease column |
| 2 | blind, edge | A source whose `endSource` write fails stays IN_PROGRESS until restart; no sweep | medium | defer: needs a max-age sweep design (AD-11 has none) |
| 3 | edge | `RequestSync` dispatch-failure path rethrows when its own `endSource` fails | low | defer with #2: same DB-outage root; rare |
| 4 | blind, edge | No per-customer dedup, rate limit or worker cap on `POST /syncs` | medium | defer: not in story intent; needs a product decision (reuse vs 429) |
| 5 | blind, edge | Parked outbox rows count as published, so COMPLETE can include a parked row | low | patch (docs): deliberate design note; `SyncStatus.COMPLETE` Javadoc now says so |
| 6 | blind, edge | Restart-failed source has null `failureReason`, contradicting "Set when FAILED" | low | patch (docs): deliberate design; schema text now names the restart case |
| 7 | blind | `TIMEOUT` covers both adapter timeout and cursor wait | low | rejected: AD-11 names TIMEOUT for both; no user harm shown |
| 8 | blind | Interrupt during `unit.run` at shutdown recorded as SOURCE_UNAVAILABLE | medium | patch: `RunSyncSource` records nothing when interrupted; covered by `SyncWorkersTest` |
| 9 | blind | `ApiExceptionHandler.logFailure` cause walk unbounded on 2-cycles | low | patch: bounded at 16 like other walkers |
| 10 | blind | Path id accepts upper-case UUID while claim rejects it | low | rejected: path id case-insensitivity has no tenancy effect (lookup also filters by customer) |
| 11 | blind | No `Retry-After` / `Cache-Control` on sync responses | low | rejected: not required by AC; added complexity |
| 12 | blind | OpenAPI server URL hard-coded to 8081 | low | rejected: matches query-api's pattern; Swagger only |
| 13 | blind | Completion scheduler lacks an enabled switch | low | rejected: tests set a long interval; no runtime harm |
| 14 | blind | Completion check runs one `publishedThrough` per sync; global backlog couples customers | low | rejected: bounded by in-progress syncs; acceptable at this scale |
| 15 | blind | No retention on sync tables | low | defer: housekeeping, outside intent |
| 16 | blind | Metrics adapter calls `SourceFailureReasons.classify` statically | low | rejected: both are `adapter.out`; ArchUnit passes; no named divergence |
| 17 | blind | `docs/problem-types.md` not updated | false | codes identical to query-api's, already listed |
| 18 | edge | `requestedAt` in 202 has nanos, DB keeps micros | low | patch: `RequestSync` truncates to micros |
| 19 | edge | DB failure in a unit reported as SOURCE_UNAVAILABLE | low | defer: needs a new reason code (contract change) |
| 20 | edge | Spec names `SourceFailureClassifier` | low | rejected (spec-only fix); names corrected in Tasks |
| 21 | gap | Copied REST error/auth contract untested in ingestion | medium | patch: ported `ApiExceptionHandlerTest`, `ProblemErrorControllerTest`; `SyncApiIT` adds non-canonical claim 403 and key-set-unreachable 503 |
| 22 | gap | `SyncWorkers` observation, MDC, shutdown untested | medium | patch: `SyncWorkersTest` |
| 23 | gap (other) | Sync goes COMPLETE at once when a poll stored the rows just before (lastOutboxId 0) | medium | patch: `JdbcSyncStore.endSource` floors a DONE source's id at its customer+source max outbox id; `SyncStoreIT` covers |

## Design Notes

Decisions taken without a human (delegated run): sync covers every wired source; restart-failed sources carry no `failureReason`; parked outbox rows count as published-past so a parked row cannot pin a sync forever; a non-UUID path id is `404`, not `400`; `POST` returns the sync body as well as `Location`; completion is a periodic check rather than a thread waiting per sync, so no thread is held while Kafka is down.

## Verification

**Commands:**
- `./mvnw -pl ingestion-service -am verify` -- expected: BUILD SUCCESS
- `scripts/sonar-check.sh` -- expected: 0 issues on changed files

# Epic 6 Context: On-demand sync

<!-- Compiled from planning artifacts. Edit freely. Regenerate with compile-epic-context if planning docs change. -->

## Goal

A customer can ask for their own data to be refreshed now (`POST /syncs`) and follow its progress per source (`GET /syncs/{id}`), instead of waiting for the next scheduled poll. Sync lives in `ingestion-service`, reuses the one ingestion unit of work, allows one sync in flight per customer and enforces a cooldown between syncs, so sources are not flooded and the customer always gets one clear answer.

## Stories

- Story 6.1: A customer requests a sync and follows it
- Story 6.2: One sync at a time, with a cooldown
- Story 6.3: Sync is proven end to end, with one token for two services

## Requirements & Constraints

- `POST /syncs` returns `202` with `Location: /syncs/{id}` before any source is fetched; the sync covers only the token's customer.
- `GET /syncs/{id}` reports overall status plus one entry per source (`IN_PROGRESS`, `DONE`, `FAILED`). Overall: `IN_PROGRESS`; `COMPLETE` (all sources `DONE` and the sync's outbox rows published); `PARTIAL` (at least one `DONE` and one `FAILED`, `DONE` sources' rows published); `FAILED` (every source `FAILED`). "Complete" means ingested and published, not categorised.
- A per-source failure carries a `failureReason` code only: `SOURCE_UNAVAILABLE`, `TIMEOUT`, `REJECTED`. No free text.
- At most one in-flight sync per customer; a request while one is in flight returns `202` with that sync's `Location` (Story 6.2).
- Cooldown (`txagg.sync.cooldown`, default 60 s) starts when a sync ends `COMPLETE` or `PARTIAL`; `FAILED` starts none. Inside it: `429` problem details with `Retry-After` in whole seconds, rounded up (Story 6.2).
- A token whose customer is not in the customer registry gets `403`; customers are never registered on demand.
- Another customer's sync, or an unknown id, is `404`. No token is `401`. All errors are RFC 9457 `application/problem+json`, including `401` and `403`.
- Sync rows are kept forever; no clean-up job and no `GET /syncs` list.
- Logs, spans and metric tags carry only ids (sync, customer), source and codes; no personal data.
- Timestamps stored UTC, presented with the business-zone (`Africa/Johannesburg`) offset; time comes from an injected `Clock`.

## Technical Decisions

- One ingestion unit of work, "fetch one source for one customer from its cursor"; scheduled polling and sync both call that one application use case. No second code path.
- A unit claims its cursor row with a lease (`locked_until`); a failed claim means the unit does not run. When a sync finds the cursor claimed by a scheduled unit it reports the source `IN_PROGRESS`, retries the claim at a short interval, then runs its own unit; no claim within `txagg.sync.source-wait` (default 30 s) means `FAILED` / `TIMEOUT`.
- Sources run on independent executions so a hung source cannot delay others; each adapter has its own breaker, bulkhead and timeouts.
- Sync completion is tied to the outbox: each source unit records the highest outbox id it wrote; the sync is `COMPLETE`/`PARTIAL` once the relay has published past it. Relay behaviour does not change.
- One in-flight sync per customer is enforced by a unique partial index on `sync_job`, not application locking (Story 6.2).
- `ingestion-service` becomes an OAuth2 resource server mirroring `query-api`: same `jwk-set-uri`, `issuer-uri`, `audiences=txagg-api`; its own copies of the authentication entry point and access-denied handler producing identical problem bodies; same API versioning properties (`spring.mvc.apiversion.use.header=API-Version`, `spring.mvc.apiversion.default=1`). Service modules share only `contracts`, so these are copies.
- Tables in the `ingestion` schema: `sync_job`, `sync_source_status`, snake case, singular names; plain JDBC (`JdbcClient`); Flyway per service.
- Hexagonal packages: REST in `adapter.in.rest`, use cases in `application`, persistence in `adapter.out.persistence`; ArchUnit enforces.

## Cross-Story Dependencies

- Builds on Epic 1/2: the per-(source, customer) cursor unit of work, cursor lease, outbox relay, customer registry, and the four source adapters with resilience.
- Story 6.2 adds the unique partial index and cooldown on top of 6.1's `sync_job`; 6.1's create path must leave room for "return the in-flight sync" and `429`.
- Story 6.3 adds the shared `docs/problem-types.md`, `docs/openapi` description for ingestion, README sync section and the e2e sync tests; 6.1's problem `type` codes must match `query-api`'s.

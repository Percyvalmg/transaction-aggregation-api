---
title: 'Story 7.2: The docs tell the production story'
type: 'chore'
created: '2026-11-21'
status: 'done'
baseline_commit: '360d8a3c7705cd88b3aaa3ebc7c3c2f2abe652b2'
route: 'dispatch'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-7-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** A reviewer preparing interview questions cannot see from `docs/` how the design would run in production, how personal data would be handled, or what comes next; four planning decisions with rejected alternatives have no ADR; and the C4 and ADR documents were written before the build, so some no longer match the code.

**Approach:** Add `docs/data-protection.md` and `docs/production.md` (AWS target and next steps), add ADRs 0014 to 0017 in the existing format and index, and correct drift in `docs/c4` and `docs/adr` against the code on `main` (Epics 1 to 4 and 6, Stories 5.1 and 5.2 built; 5.3 search, 5.4 override and 7.1 tracing not built).

## Boundaries & Constraints

**Always:** Describe only what the code does today; mark unbuilt work as unbuilt. Every port, topic, schema, service name and property quoted is taken from `compose.yaml`, `contracts` or the service code. Keep the ADR format: `# NNNN. Title`, `- Status:`, `- Date:`, Context, Decision, Alternatives considered (table), Consequences. Plain, direct prose.

**Never:** No code, migration or test changes. Do not edit `docs/problem-types.md` or `docs/openapi/*` (no API change) or README sections other than the closing docs line (Story 5.4 is editing the README in parallel). No Terraform. Do not claim the single end-to-end trace is proven (Story 7.1).

</frozen-after-approval>

## Code Map

- `docs/adr/README.md`, `docs/adr/0001..0013-*.md` -- ADR format and index table (`# | Decision | Tested`); "Tested" means checked in a 2026-11-16 spike.
- `docs/c4/context.md`, `docs/c4/container.md` -- Mermaid diagrams; container.md ends with an AWS table that moves to `docs/production.md`.
- `compose.yaml` -- 9 containers incl. `otel-lgtm` (Grafana 3000), host ports query-api 8080, ingestion 8081, mock-sources 8082, Keycloak 8180; one KRaft broker, `TXAGG_KAFKA_REPLICATION_FACTOR` default 1.
- `contracts/src/main/resources/txagg-kafka.properties` -- `acks=all`, `enable.idempotence=true`, shared by every service.
- DLTs: `txagg.transaction.ingested.v1.txagg.categoriser.dlt` (`CategorisedEventsConfig`), `txagg.transaction.ingested.v1.txagg.query.dlt` and `txagg.transaction.categorised.v1.txagg.query.dlt` (`ReadModelConfig`).
- `ingestion-service/.../db/migration/V3__outbox_parking.sql`, `OutboxProperties.maxAttempts` (default 5) -- relay parks a row after repeated row-specific failures; ADR 0005 does not say so (drift).
- `ingestion-service/.../domain/SyncStatus.java`, `SourceSyncStatus.java`, `SyncFailureReason.java`; V5 `sync_job_one_in_flight_ux` -- sync status model.
- `categoriser-service/.../domain/MccStrategy.java`, `KeywordStrategy.java`, `StrategyOrder.java` (slot 100 reserved for per-customer merchant rules, MCC 200, KEYWORD 300, FALLBACK last); only the card adapter fills `mcc`.
- `JdbcClient` used in all three services; no JPA dependency in any pom.
- `query-api` -- no `ILIKE`/`q` parameter and no V6 migration yet: search is not built. No override endpoint yet (Story 5.4). `Transition` already ignores categorised events for `OVERRIDDEN` rows.
- `KafkaOutboxRelay` sets the stored `traceparent` as a header; the single trace is not yet verified (Story 7.1).
- Planning sources: `_bmad-output/planning-artifacts/epics.md` (Epic 1 decisions, Epic 3/5/6 decisions, Story 7.2), `ARCHITECTURE-SPINE.md` (Environments, Deferred).

## Tasks & Acceptance

**Execution:**
- [x] `docs/data-protection.md` -- new: synthetic data, POPIA, minimisation, retention, encryption, access, what was not built.
- [x] `docs/production.md` -- new: AWS target (with Kafka settings in every environment) and next steps.
- [x] `docs/adr/0014..0017-*.md` -- new ADRs: JDBC over JPA; overall sync status; strategy chosen by presence of `mcc`; search technique (accepted, not built).
- [x] `docs/adr/README.md` -- index rows 0014-0017; link production and data-protection docs.
- [x] `docs/adr/0005-*.md` -- record outbox row parking.
- [x] `docs/c4/container.md`, `docs/c4/context.md` -- add OTLP backend, full topic names and DLTs, host ports; mark override and search as not built; replace AWS table with link to `docs/production.md`.
- [x] `README.md` -- closing line only: link data protection and production docs.
- [x] `ARCHITECTURE-SPINE.md` -- mark Open Question row 2 closed.
- [x] `deferred-work.md`, `sprint-status.yaml` -- Story 7.2 section; epic-7 in-progress, 7-2 done.

**Acceptance Criteria:**
- Given `docs/data-protection.md`, when read, then every point of the story's first criterion is present and retention jobs, erasure/export endpoints and field-level encryption are named as not built.
- Given `docs/production.md`, when read, then MSK RF 3 / min ISR 2, RDS, ECS per deployable, ALB `/syncs` to ingestion and the rest to query-api, `acks=all` plus idempotence everywhere and one broker in compose are stated, and the eight next steps are named.
- Given the ADR index, when read, then 0014-0017 are listed and each file follows the existing format.
- Given the C4 and ADR documents, when compared with `compose.yaml` and the code, then no statement contradicts them.
- Given `OpenApiDocumentIT` and `SyncApiIT`, when run, then both pass with the committed descriptions unchanged.

## Implementation Notes

- Implemented directly by the build agent rather than a fresh subagent: the work is documentation whose accuracy rests on the code reading already done in planning.
- Checkpoint 1 auto-approved: delegated run whose instructions cover the whole story through PR.
- Drift corrected: container diagram lacked the OTLP backend (`otel-lgtm`), full topic names, the three dead-letter topics, host ports and the registry's PostgreSQL schema, and described overrides as built; ADR 0005 did not record outbox row parking (V3, `txagg.outbox.max-attempts`) or the `traceparent` header; context diagram did not mark the override as unbuilt. AWS table moved from container.md to `docs/production.md`.
- Other ADRs (0001-0004, 0006-0013) checked against the code and left unchanged.
- Closed deferred item: spine Open Questions row 2. Added two Story 7.2 deferred items.

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Evidence / route |
|---|---|---|---|---|
| 1 | verification-gap | No gaps; docs-only diff | false | No code consumes the changed docs. |
| 2 | edge-case | ADR 0015 omits start-up recovery ending syncs FAILED with DONE sources | medium | `CompleteSyncs.failInterrupted` / `JdbcSyncStore.failInProgress`. Patched. |
| 3 | edge-case | ADR 0015 says every FAILED source has a failureReason | medium | `failInProgress` sets `failure_reason = null`. Patched. |
| 4 | edge-case | COMPLETE/PARTIAL claim rows published; parked rows excluded | medium | V3 parking, `SyncStatus` javadoc. Patched in table and consequences. |
| 5 | blind | context.md diagram edge still says "overrides a category" | medium | Line 15 contradicted the table. Patched. |
| 6 | blind | "Nothing is deleted" wrong for Kafka default retention | medium | No retention override in compose; broker default 7 days. Patched. |
| 7 | blind | DLTs and Kafka missing from data-protection and erasure | low | Patched. "Outbox payload" part false: outbox has no payload column. |
| 8 | blind | Parked rows not called out; no metric | medium | Patched in ADR 0015 and production.md metrics line. |
| 9 | blind | Trigram index cannot serve 2-char `q` | medium | pg_trgm needs 3 chars. Patched ADR 0017 and production.md. |
| 10 | blind | ADR 0015 missing recovery | medium | Same as 2. |
| 11 | blind | POPIA organisational duties missing | low | One sentence added, scoped to the bank. |
| 12 | blind | Description may hold third-party personal info | low | Patched minimisation row. |
| 13 | blind | README docs line lacks openapi and problem types | low | Patched (closing line only). |
| 14 | blind | Spine closure note vague | low | Named the four tests, CI steps and date. |
| 15 | blind | "being built" wording goes stale | low | production.md now says "not built yet"; container.md projection fact kept (true in code). |
| 16 | blind | Operator row claims health of every service | low | categoriser has no host port. Patched. |
| 17 | blind | ADR 0014-0017 dates and status value | false | Index explains decision date vs write-up; status line is explicit. Rejected. |
| 18 | blind | AWS target gaps (backups, Flyway concurrency, WAF, audience var) | low | Backups and audience patched; audience has no env var (fixed in `application.yaml`). Rest rejected as beyond the AC. |
| 19 | blind | No docs-vs-code drift test added | low | Already recorded in deferred-work (Story 7.2 section). Rejected for this story. |

## Verification

**Commands:**
- `./mvnw -B -pl query-api,ingestion-service -am verify -Dtest=ProblemTypesDocTest -Dit.test='OpenApiDocumentIT,SyncApiIT' -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false` -- expected: BUILD SUCCESS.

**Manual checks:**
- Every relative link in the changed docs resolves to an existing file.

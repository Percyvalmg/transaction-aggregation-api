---
title: 'Story 2.5: An operator sees outcomes per source, and isolation is proven end to end'
type: 'feature'
created: '2026-11-18'
status: 'done'
baseline_commit: 'dad33bc4291ae8ccce15f3a21a47fc062c0558d8'
route: 'dispatch'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-2-context.md'
  - '{project-root}/docs/adr/0007-resilience4j-for-source-adapter-resilience.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Sources are isolated (2.4) but an operator can only tell which one is unhealthy by reading logs, and nothing proves isolation and recovery against the running stack.

**Approach:** Count each ingestion unit's outcome, stored records and normalisation rejections per source through an application port implemented with Micrometer (exported over OTLP with the Resilience4j instance metrics), then add an `e2e-tests` isolation-and-recovery test, an all-four-sources check and a README "what to observe" section.

## Boundaries & Constraints

**Always:**
- Story 2.5 of `epics.md` is the acceptance source; every criterion applies.
- Meters (Micrometer counters): `txagg.ingestion.units` tags `source`, `outcome` ∈ `success|failure|rejected`; `txagg.ingestion.records.ingested` tag `source` (newly stored rows); `txagg.ingestion.records.rejected` tag `source` (records skipped by normalisation). `source` tag = `Source` enum name. No other tags; never customer id, description, card reference.
- `outcome=rejected` = the fetch was refused by the source's breaker or bulkhead (`CallNotPermittedException`, `BulkheadFullException`); any other failure of a claimed unit = `failure`; a unit that read to the end = `success`. `NOT_CLAIMED` counts nothing. A failed claim counts `failure`.
- Record counters move only after a page commits, so a failed page is not counted twice.
- `application` declares the port (e.g. `IngestionMetrics`); its Micrometer adapter lives in `adapter.out.metrics` and is the only place that classifies rejection, so `domain`/`application` import neither Micrometer nor Resilience4j. `FetchSourceForCustomer` records (Epic 6 sync reuses it).
- Resilience4j circuit-breaker and bulkhead metrics for the four instances are registered through Micrometer (starter auto-binding) and exported over OTLP with the counters.
- E2E isolation test (`e2e-tests`, profile `e2e`): fail one source (POS) via `PUT /admin/sources/POS/faults`; emit new records for all four sources via the mock emit endpoint; assert the other three's new records appear in `GET /transactions` and their `success` counters rise while POS's `failure`/`rejected` rises; then `DELETE` the fault and assert POS's accumulated records appear, each id exactly once, with no manual step. Always resets the fault in teardown.
- E2E all-sources test: a demo customer's `GET /transactions` grouped by `source` holds `CARD`, `EFT`, `CASH_VOUCHER`, `POS`.
- `compose.e2e.yaml` may shorten poll interval, breaker open wait and OTLP step so the suite finishes in a few minutes; `compose.yaml` defaults unchanged.
- Decision (human, planning): the e2e test and the README read counters through Grafana's Prometheus datasource proxy on the published Grafana port (`GET http://localhost:3000/api/datasources/proxy/uid/prometheus/api/v1/query?query=…`, anonymous in otel-lgtm); `compose.e2e.yaml` shortens the OTLP step; assertions poll until a deadline. Actuator exposure stays probes only.
- README sources section: how to fail and heal a source and what to observe (counter names, tags, breaker state, where to read them), commands that work as written.

**Never:**
- No change to `TransactionSource`, `IngestionStore`, adapters' resilience config or 2.4's transient/non-transient rules; no migration.
- No metric tag beyond `source`, `outcome`, Resilience4j's own instance `name`/`kind`/`state`.
- No `docker compose stop` of `mock-sources` to fail a source (faults go through the admin endpoint).

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Success | unit reads 2 pages, 5 stored, 1 rejected | units{success}+1, ingested+5, rejected+1 | N/A |
| Transient failure | fetch throws after retries | units{failure}+1; pages committed before still counted | N/A |
| Breaker open | `CallNotPermittedException` | units{rejected}+1 | N/A |
| Bulkhead full | `BulkheadFullException` | units{rejected}+1 | N/A |
| Non-transient | `NonTransientSourceException` | units{failure}+1 | N/A |
| Not claimed | lease held elsewhere | no counter moves | N/A |
| Store fails mid-unit | `storePage` throws | units{failure}+1; that page not counted | N/A |

</frozen-after-approval>

## Code Map

- `ingestion-service/.../application/FetchSourceForCustomer.java` -- add port param; record outcome in `run` (claim-failure, `SUCCEEDED`, catch), records after each `storePage`.
- `ingestion-service/.../application/` -- new port `IngestionMetrics` (+ a no-op for tests if useful).
- `ingestion-service/.../adapter/out/metrics/MicrometerIngestionMetrics.java` (new) -- counters; `instanceof CallNotPermittedException|BulkheadFullException` → `rejected`. `adapter.out` already allowed to import R4j (ArchUnit `coreIsFreeOfInfrastructureLibraries` covers core only).
- `ingestion-service/.../config/IngestionConfig.java` -- pass `MeterRegistry` adapter to `FetchSourceForCustomer`.
- `ingestion-service/src/test/.../application/FetchSourceForCustomerTest.java` -- matrix rows with a recording fake port.
- `ingestion-service/src/test/.../SourceIsolationIT.java` -- reuse to assert counters + R4j meters (`resilience4j.circuitbreaker.state{name=pos}`, `resilience4j.bulkhead.available.concurrent.calls`) via `MeterRegistry`; assert no meter of `txagg.ingestion.*` carries a tag outside `source`/`outcome`.
- `ingestion-service/.../application/PollRegisteredCustomers.java` -- unchanged except constructor wiring if needed.
- `e2e-tests/.../{Stack,WalkthroughIT,DemoCustomersIT}.java` -- reuse `Stack.get/compose/mockSources`, `Keycloak.userToken`, `WalkthroughIT.allTransactions` pagination pattern; add `Stack.putJson/delete/postJson` helpers.
- `e2e-tests/.../SourceIsolationE2EIT.java`, `AllSourcesIT.java` (new).
- `mock-sources/.../admin/{EmitController,FaultController}` -- emit `{"source","customerId","count"}`; faults `{latencyMs,hang,errorRate,failNext}`. Do not change.
- `compose.e2e.yaml` -- e2e-only timing env vars (`TXAGG_INGESTION_POLL_INTERVAL`, `RESILIENCE4J_CIRCUITBREAKER_CONFIGS_DEFAULT_WAITDURATIONINOPENSTATE`, `TXAGG_OTLP_METRICS_STEP`).
- `README.md` "Fail and heal a source" (~line 156) -- add "What to observe".

## Tasks & Acceptance

**Execution:**
- [x] `application/IngestionMetrics.java`, `FetchSourceForCustomer.java` -- port + recording per Always.
- [x] `adapter/out/metrics/MicrometerIngestionMetrics.java`, `IngestionConfig.java` -- Micrometer adapter + wiring.
- [x] `FetchSourceForCustomerTest.java`, `MicrometerIngestionMetricsTest.java` -- matrix rows; classification; tag set.
- [x] `ArchitectureRules.java` -- add `io.micrometer.core..` to `coreIsFreeOfInfrastructureLibraries`.
- [x] `SourceIsolationIT.java` -- counters and R4j meters present per instance against the mock image.
- [x] `e2e-tests/.../Stack.java`, `SourceIsolationE2EIT.java`, `AllSourcesIT.java`, `compose.e2e.yaml` -- e2e per Always, reading metrics through the Grafana proxy.
- [x] `README.md` -- what to observe.

**Acceptance Criteria:**
- Given the context starts, then the three `txagg.ingestion.*` counters and each instance's breaker/bulkhead meters are in the `MeterRegistry` and the OTLP registry is active.
- Given ArchUnit, then `domain`/`application` import no Micrometer or Resilience4j and it stays green.
- Given `./mvnw verify` and the e2e suite, then all existing tests stay green.

### Review Findings

Epic 2 code review (2026-11-18), production-code chunk `0d98f0e..cf9745d`; unit/integration tests and `_bmad-output` left for follow-up runs.

- [x] [Review][Decision] Scheduler observation `source` tag vs the "no tag beyond `source`, `outcome`, R4j" rule — resolved: keep. `PollScheduler` tags `tasks.scheduled.execution` with `source` (asked for by 2.4 triage #8, no personal data); accepted exception to the tag rule.
- [x] [Review][Patch] Resilience arch rule passed with any single R4j annotation [ingestion-service/src/test/java/com/percyvalmasuku/txagg/ingestion/ArchitectureTest.java] — now requires `@Retry`, `@CircuitBreaker` and `@Bulkhead` on each adapter's `fetchPage`, each named with its own `RESILIENCE_INSTANCE`; removing EFT's breaker fails it.
- [x] [Review][Patch] E2E isolation did not show healthy sources unaffected [e2e-tests/src/test/java/com/percyvalmasuku/txagg/e2e/SourceIsolationE2EIT.java] — asserts card/EFT/cash-voucher `failure|rejected` stay flat and their breakers stay closed while POS fails.
- [x] [Review][Patch] Serial e2e run only stated in comments [e2e-tests/src/test/java/com/percyvalmasuku/txagg/e2e/SourceIsolationE2EIT.java] — `@Isolated`.
- [x] [Review][Patch] `WalkthroughIT` javadoc said totals "are fixed" [e2e-tests/src/test/java/com/percyvalmasuku/txagg/e2e/WalkthroughIT.java:29] — aligned with compose/README.

Rejected: no-tests claim (false, tests exist outside chunk); 429/408 non-transient (2.4 spec); rejection classified in metrics adapter (2.5 spec); single `failure` outcome / no reason tag (spec tag rule); no latency/freshness metrics (out of scope); ignore-list retry config (ADR 0007 design, bugs still fail loudly); shutdown interrupt counted as failure (shutdown only, state not persisted); cursor cycle A→B→A (contract violation, loop pre-dates epic); CV `lastSeq` beyond returned events (contract defines it as highest returned); `WalkthroughIT` helper spin (mock contract violation, test only); hang/half-open not proven e2e (covered by `SourceIsolationIT`/`PollSchedulerTest`, spec scope); baseline reads outside `awaitTrue` (`Prometheus.scalar` retries); card adapter cleanup beyond scope (behaviour unchanged); resilience override missing from `.env.example` (e2e-only, not `txagg.*`); adapter settings/client duplication (self-contained adapters by design); inconsistent cursor validation (bad EFT cursor fails loudly as non-transient); `errorRate` < 1e-6 never fires (mock-only knob); hung mock requests hold threads (mock-only, 5-min cap).

Epic 2 code review pass 2 (2026-11-18), test-code chunk (`ingestion-service/src/test`, `mock-sources/src/test`).

- [x] [Review][Patch] Production 30s breaker open wait never asserted (every IT/e2e overrides it) [ingestion-service/src/test/java/com/percyvalmasuku/txagg/ingestion/FetchSourceForCustomerIT.java] — asserts 30s for all four breakers in the un-overridden shared context.
- [x] [Review][Patch] `readEftToTheEnd` took a non-200 as the end [mock-sources/src/test/java/com/percyvalmasuku/txagg/mocks/TestHttp.java] — status check as in its siblings.
- [x] [Review][Patch] EFT contract cursor only `isPresent` [ingestion-service/src/test/java/com/percyvalmasuku/txagg/ingestion/EftSourceContractIT.java] — `contains(mock.eftEnd(customer))`.
- [x] [Review][Patch] POS stale-cursor contract test accepted a transient classification [ingestion-service/src/test/java/com/percyvalmasuku/txagg/ingestion/PosSourceContractIT.java] — asserts `NonTransientSourceException`.
- [x] [Review][Patch] Core rule banned only `io.micrometer.core..` [ingestion-service/src/test/java/com/percyvalmasuku/txagg/ingestion/ArchitectureRules.java] — `io.micrometer..`.
- [x] [Review][Patch] Import order in `ArchitectureTest` after pass-1 patch — sorted.
- [x] [Review][Defer] `IngestionPropertiesTest` asserts a hand-copied map, not `application.yaml` [ingestion-service/src/test/java/com/percyvalmasuku/txagg/ingestion/config/IngestionPropertiesTest.java] — deferred: pre-existing pattern from Epic 1 (card), extended to three sources.

Rejected (pass 2): 429/408 and ignore-list retry (ruled in pass 1/spec); unbounded helper loops, POS-999999 overflow, container leak on reset failure, hang-test shutdown after an already failed assertion, `>=` seed counts (test-only, unreachable or low value); 2s open-wait flake (≈1.5s margin); exact rejection arithmetic (stronger, intended); fixed wait in `ScheduledIngestionIT`; cursor-unchanged on null cursor (unit never writes a cursor on failure by construction); bulkhead rejection not via use case (classification unit-tested, breaker path end to end); store failure on first page (still proves no count); OTLP check enabling OTLP (on by default); tag rule scope (accepted scheduler exception); class-level annotation hole; `PollSchedulerTest`/card-missing/`records.rejected` tag/metrics-port-throws gaps (low value); harness duplication, container count, hang test placement, redundant 5xx request, `SourceFaultsTest` style.

## Implementation Notes

- A unit whose earlier attempts fail and whose last retry is refused by the breaker it just opened counts `rejected` (the exception that ended it is `CallNotPermittedException`); `SourceIsolationIT` asserts failure +1, rejected +2 for the three POS units.
- The adapter classifies by walking the cause chain (bounded), so a wrapped refusal still counts `rejected`.
- Every counter is registered at zero for every source at start-up so each series exists before its first increment.
- Prometheus names (verified against otel-lgtm 0.41.0): `txagg_ingestion_units_total`, `txagg_ingestion_records_ingested_total`, `txagg_ingestion_records_rejected_total`, `resilience4j_circuitbreaker_state{name,state}`.
- `SourceIsolationE2EIT` tells this run's records apart by a unique past `transactedAt` given to the emit endpoint (the API does not expose source ids); its polls retry a probe that fails on its own (one transient Grafana 404 seen once, not reproduced).

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Evidence | Route |
|---|-------|---------|---------|----------|-------|
| 1 | vgap | Ingested counter never checked on a page of already-stored records (`inserted` vs `accepted`) | low | Pre-verified: no metrics assertion on a duplicate-bearing page; swapping to `accepted.size()` passes all tests | patch |
| 2 | blind | Docs say "not claimed reports nothing" but a claim that throws reports failure | low | `IngestionMetrics`/`FetchSourceForCustomer` javadoc vs `metricsOfAFailedClaimCountAFailure`; wording fix | patch |
| 3 | blind+edge | Metric calls inside the try: a throwing counter turns success into failure and double-counts | low | Micrometer counters do not throw in practice; fix restructures the unit | reject |
| 4 | blind | Rejected-record count derived twice (`candidates - accepted` vs `counts.rejected`) | false | Both equal today: normalise is the only filter; no named divergence | reject |
| 5 | blind | No duplicates counter | low | Spec fixes three counters; not in AC | reject |
| 6 | blind | No signal for unclaimed units / staleness / duration | low | Beyond AC; Epic 7 owns further observability | reject |
| 7 | blind | Healthy sources' failure/rejected never asserted flat while POS fails | low | `SourceIsolationIT` asserts only success rise; one-line assertion in deterministic IT | patch |
| 8 | blind | E2E breaker-open gauge can miss the open window | false | errorRate=1 keeps POS open ≥10s per cycle vs 5s step, polled for 2 min; final closed state is stable | reject |
| 9 | blind | Suite now mutates the "fixed" mock; compose/README say totals fixed | low | `compose.e2e.yaml` comment and README e2e paragraph outdated; WalkthroughIT reads totals live, failsafe runs serially | patch |
| 10 | blind | `awaitTrue` drops description when the probe threw | low | Rethrows raw `lastFailure`/`lastError` | patch |
| 11 | blind | Rejected classification tied to R4j exception types | false | Spec Always names exactly these types, classified in `adapter.out.metrics` | reject |
| 12 | blind | Cyclic cause chain untested | low | Guard simple; unlikely input | reject |
| 13 | blind | Tag-key check brittle against common tags | low | No common tags configured; speculative | reject |
| 14 | blind | PromQL label values unescaped | false | Only constants passed | reject |
| 15 | blind | No Grafana dashboard/alerts | low | Not in AC | reject |
| 16 | blind | `AllSourcesIT` duplicate poll loop; `allSatisfy(isPositive)` vacuous; overlaps WalkthroughIT | low | Cosmetic; AC asks for the grouping check explicitly | reject |
| 17 | edge | `Error` thrown mid-unit counts nothing | low | Pre-existing catch of RuntimeException; Errors are fatal | reject |
| 18 | edge | `Prometheus.scalar` NPE on missing `value` | low | Inside awaitTrue it is retried; odd responses not observed | reject |
| 19 | edge | Baseline reads outside `awaitTrue` fail on a transient Grafana error | medium | A transient 404 was seen during implementation; baseline reads at lines 253-255/280 unguarded | patch |
| 20 | edge | Stale baseline lets "success rises" pass without proof during failure | low | Listing of emitted records already proves serving; fix adds a step wait | reject |
| 21 | edge | Ingestion restart resets counters mid-test | low | Not in the test's path | reject |
| 22 | edge | Two runs in one second reuse `transactedAt` | false | A run takes ~18s; ids checked for duplicates | reject |
| 23 | edge | README says rejected = refused "without reaching it", but earlier attempts/pages may have reached the source | low | Classification by final exception, as spec'd; README wording | patch (with #24) |
| 24 | edge | Unit counted rejected after committing earlier pages | low | Same root cause as #23: README wording | patch (with #23) |

## Verification

**Commands:**
- `JAVA_HOME=$(/usr/libexec/java_home -v 25) docker compose build mock-sources && ./mvnw -q -pl mock-sources,ingestion-service -am verify` -- expected: green.
- `docker compose down -v && docker compose -f compose.yaml -f compose.e2e.yaml up --detach --build --wait && ./mvnw -q -pl e2e-tests -Pe2e verify` -- expected: green.
- `scripts/sonar-check.sh` -- expected: no new issues before push.

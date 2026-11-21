---
title: 'Story 7.3: A reviewer goes from clone to a working system by the README alone'
type: 'chore'
created: '2026-11-21'
status: 'done'
baseline_commit: 'b6cbcc23a641ee11c6f8f69ef340e045a99f9d78'
route: 'dispatch'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-7-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** The README grew story by story: it still calls the system "the platform skeleton", its walkthrough stops at the taxonomy, aggregates use a hard-coded November 2026 range, the reviewer steps (override, sync, failing source, categoriser outage) are scattered in reference sections, and nothing lists the known limitations. The e2e walkthrough test covers only token and listing.

**Approach:** Restructure the README into prerequisites, one-command start, an eight-step walkthrough in the AC order, build and test in the spine's order, documentation links and a known-limitations section, keeping the existing reference sections below. Realign `WalkthroughIT` into the same eight ordered steps, reusing shared helpers. Rehearse every README command on a fresh clone.

## Boundaries & Constraints

**Always:** Every README command is copied verbatim into the rehearsal and works in bash and zsh with only Docker, `curl`, `grep`, `sed`, `sort`, `uniq`, `date`. Date ranges are computed at run time (`TZ=Africa/Johannesburg date +%F`), never hard-coded. Trimmed features (5.3 search, 7.1 single trace) are absent from the walkthrough and test and named under known limitations. Every open item in `deferred-work.md` is closed (with `status: closed by Story 7.3 (2026-11-21): …`) or listed under known limitations. Rehearsal and e2e run under their own `COMPOSE_PROJECT_NAME`; never remove volumes of the default project.

**Never:** No production code, migration or API change (docs/openapi untouched unless descriptions change). No hard-coded secrets. No new e2e duplication of existing test bodies: share helpers.

**JDK decision:** the walkthrough needs no JDK (Docker and `curl` only, rehearsed so). The build and test commands need JDK 25: Testcontainers and the e2e suite's `docker compose stop` need the host's Docker, which a Maven container does not reach portably. The README states this as a prerequisite of the build-and-test section only. Decided here per the AC: the "no JDK" criterion is on the walkthrough rehearsal; the build-and-test criterion says only "on a fresh clone".

</frozen-after-approval>

## Code Map

- `README.md` -- rewrite top half; keep reference sections (Categorisation, Filtering, Overriding, Aggregates, Sync on demand, Host ports, Mock sources, Fail and heal, Build and test, Sonar) with anchors fixed.
- `e2e-tests/.../WalkthroughIT.java` -- becomes the ordered eight-step walkthrough (`@TestMethodOrder`, `@Isolated`, user `demo-spaza`); keeps its mock-total readers for step 2.
- `e2e-tests/.../CategoriserOutageE2EIT.java` -- folded into walkthrough step 8 and deleted; `AllSourcesIT.java` subsumed by step 2 and deleted.
- `e2e-tests/.../SyncE2EIT.java` -- sync request/await helpers move to new `Syncs`; fault URL helpers to `MockSources`.
- `e2e-tests/.../SourceIsolationE2EIT.java` -- uses `MockSources` fault helpers; keeps metric checks.
- `e2e-tests/.../AggregatesMatchTransactionsIT.java`, `DemoCategoriesIT.java` -- call `QueryApi.allTransactions` / `QueryApi.read`.
- New `QueryApi` (list pages, GET-with-token JSON), `Syncs` (request, location, awaitEnd).
- `compose.e2e.yaml` -- generator off, 5 s poll, 10 s breaker wait, cooldown 0: test asserts exact deltas; README (generator on) shows the same effect.
- `.github/workflows/ci.yml` -- gitleaks v8.30.1 with `.gitleaks.toml`; build order source.
- `_bmad-output/implementation-artifacts/deferred-work.md`, `sprint-status.yaml`.

## Tasks & Acceptance

**Execution:**
- [x] `e2e-tests/...` -- add `QueryApi`, `Syncs`, `MockSources.fail/heal`; rewrite `WalkthroughIT` as steps 1–8; delete `CategoriserOutageE2EIT`, `AllSourcesIT`; update callers.
- [x] `README.md` -- prerequisites (memory, first-build time, JDK only for build/test), start, Swagger UIs (8080, 8081), walkthrough 1–8, build/test in spine order, docs links (C4, ADRs, OpenAPI, data protection, production), known limitations (5.3, 7.1, CAP shortfalls, open deferred items), realm users as synthetic fixtures.
- [x] Rehearsal on a fresh clone of the branch; record timings and container memory peaks.
- [x] `deferred-work.md` -- close fixed/verified items; Story 7.3 section. `sprint-status.yaml` -- 7-3 done.

**Acceptance Criteria:**
- Given the README, when read top to bottom, then it has every item of AC 1 and the walkthrough steps in AC order.
- Given a fresh clone and Docker, when every walkthrough command is pasted as written, then each works and the first authenticated call lists transactions within minutes of `docker compose up`.
- Given the e2e stack, when `WalkthroughIT` runs, then its eight steps pass in README order: override lowers `totalSpend` for the day by exactly the amount; sync ends `COMPLETE`; with POS failed the other three are listed and POS is caught up after healing; with the categoriser stopped new records are `PENDING`, then `CATEGORISED`.
- Given the README build and test commands on a fresh clone, when run, then they pass; CI and SonarCloud are green; gitleaks finds nothing.

## Implementation Notes

- Implemented directly by the build agent, not a fresh subagent: the rehearsal and the README depend on the investigation and on runs this session made. Checkpoint 1 auto-approved: delegated run whose instructions cover the story through PR.
- Rehearsal (2026-11-21, macOS, Docker Desktop, zsh): fresh `git clone` of the branch, `COMPOSE_PROJECT_NAME=story73-rehearsal`, the existing `txagg/*:local` images retagged away so compose built them; every `sh` block of Start and Walkthrough extracted verbatim and run in order. All worked. `docker compose up --detach --wait` returned in 42 s (BuildKit `.m2` cache warm, so not a cold build; CI's cold figures are 59 s images + 204 s healthy), first authenticated call listing transactions 45 s after `up` started, whole walkthrough 305 s. Override: 76983.67 − 933.03 = 76050.64 exactly. Output-only fixes afterwards (`-w '\n'`, guards); rerun on the final commit, see Verification.
- Memory (cgroup `memory.stat` anon): ingestion 363 MiB (hit `max` 278 times, no OOM kill), query-api 372, categoriser 344 of 384 MiB; stack peak about 3.5 GB (`docker stats`).
- JDK: walkthrough needs none (rehearsed); build/test need JDK 25, stated in the README.
- `CategoriserOutageE2EIT` and `AllSourcesIT` folded into `WalkthroughIT` steps 8 and 2; shared helpers `QueryApi`, `Syncs`, `MockSources.fail/heal/emitForEverySource`, `Stack.putJson` with headers, `Await.pause`.
- Deferred items closed: SERIALIZABLE_PACKAGES (1.5), categoriser DLT handler (1.6), outcome metric by strategy (3.2), V7 order (5.2), no e2e override (5.4); partly: OTLP check (1.1), ingestion metrics (1.5), mem_limit measurement (1.1). All others listed in README Known limitations.

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Evidence / route |
|---|---|---|---|---|
| 1 | all | `{{TIMINGS}}` placeholder left in README | medium | Filled from the build/test run. Patched. |
| 2 | blind, edge | `cut` missing from the tool list | low | Step 1 uses it. Patched. |
| 3 | blind, edge | No guard when `ID` or `LOCATION` is empty | low | Old README had the `ID` guard. Patched both. |
| 4 | blind | README step 5 caveat omits a pending debit being categorised between reads | low | Real with the generator on. Wording patched; the test waits for no `PENDING`. |
| 5 | blind | Step 8 differs: README emits 2 EFT, test 1 of each source | medium | Claimed "same steps". Test aligned to 2 EFT; fixture id named in the README comment. |
| 6 | all | Step 4 test fails in early January (year-to-date empty) | medium | Real. Test starts 365 days back in the first week, as the README advises. Patched. |
| 7 | edge | Step 6 meets a POS breaker left open by an earlier class | medium | `SourceIsolationE2EIT` heals without awaiting closed. Step 6 now awaits closed. Patched. |
| 8 | blind | Build/test `down -v` deletes the walkthrough's data without saying so | low | Comment patched. Running under the default project is the reviewer's choice. |
| 9 | edge | Commands hard-code default ports | low | Note added. |
| 10 | edge | Upgrade note for pre-1.8 volumes dropped | low | Restored under Stop, restart and reset. |
| 11 | vgap, blind | deferred-work says step 7 reads ingestion units | low | It reads only the breaker. Patched. |
| 12 | vgap | README commands not run by CI | medium | Defer: already in deferred-work (Story 7.3) and Known limitations. |
| 13 | vgap | Step 8 no longer pins per-source counts after restart | low | Categoriser is source-agnostic; `SourceIsolationE2EIT` pins per source. Rejected. |
| 14 | edge | Step 5 runs out of OPERATING debits after many reruns on one stack | low | Each rerun uses one; the e2e suite requires empty volumes per README. Rejected. |
| 15 | edge | heal in `finally` masks the original failure | low | Only when the mock admin fails too. Rejected. |
| 16 | blind | `signIn` runs per parameterised invocation | low | Three extra token calls. Rejected. |
| 17 | blind | Step 3 test does not check `UNCATEGORISED` | low | `DemoCategoriesIT`, `TaxonomyFileTest` cover it. Rejected. |
| 18 | blind | Wildcard test names in the CAP table; item placement in lists | low | Cosmetic. Rejected. |
| 19 | blind | `transactedAt` offsets per class not centralised | low | No collision today (1–5 days distinct). Rejected. |
| 20 | blind | Spec/sprint not finished | false | Done at step 5. |
| 21 | blind | Line wraps past 100 columns | low | Patched. |

## Verification

**Commands:**
- README build/test block on a fresh clone with `COMPOSE_PROJECT_NAME=story73-rehearsal` -- expected: all pass.
- `docker run --rm -v "$PWD:/repo" zricethezav/gitleaks:v8.30.1 detect --source /repo --config /repo/.gitleaks.toml --redact` -- expected: no leaks.

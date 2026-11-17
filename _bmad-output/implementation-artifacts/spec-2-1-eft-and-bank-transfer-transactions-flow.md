---
title: 'Story 2.1: EFT and bank-transfer transactions flow'
type: 'feature'
created: '2026-11-17'
status: 'done'
route: 'dispatch'
baseline_commit: '0d98f0e4c1b3eff8f319967ab55821ebfb6b2fea'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-2-context.md'
  - '{project-root}/_bmad-output/planning-artifacts/epics.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Only `CARD` flows end to end; `mock-sources` serves no `EFT` endpoint and `ingestion-service` has no EFT adapter, so a customer's EFT and bank-transfer transactions never reach `GET /transactions`.

**Approach:** Serve `EFT` from `mock-sources` exactly as `contracts/.../sources/eft.openapi.yaml` fixes it (opaque-token pagination, local SA time, `DR`/`CR`), add an `EftTransactionSource` adapter mirroring the card adapter, wire it so the existing poll round picks it up, and prove it with mock contract tests, an adapter contract IT against the packaged image, the scheduled IT and the e2e walkthrough.

## Boundaries & Constraints

**Always:**
- Story 2.1 of `epics.md` (lines 827-873) is the acceptance source; every criterion applies.
- `TransactionSource`, `SourcePage`, `FetchSourceForCustomer`, `PollRegisteredCustomers`, `IngestionStore`, `CanonicalCandidate`, the card adapter and its settings stay unchanged. No migration.
- Mock: package `com.percyvalmasuku.txagg.mocks.eft`; in-memory, append-only, one sequence across customers (ids `EFT-%08d`); seeded at start-up for every demo customer from `txagg.mock.seed`; implements `SourceEmitter` so `/admin/emit` and the background generator cover it. `next` = base64url (no padding) of `eft:<n>` where `n` = records of that customer already returned; always present; a token that does not decode to this form, or points past the customer's current end, is `400` `EFT-400` with a description that never echoes the value. `limit` 1-100, default 25; `customerId` path param must be a lower-case UUID (else `400`).
- Mock data: `valueDateTime` = record instant in `Africa/Johannesburg`, `yyyy-MM-dd'T'HH:mm:ss`; amount positive with two decimals, `ZAR`. Reference/counterparty catalogue walked by sequence (like `CardRecordFactory.MERCHANTS`) so any run covers every entry: salary/wages (DR), rent/lease (DR), SARS VAT/PAYE/UIF (DR), own-account transfer (DR and CR), electricity/municipal (DR), insurance premium (DR), loan repayment (DR), customer payment received (CR), interest received (CR).
- Adapter: package `adapter.out.source.eft`, own `HttpClient`/`RestClient` with own connect and response timeouts (`EftSourceSettings`, same validation as card). Cursor = `next` verbatim; requests `limit=100`. Empty `items` → `SourcePage.empty()` (cursor unchanged). Mapping: `paymentId`→id; `amount` as given; `DR`→`DEBIT`, `CR`→`CREDIT`, else null; `valueDateTime` with `localZone` `Africa/Johannesburg`; description = `<counterpartyName> | <reference>` (either part null → the other alone); `mcc` and `maskedCardRef` null. Records read node by node: bad fields reject the candidate, never the page. Non-2xx, unreadable body, missing `items` array or missing `next` with items fail the fetch; error messages never include URL or body.
- Config `txagg.ingestion.eft.{base-url,connect-timeout,response-timeout}` (defaults `http://mock-sources:8080`, `2s`, `5s`), required like `card`; env vars in `compose.yaml` and `.env.example`.

**Never:**
- No Resilience4j, failure-injection controls or metrics (Stories 2.4/2.5); no cash-voucher or POS work.
- No shared settings/HTTP helper refactor across adapters; no stub or WireMock in contract ITs.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| First page | no `after`, 25 seeded | 25 items in arrival order, `next`=`eft:25` encoded | N/A |
| Caught up | `after` = current end | `items: []`, same `next` | N/A |
| Resume | 3 emitted after reading to end | exactly the 3, in order | N/A |
| Unknown customer | well-formed UUID not in fixture | `items: []`, valid `next` | N/A |
| Bad token | garbage / foreign / past-end `after` | 400 `EFT-400` | description omits value |
| Bad params | `limit` 0/101/`x`, upper-case UUID | 400 `EFT-400` | description omits value |
| Adapter, bad record | `debitCreditIndicator: "XX"` | candidate rejected (`MISSING_DIRECTION`), page ok | N/A |
| Adapter, 500 / timeout | server error or slow | fetch throws; unit FAILED, cursor unchanged | IllegalStateException, no URL/body |

</frozen-after-approval>

## Code Map

- `contracts/src/main/resources/sources/eft.openapi.yaml` -- the description; read only.
- `mock-sources/.../mocks/card/*` -- pattern to mirror (Controller, Mock, RecordFactory, record, Store); `CardRecordFactory.mix` seeding, `CardMock.seed` interleaving.
- `mock-sources/.../mocks/admin/{SourceEmitter,EmitController}.java` -- emit picks up any `SourceEmitter` bean; no change.
- `mock-sources/src/test/.../card/{CardContractTest,CardMockTest}.java`, `RunningMock`, `TestHttp` -- test patterns (atlassian `OpenApiInteractionValidator`).
- `mock-sources/src/test/.../admin/AdminEmitTest.java:92` -- EFT is listed as refused; must move to accepted.
- `ingestion-service/.../adapter/out/source/card/{CardTransactionSource,CardSourceSettings}.java` -- adapter pattern; unchanged.
- `ingestion-service/.../config/{IngestionConfig,IngestionProperties}.java` -- add EFT bean and `Eft` properties record.
- `ingestion-service/src/main/resources/application.yaml` -- `txagg.ingestion.eft.*` block.
- `ingestion-service/src/test/.../MockSources.java` -- `emitCard` generalise to `emit(source, …)`.
- `ingestion-service/src/test/.../FetchSourceForCustomerIT.java:114` -- asserts card is the only adapter and EFT unwired; change to CARD+EFT, use `CASH_VOUCHER` as unwired.
- `ingestion-service/src/test/.../ScheduledCardIngestionIT.java` -- scheduler IT; extend to EFT.
- `ingestion-service/src/test/.../adapter/out/source/card/CardTransactionSourceTest.java` -- local `HttpServer` pattern for adapter unit test.
- `e2e-tests/src/test/.../WalkthroughIT.java:62-96,131` -- assumes all items `CARD` and totals from mock card only.
- `compose.yaml:227`, `.env.example:69`, `README.md:93-141` -- card-only config/docs.

## Tasks & Acceptance

**Execution:**
- [x] `mock-sources/.../mocks/eft/{EftPayment,EftPaymentStore,EftRecordFactory,EftMock,EftController}.java` -- implement the EFT source per Always -- AC 1-2.
- [x] `mock-sources/src/test/.../eft/{EftContractTest,EftMockTest,EftPaymentStoreTest}.java` -- validate every response shape against the description; pagination to end once in order, resume, bad tokens/params, ids unique across customers, catalogue keyword coverage, no 13-19 digit run anywhere -- AC 1-2.
- [x] `mock-sources/src/test/.../admin/AdminEmitTest.java`, `generator/GeneratorTest.java` -- EFT now accepted/generated -- keep suite truthful.
- [x] `ingestion-service/.../adapter/out/source/eft/{EftSourceSettings,EftTransactionSource}.java` -- adapter per Always -- AC 3-4.
- [x] `ingestion-service/.../config/{IngestionProperties,IngestionConfig}.java`, `application.yaml`, `compose.yaml`, `.env.example` -- wire EFT -- AC 5.
- [x] `ingestion-service/src/test/.../adapter/out/source/eft/EftTransactionSourceTest.java` -- matrix adapter rows, mapping, UTC conversion, timeouts -- AC 4.
- [x] `ingestion-service/src/test/.../{MockSources,EftSourceContractIT,FetchSourceForCustomerIT}.java` -- contract IT against image (read to end, all normalise, emit-resume, re-read from start same ids) -- AC 6-7.
- [x] `ingestion-service/src/test/.../ScheduledCardIngestionIT.java` → `ScheduledIngestionIT.java` -- also assert EFT rows = 25×3, one EFT cursor row per customer, stable after extra rounds -- AC 5-6.
- [x] `e2e-tests/src/test/.../WalkthroughIT.java` -- expected = card total + EFT count (paged to end); sources ⊆ {CARD, EFT} and EFT present -- AC 8.
- [x] `README.md` -- mention EFT endpoint and that EFT is polled alongside card.

**Acceptance Criteria:**
- Given the mock, when EFT is requested for a demo customer, then responses conform to the description, paging to the end yields each record once in arrival order, and shape/pagination differ from CARD.
- Given EFT mock data, then it is synthetic, fixture-only, ids unique across customers, no full card number, and descriptions carry payroll, rent, tax and own-account transfer keywords.
- Given the adapter, then it lives in `adapter.out.source.eft` with its own client and timeouts, and the port, use case and card adapter are unchanged.
- Given an EFT record, when normalised, then `source=EFT`, positive amount, currency, direction from `DR`/`CR`, `transactedAt` in UTC (local minus 2h), `mcc` and `maskedCardRef` null.
- Given the scheduler fires, then every registered customer is polled for EFT and its cursor row is inserted on first use, with no migration.
- Given repeated ingestion, then exactly one row per `(EFT, source_txn_id)`.
- Given the packaged image, then `EftSourceContractIT` passes against it.
- Given the compose stack, when a demo customer calls `GET /transactions`, then the list includes their EFT transactions with `source` `EFT`.

## Implementation Notes

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Evidence | Route |
|---|-------|---------|---------|----------|-------|
| 1 | verification-gap | EFT yaml defaults not asserted from real `application.yaml` | low | `IngestionPropertiesTest.yaml()` binds a hand copy; same pre-existing pattern as `card.*`, Outbox/Topic props | defer |
| 2 | edge-case | `next` >256 chars stored, then refused forever | low | Only if source violates its own description; fix is a new guard; card adapter has same exposure | reject |
| 3 | edge-case | Mock restart leaves EFT cursor past end -> 400 each round | low | Real, but same documented known issue as card (README L70); resolves once mock generates past old count; README names card only | patch (README) |
| 4 | edge-case | Unbounded response body buffered | low | Pre-existing card pattern; source is local mock | reject |
| 5 | edge-case | Emit `transactedAt` with extreme years breaks EFT format | low | Test/demo control only; guard would add complexity in pre-existing `EmitController` | reject |
| 6 | blind | Test helpers put `next` in query unencoded | low | `TestHttp.eftPath`, `WalkthroughIT.mockEftTotal` concatenate raw token; works only because base64url | patch |
| 7 | blind | `while(true)` read loops in test helpers can hang | low | Real on regression; fix adds guard | reject |
| 8 | blind | Adapter doesn't cap `next` length | low | Same as #2 | reject |
| 9 | blind | `description(null, " ")` returns blank, not null | low | Confirmed in `EftTransactionSource.description`; direct correction | patch |
| 10 | blind | No mock-to-adapter time round-trip test | false | Each side pinned to description zone by own tests (`EftMockTest.valueTimesAreLocalSouthAfrican...`, adapter `mapsEachField...ConvertsLocalTimeToUtc`); drift on one side fails that side's test | reject |
| 11 | blind | `EftSourceContractIT` only asserts direction non-null | low | L103; seed has CR rows, an all-DEBIT mapping would pass the IT (unit test covers mapping) | patch |
| 12 | blind | ScheduledIngestionIT EFT cursor not asserted to end token | low | L60-63 checks non-null only; card checks exact `0:25` | patch |
| 13 | blind | Fixed park + vacuous duplicate query in ScheduledIngestionIT | low | Unique constraint makes query redundant; harmless extra check; park costs 4s | reject |
| 14 | blind | `EftContractTest.validate` uses `customer` path for all | false | Validator checks response against operation only; any matching path selects same operation | reject |
| 15 | blind | `everyBatchToTheEndConforms` reads fixed 6 batches, not to end | low | Confirmed L51-58; may stop before end if shared mock grew | patch |
| 16 | blind | README seed sentence implies EFT masked card; no EFT limit/EFT-400 note | low | Confirmed README diff | patch |
| 17 | blind | No adapter test for `next == after` with items | false | `FetchSourceForCustomer` already rejects a non-advancing cursor for every adapter | reject |

## Verification

**Commands:**
- `./mvnw -q -pl mock-sources,ingestion-service -am verify` -- expected: green (needs `docker compose build mock-sources` first for ITs).
- `docker compose down -v && docker compose -f compose.yaml -f compose.e2e.yaml up --detach --build --wait && ./mvnw -q -pl e2e-tests -Pe2e verify` -- expected: green.
- `scripts/sonar-check.sh` -- expected: no new issues before push.

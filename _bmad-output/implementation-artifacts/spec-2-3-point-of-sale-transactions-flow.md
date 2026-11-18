---
title: 'Story 2.3: Point-of-sale transactions flow'
type: 'feature'
created: '2026-11-18'
status: 'done'
baseline_commit: 'd783dfc8fc477e089c77cddc79aa799d0b9d1d68'
route: 'dispatch'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-2-context.md'
  - '{project-root}/_bmad-output/planning-artifacts/epics.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** `CARD`, `EFT` and `CASH_VOUCHER` flow end to end, but `mock-sources` serves no `POS` endpoint and `ingestion-service` has no POS adapter, so a merchant's point-of-sale sales, settlements and refunds never reach `GET /transactions`.

**Approach:** Serve `POS` from `mock-sources` exactly as `contracts/.../sources/pos.openapi.yaml` fixes it (bare JSON array, `Link rel="next"` paging on `startingAfter` = last `saleId`, signed decimal-string `signedAmount`, `+02:00` timestamps), add a `PosTransactionSource` adapter mirroring the cash-voucher one, wire it into the poll round, and prove it with mock contract tests, an adapter contract IT against the packaged image, the scheduled IT and the e2e walkthrough. All four sources then flow.

## Boundaries & Constraints

**Always:**
- Story 2.3 of `epics.md` (lines 921-967) is the acceptance source; every criterion applies.
- `TransactionSource`, `SourcePage`, `FetchSourceForCustomer`, `PollRegisteredCustomers`, `IngestionStore`, `CanonicalCandidate`, the card/EFT/cash-voucher adapters and their settings stay unchanged. No migration.
- Mock: package `com.percyvalmasuku.txagg.mocks.pos`; in-memory, append-only; one source-wide sequence numbers every sale (from 1); ids `POS-%06d` of that sequence; seeded at start-up for every demo customer from `txagg.mock.seed` (25 each, interleaved like cash voucher); implements `SourceEmitter` so `/admin/emit` and the background generator cover it.
- Mock endpoint `GET /pos/merchants/{merchantId}/sales?startingAfter&pageLimit`: returns the merchant's sales after `startingAfter` (from the first when absent), at most `pageLimit` (1-100, default 20), in arrival order, as a bare array. When more sales follow, header `Link: </pos/merchants/{id}/sales?startingAfter=<last saleId>&pageLimit=<n>>; rel="next"`; otherwise no `Link`. Unknown well-formed merchant → `[]`, no `Link`. `merchantId` not a lower-case UUID, `pageLimit` not an integer 1-100, empty `startingAfter`, or `startingAfter` not a sale of this merchant → `400` `{error:"invalid_request", message}` whose message never echoes the value.
- Mock data: `signedAmount` string with exactly two decimals, never zero (from `BigDecimal` scale 2, never `double`); `currency` `ZAR`; `timestamp` = record instant at `+02:00`, whole seconds (`2026-11-16T12:15:30+02:00`); `terminalId` synthetic `T-00NN`; kind (sign + `itemSummary`) walked by sequence from a catalogue so any run covers every entry. Credits from the merchant's view (money in) include settlement credits whose summary contains "settlement" (e.g. `Card settlement batch`, `QR payment settlement`, `Cash sales settlement`); debits include refunds and acquirer/terminal fees. All names made up; no 13-19 digit run in any string.
- Adapter: package `adapter.out.source.pos`, own `HttpClient`/`RestClient` with own connect and response timeouts (`PosSourceSettings`, same validation as cash voucher). Cursor = last `saleId` read; absent cursor → no `startingAfter`; requests `pageLimit=100`. The `Link` header is ignored: the next fetch from the cursor is the paging, and an empty array → `SourcePage.empty()`. Mapping: `saleId`→id; `signedAmount` string `-X` → amount `X`, `DEBIT`; `X` → amount `X`, `CREDIT`; non-string or unparseable → amount and direction null (zero passes through and normalisation rejects it); `currency` as given; `timestamp` passed as given with `localZone` null (normalisation converts the offset to UTC); description = `itemSummary` as given, null when missing/blank; `terminalId` not mapped; `mcc` and `maskedCardRef` null (the description supplies neither). Bad fields reject the candidate, never the page. Non-2xx (including `400` for an unknown `startingAfter`), unreadable body, a body that is not a JSON array, or a non-empty page whose last element has no string `saleId` fail the fetch; messages never include URL, body or ids.
- Config `txagg.ingestion.pos.{base-url,connect-timeout,response-timeout}` (defaults `http://mock-sources:8080`, `2s`, `5s`), required like `cash-voucher`; env vars in `compose.yaml` and `.env.example`.

**Never:**
- No Resilience4j, failure-injection controls or metrics (Stories 2.4/2.5).
- No shared settings/HTTP helper refactor across adapters; no stub or WireMock in contract ITs.
- No fix for the in-memory mock restart limitation (README known issue); only extend its wording to POS.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| First page | no `startingAfter`, `pageLimit=20`, 25 seeded | first 20 sales, `Link` next with `startingAfter`=20th `saleId` | N/A |
| Last page | follow `Link` | remaining 5, no `Link` | N/A |
| Caught up | `startingAfter` = last `saleId` | `[]`, no `Link` | N/A |
| Resume | 3 emitted after reading to end | exactly the 3, in order | N/A |
| Unknown merchant | well-formed UUID not in fixture | `[]` | N/A |
| Bad params | upper-case id, `pageLimit` 0/101/`x`, empty or foreign/unknown `startingAfter` | 400 | message omits value |
| Adapter, signs | `-120.50` / `349.90` | `120.50` DEBIT / `349.90` CREDIT | N/A |
| Adapter, bad record | `signedAmount: 12.5` (number), `timestamp` without offset | candidate rejected, page ok | N/A |
| Adapter, time | `2026-11-16T00:30:00+02:00` | `transactedAt` `2026-11-15T22:30:00Z` | N/A |
| Adapter, 400 / 500 / timeout | stale cursor, server error, slow | fetch throws; unit FAILED, cursor unchanged | IllegalStateException, no URL/body |

</frozen-after-approval>

## Code Map

- `contracts/src/main/resources/sources/pos.openapi.yaml` -- the description; read only.
- `mock-sources/.../mocks/cashvoucher/{CashVoucherController,CashVoucherMock,CashVoucherEvent,CashVoucherEventStore,CashVoucherRecordFactory}.java` -- pattern to mirror (global seq, `mix` seeding, kind walk by `floorMod(seq+seed)`, seed interleave, `SourceEmitter`). POS store keeps per-merchant list plus `saleId`→index map for `startingAfter`.
- `mock-sources/.../mocks/admin/{Source,SourceEmitter,EmitController}.java` -- `Source.POS` exists; emit picks up any `SourceEmitter` bean; leave the "not implemented yet" branch as is.
- `mock-sources/src/test/.../cashvoucher/{CashVoucherContractTest,CashVoucherMockTest,CashVoucherEventStoreTest}.java`, `TestHttp` -- test patterns (atlassian validator incl. headers); add POS helpers (read to end following `Link`, total) to `TestHttp`.
- `mock-sources/src/test/.../admin/AdminEmitTest.java:126-142` -- remove the `POS` refused case, add a POS accepted case like line ~112. `generator/GeneratorTest.java` -- add POS totals.
- `ingestion-service/.../adapter/out/source/cashvoucher/{CashVoucherTransactionSource,CashVoucherSourceSettings}.java` -- adapter pattern; unchanged.
- `ingestion-service/src/test/.../application/fakes/AfterIdPosSource.java` -- confirms the port fits this cursor; unchanged.
- `ingestion-service/.../config/{IngestionConfig,IngestionProperties}.java`, `src/main/resources/application.yaml:~76` -- add `Pos` record/bean/block; `IngestionPropertiesTest` extends.
- `ingestion-service/src/test/.../MockSources.java` -- add `posEnd(customer)` (last `saleId` read to end) and POS reading helper.
- `ingestion-service/src/test/.../FetchSourceForCustomerIT.java:116-124` -- wired = all four sources; drop the `Source.POS` unwired assertion (unit `FetchSourceForCustomerTest:262` covers refusal).
- `ingestion-service/src/test/.../ScheduledIngestionIT.java` -- extend to POS rows, cursor per customer = `posEnd`, stability, emit-resume.
- `ingestion-service/src/test/.../CashVoucherSourceContractIT.java`, `adapter/out/source/cashvoucher/CashVoucherTransactionSourceTest.java` -- patterns for the new IT and unit test.
- `e2e-tests/src/test/.../WalkthroughIT.java:62-106,158-170` -- add POS total (followed to end) and `POS` to allowed sources.
- `compose.yaml:~236`, `.env.example:~84`, `README.md:70-74,99-126,155-158` -- add POS everywhere card/EFT/voucher are listed.

## Tasks & Acceptance

**Execution:**
- [x] `mock-sources/.../mocks/pos/{PosSale,PosSaleStore,PosRecordFactory,PosMock,PosController}.java` -- implement the source per Always -- AC 1-2.
- [x] `mock-sources/src/test/.../pos/{PosContractTest,PosMockTest,PosSaleStoreTest}.java`, `TestHttp.java` -- validate every response (body and `Link`) against the description, read-to-end once in order following `Link`, resume, unknown merchant, bad params incl. foreign `startingAfter`, ids unique across customers, settlement credits and debits present, catalogue coverage, amounts scale 2 non-zero, `+02:00`, no 13-19 digit run -- AC 1-2.
- [x] `mock-sources/src/test/.../admin/AdminEmitTest.java`, `generator/GeneratorTest.java` -- POS now accepted/generated.
- [x] `ingestion-service/.../adapter/out/source/pos/{PosSourceSettings,PosTransactionSource}.java` -- adapter per Always -- AC 3-4.
- [x] `ingestion-service/.../config/{IngestionProperties,IngestionConfig}.java`, `application.yaml`, `compose.yaml`, `.env.example`, `IngestionPropertiesTest.java` -- wire it -- AC 5.
- [x] `ingestion-service/src/test/.../adapter/out/source/pos/PosTransactionSourceTest.java` -- matrix adapter rows, mapping, offset→UTC, no `startingAfter` without cursor, non-array body, missing last `saleId`, 400, timeouts, messages without URL/ids.
- [x] `ingestion-service/src/test/.../{MockSources,PosSourceContractIT,FetchSourceForCustomerIT,ScheduledIngestionIT}.java` -- contract IT against image (read to end, all normalise, both directions present, emit-resume, re-read same ids); scheduler asserts POS rows per customer, cursor = last `saleId`, stable, emit-resume -- AC 5-7.
- [x] `e2e-tests/src/test/.../WalkthroughIT.java` -- expected = all four sources; POS present -- AC 8.
- [x] `README.md` -- document the POS endpoint, its sign/zone mapping, that all four sources are polled, and POS in the restart known issue (`400` to a lost `startingAfter`).

**Acceptance Criteria:**
- Given the mock, when `POS` is requested for a demo customer, then responses conform to the description, following `Link` to the end yields each sale once in arrival order, and shape/pagination differ from CARD, EFT and CASH_VOUCHER.
- Given the POS data, then it is synthetic, fixture-only, ids unique across customers, no full card number, and includes settlement credits.
- Given the adapter, then it lives in `adapter.out.source.pos` with its own client and timeouts, and port, use case and other adapters are unchanged.
- Given a POS sale, when normalised, then `source=POS`, `saleId`, positive exact amount, currency, direction from the sign, `transactedAt` in UTC, `mcc` and `maskedCardRef` null.
- Given the scheduler fires, then every registered customer is polled for `POS` and its cursor row is inserted on first use, with no migration.
- Given repeated ingestion, then exactly one row per `(POS, source_txn_id)`.
- Given the packaged image, then `PosSourceContractIT` passes against it.
- Given the compose stack, when a demo customer calls `GET /transactions`, then the list includes their POS transactions with `source` `POS`.

## Implementation Notes

- Port, use case, other adapters unchanged; no migration.
- Catalogue: 3 settlement credits, 2 counter-sale credits, 3 debits (refund, acquirer fee, terminal rental fee).
- Adapter sends `startingAfter` as a URI template variable (strict encoding); `-0.00` maps to `0.00` DEBIT and normalisation rejects it.
- `AdminEmitTest`: POS refused case replaced by a POS emit to a non-demo customer (still refused) plus a POS accepted case.
- Sonar fixes: split assertions in `ScheduledIngestionIT` (S5961), `isEmpty` style in `PosSaleStoreTest`.
- `OutboxRelayIT` failed once in a second full run (untouched by this story) and passed on rerun; likely flaky.

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Evidence | Route |
|---|-------|---------|---------|----------|-------|
| 1 | verification-gap | `EmitController` "not implemented yet" branch now unreachable | low | Real: all four `Source` values have an emitter; kept as deliberate guard for a missing emitter (otherwise NPE) | reject |
| 2 | blind | Stale POS cursor (400) blocks customer with no reset path | medium | Real after mock restart; frozen intent excludes fixing the in-memory restart limitation; same class as 2.2 #6 | defer |
| 3 | blind | Every non-2xx collapses to one message; can't tell stale cursor from other 400s | low | Real; status code is kept; fix adds body parsing; Story 2.5 owns per-source outcomes | reject |
| 4 | blind | Per-customer kind coverage relies on 3 customers coprime with 8 kinds | low | Same as 2.2 #2; test fails loudly if fixture changes | reject |
| 5 | blind | `PosContractTest.validate` uses `customer`'s path for all responses | low | `validateResponse` uses path only to select the operation; template matches for any id; no response check is lost | reject |
| 6 | blind | `WalkthroughIT.mockPosTotal` loop unbounded | low | Same as 2.2 #5; only on mock regression; fix adds guard | reject |
| 7 | blind | Dropped unwired-source coverage in `FetchSourceForCustomerIT` | false | `FetchSourceForCustomerTest:262` still asserts refusal of an unwired source | reject |
| 8 | blind | Fourth copy of settings/client setup | low | Spec Never forbids shared helper refactor this story | reject |
| 9 | blind | merchantId = customerId undocumented | false | Description defines `merchantId` as "The customer, as a lower-case UUID" | reject |
| 10 | blind | `terminalId` silently dropped | false | Spec Always records "`terminalId` not mapped"; adapter Javadoc lists mapped fields | reject |
| 11 | blind | Description whitespace kept | low | Other adapters pass text as given too; mock never pads | reject |
| 12 | blind | No adapter test for >4 decimals | low | `CanonicalCandidate.normalise` rejects `TOO_MANY_DECIMAL_PLACES`, covered by domain tests; adapter passes text through | reject |
| 13 | blind | Conditional Link assertion in `firstPageHoldsTwentySalesAndLinksToTheRest` | low | Conditional tolerates emits from other tests in shared context; last-page no-Link covered by `caughtUpIsAnEmptyArrayWithNoLink` and read-to-end tests | reject |
| 14 | blind | Fixture `add(odd, sale("FIRST"))` mismatched | low | Confirmed at `PosTransactionSourceTest:347`; direct correction | patch |
| 15 | blind | Link regex strict and duplicated in test helpers | low | Mock emits one exact format fixed by the description; test-only | reject |
| 16 | blind | Spec and OpenAPI not in diff | false | Excluded by design; spec is the claims file | reject |
| 17 | edge | Duplicate saleId mid-append leaves partial state | false | Ids derive from a strictly increasing source-wide seq; duplicate unreachable | reject |
| 18 | edge | seq > 999999 widens ids, breaks `^POS-\d{6}$` test | low | Unreachable in demo runs; ids stay unique; cursor is not lexically compared | reject |
| 19 | edge | Whitespace-only saleId/cursor stored then 400 forever | low | Only if source violates its own data; mock never emits; same stance as 2.2 #3 | reject |
| 20 | edge | Base URL without host / with fragment passes validation | low | Same validation as other adapters (2.2 #15); fails loudly per fetch | reject |

## Design Notes

Direction is from the merchant's point of view, which is the customer's: positive `signedAmount` is money in (`CREDIT`), so settlement batches land as income for Epic 3's "Sales revenue" rule (signal: "settlement" in the description). Mapping positive to `DEBIT` was the failure the architecture review (M3) warned about.

The cursor is the last `saleId`, not the `Link` URL: storing a URL would tie the cursor to the mock's host. Because the mock refuses a `startingAfter` it does not know, a mock restart that loses emitted sales leaves a cursor the source rejects with `400`; the unit fails each round and the cursor stays put. That is the documented in-memory restart limitation, now covering POS too.

## Verification

**Commands:**
- `docker compose build mock-sources && ./mvnw -q -pl mock-sources,ingestion-service -am verify` -- expected: green.
- `docker compose down -v && docker compose -f compose.yaml -f compose.e2e.yaml up --detach --build --wait && ./mvnw -q -pl e2e-tests -Pe2e verify` -- expected: green.
- `scripts/sonar-check.sh` -- expected: no new issues before push.

# Transaction Aggregation API

Collects a customer's transactions from several sources, categorises them, and serves them with
aggregates through an authenticated API. This is the platform skeleton: every container starts and
reports healthy, and the business behaviour arrives story by story.

## Prerequisite

Docker with Compose, with at least 6 GB of memory available to Docker (the containers' limits add
up to about 5.2 GB; Docker Desktop's default of 8 GB is enough). No JDK is needed: the images build
the code. The commands below use `curl`, `grep`, `cut` and `sed`.

## Run it

From the repository root, in order. Keycloak answers on host port **8180**, `query-api` on host
port **8080**.

1. Start everything and wait until every service is healthy:

   ```sh
   cp .env.example .env && docker compose up --detach --wait
   ```

   The first start downloads the images and builds the four application images in one shared
   build stage: expect about 4 minutes on a fast connection (measured on a GitHub Actions runner),
   and allow up to 10. Later starts, with the images built, take about 2 minutes on a CI runner and
   under a minute on a recent laptop; Keycloak is the last service to report healthy.

2. Get a token for the demo user `demo-spaza` from Keycloak (host port 8180). The password is
   `KEYCLOAK_DEMO_PASSWORD` from `.env`:

   ```sh
   TOKEN=$(curl -sf http://localhost:8180/realms/txagg/protocol/openid-connect/token \
     -d grant_type=password -d client_id=txagg-cli -d username=demo-spaza \
     --data-urlencode "password=$(grep '^KEYCLOAK_DEMO_PASSWORD=' .env | cut -d= -f2-)" \
     | sed -nE 's/.*"access_token":"([^"]+)".*/\1/p')
   [ -n "$TOKEN" ] || echo "No token: check KEYCLOAK_DEMO_PASSWORD in .env and that keycloak is healthy (docker compose ps)"
   ```

3. List that customer's transactions from `query-api` (host port 8080):

   ```sh
   curl -i http://localhost:8080/transactions -H "Authorization: Bearer $TOKEN"
   ```

   The answer is `200` with the customer's transactions, newest first. A transaction first shows
   `"categorisationStatus":"PENDING"` with `"category":null` and `"group":null` (awaiting
   categorisation); once `categoriser-service` has decided, it shows `"CATEGORISED"` with the
   category and its group, each as a code and display name (`UNCATEGORISED` when no rule matched). Nobody asks
   for them: `ingestion-service` polls the card source every 30 seconds, so within about a minute
   of the start the list fills; until then `items` is empty. The token lasts 15 minutes; run step 2
   again for a new one. `demo-salon` and `demo-courier` are the other demo users, each seeing only
   their own transactions.

   To fetch one of them, pass its `id`; the answer has the same shape as an item of the list:

   ```sh
   ID=$(curl -s "http://localhost:8080/transactions?limit=1" -H "Authorization: Bearer $TOKEN" \
     | sed -nE 's/.*"id":"([0-9a-f-]+)".*/\1/p')
   [ -n "$ID" ] || echo "No transaction yet: wait for the first poll, or run step 2 again for a new token"
   curl -i "http://localhost:8080/transactions/$ID" -H "Authorization: Bearer $TOKEN"
   ```

   Another customer's id answers `404`, exactly as an id nobody has; an id that is not a UUID
   answers `400`.

4. Read the category taxonomy, the same for every customer: each group with its code and name, and
   its categories with code, name and `excludedFromSpend` (true only for `TRANSFERS`):

   ```sh
   curl -i http://localhost:8080/categories -H "Authorization: Bearer $TOKEN"
   ```

`.env.example` holds throwaway, local-only values. Compose stops with a message naming the variable
if a password is missing.

### Stop, restart and reset

- `docker compose down` stops the stack and removes its containers. PostgreSQL, Kafka and Keycloak
  keep their data in named volumes (the schema registry keeps its schemas in PostgreSQL), so the
  next `docker compose up` starts on the same transactions, topics, schemas and realm. Only the
  traces and metrics in Grafana are lost.
- `docker compose down -v` deletes the volumes too: it resets all data, and the next start begins
  from an empty database, a fresh realm import and new topics.
- After changing source code, rebuild the images: `docker compose up --build`.
- The database roles and their passwords are created once, on an empty volume. Changing a
  `*_DB_PASSWORD` (or `POSTGRES_PASSWORD`) in `.env` after the first start needs
  `docker compose down -v` before the next `up`.
- Coming from a checkout older than these volumes (Story 1.8): run `docker compose down -v` once,
  then add `REGISTRY_DB_PASSWORD` to `.env` (see `.env.example`), or copy `.env.example` again.
- Known issue: `mock-sources` keeps its data in memory. After it restarts, its card, EFT,
  cash-voucher and POS records are generated again from the seed and the ingestion cursors are
  ahead of them, so new mock records are stored only once the mock has generated past the old
  count; until then the EFT source answers `400` (`EFT-400`) to the stored token, the cash-voucher
  source answers an empty list to the stored `sinceSeq`, and the POS source answers `400`
  (`invalid_request`) to a stored `startingAfter` whose sale it no longer holds, so that customer's
  POS unit fails each round and its cursor stays put. `docker compose down -v` avoids it.

## Categorisation

`categoriser-service` gives every ingested transaction one category of the taxonomy
(`GET /categories`): a transaction with a merchant category code by its MCC, any other by keywords
in its description. Each item of `GET /transactions` has one of three `categorisationStatus` values:

| Status | Meaning | `category` and `group` |
| --- | --- | --- |
| `PENDING` | Awaiting categorisation: the transaction is stored and listed, but the categoriser has not decided yet. | `null` |
| `CATEGORISED` | Decided by the rules. | code and name; `UNCATEGORISED` when no rule matched |
| `OVERRIDDEN` | The customer chose the category; no rule ever changes it. Set by `PUT /transactions/{id}/category` (see below). | code and name |

Awaiting categorisation and Uncategorised are different things. `PENDING` says nothing about the
transaction: the categoriser has not seen it yet, and it gets a category as soon as it does.
`UNCATEGORISED` is a decision: the categoriser saw the transaction and no rule matched, so it is a
real category (group `UNCATEGORISED`) that a later rules change or an override can replace. A
transaction is never shown as `UNCATEGORISED` while it waits.

A categoriser outage delays categories, never transactions. To see it, with the stack started as
in [Run it](#run-it) and `TOKEN` from its step 2 (run step 2 again if 15 minutes have passed):

```sh
# Stop the categoriser, then add two EFT payments for demo-spaza at the mock.
docker compose stop categoriser-service
curl -s -w '\n' -X POST http://localhost:8082/admin/emit -H 'Content-Type: application/json' \
  -d '{"source":"EFT","customerId":"2540e6ad-271b-41a3-8772-171d45777b1f","count":2}'
# Within one poll (30 s) they are listed, newest first, awaiting categorisation:
# "categorisationStatus":"PENDING","category":null
sleep 40
curl -s "http://localhost:8080/transactions?limit=5" -H "Authorization: Bearer $TOKEN" \
  | grep -oE '"categorisationStatus":"[A-Z]+","category":(null|\{"code":"[A-Z_]+")'
# Start it again: with no other step it catches up and each one becomes
# "categorisationStatus":"CATEGORISED","category":{"code":"…"
docker compose start categoriser-service
sleep 60
curl -s "http://localhost:8080/transactions?limit=5" -H "Authorization: Bearer $TOKEN" \
  | grep -oE '"categorisationStatus":"[A-Z]+","category":(null|\{"code":"[A-Z_]+")'
```

The background generator adds records meanwhile, so the newest five may include some of those; all
show `PENDING` while the categoriser is stopped. The demo data of all four sources falls into
several categories across more than one group, and each demo customer has at least one
`UNCATEGORISED` card transaction (an MCC with no mapping), so the fallback is visible. The rules are
global and live in `categoriser-service`'s schema; every result carries the `rulesetVersion` it was
decided under, and a migration that changes the rules raises it.

## Filtering transactions

`GET /transactions` takes optional filters, in any combination; all given ones hold together and
the order and pagination stay the same. `from` and `to` are inclusive business dates
(`YYYY-MM-DD`, Africa/Johannesburg); `minAmount` and `maxAmount` are inclusive bounds on the amount,
which is the magnitude whatever the direction; `categoryCode` and `groupCode` are codes of
`GET /categories`; `source` (`CARD`, `EFT`, `CASH_VOUCHER`, `POS`), `direction` (`CREDIT`, `DEBIT`)
and `status` (`PENDING`, `CATEGORISED`, `OVERRIDDEN`) are upper case. A pending transaction has no
category, so it never matches `categoryCode` or `groupCode`. With `TOKEN` from step 2 of
[Run it](#run-it):

```sh
curl -s "http://localhost:8080/transactions?direction=DEBIT&groupCode=OPERATING&minAmount=100&from=2026-11-01&to=2026-11-30" \
  -H "Authorization: Bearer $TOKEN"
```

A refused filter is a `400` `invalid-parameter` problem whose `parameter` member names it. A
`nextCursor` holds a fingerprint of the filters it was listed under: send it with the same filters
(the page size may change), or it is refused naming `cursor`.

## Overriding a category

A customer can set the category of one of their transactions with
`PUT /transactions/{id}/category` and a body `{"categoryCode": "<code>"}`, any code of
`GET /categories`, `TRANSFERS` and `UNCATEGORISED` included, whatever the transaction's status
(a `PENDING` one too). The answer is `200` with the transaction as `GET /transactions/{id}` shows
it, now `"categorisationStatus":"OVERRIDDEN"`. With `TOKEN` and `ID` from steps 2 and 3 of
[Run it](#run-it):

```sh
curl -s -X PUT "http://localhost:8080/transactions/$ID/category" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"categoryCode":"INSURANCE"}'
# {"id":"…",…,"categorisationStatus":"OVERRIDDEN","category":{"code":"INSURANCE","name":"Insurance"},
#  "group":{"code":"OPERATING","name":"Operating"}}
```

The override sticks: no categorisation that arrives later, first time or redelivered, under any
rule-set version, changes it. Choosing the category a transaction already has from the rules still
makes it `OVERRIDDEN`, so a later rule set cannot move it. Overriding again with another code
replaces it; with the code it is already overridden to, it changes nothing. A code not in the
taxonomy is `422 unknown-category`, a missing or malformed body `400 bad-request`, and another
customer's id `404`, exactly as an id nobody has; the body is checked before the id is looked up,
so a bad code is `422` whoever owns the id. In each case the transaction is unchanged. The row keeps
only the current choice and when that code was chosen (`overridden_at`, not shown by the API): there
is no history of overrides and no way to remove one in this build, both future work. The change goes through the same use case as the events (`ApplyTransition`): the row
is locked, and the row and the aggregates' rollups change in one database transaction, so an
override racing a categorisation ends overridden whichever comes first.

## Aggregates

Aggregates are computed from daily rollups that `query-api` keeps in the same database transaction
as each transaction it stores, categorises or a customer overrides, so they agree with
`GET /transactions`; an overridden transaction counts under the category the customer chose. A day is the
business date stored with each transaction when it arrives, its date in `TXAGG_BUSINESS_ZONE`
(`Africa/Johannesburg` by default; changing it later does not re-date stored transactions): a
transaction at 01:00 Johannesburg time counts toward that Johannesburg date, not the UTC date before
it, and one arriving late for a past day is in that day's totals on the next read.

Every aggregate endpoint takes `from` and `to`, ISO business dates, both inclusive, `from` not
after `to` and at most 366 days counted inclusively; anything else is `400 invalid-parameter`. The
response is a list of currency blocks, each with its own totals; amounts of different currencies
are never converted or added together, and every amount is a decimal string.

Cash flow lists, for each period, `inflow` (credits), `outflow` (debits) and `net` (inflow minus
outflow, negative when more went out). Every transaction counts, whatever its status or category,
including those awaiting categorisation and transfers. `granularity` is `day`, `week` (ISO week,
Monday to Sunday) or `month` (calendar month); every period of the range is listed, those without
transactions at zero, and a first or last period cut by the range carries its actual start and end.
With `TOKEN` from step 2 of [Run it](#run-it):

```sh
curl -s "http://localhost:8080/aggregates/cash-flow?from=2026-11-01&to=2026-11-30&granularity=week" \
  -H "Authorization: Bearer $TOKEN"
# {"from":"2026-11-01","to":"2026-11-30","granularity":"week","currencies":[{"currency":"ZAR",
#  "inflow":"…","outflow":"…","net":"…","periods":[{"start":"2026-11-01","end":"2026-11-01",…},
#  {"start":"2026-11-02","end":"2026-11-08",…},…,{"start":"2026-11-30","end":"2026-11-30",…}]}]}
```

Spend is debits only, categorised in any category that is not excluded from spend: `TRANSFERS`
(money moved between the customer's own accounts) is in no spend figure, `UNCATEGORISED` (no rule
matched) counts, and credits never do. Debits still awaiting categorisation are reported as
`awaitingCategorisation` beside `totalSpend` and are inside no category, group or total; once the
categoriser catches up, or the customer overrides the category, the amount moves into its
category. A debit overridden to `TRANSFERS` leaves every spend figure. Spend by category lists, per currency,
the category groups with spend in the range in the taxonomy's display order, each with its `total`
and its categories (only those with spend), so a group total is the sum of its categories and
`totalSpend` the sum of the groups:

```sh
curl -s "http://localhost:8080/aggregates/spend/by-category?from=2026-11-01&to=2026-11-30" \
  -H "Authorization: Bearer $TOKEN"
# {"from":"2026-11-01","to":"2026-11-30","currencies":[{"currency":"ZAR","totalSpend":"…",
#  "awaitingCategorisation":"…","groups":[{"code":"OPERATING","name":"Operating","total":"…",
#  "categories":[{"code":"UTILITIES","name":"Utilities","total":"…"},…]},…]}]}
```

Spend by period takes `granularity` as cash flow does and
lists every period with its `spend` and `awaitingCategorisation`; spend by source lists each source
(`CARD`, `EFT`, `CASH_VOUCHER`, `POS`) with spend or debits awaiting categorisation in the range. Unlike
cash flow, a currency with neither spend nor debits awaiting categorisation in the range (only
credits or transfers) has no block on any spend endpoint. For the same range, each currency's
`totalSpend` and `awaitingCategorisation` are the same on all three:

```sh
curl -s "http://localhost:8080/aggregates/spend/by-period?from=2026-11-01&to=2026-11-30&granularity=month" \
  -H "Authorization: Bearer $TOKEN"
# {"from":"2026-11-01","to":"2026-11-30","granularity":"month","currencies":[{"currency":"ZAR",
#  "totalSpend":"…","awaitingCategorisation":"…","periods":[{"start":"2026-11-01","end":"2026-11-30",…}]}]}
curl -s "http://localhost:8080/aggregates/spend/by-source?from=2026-11-01&to=2026-11-30" \
  -H "Authorization: Bearer $TOKEN"
# {"from":"2026-11-01","to":"2026-11-30","currencies":[{"currency":"ZAR","totalSpend":"…",
#  "awaitingCategorisation":"…","sources":[{"source":"CARD","spend":"…","awaitingCategorisation":"…"},…]}]}
```

So for each currency over a range, cash flow's `outflow` equals `totalSpend` plus the debits
categorised `TRANSFERS` plus `awaitingCategorisation`, and `inflow` is the sum of the credits.
`HandComputedAggregatesApiIT` checks all four endpoints, to four decimal places, against totals
worked out by hand for a fixed data set in two currencies
([`query-api/src/test/resources/hand-computed`](query-api/src/test/resources/hand-computed), with
the arithmetic in `workings.txt`), including a 01:00 Johannesburg transaction, a late arrival, and
two overrides (a debit moved into `TRANSFERS` and a pending one moved into a category);
the end-to-end `AggregatesMatchTransactionsIT` checks the same identities against
`GET /transactions` for each demo customer on the running stack.

## Sync on demand

`ingestion-service` (host port **8081**) fetches a customer's sources now, instead of at the next
scheduled poll. It takes the same Keycloak token as `query-api`, so with the stack started as in
[Run it](#run-it) and `TOKEN` from its step 2:

```sh
# Request a sync: 202 at once, before any source is fetched, with Location: /syncs/{id}.
LOCATION=$(curl -s -o /dev/null -D - -X POST http://localhost:8081/syncs -H "Authorization: Bearer $TOKEN" \
  | sed -nE 's/^[Ll]ocation: *([^[:space:]]+).*/\1/p')
echo "$LOCATION"
# Follow it: repeat this call until the status is no longer IN_PROGRESS (a few seconds).
curl -s "http://localhost:8081$LOCATION" -H "Authorization: Bearer $TOKEN"
```

The sync covers only the token's customer; a token whose customer is not registered gets `403`, and
another customer's sync or an unknown id is `404`. The answer has the overall `status`,
`requestedAt` and `completedAt` with the `+02:00` offset of Africa/Johannesburg, and one entry per
source:

| Overall status | Meaning |
| --- | --- |
| `IN_PROGRESS` | A source is still being fetched, or the rows fetched are not all published yet. |
| `COMPLETE` | Every source is `DONE` and every row the sync stored is published. Ingested and published, not necessarily categorised: categories follow within seconds, as in [Categorisation](#categorisation). |
| `PARTIAL` | At least one source `DONE` (its rows published) and at least one `FAILED`. |
| `FAILED` | Every source `FAILED`. |

A source is `IN_PROGRESS`, `DONE` or `FAILED`; a failed one carries a `failureReason` code and no
other text: `SOURCE_UNAVAILABLE` (the source failed or answered an error), `TIMEOUT` (it did not
answer in time, or a scheduled poll held its cursor for longer than `TXAGG_SYNC_SOURCE_WAIT`, 30 s)
or `REJECTED` (its circuit breaker or bulkhead refused the call). Fail POS as in
[Fail and heal a source](#fail-and-heal-a-source) to see a `PARTIAL` sync.

A customer has at most one sync in flight: a `POST /syncs` while one is answers `202` with that
sync's `Location`, and starts nothing. After a sync ends `COMPLETE` or `PARTIAL`, a new request
within the cooldown (`TXAGG_SYNC_COOLDOWN`, 60 s) is refused with `429` and a `Retry-After` header in
whole seconds; a `FAILED` sync starts no cooldown, so the customer can retry at once. Every error is a
problem details body whose `type` is listed in [docs/problem-types.md](docs/problem-types.md); both
services refuse a missing, expired or foreign token alike. The API description is at
http://localhost:8081/swagger-ui.html and committed as
[docs/openapi/ingestion-service.json](docs/openapi/ingestion-service.json). The end-to-end suite's
`SyncE2EIT` runs both calls against the stack, once with every source and once with POS failed, and
checks that records emitted before the sync are listed by `GET /transactions`; `compose.e2e.yaml` turns the
cooldown off for it.

## Host ports

Each port is published on `127.0.0.1` only and can be changed in `.env`.

| Service | Address | Variable |
| --- | --- | --- |
| `query-api` | http://localhost:8080 | `QUERY_API_PORT` |
| `ingestion-service` | http://localhost:8081 | `INGESTION_SERVICE_PORT` |
| `mock-sources` | http://localhost:8082 | `MOCK_SOURCES_PORT` |
| Keycloak | http://localhost:8180 | `KEYCLOAK_PORT` |
| Grafana (traces, metrics) | http://localhost:3000 | `GRAFANA_PORT` |

Health, on each service: `GET /actuator/health/liveness` and `GET /actuator/health/readiness`.
PostgreSQL, Kafka, the schema registry and `categoriser-service` stay inside the compose network.

## Mock sources

`mock-sources` stands in for the transaction sources. Each source's API is fixed by an OpenAPI
description in `contracts/src/main/resources/sources/`, and the three demo customers are defined
once, in `contracts/src/main/resources/fixtures/demo-customers.json`. The mock serves, from
synthetic, in-memory data, the `CARD` source at `GET /card/transactions?customerId=…&page=…&size=…`
and the `EFT` source at `GET /eft/customers/{customerId}/payments?limit=…&after=…`, where `after` is
the opaque `next` token of the previous response (absent for the first batch), and the
`CASH_VOUCHER` source at `GET /cash-vouchers/events?accountRef=…&sinceSeq=…&max=…`, where `sinceSeq`
is `0` for the first request and then the `lastSeq` of the previous response, and the `POS` source at
`GET /pos/merchants/{merchantId}/sales?startingAfter=…&pageLimit=…`, a bare JSON array whose next
page is in the `Link` header (`<…?startingAfter=<last saleId>&pageLimit=…>; rel="next"`; no
`rel="next"` at the end), where `startingAfter` is absent for the first page. EFT records carry a
`DR`/`CR` indicator and a local South African `valueDateTime`; their references cover payroll, rent,
SARS tax, own-account transfers, utilities, insurance, loan repayments and income. EFT `limit` is 1
to 100 (default 25); a bad `after`, or one past the customer's current end, gets `400` with
`errorCode` `EFT-400`. Cash-voucher events are voucher purchases (`ISSUED`, money out) and
redemptions (`REDEEMED`, money in) at synthetic retail and spaza outlets, with `value` a JSON number
and the time in epoch milliseconds (`occurredAtEpochMs`); one `seq` numbers the events of every
customer, so a customer's `seq` values are increasing but not contiguous. Cash-voucher `max` is 1 to
500 (default 100); a `sinceSeq` past the end is not an error (no events, `lastSeq` echoes it); a
missing or bad parameter gets `400` with `{"status":400,"detail":"…"}`. POS sales are a merchant's
counter sales and settlement credits (`Card settlement batch`, `QR payment settlement`,
`Cash sales settlement`) as positive `signedAmount` strings (money in), and refunds and
acquirer/terminal fees as negative ones (money out), with `timestamp` at the `+02:00` offset; one
sequence numbers every merchant's sales (`POS-000001`, …). POS `pageLimit` is 1 to 100 (default
20); an unknown merchant gets `[]`; a bad parameter, or a `startingAfter` that is not a sale of this
merchant, gets `400` with `{"error":"invalid_request","message":"…"}`. The seed (`TXAGG_MOCK_SEED`)
fixes each record's id and amount, plus, for card, its merchant and masked card and, for EFT, its
reference and counterparty; the times of the start-up records are counted back from the moment the
mock starts. `POST /admin/emit` with a JSON body such as
`{"source":"CARD","customerId":"…","count":3,"transactedAt":"2026-11-01T08:00:00Z"}` appends new
records for a demo customer at the end of the source's arrival order (`"source":"EFT"` for EFT,
`"source":"CASH_VOUCHER"` for cash vouchers, `"source":"POS"` for POS sales); `transactedAt` is optional and a past time stands for
a late arrival. A background generator appends one record per demo customer and source every 20
seconds (`TXAGG_MOCK_GENERATOR_INTERVAL`), so new transactions appear without any request;
`TXAGG_MOCK_GENERATOR_ENABLED=false` switches it off. `GET /admin/customers` lists, read-only, the
customers the mock holds records for: `{"customers":["…","…","…"]}`.

`ingestion-service` collects card, EFT, cash-voucher and POS transactions on its own, all four
sources polled: every 30 seconds
(`TXAGG_INGESTION_POLL_INTERVAL`) it reads each source for every registered customer from that
customer's cursor for that source and stores only what is new. Each source has its own adapter with
its own base URL and timeouts (`TXAGG_INGESTION_CARD_*`, `TXAGG_INGESTION_EFT_*`,
`TXAGG_INGESTION_CASH_VOUCHER_*`, `TXAGG_INGESTION_POS_*`). EFT times are converted from South African time to UTC;
cash-voucher epoch milliseconds are read as UTC instants, `ISSUED` becomes a debit and `REDEEMED` a
credit, and the description reads `Cash voucher purchase | <outlet>` or
`Cash voucher redemption | <outlet>`. A POS `signedAmount` of `-X` becomes a debit of `X` and `X` a
credit of `X` (the merchant's money in, so settlements count as income); its `+02:00` timestamp is
converted to UTC, the description is the `itemSummary`, and the POS cursor is the last `saleId`
read (the `Link` header is not stored). `TXAGG_INGESTION_SCHEDULER_ENABLED=false` switches
polling off.

Every stored transaction is published, and nothing else. Each newly stored transaction gets an
`outbox` row in the same database transaction; an outbox relay, the only Kafka producer in the
service, publishes pending rows every second (`TXAGG_OUTBOX_RELAY_INTERVAL`), at most 100 at a time
(`TXAGG_OUTBOX_BATCH_SIZE`), as `TransactionIngested` Avro events on
`txagg.transaction.ingested.v1` (3 partitions, `TXAGG_KAFKA_PARTITIONS`), keyed by customer id, with
the schema registered in Apicurio Registry as `txagg.transaction.ingested.v1-value`. A row is
marked published only after the broker acknowledged it, so a broker outage or a restart delays
events but loses none; delivery is at-least-once, and a resent event keeps its `eventId`. The event
schemas, the topic name and the Kafka client settings every service imports live in `contracts`.

### Fail and heal a source

A test and demonstration control over synthetic data: the mock's fault endpoint makes one source
slow, hung or failing while the other three stay normal. It is published on the mock's host port
(`MOCK_SOURCES_PORT`, default 8082), needs no token and holds its settings in memory only, so a
mock restart heals every source. Each source (`CARD`, `EFT`, `CASH_VOUCHER`, `POS`) has four
settings: `latencyMs` (0 to 60000, added to every request), `hang` (`true` holds every request
until the hang is cleared or reset, at most 5 minutes), `errorRate` (0 to 1, the share of requests
that fail) and `failNext` (0 to 1000, how many of the next requests fail, counted down as they do).
A failed request gets `503` with `{"error":"injected_failure"}`. Faults apply only to that source's
data path; the admin endpoints and the health probes are never faulted.

```bash
# Fail every POS call; the other sources stay normal.
curl -s -X PUT http://localhost:8082/admin/sources/POS/faults \
  -H 'Content-Type: application/json' -d '{"errorRate":1}'
# Read the current settings: {"latencyMs":0,"hang":false,"errorRate":1,"failNext":0}
curl -s http://localhost:8082/admin/sources/POS/faults
# Fail the next 1000 POS calls instead: once the breaker opens, failNext stops counting down,
# because the calls no longer reach the mock.
curl -s -X PUT http://localhost:8082/admin/sources/POS/faults \
  -H 'Content-Type: application/json' -d '{"failNext":1000}'
# Hang POS, or slow it down by two seconds.
curl -s -X PUT http://localhost:8082/admin/sources/POS/faults \
  -H 'Content-Type: application/json' -d '{"hang":true}'
curl -s -X PUT http://localhost:8082/admin/sources/POS/faults \
  -H 'Content-Type: application/json' -d '{"latencyMs":2000}'
# Heal POS: back to normal.
curl -s -X DELETE http://localhost:8082/admin/sources/POS/faults
```

`PUT` replaces all four settings (a field left out is normal); `DELETE` resets the source and
releases its hung requests at once (a request already in its added latency still finishes that
delay). An unknown source, an unknown field or a value out of range gets `400` with
`{"reason":"…"}`, which names the rule broken, never the value sent.

#### What to observe

Which source is unhealthy shows in `ingestion-service`'s metrics, exported over OTLP to the
`otel-lgtm` backend (every 30 seconds, `TXAGG_OTLP_METRICS_STEP`) and read in Grafana
(http://localhost:3000, `GRAFANA_PORT`; Explore, Prometheus datasource), or from the shell through
Grafana's Prometheus datasource proxy, which needs no login:

| Metric (as Prometheus names it) | Tags | Counts |
|---|---|---|
| `txagg_ingestion_units_total` | `source`, `outcome` | ingestion units (one source, one customer) that ended: `success` read the source to the end, `failure` failed (an error after retries, a `4xx`, a store failure), `rejected` ended because the source's open circuit breaker or full bulkhead refused its call (earlier attempts or pages of the same unit may have reached the source) |
| `txagg_ingestion_records_ingested_total` | `source` | transactions newly stored, counted once their page is committed |
| `txagg_ingestion_records_rejected_total` | `source` | source records skipped because they could not be normalised |
| `resilience4j_circuitbreaker_state` | `name`, `state` | 1 for the current state of each breaker (`card`, `eft`, `cash-voucher`, `pos`): `closed`, `open`, `half_open`, … |
| `resilience4j_circuitbreaker_not_permitted_calls_total`, `resilience4j_circuitbreaker_failure_rate`, `resilience4j_circuitbreaker_calls_milliseconds_count`, `resilience4j_bulkhead_available_concurrent_calls`, `resilience4j_retry_calls_total` | `name`, `kind` | per instance: calls refused while open, failure rate, calls by `kind` (`successful`, `failed`, `ignored`), free bulkhead slots, retries by `kind` |

`source` is `CARD`, `EFT`, `CASH_VOUCHER` or `POS`. No tag holds a customer id, a description or a
card reference.

```bash
# Units by source and outcome: with POS failed, POS's failure and then rejected counts rise while
# the other three sources' success counts keep rising.
curl -s -G http://localhost:3000/api/datasources/proxy/uid/prometheus/api/v1/query \
  --data-urlencode 'query=sum by (source, outcome) (txagg_ingestion_units_total)'
# The state each breaker is in: pos shows open while POS fails, then half_open and closed by itself
# once healed.
curl -s -G http://localhost:3000/api/datasources/proxy/uid/prometheus/api/v1/query \
  --data-urlencode 'query=resilience4j_circuitbreaker_state == 1'
# Records stored per source: POS catches up after healing.
curl -s -G http://localhost:3000/api/datasources/proxy/uid/prometheus/api/v1/query \
  --data-urlencode 'query=sum by (source) (txagg_ingestion_records_ingested_total)'
```

A value appears up to one export step after it changes. The logs say the same per unit:
`docker compose logs -f ingestion-service | grep 'Ingestion unit'` shows the failed
source's units ending `FAILED` while the other sources' units keep storing, and
`GET /transactions` keeps listing the other sources' new transactions. In `ingestion-service`, each
adapter's page fetch has its own Resilience4j retry, circuit breaker and bulkhead, named `card`,
`eft`, `cash-voucher` and `pos` and configured under `resilience4j.*` in its `application.yaml`;
no instance is shared between sources:

- **Transient failures** (an I/O error, a timeout, a `5xx` such as the injected `503`) are retried,
  three attempts 500 ms apart, and counted by the source's breaker. Once at least 5 calls are
  recorded and half or more of the last 10 failed, the breaker opens and further calls are refused without reaching the source; after
  30 seconds it lets 2 trial calls through (half-open) and closes again by itself when they
  succeed. The next poll then ingests everything that arrived meanwhile, exactly once.
- **Non-transient failures** (a `4xx`, such as the `400` for a POS `startingAfter` the mock no
  longer knows after a restart; a body that cannot be read; a missing id or position; a stored
  cursor that cannot be read) fail only that customer's unit, once, without a retry, and the breaker
  ignores them, so one customer's bad data cannot stop the source for every other customer.
- A failed or refused fetch fails its unit with the cursor where it was: no partial page is stored.
- Each source is polled on its own thread, so a hung or slow source neither delays nor skips the
  others' polls. The bulkhead (2 calls of a source at a time, a third refused at once) guards a
  source against concurrent callers, such as the on-demand sync of Epic 6; the single poll thread
  of a source never fills it.

## Build and test

For development, with JDK 25 (Temurin) and Docker. The order is the one CI uses.

```sh
./mvnw -B package                           # package and unit tests
docker compose build                        # images
./mvnw -B verify -DskipUnitTests=true       # integration and contract tests (Testcontainers)
docker compose -f compose.yaml -f compose.e2e.yaml up --detach --wait   # start the stack
./mvnw -B -Pe2e -pl e2e-tests -am verify    # end-to-end tests against the running stack
```

The end-to-end suite runs only under `-Pe2e`, against a stack that is already running; it never
starts the stack, and only the categoriser outage test stops a container (`categoriser-service`,
started again when the test ends). `compose.e2e.yaml` switches the mock's background generator off, so
each customer's card, EFT, cash-voucher and POS totals change only through the suite's own emits,
which the walkthrough test reads live from the mock when it checks that the API reaches exactly their
sum. The e2e classes must run one after another, not in parallel: the isolation test fails POS for
every customer, and the outage test stops the categoriser, while they run. `compose.e2e.yaml` also shortens the ingestion poll interval (5 s), the circuit breakers'
open wait (10 s) and the metrics export step (5 s). The isolation test fails POS through the mock's
fault endpoint, emits new records for all four sources, checks that the other three are listed and
counted as `success` while POS's `failure`/`rejected` count rises, then heals POS and checks that
its accumulated records appear exactly once with no other step; it reads the counters through
Grafana as above and always heals POS when it ends.
The outage test stops `categoriser-service`, emits new records for all four sources, checks that
they are listed `PENDING` with no category, then starts it and checks that each becomes
`CATEGORISED` exactly once; another test checks that each demo customer's categorised transactions
span several categories and groups, every source with one not `UNCATEGORISED`, and at least one
`UNCATEGORISED`.
It follows the walkthrough above (a token from Keycloak on its host port, then `GET /transactions`),
waits up to two minutes for every card, EFT, cash-voucher and POS record to arrive with no ingestion
request made, and checks
that the fixture in `contracts`, the realm users' `customer_id`, `ingestion.customer_registry` and
the mock's `GET /admin/customers` hold exactly the same customer ids. Start from an empty volume
(`docker compose down -v` first) so the mock's totals and the stored rows match.

The images must be built before the integration step: integration and contract tests run on the
compose images, and the adapters' contract tests (`CardSourceContractIT`, `EftSourceContractIT`,
`CashVoucherSourceContractIT`, `PosSourceContractIT`) run
against the packaged `txagg/mock-sources:local` image, never a stub. Without it the test fails with
"run `docker compose build mock-sources` first".

## Sonar check before a PR

SonarCloud's PR quality gate fails on any bug or vulnerability in new code. To catch those before
pushing, run the same Java analyzers on a local SonarQube (Docker, first start takes about a minute):

```sh
git config core.hooksPath .githooks         # once: run the check on every branch push
scripts/sonar-check.sh                      # or run it by hand
```

It fails when files changed against `origin/main` carry any open issue: bug, vulnerability or code
smell. Security hotspots are listed but do not fail it. The SonarQube container (`txagg-sonar`, port
9009) is kept for the next run. `SKIP_SONAR=1 git push` skips the hook once.

The design is described in `docs/`: the [brief](docs/brief.md), [C4 diagrams](docs/c4/context.md),
[architecture decision records](docs/adr/README.md), the [AWS target and next steps](docs/production.md)
and [data protection](docs/data-protection.md). The API descriptions are in [docs/openapi](docs/openapi)
and the problem types in [docs/problem-types.md](docs/problem-types.md).

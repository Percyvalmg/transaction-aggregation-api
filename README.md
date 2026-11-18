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

   The answer is `200` with the customer's card transactions, newest first, each with
   `"categorisationStatus":"PENDING"` and `"category":null`: they await categorisation. Nobody asks
   for them: `ingestion-service` polls the card source every 30 seconds, so within about a minute
   of the start the list fills; until then `items` is empty. The token lasts 15 minutes; run step 2
   again for a new one. `demo-salon` and `demo-courier` are the other demo users, each seeing only
   their own transactions.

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
starts or stops a container. `compose.e2e.yaml` switches the mock's background generator off, so
each customer's card, EFT, cash-voucher and POS totals are fixed while the suite checks that the API
reaches exactly their sum.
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

The design is described in `docs/`: the brief, C4 diagrams and architecture decision records.

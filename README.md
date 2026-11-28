# Transaction Aggregation API

Collects a customer's transactions from four mock sources (card, EFT and bank transfer, cash
voucher, merchant point of sale), gives each one a category from a fixed small-business taxonomy,
and serves the transactions and their aggregates through an authenticated REST API. Three services
share only Kafka events: `ingestion-service` polls the sources and publishes each stored
transaction through a transactional outbox, `categoriser-service` categorises them, and `query-api`
keeps the read model and serves it. `mock-sources` stands in for the four sources. Everything runs
locally under Docker Compose; all data is synthetic.

- [Prerequisites](#prerequisites)
- [Start](#start)
- [Walkthrough](#walkthrough): token, transactions of all four sources, taxonomy, aggregates,
  override, sync, a failing source, a categoriser outage
- [Observability](#observability): traces, metrics, one transaction's trace, health endpoints
- [Build and test](#build-and-test)
- [Documentation](#documentation)
- [Known limitations](#known-limitations)
- Reference: [categorisation](#categorisation), [filtering](#filtering-transactions),
  [overrides](#overriding-a-category), [aggregates](#aggregates), [sync](#sync-on-demand),
  [host ports](#host-ports), [mock sources](#mock-sources),
  [failing a source](#fail-and-heal-a-source), [Sonar check](#sonar-check-before-a-pr)

## Prerequisites

- Docker with Compose v2, with at least 6 GB of memory available to Docker. The containers' limits
  add up to about 5.2 GB; Docker Desktop's default of 8 GB is enough. In a rehearsal of the
  walkthrough the whole stack used about 3.5 GB at its peak, and each JVM service ran within a few
  MiB of its 384 MiB limit without being killed.
- The first start downloads the images and builds the four application images: about 4 to 5
  minutes on a fast connection (on a GitHub Actions runner the images build in about 1 minute and
  every service is healthy about 3.5 minutes later). Allow up to 10 minutes.
- `curl`, `grep`, `cut`, `sed`, `sort`, `uniq` and `date`, in bash or zsh. The walkthrough needs nothing
  else: no JDK, since the images build the code.
- Host ports 8080, 8081, 8082, 8180 and 3000 free on `127.0.0.1` (each can be changed in `.env`).
- Only for [Build and test](#build-and-test): JDK 25 (Temurin). The integration tests start
  containers through Testcontainers and the end-to-end suite stops and starts a compose service, so
  they run on the host, next to Docker.

## Start

From the repository root:

```sh
cp .env.example .env && docker compose up --detach --wait
```

It returns once all nine containers are healthy; Keycloak is the last. Later starts, with the
images built, take under a minute on a recent laptop. `.env.example` holds throwaway, local-only
values; compose stops with a message naming the variable if a password is missing.

The public API is served on two host ports, each with its Swagger UI (open without a token; use
**Authorize** with the token of walkthrough step 1 to try a call):

| Service | Serves | Swagger UI |
| --- | --- | --- |
| `query-api`, port **8080** | transactions, categories, aggregates, category overrides | http://localhost:8080/swagger-ui.html |
| `ingestion-service`, port **8081** | on-demand syncs | http://localhost:8081/swagger-ui.html |

Keycloak (tokens) is on port 8180, `mock-sources` on 8082 and Grafana (traces and metrics) on 3000:
see [Host ports](#host-ports).

A [Bruno](https://www.usebruno.com/) collection in `bruno/` calls every endpoint of both services
and the mock's admin endpoints. Copy its secrets first (`cp bruno/.env.example bruno/.env`), then
open the folder in Bruno and select the `local` environment: the
collection fetches and refreshes a Keycloak token on its own (password grant, `demo-spaza` by
default; change `username` in the environment to switch customer). From the command line:
`cd bruno && bru run --env local Transactions Categories Aggregates Syncs`.

## Walkthrough

Run the steps in order, in one shell, from the repository root; each reuses the variables of the
earlier ones. Nobody needs to ask for data: the mock adds one record per customer and source every
20 seconds and `ingestion-service` polls every source every 30 seconds, so numbers keep moving while
you watch. A token lasts 15 minutes: if a call answers `401`, run step 1 again. The commands use
the default host ports; if you changed one in `.env`, change it in the commands too.

### 1. Get a token from the local Keycloak

The realm holds three synthetic demo users, `demo-spaza`, `demo-salon` and `demo-courier`, each
mapped to one demo customer by a `customer_id` claim. They are test fixtures with no real person
behind them; their password is the throwaway `KEYCLOAK_DEMO_PASSWORD` of `.env`.

```sh
TOKEN=$(curl -sf http://localhost:8180/realms/txagg/protocol/openid-connect/token \
  -d grant_type=password -d client_id=txagg-cli -d username=demo-spaza \
  --data-urlencode "password=$(grep '^KEYCLOAK_DEMO_PASSWORD=' .env | cut -d= -f2-)" \
  | sed -nE 's/.*"access_token":"([^"]+)".*/\1/p')
[ -n "$TOKEN" ] || echo "No token: check KEYCLOAK_DEMO_PASSWORD in .env and that keycloak is healthy (docker compose ps)"
```

### 2. List transactions from all four sources

```sh
curl -s "http://localhost:8080/transactions?limit=200" -H "Authorization: Bearer $TOKEN" \
  | grep -oE '"source":"[A-Z_]+"' | sort | uniq -c
```

Within about a minute of the start this counts the newest 200 transactions by source: `CARD`,
`EFT`, `CASH_VOUCHER` and `POS`. Before the first poll the list is empty. To see one transaction in
full:

```sh
curl -s -w '\n' "http://localhost:8080/transactions?limit=1" -H "Authorization: Bearer $TOKEN"
```

The list is newest first, paged by `nextCursor`. Each item has its source, a decimal-string
`amount` with `currency` and `direction`, `transactedAt` at the Africa/Johannesburg offset, and a
`categorisationStatus`: `PENDING` with `"category":null` and `"group":null` while it awaits
categorisation, then `CATEGORISED` with the category and its group, each as a code and a display
name (`UNCATEGORISED` when no rule matched). `demo-salon` and `demo-courier` see only their own
transactions; another customer's transaction id answers `404`, exactly as an id nobody has.

### 3. Read the taxonomy

```sh
curl -s -w '\n' http://localhost:8080/categories -H "Authorization: Bearer $TOKEN"
```

The same for every customer: each group with its code and name, and its categories with code, name
and `excludedFromSpend` (true only for `TRANSFERS`).

### 4. Read each aggregate

For the year to date in the business zone (on 1 January, set `FROM` to a date of last year):

```sh
TO=$(TZ=Africa/Johannesburg date +%F); FROM=${TO%%-*}-01-01; echo "$FROM to $TO"
curl -s -w '\n' "http://localhost:8080/aggregates/cash-flow?from=$FROM&to=$TO&granularity=month" \
  -H "Authorization: Bearer $TOKEN"
curl -s -w '\n' "http://localhost:8080/aggregates/spend/by-category?from=$FROM&to=$TO" \
  -H "Authorization: Bearer $TOKEN"
curl -s -w '\n' "http://localhost:8080/aggregates/spend/by-period?from=$FROM&to=$TO&granularity=month" \
  -H "Authorization: Bearer $TOKEN"
curl -s -w '\n' "http://localhost:8080/aggregates/spend/by-source?from=$FROM&to=$TO" \
  -H "Authorization: Bearer $TOKEN"
```

Cash flow is inflow, outflow and net per period, counting every transaction. Spend counts
categorised debits except `TRANSFERS`; debits still awaiting categorisation are reported apart, as
`awaitingCategorisation`. Every figure is per currency, never converted. See
[Aggregates](#aggregates) for the rules.

### 5. Override a category and see the aggregates change

Pick a categorised debit, read its day's spend, override its category to `TRANSFERS` (money moved
between the customer's own accounts, excluded from spend), and read the day's spend again:

```sh
ID=$(curl -s "http://localhost:8080/transactions?direction=DEBIT&status=CATEGORISED&groupCode=OPERATING&limit=1" \
  -H "Authorization: Bearer $TOKEN" | sed -nE 's/.*"id":"([0-9a-f-]+)".*/\1/p')
[ -n "$ID" ] || echo "No categorised OPERATING debit yet: wait for the next poll, or run step 1 again for a new token"
DAY=$(curl -s "http://localhost:8080/transactions/$ID" -H "Authorization: Bearer $TOKEN" \
  | sed -nE 's/.*"transactedAt":"([0-9]{4}-[0-9]{2}-[0-9]{2}).*/\1/p'); echo "$ID on $DAY"
curl -s "http://localhost:8080/aggregates/spend/by-category?from=$DAY&to=$DAY" \
  -H "Authorization: Bearer $TOKEN" | grep -oE '"totalSpend":"[^"]+"'
curl -s -w '\n' -X PUT "http://localhost:8080/transactions/$ID/category" -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"categoryCode":"TRANSFERS"}'
curl -s "http://localhost:8080/aggregates/spend/by-category?from=$DAY&to=$DAY" \
  -H "Authorization: Bearer $TOKEN" | grep -oE '"totalSpend":"[^"]+"'
```

The `PUT` answers the transaction, now `"categorisationStatus":"OVERRIDDEN"` in `TRANSFERS`, and the
day's `totalSpend` drops by its amount. When the day is today, a debit of that day that the
generator adds or the categoriser decides between the two reads can move it too. No later categorisation changes an override. See
[Overriding a category](#overriding-a-category).

### 6. Request a sync and follow it

`ingestion-service` takes the same token:

```sh
LOCATION=$(curl -s -o /dev/null -D - -X POST http://localhost:8081/syncs -H "Authorization: Bearer $TOKEN" \
  | sed -nE 's/^[Ll]ocation: *([^[:space:]]+).*/\1/p'); echo "$LOCATION"
[ -n "$LOCATION" ] || echo "No sync accepted: within 60 s of the last sync it is 429; wait and request again"
curl -s -w '\n' "http://localhost:8081$LOCATION" -H "Authorization: Bearer $TOKEN"
```

`POST /syncs` answers `202` at once, before any source is fetched, with `Location: /syncs/{id}`.
Repeat the `GET` until the status is no longer `IN_PROGRESS` (a few seconds): `COMPLETE`, with
every source `DONE`. A second request while one runs returns the same sync; one within 60 seconds of
the last completed sync gets `429` with `Retry-After`. See [Sync on demand](#sync-on-demand).

### 7. Fail one source and see the others keep flowing

Fail every call to the POS source at the mock, wait for two polls, and print the time of each
source's newest transaction:

```sh
curl -s -w '\n' -X PUT http://localhost:8082/admin/sources/POS/faults \
  -H 'Content-Type: application/json' -d '{"errorRate":1}'
sleep 60
for source in CARD EFT CASH_VOUCHER POS; do
  printf '%s ' "$source"
  curl -s -w '\n' "http://localhost:8080/transactions?source=$source&limit=1" -H "Authorization: Bearer $TOKEN" \
    | sed -nE 's/.*"transactedAt":"([^"]+)".*/\1/p'
done
```

`CARD`, `EFT` and `CASH_VOUCHER` show a time from the last half minute; `POS` stays at the newest
record stored before it was failed. Heal it, and with no other step its circuit breaker closes and the POS records
that piled up arrive, each once:

```sh
curl -s -w '\n' -X DELETE http://localhost:8082/admin/sources/POS/faults
sleep 90
for source in CARD EFT CASH_VOUCHER POS; do
  printf '%s ' "$source"
  curl -s -w '\n' "http://localhost:8080/transactions?source=$source&limit=1" -H "Authorization: Bearer $TOKEN" \
    | sed -nE 's/.*"transactedAt":"([^"]+)".*/\1/p'
done
```

The per-source outcome counters and breaker states are in Grafana: see
[What to observe](#what-to-observe).

### 8. Stop the categoriser and see new transactions appear awaiting categorisation

```sh
docker compose stop categoriser-service
# Add two EFT payments at the mock for demo-spaza (its customer id in the demo fixture).
curl -s -w '\n' -X POST http://localhost:8082/admin/emit -H 'Content-Type: application/json' \
  -d '{"source":"EFT","customerId":"2540e6ad-271b-41a3-8772-171d45777b1f","count":2}'
sleep 40
curl -s "http://localhost:8080/transactions?limit=5" -H "Authorization: Bearer $TOKEN" \
  | grep -oE '"categorisationStatus":"[A-Z]+","category":(null|\{"code":"[A-Z_]+")'
```

Within one poll the new transactions are listed, newest first, as
`"categorisationStatus":"PENDING","category":null`: stored and visible, awaiting categorisation,
never shown as `UNCATEGORISED`. Start the categoriser again and, with no other step, it catches up:

```sh
docker compose start categoriser-service
sleep 60
curl -s "http://localhost:8080/transactions?limit=5" -H "Authorization: Bearer $TOKEN" \
  | grep -oE '"categorisationStatus":"[A-Z]+","category":(null|\{"code":"[A-Z_]+")'
```

Each now shows `"categorisationStatus":"CATEGORISED","category":{"code":"…"`. The generator adds
records meanwhile, so the newest five may include some of those; all show `PENDING` while the
categoriser is stopped.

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
- `mock-sources` keeps its data in memory; restart it only together with `docker compose down -v`
  (see [Known limitations](#known-limitations)).

## Build and test

Needs JDK 25 (Temurin) and Docker, with `.env` copied as in [Start](#start). The order is the
architecture's build order, the one CI runs: package and unit tests, then images, then integration,
contract and API tests, then end to end.

```sh
./mvnw -B package                                    # package and unit tests
docker compose build                                 # images
./mvnw -B verify -DskipUnitTests=true                # integration, contract and API tests (Testcontainers)
docker compose down -v                               # deletes all data: the e2e suite needs empty volumes
docker compose -f compose.yaml -f compose.e2e.yaml up --detach --wait
./mvnw -B -Pe2e -pl e2e-tests -am verify -DskipUnitTests=true   # end to end, against the running stack
docker compose down -v
```

On a recent laptop with the Maven and Docker caches warm the whole block takes about 9 minutes:
under a minute to package, about 6.5 minutes of integration, contract and API tests, half a minute to
start the stack and under a minute of end-to-end tests. The first run downloads the Maven
dependencies and builds the images, and takes longer; CI's job takes about 22 minutes.

The images must be built before the integration step: integration and contract tests run on the
compose images, and the adapters' contract tests (`CardSourceContractIT`, `EftSourceContractIT`,
`CashVoucherSourceContractIT`, `PosSourceContractIT`) run against the packaged
`txagg/mock-sources:local` image, never a stub. Without it they fail with "run
`docker compose build mock-sources` first". API tests (`*ApiIT`) call each service over HTTP with
signed test tokens and no Keycloak.

The end-to-end suite runs only under `-Pe2e`, against a stack that is already running; it never
starts the stack. `compose.e2e.yaml` switches the mock's background generator off, so each
customer's records change only through the suite's own emits, and shortens the ingestion poll
(5 s), the circuit breakers' open wait (10 s) and the metrics export step (5 s); it also turns the
sync cooldown off. The classes run one after another, never in parallel, since some fail POS or stop
the categoriser for every customer:

- `WalkthroughIT` performs the [walkthrough](#walkthrough)'s eight steps in the same order, for
  `demo-spaza`: a token from Keycloak on its host port; every card, EFT, cash-voucher and POS record
  the mock holds reaching `GET /transactions` (read live from the mock, for all three demo users)
  with no ingestion request; the taxonomy; the four aggregates for the year to date; an override to
  `TRANSFERS` that lowers the day's `totalSpend` by exactly the amount; a sync that ends `COMPLETE`;
  POS failed while new records of the other three sources are listed, then healed and caught up;
  the categoriser stopped while new records are listed `PENDING`, then started and each record
  `CATEGORISED` exactly once. Where the README waits for the generator, the test emits the records.
- `SourceIsolationE2EIT` fails POS and also checks the per-source counters and breaker states
  through Grafana, and that POS's records appear exactly once after healing.
- `SyncE2EIT` checks one token for both services, identical problem bodies for refused requests,
  and a `COMPLETE` and a `PARTIAL` sync whose records are listed.
- `AggregatesMatchTransactionsIT` checks each demo customer's aggregates against the sums of the
  listed transactions; `DemoCategoriesIT` that the demo data spans several categories and groups and
  shows the `UNCATEGORISED` fallback; `DemoCustomersIT` that the fixture in `contracts`, the realm
  users' `customer_id`, `ingestion.customer_registry` and the mock hold the same customer ids;
  `SmokeIT` the health probes.

## Documentation

- [Brief](docs/brief.md): the assignment as received.
- C4 diagrams: [system context](docs/c4/context.md) and [containers](docs/c4/container.md).
- [Architecture decision records](docs/adr/README.md), one per decision with its rejected
  alternatives.
- OpenAPI descriptions, generated by springdoc and checked by a test against the running code:
  [query-api](docs/openapi/query-api.json) and [ingestion-service](docs/openapi/ingestion-service.json).
- [Problem types](docs/problem-types.md): every `type` of an error body.
- [Data protection](docs/data-protection.md): synthetic data, POPIA, minimisation, retention,
  encryption and access.
- [Production](docs/production.md): the AWS target (described, not deployed) and the next steps.

## Known limitations

### Out of scope

Out of scope by design, and described in [docs/production.md](docs/production.md): removing an
override and keeping its history, per-customer merchant rules, a fraud or rules engine, more than
one `ingestion-service` instance, re-categorisation after a rule-set change, dead-letter redrive,
retention jobs, erasure and export endpoints, field-level encryption, a cloud deployment and
Terraform.

### Against the capabilities of the specification

| Capability | Result | Shown by |
| --- | --- | --- |
| CAP-1 four mock sources | Met. One shortfall against the success signal: "stops one mock" is done by failing a source through the mock's fault endpoint, because one `mock-sources` application serves all four ([ADR 0004](docs/adr/0004-one-mock-application-for-the-four-sources.md)). | Walkthrough step 7; `*ContractTest`, `*SourceContractIT`, `FaultInjectionTest` |
| CAP-2 isolated ingestion | Met | Step 7; `SourceIsolationE2EIT`, `SourceIsolationIT` |
| CAP-3 normalise, dedupe, idempotent | Met | `IngestionStoreIT`, `ScheduledIngestionIT`, `WalkthroughIT` step 2 (exact counts) |
| CAP-4 polling and on-demand sync | Met. The end-to-end sync tests cannot tell whether the sync or the 5-second poll fetched a record; `SyncApiIT` proves it with the poll switched off. | Steps 2 and 6; `SyncE2EIT`, `SyncApiIT`, `SyncAdmissionIT` |
| CAP-5 store and publish cannot drift | Met | `OutboxRelayIT` (paused broker, stop between store and publish), `OutboxStoreIT` |
| CAP-6 categorisation | Met | Steps 2 and 8; `CategorisationChainTest` (a strategy added in a test), `CategorisedEventIT`, `DemoCategoriesIT` |
| CAP-7 customer override | Met for later and redelivered categorisations under any rule-set version. Re-categorisation after a rule-set change has no trigger in this build, so it cannot revert an override either. | Step 5; `CategoryOverrideApiIT`, `HandComputedAggregatesApiIT` |
| CAP-8 retrieval | Met: filters, text search, stable keyset pagination, fetch by id and the taxonomy. | Steps 2 and 3; `TransactionsApiIT`, `TransactionFiltersApiIT`, `TransactionSearchApiIT`, `TransactionByIdApiIT`, `CategoriesApiIT` |
| CAP-9 aggregates | Met | Steps 4 and 5; `HandComputedAggregatesApiIT`, `AggregatesMatchTransactionsIT` |
| CAP-10 authentication and tenancy | Met | Step 1; `TransactionsApiIT`, `CategoryOverrideApiIT`, `SyncApiIT`, `SyncE2EIT` |
| CAP-11 observability | Met: one trace per transaction from source fetch to both `query-api` projections, found by the transaction's id; health endpoints; per-source ingestion, outbox and dead-letter metrics; JSON logs; and no personal data in exported spans, service logs or metric labels, checked by scanning all three after a full pipeline run. | [Observability](#observability); `TraceE2EIT`, `PersonalDataE2EIT`, `PipelineMetricsE2EIT`, `SmokeIT`, `SourceIsolationE2EIT`, `RelaySpansTest` |
| CAP-12 one-command start-up | Met | This README, `WalkthroughIT`, CI |

### Known issues

Recorded during the build and not fixed. The `mock-sources` items affect only the stand-in for the
sources; the others are listed with the condition that triggers them.

After a `mock-sources` restart (avoided by `docker compose down -v`):

- The mock regenerates its records from the seed and the stored cursors are ahead of them. The card
  source then skips new records until it has generated past the old count; the EFT source answers
  `400` (`EFT-400`) to the stored token; the cash-voucher source answers an empty list to the
  stored `sinceSeq`; the POS source answers `400` to a `startingAfter` it no longer holds, so that
  customer's POS unit fails every round.
- Cash-voucher and EFT ids come from one sequence per source, so a regenerated id can equal one
  stored for another customer before the restart, and that new record is dropped as a duplicate.

Assumptions of a single `ingestion-service` and `query-api` instance and stop-then-start deploys:

- Start-up recovery fails every `IN_PROGRESS` sync, a second instance's included.
- The sync cooldown compares times from the request's clock and the completing instance's clock.
- Migration V5 of `ingestion-service` (one sync in flight) and V5 of `query-api` (daily rollups)
  assume no older instance writes while or after they run.
- `categoriser-service` reads its rule set once at start-up; a rule change needs a restart.

Work that can be held with no alert:

- A `query-api` partition whose record keeps failing is retried without limit (by design, AD-6),
  and readiness stays `UP`; only the retried-deliveries counter
  (`txagg_listener_records_retried_total`) and the logs show it. This includes a categorised event
  naming a category code that `query-api`'s taxonomy copy lacks, and a transaction whose daily
  rollup disagrees with the read model.
- When sending a poison record to its dead-letter topic fails (registry down, or a topic with more
  partitions than its dead-letter topic), `categoriser-service` and `query-api` retry the recovery
  on every poll with no back-off; this shows in the logs only.
- The schema registry client has no connect or read timeout, so a registry that accepts
  connections and never answers holds the consumer.
- A sync source whose end cannot be written (database outage) stays `IN_PROGRESS` until the service
  restarts.

Memory: the JVM services run within a few MiB of their 384 MiB container limit (measured in the
README rehearsal: 363 MiB `ingestion-service`, 372 MiB `query-api`, 344 MiB `categoriser-service`),
with no OOM kill seen, and none sets `-XX:+ExitOnOutOfMemoryError`.

Growth: published `outbox` rows and the `sync_job` and `sync_source_status` rows are never
deleted.

API details:

- A database failure inside a sync is reported as `SOURCE_UNAVAILABLE`.
- A path with an encoded slash (`%2F`) gets Tomcat's own HTML `400`, not a problem body.
- A `nextCursor` issued before the filters were added (two parts) is refused with `400 cursor`.
- A currency with only credits or transfers in the range has a cash-flow block but none on the
  spend endpoints.
- After an override, the row's `ruleset_version` depends on whether the override or a racing
  categorisation came first; the API does not show it.

Not verified, or verified only in part:

- A non-default `TXAGG_BUSINESS_ZONE` reaching the stored business date.
- A local source time in a daylight-saving gap or overlap is resolved silently; unreachable today,
  since the only source with local times uses Africa/Johannesburg, which has no daylight saving.
- The cash-voucher description's `multipleOf: 0.01` on a JSON number against a float-based
  validator, for every amount.
- The filtered list's catch-all predicates under a generic query plan on a large customer (speed
  only; results are correct).
- `overridden_at` set exactly when the status is `OVERRIDDEN` is enforced by the code, not by a
  database constraint.
- The `ingestion-service` properties tests bind a copy of the defaults rather than the packaged
  `application.yaml`.
- An expired token is compared across the two services only by each service's own test.
- The end-to-end aggregates check reconciles range totals per currency, not each period.
- Nothing checks that `docs/c4` and `docs/adr` still match the code; `docs/openapi` and
  `docs/problem-types.md` are checked.
- `TransactionByIdApiIT` and `TransactionsApiIT` each write the read-model columns by hand.
- `OutboxRelayIT.unreachableBrokerWithNoMetadataFailsTheBatchWithinTheSendTimeout` has hung a CI
  run once; a rerun passes.
- The README's shell commands were rehearsed by hand on a fresh clone; `WalkthroughIT` performs the
  same steps in Java, so a change that breaks only a README `sed` or `grep` would not fail CI.
- The build and test commands need JDK 25 on the host; there is no Docker-only way to run the tests.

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

A categoriser outage delays categories, never transactions: see
[walkthrough step 8](#8-stop-the-categoriser-and-see-new-transactions-appear-awaiting-categorisation).

The demo data of all four sources falls into several categories across more than one group, and
each demo customer has at least one `UNCATEGORISED` card transaction (an MCC with no mapping), so
the fallback is visible. The rules are global and live in `categoriser-service`'s schema; every
result carries the `rulesetVersion` it was decided under, and a migration that changes the rules
raises it.

## Filtering transactions

`GET /transactions` takes optional filters, in any combination; all given ones hold together and
the order and pagination stay the same. `from` and `to` are inclusive business dates
(`YYYY-MM-DD`, Africa/Johannesburg); `minAmount` and `maxAmount` are inclusive bounds on the amount,
which is the magnitude whatever the direction; `categoryCode` and `groupCode` are codes of
`GET /categories`; `source` (`CARD`, `EFT`, `CASH_VOUCHER`, `POS`), `direction` (`CREDIT`, `DEBIT`)
and `status` (`PENDING`, `CATEGORISED`, `OVERRIDDEN`) are upper case. A pending transaction has no
category, so it never matches `categoryCode` or `groupCode`. With `TOKEN`, `FROM` and `TO` from
steps 1 and 4 of the [walkthrough](#walkthrough):

```sh
curl -s "http://localhost:8080/transactions?direction=DEBIT&groupCode=OPERATING&minAmount=100&from=$FROM&to=$TO" \
  -H "Authorization: Bearer $TOKEN"
```

`q` searches the description: a case-insensitive substring match, so in the demo data `q=spaza`
finds `Kasi Corner Spaza` and `Ubuntu Spaza Shop`. It is 2 to 100 Unicode code points, matched as
sent (no trimming), and `%`, `_` and `\` in it match themselves. Matching is accent-sensitive
(`q=cafe` does not find `Café`), and case folding of non-ASCII letters follows the database's locale
(`LC_CTYPE`; the compose PostgreSQL image's is UTF-8). It combines with every filter. The technique
is PostgreSQL `ILIKE` scoped to the customer, with no index in this build; a `pg_trgm` GIN index on
the description is the production path
([ADR 0017](docs/adr/0017-search-is-an-ilike-substring-match-scoped-to-the-customer.md),
[production.md](docs/production.md#a-trigram-index-for-search)). The service itself never writes the
search text to a log line, span or metric; it travels in the query string, so a proxy in front may
log it ([data protection](docs/data-protection.md)).

```sh
curl -s "http://localhost:8080/transactions?q=spaza&source=CASH_VOUCHER" \
  -H "Authorization: Bearer $TOKEN"
```

A refused filter is a `400` `invalid-parameter` problem whose `parameter` member names it. A
`nextCursor` holds a fingerprint of the filters and the search it was listed under: send it with the same filters
(the page size may change), or it is refused naming `cursor`.

## Overriding a category

A customer can set the category of one of their transactions with
`PUT /transactions/{id}/category` and a body `{"categoryCode": "<code>"}`, any code of
`GET /categories`, `TRANSFERS` and `UNCATEGORISED` included, whatever the transaction's status
(a `PENDING` one too). The answer is `200` with the transaction as `GET /transactions/{id}` shows
it, now `"categorisationStatus":"OVERRIDDEN"`. With `TOKEN` and `ID` from steps 1 and 5 of
the [walkthrough](#walkthrough) (overriding again replaces the earlier choice):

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
With `TOKEN`, `FROM` and `TO` from steps 1 and 4 of the [walkthrough](#walkthrough); the comments
show the shape of an answer for November 2026:

```sh
curl -s "http://localhost:8080/aggregates/cash-flow?from=$FROM&to=$TO&granularity=week" \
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
curl -s "http://localhost:8080/aggregates/spend/by-category?from=$FROM&to=$TO" \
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
curl -s "http://localhost:8080/aggregates/spend/by-period?from=$FROM&to=$TO&granularity=month" \
  -H "Authorization: Bearer $TOKEN"
# {"from":"2026-11-01","to":"2026-11-30","granularity":"month","currencies":[{"currency":"ZAR",
#  "totalSpend":"…","awaitingCategorisation":"…","periods":[{"start":"2026-11-01","end":"2026-11-30",…}]}]}
curl -s "http://localhost:8080/aggregates/spend/by-source?from=$FROM&to=$TO" \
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
scheduled poll, through the same ingestion path. It takes the same Keycloak token as `query-api`;
[walkthrough step 6](#6-request-a-sync-and-follow-it) gives both calls.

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

Grafana (http://localhost:3000, no login) holds five provisioned dashboards in the `txagg` folder,
built on the metrics below and the services' standard Spring Boot, Kafka and JVM meters:

| Dashboard | Shows |
|---|---|
| Pipeline overview | transactions stored and categorised, open breakers, failed units, consumer lag, API errors and logged warnings |
| Ingestion and sources | units by source and outcome, records stored and rejected, each breaker's state, failure rate, refused calls, retries, bulkhead slots, unit, store, sync and outbox timings, the outbox backlog (pending, parked, oldest pending row's age) and relay publishes by outcome |
| Categorisation and Kafka | categorisation by strategy, listener rate and latency, lag per topic and partition, sends per template, dead-lettered records and retried deliveries by service and topic |
| HTTP APIs | request rate, status mix and latency per endpoint, refused (`401`, `403`) requests |
| JVM and resources | heap, GC, CPU, threads, database pools, log events by level, restarts |

They are files in `infra/grafana/dashboards`, re-read every 30 seconds; a change made in the
Grafana UI is not saved, so export the JSON over the file. Rates use a 5-minute window, so a change
shows within a minute or two.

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
| `txagg_outbox_pending`, `txagg_outbox_parked` | none | gauges: outbox rows not yet published, and rows parked after `TXAGG_OUTBOX_MAX_ATTEMPTS` row-specific failures (no longer published) |
| `txagg_outbox_oldest_pending_age_seconds` | none | gauge: age of the oldest pending outbox row's event; 0 when none is pending |
| `txagg_outbox_relay_publishes_total` | `outcome` | outbox rows the relay `published`, and rows of batches that `failed` and stay pending for the next batch; a failed batch's rows may include some the broker had already acknowledged, counted `published` again when resent |
| `txagg_listener_records_retried_total` | `topic` | `categoriser-service` and `query-api`: failed deliveries of a consumed record that are retried (registry, broker or database out of reach) |
| `txagg_listener_records_dead_lettered_total` | `topic` | `categoriser-service` and `query-api`: consumed records sent to the dead-letter topic (undeserialisable or invalid) |

The `txagg_listener_*` counters come from the two services their rows name (the `job` and
`service_name` labels tell them apart); every other meter above from `ingestion-service`. `source` is `CARD`, `EFT`,
`CASH_VOUCHER` or `POS`; `topic` is the topic consumed. No tag holds a customer id, a description or
a card reference.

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

## Observability

Every service exports its traces and metrics over OTLP to the `otel-lgtm` container and writes JSON
(ECS) logs to standard output. Nothing needs a login.

| What | Where |
| --- | --- |
| Grafana: dashboards (folder `txagg`), Explore | http://localhost:3000 |
| Traces (Tempo), through Grafana's datasource proxy | http://localhost:3000/api/datasources/proxy/uid/tempo/api/search |
| Metrics (Prometheus), through Grafana's datasource proxy | http://localhost:3000/api/datasources/proxy/uid/prometheus/api/v1/query |
| Logs | `docker compose logs <service>` |

The dashboards and the metrics are described in [What to observe](#what-to-observe).

### Follow one transaction in a single trace

Each ingestion unit (one source, one customer, one poll) is a trace of its own, holding that unit's
new transactions. A transaction's trace holds the unit's span (the root), the source fetch (an HTTP
client span per page, with `mock-sources`' server span under it), the store with its outbox write,
the outbox relay's publish (a child of the store span: the relay starts it from the `traceparent`
stored on the outbox row and sends it as the record header), the categoriser's consume and
produce, and both `query-api` projections, ingested and categorised. The consume and relay spans
carry the `transactionId` and `eventId`, so the trace is found by the transaction's id. With
`TOKEN` from walkthrough step 1, emit one card record for `demo-spaza` at the mock, find its id,
then its trace:

```sh
# A card record at a time no other record has: 1 January 2026, 00:MM:SS UTC from the clock now.
AT=$(date -u +%M:%S)
curl -s -w '\n' -X POST http://localhost:8082/admin/emit -H 'Content-Type: application/json' \
  -d '{"source":"CARD","customerId":"2540e6ad-271b-41a3-8772-171d45777b1f","count":1,"transactedAt":"2026-01-01T00:'"$AT"'Z"}'
# One poll (30 s) and a few seconds to categorise and project it.
sleep 45
# Its id; the API shows times in South African time (+02:00).
ID=$(curl -s "http://localhost:8080/transactions?from=2026-01-01&to=2026-01-01&limit=100" \
  -H "Authorization: Bearer $TOKEN" \
  | grep -oE "\"id\":\"[^\"]+\"[^}]*\"transactedAt\":\"2026-01-01T02:$AT\+02:00\"" | cut -d'"' -f4)
echo "$ID"
# The trace holding it, searched in Tempo by the transactionId span attribute over the last hour
# (without start and end, Tempo searches only its most recent spans). Spans reach the search up to
# a minute after they end, so it asks every 5 seconds for up to a minute.
for _ in $(seq 12); do
  TRACE=$(curl -s -G http://localhost:3000/api/datasources/proxy/uid/tempo/api/search \
    --data-urlencode "q={ span.transactionId = \"$ID\" }" \
    --data-urlencode "start=$(( $(date +%s) - 3600 ))" --data-urlencode "end=$(date +%s)" \
    | grep -oE '"traceID":"[0-9a-f]+"' | head -n 1 | cut -d'"' -f4)
  [ -n "$TRACE" ] && break; sleep 5
done
echo "$TRACE"
# Its spans by service: ingestion-service, mock-sources, categoriser-service and query-api.
curl -s "http://localhost:3000/api/datasources/proxy/uid/tempo/api/traces/$TRACE" \
  | grep -oE '"service.name","value":\{"stringValue":"[^"]+"|"name":"[^"]+","kind":"[A-Z_]+"'
```

If `ID` is empty, the record is not listed yet: wait a few seconds and run the `ID=` line again.

If `TRACE` is still empty after the minute, run the loop again. In Grafana, open **Explore**, choose the **Tempo** datasource, and run the TraceQL query
`{ span.transactionId = "<id>" }`, or paste the trace id, to see the same trace as a waterfall.
`TraceE2EIT` follows these steps for a record it emits, checking each span's parent, also with the
categoriser stopped while the record is ingested; `PersonalDataE2EIT` scans the exported spans,
every service's logs and every metric label value for the demo data's descriptions, card
references and names (also URL-encoded and JSON-escaped) after a full pipeline run.

Spans and log lines carry only ids (`transactionId`, `customerId`, `syncId`, `eventId`), the
`source`, category codes and the framework's own fields (HTTP method, status, URI, Kafka topic,
partition and offset): never a description, a name or a card reference ([data
protection](docs/data-protection.md)).

### Health

| Service | Liveness | Readiness |
| --- | --- | --- |
| `query-api` | http://localhost:8080/actuator/health/liveness | http://localhost:8080/actuator/health/readiness |
| `ingestion-service` | http://localhost:8081/actuator/health/liveness | http://localhost:8081/actuator/health/readiness |
| `mock-sources` | http://localhost:8082/actuator/health/liveness | http://localhost:8082/actuator/health/readiness |

Each answers `{"status":"UP"}`. Readiness includes the database and Kafka for the three pipeline
services. `categoriser-service` publishes no port; read its endpoints inside its container (the
image has no `curl`, so bash opens the connection):

```sh
docker compose exec categoriser-service bash -c \
  "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /actuator/health/readiness HTTP/1.0\r\n\r\n' >&3 && cat <&3"
```

Replace `readiness` with `liveness` for the other probe. `docker compose ps` shows every container's
health check, which reads readiness the same way.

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

# Transaction Aggregation API

Collects a customer's transactions from several sources, categorises them, and serves them with
aggregates through an authenticated API. This is the platform skeleton: every container starts and
reports healthy, and the business behaviour arrives story by story.

## Prerequisite

Docker with Compose, and about 6 GB of memory available to Docker. No JDK is needed: the images
build the code.

## Start

```sh
cp .env.example .env && docker compose up
```

`.env.example` holds throwaway, local-only values. Compose stops with a message naming the variable
if a password is missing. The first start builds the four application images in one shared build
stage and takes a few minutes; later starts take well under a minute.

`docker compose down` stops the stack and removes its containers. Only PostgreSQL has a volume:
Kafka topics, registry schemas, Keycloak data and the traces and metrics in Grafana are lost on
`down`. `docker compose down -v` deletes the PostgreSQL data as well.

- After changing source code, rebuild the images: `docker compose up --build`.
- The database roles and their passwords are created once, on an empty volume. Changing a
  `*_DB_PASSWORD` (or `POSTGRES_PASSWORD`) in `.env` after the first start needs
  `docker compose down -v` before the next `up`.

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
once, in `contracts/src/main/resources/fixtures/demo-customers.json`. The mock serves the `CARD`
source at `GET /card/transactions?customerId=…&page=…&size=…` from synthetic, in-memory data. The
seed (`TXAGG_MOCK_SEED`) fixes each record's id, amount, merchant and masked card; the times of the
start-up records are counted back from the moment the mock starts. `POST /admin/emit` with a JSON body such as
`{"source":"CARD","customerId":"…","count":3,"transactedAt":"2026-11-01T08:00:00Z"}` appends new
records for a demo customer at the end of the source's arrival order; `transactedAt` is optional
and a past time stands for a late arrival. A background generator appends one record per demo
customer every 20 seconds (`TXAGG_MOCK_GENERATOR_INTERVAL`), so new transactions appear without any
request; `TXAGG_MOCK_GENERATOR_ENABLED=false` switches it off.

`ingestion-service` collects card transactions on its own: every 30 seconds
(`TXAGG_INGESTION_POLL_INTERVAL`) it reads the card source for every registered customer from that
customer's cursor and stores only what is new. `TXAGG_INGESTION_SCHEDULER_ENABLED=false` switches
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
docker compose up --detach --wait           # start the stack
./mvnw -B -Pe2e -pl e2e-tests verify        # end-to-end tests against the running stack
```

The images must be built before the integration step: integration and contract tests run on the
compose images, and the card adapter's contract test (`CardSourceContractIT`) runs against the
packaged `txagg/mock-sources:local` image, never a stub. Without it the test fails with
"run `docker compose build mock-sources` first".

## Sonar check before a PR

SonarCloud's PR quality gate fails on any bug or vulnerability in new code. To catch those before
pushing, run the same Java analyzers on a local SonarQube (Docker, first start takes about a minute):

```sh
git config core.hooksPath .githooks         # once: run the check on every branch push
scripts/sonar-check.sh                      # or run it by hand
```

It fails when files changed against `origin/main` carry an open bug or vulnerability. Code smells
and security hotspots are listed but do not fail it. The SonarQube container (`txagg-sonar`, port
9009) is kept for the next run. `SKIP_SONAR=1 git push` skips the hook once.

The design is described in `docs/`: the brief, C4 diagrams and architecture decision records.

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
| Keycloak | http://localhost:8180 | `KEYCLOAK_PORT` |
| Grafana (traces, metrics) | http://localhost:3000 | `GRAFANA_PORT` |

Health, on each service: `GET /actuator/health/liveness` and `GET /actuator/health/readiness`.
PostgreSQL, Kafka, the schema registry, `mock-sources` and `categoriser-service` stay inside the
compose network.

## Build and test

For development, with JDK 25 (Temurin) and Docker. The order is the one CI uses.

```sh
./mvnw -B package                           # package and unit tests
docker compose build                        # images
./mvnw -B verify -DskipUnitTests=true       # integration tests (Testcontainers)
docker compose up --detach --wait           # start the stack
./mvnw -B -Pe2e -pl e2e-tests verify        # end-to-end tests against the running stack
```

The design is described in `docs/`: the brief, C4 diagrams and architecture decision records.

# Running it in production

The submission runs locally with `docker compose up`. This page describes how the same design would
run on AWS and what would be built next. Nothing here is deployed, and there is no Terraform. The
containers are in the [container diagram](c4/container.md); personal data is covered in
[data-protection.md](data-protection.md).

## AWS target

| Local (`compose.yaml`) | AWS |
|---|---|
| Kafka: one KRaft node, topics with replication factor 1 | Amazon MSK across three availability zones. Topics are created with replication factor 3 (`TXAGG_KAFKA_REPLICATION_FACTOR=3`) and the cluster configuration sets `min.insync.replicas=2`. |
| PostgreSQL 18 container, one schema and role per service | Amazon RDS for PostgreSQL, Multi-AZ, encrypted at rest, with automated backups and point-in-time recovery. The same schemas and roles, created by the script in `infra/postgres`, with each password in Secrets Manager. |
| One container per service | One ECS service per deployable: `ingestion-service`, `categoriser-service`, `query-api`. `mock-sources` is not deployed; the source adapters' base URLs point at the real sources. |
| Two host ports: `query-api` on 8080, `ingestion-service` on 8081 | One Application Load Balancer with TLS. Requests whose path starts with `/syncs` go to `ingestion-service`; every other path goes to `query-api`. Clients use one host name. |
| Apicurio Registry container, schemas stored in PostgreSQL | Apicurio Registry as its own ECS service, storing schemas in its own `registry` schema on RDS. Internal only. |
| Keycloak in development mode | The bank's identity provider. The services need only its issuer and key-set address (`TXAGG_AUTH_ISSUER_URI`, `TXAGG_AUTH_JWK_SET_URI`), tokens with the audience `txagg-api` (fixed in each service's `application.yaml`), and a `customer_id` claim in each token. |
| `grafana/otel-lgtm` | An OpenTelemetry collector forwarding traces and metrics to the bank's monitoring platform. The services already export over OTLP (`TXAGG_OTLP_ENDPOINT`). |
| Passwords in `.env` | AWS Secrets Manager, injected into each task as environment variables. |

### Kafka settings in every environment

The producer settings are the same locally and on MSK. Every service imports one Kafka client
properties file from `contracts` (`txagg-kafka.properties`) and overrides none of its keys, so
`acks=all` and the idempotent producer (`enable.idempotence=true`) apply in every environment.

What differs is the broker. Compose runs one broker, so `acks=all` is satisfied by that one copy and
losing it loses the data; that is acceptable for a local demo with synthetic data. On MSK, with three
replicas and `min.insync.replicas=2`, an acknowledged write is on at least two brokers, and the
cluster keeps accepting writes while one broker is down. Producers then wait instead of losing data
if two are down: the outbox relay keeps rows pending, and the categoriser does not commit its offset.

Topics are declared by their producer at start-up with `TXAGG_KAFKA_PARTITIONS` partitions (default
3) and `TXAGG_KAFKA_REPLICATION_FACTOR` replicas. Broker auto-creation stays off. Client TLS and IAM
authentication for MSK would be added as environment settings; they are not exercised in this build.

### Scaling on ECS

| Service | Instances | Why |
|---|---|---|
| `ingestion-service` | One | The poll scheduler, the outbox relay and the sync completion check assume a single instance, and start-up fails every sync still `IN_PROGRESS`. See "Running more than one ingestion instance" below. |
| `categoriser-service` | Up to the partition count | Stateless apart from its ruleset; Kafka spreads the ingested topic's partitions across the consumer group. |
| `query-api` | Several for the HTTP side; consumers up to the partition count | Reads are plain SQL against the read model and rollups. Each instance also joins the `txagg.query` consumer group. |

Each ECS service uses the existing readiness endpoint (`/actuator/health/readiness`, which includes
the database and Kafka) as its load-balancer and container health check.

## Next steps

Work that was deliberately left out of this build, in the order it would likely be picked up.

### A fraud or rules engine on the categorised stream

The next consumer of `txagg.transaction.categorised.v1`. Each event carries the whole canonical
transaction plus its category, strategy and ruleset version, so a new service subscribes with its
own consumer group and needs nothing from the existing services: no new topic, no API call and no
change to any producer.

### Per-customer merchant rules

The categoriser runs an ordered chain of strategies, and the slot ahead of the global rules is
reserved for per-customer merchant rules (`StrategyOrder.PER_CUSTOMER_MERCHANT_RULES`, ahead of the
MCC and keyword strategies). A customer's own rule, such as "this merchant is always Equipment for
me", would then win over the global mapping. It needs a store of rules per customer in the
`categoriser` schema and a way to fill it. The natural source is the customer's overrides, which
means `query-api` publishing an override event through its own outbox; there is no such event today.

### Debezium as the production relay

The outbox relay in `ingestion-service` polls the `outbox` table
([ADR 0005](adr/0005-transactional-outbox-with-a-polling-relay.md)). In production, Debezium's
PostgreSQL connector with the outbox event router would read the write-ahead log instead: no polling
delay, events in commit order, and no relay code in the service. The `outbox` table stays as it is,
including the `traceparent` column, which becomes the record header (the connector's own tracing would replace the relay's producer span).

### Running more than one ingestion instance

This build runs one instance. Some of the work is already safe to run twice: a source and customer
pair is claimed with a lease on its cursor row, so two instances cannot fetch the same pair at once,
and the relay locks its batch with `FOR UPDATE SKIP LOCKED`. Three things are not:

- The relay's ordering across concurrent batches is unproven, so one relay must stay active.
- Start-up recovery fails every sync still `IN_PROGRESS`, which would fail the syncs another live
  instance is running.
- The scheduler would poll every customer from every instance, doubling calls to the sources even
  though the leases stop duplicate fetches.

Leader election for the relay and the scheduler (for example a PostgreSQL advisory lock), and
ownership of each sync by the instance that started it, would remove the limit. With Debezium as
the relay, only the scheduler and sync ownership remain.

### Re-categorisation after a ruleset change

The categoriser stamps each result with `rulesetVersion`, an integer raised whenever the MCC map or
keyword rules change, and `query-api` applies a categorised event only when its version is at least
the stored one and the transaction is not overridden
([ADR 0006](adr/0006-deduplication-event-key-and-idempotent-consumers.md)). Re-categorising existing
transactions is therefore safe to replay; what is missing is the trigger. Either reset the
categoriser's consumer group on `txagg.transaction.ingested.v1`, which needs that topic retained long
enough, or have `ingestion-service` re-publish stored transactions through its outbox. The
categoriser also reads its ruleset once at start-up, so a rules change needs a restart today.

### Dead-letter redrive

An event that cannot be deserialised or fails validation goes to a dead-letter topic named
`<topic>.<group>.dlt`: `txagg.transaction.ingested.v1.txagg.categoriser.dlt`,
`txagg.transaction.ingested.v1.txagg.query.dlt` and `txagg.transaction.categorised.v1.txagg.query.dlt`.
Nothing reads them in this build. A redrive tool would show what landed there and, once the cause is
fixed, publish the records back to their original topic. Every consumer is idempotent, so a redriven
event that was already applied changes nothing.

### Removing an override

A customer's category override (`PUT /transactions/{id}/category`, Story 5.4) is
stored on the transaction row and cannot be removed: there is no override history and the
rule-based category it replaced is not kept. Removing an
override needs `query-api` to keep the latest rule-based result beside the override, so that removal
can restore it and move the amount between rollups in the same database transaction.

### A trigram index for search

Transaction search (`q` on `GET /transactions`, Story 5.3) is a case-insensitive substring match on
the description with `ILIKE`, scoped to the customer ([ADR 0017](adr/0017-search-is-an-ilike-substring-match-scoped-to-the-customer.md)).
No index serves it in this build: the customer filter narrows the scan to one customer's rows. At production volumes, a `pg_trgm` GIN index on the description
lets PostgreSQL answer the same `ILIKE` query without reading every one of the customer's rows.
Trigrams need at least three characters, so a two-character search would still scan; raising the
minimum length of `q` to 3 would come with the index.

### Also left for production

- Retention jobs, erasure and export endpoints, and field-level encryption
  ([data-protection.md](data-protection.md#not-built)).
- Deleting published outbox rows; today the `outbox` table grows without limit.
- Metrics and alerts for the pipeline itself: pending and parked outbox rows, consumer lag,
  dead-lettered records and categorisation outcomes by strategy. A parked row is republished today
  only by a manual SQL update ([ADR 0005](adr/0005-transactional-outbox-with-a-polling-relay.md)).
- Source corrections to a past transaction. Canonical transactions are immutable after insert, so a
  correction needs its own model.

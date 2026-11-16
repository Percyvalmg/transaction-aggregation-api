# Architecture decision records

Each record states one decision, the alternatives that were weighed, and what follows from it. The assignment is described in [the project brief](../brief.md); the system's shape is in the [context](../c4/context.md) and [container](../c4/container.md) diagrams.

"Tested" means the decision was checked in one of two technical spikes on 2026-11-16 against Spring Boot 4.1.2 with PostgreSQL, Kafka, Apicurio Registry and Keycloak running in containers. Each tested record says what the spike showed.

| # | Decision | Tested |
|---|---|---|
| [0001](0001-three-services-sharing-only-events.md) | Three services sharing only events | No |
| [0002](0002-one-schema-per-service-query-api-is-the-only-writer-of-the-read-model.md) | One schema per service; query-api is the only writer of the read model | Yes |
| [0003](0003-the-sync-api-lives-in-ingestion-service.md) | The sync API lives in ingestion-service | Yes |
| [0004](0004-one-mock-application-for-the-four-sources.md) | One mock application for the four sources | No |
| [0005](0005-transactional-outbox-with-a-polling-relay.md) | Transactional outbox with a polling relay | Yes |
| [0006](0006-deduplication-event-key-and-idempotent-consumers.md) | Deduplication, event key and idempotent consumers | Yes |
| [0007](0007-resilience4j-for-source-adapter-resilience.md) | Resilience4j for source adapter resilience | Yes |
| [0008](0008-avro-events-with-apicurio-registry.md) | Avro events with Apicurio Registry | Yes |
| [0009](0009-the-taxonomy-is-a-file-copied-into-each-service-by-migration.md) | The taxonomy is a file, copied into each service by migration | No |
| [0010](0010-ingestion-is-scoped-to-one-source-and-one-customer.md) | Ingestion is scoped to one source and one customer | No |
| [0011](0011-hexagonal-structure-inside-each-service.md) | Hexagonal structure inside each service | No |
| [0012](0012-transactions-are-visible-before-they-are-categorised.md) | Transactions are visible before they are categorised | No |
| [0013](0013-api-version-in-a-request-header.md) | API version in a request header | Yes |

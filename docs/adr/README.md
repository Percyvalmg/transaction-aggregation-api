# Architecture decision records

Each record states one decision, the alternatives that were weighed, and what follows from it. The assignment is described in [the project brief](../brief.md); the system's shape is in the [context](../c4/context.md) and [container](../c4/container.md) diagrams. How it would run on AWS and what comes next is in [production.md](../production.md); personal data is covered in [data-protection.md](../data-protection.md).

"Tested" means the decision was checked in one of two technical spikes on 2026-11-16 against Spring Boot 4.1.2 with PostgreSQL, Kafka, Apicurio Registry and Keycloak running in containers. Each tested record says what the spike showed. Records 0014 to 0017 hold decisions made during planning on the same day and written up during the build; 0017 is not built yet.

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
| [0014](0014-plain-jdbc-over-jpa.md) | Plain JDBC over JPA | No |
| [0015](0015-one-overall-sync-status-from-the-per-source-outcomes.md) | One overall sync status from the per-source outcomes | No |
| [0016](0016-the-categorisation-strategy-follows-the-presence-of-an-mcc.md) | The categorisation strategy follows the presence of an MCC | No |
| [0017](0017-search-is-an-ilike-substring-match-scoped-to-the-customer.md) | Search is an ILIKE substring match scoped to the customer (not built yet) | No |

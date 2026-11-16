# Project brief: Transaction Aggregation API

Input for the spec (`bmad-spec`). It records what was asked and the agreed direction. It is not
the spec itself.

## Origin

Take-home assessment for **Capitec Bank, Software Engineer III (Backend)**, invited 2026-11-10.
One of three briefs offered; this one was chosen.

> **Transaction Aggregation API.** Build a system that aggregates customer financial transaction
> data from multiple mock data sources and categorizes the transactions. It will need an extensive
> API for retrieving aggregated information.

## Submission requirements (from the invite)

- **Production-grade**: the quality and standards of real-world work.
- **Runnable Dockerfile** that builds and runs the project.
- **README** explaining how to build, run and test.
- Delivered as a **GitHub link** by email.
- Built in the language of the role: **Java**.
- Treated as the only evidence of skill level. Followed by an interview on the solution plus
  design and architecture questions.

## Timeline

| Phase | Dates |
|---|---|
| Architecture and planning | 2026-11-10 to 2026-11-16 |
| Build | 2026-11-17 to 2026-11-27 |
| Hardening, README, submit | by 2026-11-28 (hard deadline 2026-12-01) |

## Agreed direction (confirmed by the spec and architecture)

Event-driven ingestion feeding a query-optimised read model behind a REST API, built as three
services that share only Kafka events:

```
mock sources ──► ingestion service: source adapters ──► canonical transaction
                 (per-source resilience)                         │
                                                                 ▼
                                               PostgreSQL + transactional outbox
                                                                 │
                                                                 ▼
                                          Kafka: transaction ingested ──────────┐
                                                                 │              │
                                                                 ▼              │
                                                       categoriser service      │
                                                                 │              │
                                                                 ▼              │
                                          Kafka: transaction categorised        │
                                                                 │              │
                                                                 ▼              ▼
                                               query API: PostgreSQL read model ──► REST API
```

- **Mock sources** with different shapes and behaviour, e.g. card, EFT and bank transfer, cash
  voucher, merchant point-of-sale. Each mock should behave like a real downstream system: its own
  format, pagination, latency and failures.
- **Source adapters**: one per source, isolated from each other (circuit breaker, bulkhead,
  timeouts, retries only where safe).
- **Normalisation** into one canonical transaction model; deduplication; idempotent ingestion.
- **Transactional outbox → Kafka** so stored transactions and published events can't drift apart.
- **Categorisation** as a consumer that publishes its result as a second event: rules-based first,
  designed so other strategies can be plugged in. It never writes the read model.
- **Read model and API**: the query API alone writes the read model, from both event streams. A
  transaction is visible as soon as it is ingested, shown as awaiting categorisation until its
  category arrives. Customer transactions, filters, search, pagination, and aggregates (spend by
  category, by period, by source, cash flow).
- A fraud or rules engine is a natural next consumer of the categorised event stream; name it in
  the design, don't build it.

## Quality bar

- Tests: unit, integration (Testcontainers), contract tests between adapters and mock sources,
  and API tests.
- Observability: structured logs, metrics, health checks, tracing across the pipeline.
- Security: authenticated API, customers can only see their own data, no secrets in the repo.
- Docs: C4-style diagrams, ADRs for key decisions, an OpenAPI description per public service, and
  a README with one-command start-up (`docker compose up`).
- CI: build, test and image build on GitHub Actions.

## Out of scope

- Real bank or third-party integrations (sources are mocks).
- A UI.
- Deployment to a cloud account. The design may show the AWS target and include IaC, but the
  submission must run locally.

## Open questions for the spec (resolved)

All resolved on 2026-11-16. The spec is the authority:
`_bmad-output/specs/spec-transaction-aggregation-api/SPEC.md`.

1. Customer framing: **small businesses and entrepreneurs**; the data model is customer-agnostic.
2. Categorisation: **fixed two-level taxonomy** oriented to small-business bookkeeping; MCC mapping
   for cards, keyword rules for other sources; a customer override on a transaction wins; explicit
   "uncategorised". Per-customer merchant rules are named in the design, not built.
3. Ingestion trigger: **scheduled polling per source plus an asynchronous on-demand sync**
   (`POST /syncs` returns 202 with a status resource; one in-flight sync per customer; cooldown).
   No push from sources.
4. **Java 25, Spring Boot 4.1, Maven.**
5. **Apache Kafka (KRaft); Avro with a schema registry**, versioned JSON as fallback. Production:
   replication factor 3, min ISR 2, `acks=all`, idempotent producer.
6. **OAuth2 resource server with Keycloak** in compose.
7. **`BigDecimal` plus ISO currency, ZAR default; UTC storage, Africa/Johannesburg display.**
   Aggregates come from daily rollups keyed on the Johannesburg business date and adjusted with
   every change to a transaction, so late data changes past days.
8. AWS target (MSK, RDS, ECS) **described only**; Terraform is a stretch item.

Also settled while writing the spec: transfers are excluded from spend totals; no personal data
in logs or traces; no full card numbers; the docs carry a data-protection section (POPIA).

Settled in the architecture on 2026-11-16 (see `docs/adr` and `docs/c4`): three services plus one
mock application, to show independent scaling and failure isolation; one database schema per
service; the sync API served by the ingestion service and everything else by the query API; the
awaiting-categorisation status; and the API version carried in an `API-Version` request header.

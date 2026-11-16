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

## Agreed direction (to be confirmed in the spec and architecture)

Event-driven ingestion feeding a query-optimised read model behind a REST API:

```
mock sources ──► source adapters ──► normalise to canonical transaction
                 (per-source resilience)          │
                                                  ▼
                                   PostgreSQL + transactional outbox
                                                  │
                                                  ▼
                                               Kafka
                                                  │
                                                  ▼
                                      categorisation consumer
                                                  │
                                                  ▼
                                  PostgreSQL read model ──► REST API
```

- **Mock sources** with different shapes and behaviour, e.g. card, EFT and bank transfer, cash
  voucher, merchant point-of-sale. Each mock should behave like a real downstream system: its own
  format, pagination, latency and failures.
- **Source adapters**: one per source, isolated from each other (circuit breaker, bulkhead,
  timeouts, retries only where safe).
- **Normalisation** into one canonical transaction model; deduplication; idempotent ingestion.
- **Transactional outbox → Kafka** so stored transactions and published events can't drift apart.
- **Categorisation** as a consumer: rules-based first, designed so other strategies can be plugged in.
- **Read model and API**: customer transactions, filters, search, pagination, and aggregates
  (spend by category, by period, by source, cash flow).
- A fraud or rules engine is a natural next consumer of the categorised event stream; name it in
  the design, don't build it.

## Quality bar

- Tests: unit, integration (Testcontainers), contract tests between adapters and mock sources,
  and API tests.
- Observability: structured logs, metrics, health checks, tracing across the pipeline.
- Security: authenticated API, customers can only see their own data, no secrets in the repo.
- Docs: C4-style diagrams, ADRs for key decisions, an OpenAPI spec, and a README with one-command
  start-up (`docker compose up`).
- CI: build, test and image build on GitHub Actions.

## Out of scope

- Real bank or third-party integrations (sources are mocks).
- A UI.
- Deployment to a cloud account. The design may show the AWS target and include IaC, but the
  submission must run locally.

## Open questions for the spec

1. Customer framing: individuals, small businesses and entrepreneurs, or both? (Capitec's unit
   for this role serves entrepreneurs and small businesses.)
2. Categorisation: fixed taxonomy, merchant-code (MCC) mapping, keyword rules, user overrides?
3. Ingestion trigger: scheduled polling, on-demand sync per customer, push from sources, or a mix?
4. Java version (21 LTS or 25 LTS), Spring Boot version, build tool.
5. Kafka in compose: Apache Kafka (KRaft) or Redpanda; schema format (JSON Schema or Avro, with
   or without a schema registry).
6. API auth for the demo: OAuth2 resource server with a local identity provider, or signed test tokens.
7. Currency and money handling, time zones, and how aggregates handle late-arriving data.
8. How much of the AWS target to show as IaC (Terraform) versus describe only.

# 0001. Three services sharing only events

- Status: accepted
- Date: 2026-11-16

## Context

The pipeline has three stages with different loads and failure modes: collecting from sources, categorising, and serving reads. The stages could run in one process or in several. The submission is meant to demonstrate independent scaling and failure isolation, not only describe them.

## Decision

Build three deployable services, `ingestion-service`, `categoriser-service` and `query-api`, in one Maven reactor. They communicate only through Kafka topics. There is no service-to-service HTTP and no shared domain library; the shared modules are `contracts`, which holds schemas and reference files, and `telemetry`, which holds telemetry code that must not drift between services (type-only span export, listener record counters) and no domain code.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Modular monolith: one application, three modules, Kafka between them | One image and one pipeline, cheapest in an eleven-day build. Rejected because the stages would share one process: none could be scaled on its own, and a failure in one could take the others down. |
| Two deployables: a write side and a read side | Rejected because categorisation would still share a process with another stage, so it could not scale or fail independently of it. |

## Consequences

- A slow or failed categoriser does not stop collection, and a busy `query-api` slows neither collection nor categorisation.
- Each stage can be scaled and released separately.
- Cost: three images, three configurations and three sets of migrations to build and test.
- Cost: data ownership across services has to be explicit, which [ADR 0002](0002-one-schema-per-service-query-api-is-the-only-writer-of-the-read-model.md) settles.

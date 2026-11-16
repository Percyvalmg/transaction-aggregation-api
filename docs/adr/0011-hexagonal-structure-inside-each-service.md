# 0011. Hexagonal structure inside each service

- Status: accepted
- Date: 2026-11-16

## Context

Without a shared convention, three services built independently would each take a different internal shape. The specification asks for pluggable source adapters and pluggable categorisation strategies.

## Decision

`ingestion-service` and `categoriser-service` use ports and adapters: business rules in `domain` and `application` know only interfaces, and each technology is an adapter. `query-api` uses the same packages, but its read endpoints may call a query class directly; its writes go through the application layer. An ArchUnit test in each service fails the build if the `domain` or `application` packages import web, messaging or persistence frameworks.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Layered controller, service, repository everywhere | Less code and familiar. Rejected because the rules for fetch, normalise and deduplicate would become entangled with four source clients. |
| Hexagonal for reads as well | Uniform. Rejected because a domain layer adds nothing to a query that maps rows to a response. |

## Consequences

- A fifth source or a new categorisation strategy is one new class, with no edit to the existing ones.
- Business rules are unit-tested without containers.
- Cost: more interfaces and mapping code than a layered design.

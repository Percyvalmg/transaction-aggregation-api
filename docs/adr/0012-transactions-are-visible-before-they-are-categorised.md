# 0012. Transactions are visible before they are categorised

- Status: accepted
- Date: 2026-11-16

## Context

`query-api` consumes two event streams, and Kafka gives no ordering between topics. A transaction could be shown as soon as it is ingested, or only once it has a category.

## Decision

`query-api` consumes both streams. A transaction appears when ingested, with the status awaiting categorisation, and gains its category when the categorised event arrives. The categorised event carries the whole transaction, so either arrival order gives the same result. Awaiting categorisation is a status. It is not the category Uncategorised, which means that no rule matched. Aggregates report amounts awaiting categorisation as a separate figure outside the category totals. A customer may override a transaction that is awaiting categorisation.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Consume only the categorised events | One input and no ordering question. Rejected because a categoriser outage would hide new transactions from customers even though collection was working. |

## Consequences

- A categoriser outage delays categories, not visibility.
- Totals reconcile while categories are still arriving.
- Cost: the projection must handle both arrival orders, and category totals change as events land.

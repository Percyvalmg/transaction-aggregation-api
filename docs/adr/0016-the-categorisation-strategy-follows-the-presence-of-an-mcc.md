# 0016. The categorisation strategy follows the presence of an MCC

- Status: accepted
- Date: 2026-11-16

## Context

The specification categorises card transactions by their merchant category code (MCC) and transactions from the other sources by keyword rules on the description. The categoriser has to decide which of the two applies to an event. The canonical transaction carries both a `source` and a nullable `mcc`, and only the card adapter fills `mcc` today. The categoriser runs an ordered chain of strategies, each its own class ([ADR 0011](0011-hexagonal-structure-inside-each-service.md)); the first match wins, and a fallback at the end returns `UNCATEGORISED`.

## Decision

The choice follows the data, not the source. A transaction with an `mcc` is categorised by the MCC strategy; one without is categorised by the keyword strategy. No strategy or rule branches on `source`. A transaction whose `mcc` has no mapping does not fall through to the keyword rules: it reaches the fallback and is `UNCATEGORISED`. Codes are four-character strings compared as given, so `0742` is never `742`. Each result records the strategy that decided it (`MCC`, `KEYWORD` or `FALLBACK`).

The chain's order is fixed in `StrategyOrder`: a slot reserved for per-customer merchant rules (not built), then MCC, then keywords, then the fallback.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Choose by `source`: `CARD` to MCC, everything else to keywords | Mirrors the specification's wording. Rejected because a source name would enter the business rules, and a new source that supplies an MCC, such as a point-of-sale feed, would need a rule change to be categorised by it. |
| MCC first, then keywords when the MCC has no mapping | Fewer `UNCATEGORISED` card transactions. Rejected because card descriptions are merchant names chosen by the acquirer and would match keywords written for EFT and voucher references by accident; an unmapped MCC is better fixed in the MCC map, where it is visible as `UNCATEGORISED`. |

## Consequences

- A fifth source that supplies an MCC is categorised correctly with no change to the categoriser.
- The source adapters own the source formats and the categoriser stays source-agnostic, as the layering rules require.
- `strategyId` in each categorised event shows which rule set decided, which makes an unmapped MCC easy to find.
- Cost: a card transaction with an unmapped MCC stays `UNCATEGORISED` even when its description would match a keyword rule.

# C4 level 1: system context

Who uses the Transaction Aggregation API and what it depends on.

```mermaid
flowchart TB
  CUST(["Customer<br/>small-business owner, through a client application"])
  OPS(["Operator<br/>watches health, metrics and traces"])
  SYS["Transaction Aggregation API<br/>collects, categorises and serves a customer's transactions and aggregates"]
  IDP["Identity provider<br/>Keycloak: issues access tokens"]
  SRC["Transaction sources<br/>card, EFT, cash voucher, point of sale<br/>mocked in this submission"]
  FUT["Fraud or rules engine<br/>future consumer, not built"]

  CUST -->|signs in| IDP
  CUST -->|reads transactions and aggregates, requests a sync; overriding a category is not built yet| SYS
  OPS -->|observes| SYS
  SYS -->|validates tokens with keys from| IDP
  SYS -->|polls for each customer| SRC
  SYS -.->|categorised events| FUT
```

| Element | Notes |
|---|---|
| Customer | Sees only their own data. Identity comes from the `customer_id` claim in the access token. Overriding a category is designed but not built yet (Story 5.4). |
| Transaction sources | Four systems with different payload shapes and pagination. All are mocks; all data is synthetic. |
| Fraud or rules engine | Named as the next consumer of the categorised event stream. Dotted because it does not exist yet. |
| Operator | Reads traces and metrics in Grafana, and the health endpoints of the services published on host ports. |

Next: [containers](container.md). Decisions: [ADR index](../adr/README.md). Production: [production.md](../production.md).

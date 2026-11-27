# Data protection

How this system treats customer data, what holds in the local build, and what a production
deployment would add. The production deployment it refers to is described in
[production.md](production.md).

## The data in this repository is synthetic

Every transaction, customer and user in the repository is made up. `mock-sources` generates the
transactions from a fixed seed (`TXAGG_MOCK_SEED`); the three demo customers are a fixture in
`contracts`; the Keycloak realm's users are demo accounts whose password comes from `.env`. No real
person, account, card or merchant appears anywhere, and no real credential or key is committed.

## POPIA applies in production

Transaction data about an identifiable customer is personal information under the Protection of
Personal Information Act (POPIA), and in a bank it is also subject to financial-sector record-keeping
rules. A production deployment would need a lawful basis and a stated purpose for processing,
records kept only as long as that purpose and the law require, security safeguards, and a way for a
customer to see and correct what is held about them. This build is not a production deployment and
makes no compliance claim; the points below are the design choices that keep that path open.
Organisational duties, such as a registered Information Officer, notifying the Regulator and
customers of a security compromise, and the rules on sending personal information outside South
Africa (which decide the AWS region), belong to the bank and are out of scope here.

## Data minimisation

The system keeps what categorisation and the aggregates need and nothing else.

| Data | Where it is held | Why |
|---|---|---|
| Customer id (UUID) | Every table, event and log line about a customer | Tenancy. It is opaque: no name, ID number or account number is stored with it. |
| Amount, currency, direction, time | Canonical transaction, events, read model, rollups | The aggregates. |
| Description | Canonical transaction, events, read model | Keyword categorisation and what the customer sees. Free text from the source: an EFT or transfer reference can hold a third party's name or account details, which is why it is kept out of logs and is the first candidate for field-level encryption. |
| Merchant category code (`mcc`) | Card transactions only | MCC categorisation. |
| Masked card reference | Card transactions only | Shown to the customer. Only the last four digits, as `****1234`; no full card number is in any payload, table, event, log or response. |

- No event, table or rule carries a customer type, segment, name, address or contact detail.
- The customer's name exists only in the identity provider. The services read only the
  `customer_id` claim from the token.
- Logs and metric tags are written to carry only `transactionId`, `customerId`, `syncId`, `source`,
  `eventId` and category codes, never descriptions, names or card references. A sync's failure is
  recorded as a code (`SOURCE_UNAVAILABLE`, `TIMEOUT`, `REJECTED`), not as the source's error text.
  An automated scan of every container's logs and exported spans for the demo data's descriptions,
  card references and user names belongs to Story 7.1 and is not built yet.
- The search text `q` of `GET /transactions` may hold personal data, such as part of a name or
  reference. `query-api` never writes it to a log line, span or metric, but it travels in the URL
  query string: an access log in front of `query-api` (proxy, load balancer) must not record query
  strings, or must redact `q`.

## Access is limited to the owning customer

- Both public services, `query-api` and `ingestion-service`, accept only tokens from the `txagg`
  realm with the audience `txagg-api`.
- The customer is taken from the token's `customer_id` claim, never from a path, query parameter or
  body. Every query and command is filtered by it.
- Another customer's transaction or sync is answered with `404`, the same as one that does not
  exist, so an id cannot be used to probe for other customers' data.
- Each service connects to PostgreSQL as its own role and can read only its own schema
  ([ADR 0002](adr/0002-one-schema-per-service-query-api-is-the-only-writer-of-the-read-model.md)).
- There is no administrator or support API over customer data. Operators see health, metrics and
  traces, which carry ids and codes only.

## Retention is policy-driven

How long data is kept is a policy decision for the bank, not a constant in the code. Financial
records are typically kept for five years after the transaction or the end of the relationship;
the bank's records-management policy sets the actual period per data set.

In this build no job deletes anything:

- Canonical transactions, the read model, rollups, published outbox rows and sync rows are kept
  indefinitely.
- Kafka topics, including the three dead-letter topics, use the broker's default time-based
  retention of seven days; `compose.yaml` sets no override. Events and dead letters carry the
  description and masked card reference.

A production deployment would set a retention period per table and per topic and enforce it with
scheduled jobs (see "Not built" below). Kafka retention on the ingested topic also has to be long
enough to replay events when the categorisation rules change ([production.md](production.md#next-steps)).

## Encryption

| | Local (`docker compose up`) | AWS target |
|---|---|---|
| In transit | Plain HTTP and plain Kafka on a private compose network; published ports bind to `127.0.0.1` only. | TLS at the load balancer and between every service and MSK, RDS, the schema registry and the identity provider. |
| At rest | Docker volumes, unencrypted. | KMS-managed encryption for RDS (including snapshots and backups), MSK and the services' log storage. |
| Secrets | Database and Keycloak passwords come from `.env`, which is git-ignored; `.env.example` holds throwaway local values only. | AWS Secrets Manager, injected into each ECS task as environment variables; no secret in an image or the repository. |

## Not built

Named here so their absence is a known decision, not an oversight. Each is production work.

| Work | What it would do |
|---|---|
| Retention jobs | Delete or archive canonical transactions, read-model rows, rollups, published outbox rows and sync rows past their retention period, and set per-topic retention in Kafka. |
| Erasure endpoint | Remove or anonymise one customer's data across all three schemas, and account for copies in Kafka topics and dead-letter topics until they expire, when the law allows it. Because each service owns its own schema, this needs a command each service acts on, for example an event every service consumes. |
| Export endpoint | Give a customer a copy of the data held about them, in a portable format. |
| Field-level encryption | Encrypt the description and masked card reference at the column or event-field level, so that database and broker administrators cannot read them. |
| Audit log of data access | Record who read which customer's data, for support and regulatory access. |

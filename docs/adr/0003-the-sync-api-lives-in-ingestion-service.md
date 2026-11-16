# 0003. The sync API lives in ingestion-service

- Status: accepted
- Date: 2026-11-16

## Context

A customer can request an on-demand sync and follow its progress. Sync jobs are ingestion state, but the customer-facing API is otherwise served by `query-api`.

## Decision

`ingestion-service` serves `POST /syncs` and `GET /syncs/{id}` itself. Both it and `query-api` are OAuth2 resource servers with identical token validation. Locally they listen on two ports; on the AWS target a load balancer routes by path.

Tested: a spike on 2026-11-16 showed a Keycloak token being accepted when its issuer is an address the service cannot reach, with signing keys fetched from a second, reachable address. This is the arrangement both services need inside Docker Compose.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| `query-api` as the single front door, forwarding sync commands to ingestion | One host for clients. Rejected because it needs a command channel and a status channel between the services, and duplicates sync state in a service that does not own it. |

## Consequences

- Sync state has one owner and no extra hop.
- Cost: two public services must validate tokens identically; shared configuration enforces this and a test verifies it.
- Cost: local clients use two ports.

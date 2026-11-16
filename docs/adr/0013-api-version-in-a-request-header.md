# 0013. API version in a request header

- Status: accepted
- Date: 2026-11-16

## Context

The API will change, and two public services must evolve the same way. Stored links, such as the `Location` returned by `POST /syncs`, should stay valid.

## Decision

Paths carry no version. A client states the version in the `API-Version` request header; a request without it gets version 1. Both public services use Spring Framework's built-in API versioning with the same two properties: `spring.mvc.apiversion.use.header=API-Version` and `spring.mvc.apiversion.default=1`.

Tested: a spike on 2026-11-16 showed a request without the header resolving to version 1, `API-Version: 2` reaching the version 2 handler, and an unsupported version returning 400 as a problem-details body.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Version in the path, such as `/api/v1` | Visible and easy to route. Rejected because one resource gets several addresses, the whole API is versioned at once, and stored links break when the version changes. |
| Version in the media type | Closest to REST conventions. Rejected because it is awkward for clients and for OpenAPI tooling. |
| No versioning yet | Nothing to build. Rejected because the two services could later choose different mechanisms. |

## Consequences

- Paths match the specification and remain stable.
- An endpoint can change version without moving the others.
- Cost: the version is less visible than in a URL, so the README and OpenAPI description state the header.
- Cost: springdoc describes one operation per path and method, so each endpoint has one live version in this build.

# 0004. One mock application for the four sources

- Status: accepted
- Date: 2026-11-16

## Context

The system needs four mock transaction sources that behave like real source systems: different payload shapes, different pagination, latency and failures on demand.

## Decision

Build one small Spring Boot application, `mock-sources`, with four endpoints. Each endpoint follows its own OpenAPI description, held in the `contracts` module and written before the mock or the adapters are built. An admin endpoint injects latency and failures per source. Adapter contract tests run against the packaged application.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Four separate mock applications | Closest to reality. Rejected because it quadruples build and Docker Compose work without testing anything more. |
| WireMock stubs | Quick to start. Rejected because stateful pagination, per-customer data and scripted failure are awkward to express, and stubs written by the adapter's author tend to mirror the adapter's assumptions. |

## Consequences

- One extra image gives realistic, stateful sources that tests can drive.
- The source API descriptions are a contract both sides are tested against.
- Cost: the four sources share a process, so the mock cannot show one source's host being down while the others are up; failure injection simulates it per endpoint.

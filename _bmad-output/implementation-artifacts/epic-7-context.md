# Epic 7 Context: Traceable and submission-ready

<!-- Compiled from planning artifacts. Edit freely. Regenerate with compile-epic-context if planning docs change. -->

## Goal

Make the submission complete for a reviewer. An operator can follow one transaction through the whole pipeline in a single trace, and no personal data reaches logs, spans or metric tags. The docs state how the design would run in production, how personal data is handled and what comes next. A reviewer on a clean machine gets from clone to categorised transactions and correct aggregates using only the README. This epic is also the hardening buffer: if time runs short, the extra ADRs shrink first, while the data-protection document and the README walkthrough are not cut. Terraform has no story. Stories 7.2 and 7.3 are done; Story 7.1 (the single trace and the no-personal-data check) is what remains.

## Stories

- Story 7.1: An operator follows one transaction in a single trace
- Story 7.2: The docs tell the production story
- Story 7.3: A reviewer goes from clone to a working system by the README alone

## Requirements & Constraints

- **One trace per transaction.** One trace id covers the source fetch, the store with its outbox write, the relay's publish, the categoriser's consume and produce, and both `query-api` projections (ingested and categorised).
- **Proven end to end.** An `e2e-tests` case ingests a transaction against the compose stack, queries the OTLP backend, and finds spans from `ingestion-service`, `categoriser-service` and `query-api` under one trace id. Nothing yet checks automatically that traces reach the backend: export is off in some tests, and only metrics are currently read back through Grafana by the e2e suite. The README's known limitations list traces as unproven. Story 7.1 should close that entry.
- **The relay's own span.** This is an open question: does the relay's span link to the ingest trace in the backend? If it does not, the fallback is to link spans by `eventId`. Either way the outcome must be recorded in the spine's open-questions table.
- **No personal data in telemetry.** Logs, span attributes and metric tags carry only `transactionId`, `customerId`, `syncId`, `source`, `eventId` and category codes. They never carry descriptions, names, account numbers or card references (not even `maskedCardRef`). The e2e suite runs the full pipeline, then scans the exported spans and every service container's logs for the demo data's descriptions, card references and user names, and fails if any of them appears.
- **README observability section.** It says where to open traces and metrics, how to find one transaction's trace, and where each service's liveness and readiness endpoints are. Every address must work exactly as written.
- **Known telemetry gaps that fit Story 7.1** (optional, tags limited to the allowed fields): no outbox backlog gauge or relay counters, and no metric for dead-lettered or retried records in the categoriser. Another bug drops sync log lines in the ECS format: `syncId` is set both in the MDC and as a key-value pair, so Logback throws on the duplicate and loses the line. This matters for the log scan.
- No full card number anywhere. All data is synthetic.

## Technical Decisions

- **Trace propagation through the outbox.** When the ingest transaction writes an outbox row, it stores the ingest span's W3C `traceparent` (`00-<traceId>-<spanId>-01`) in a column on that row. The relay runs outside the ingest span and sets that value as the `traceparent` record header. Listeners run with `spring.kafka.listener.observation-enabled=true` and continue the trace. A spike confirmed that the trace id survives the outbox hop into a listener.
- The categoriser has no outbox. It produces the categorised event inside the consume, so the trace continues naturally into `query-api`'s categorised listener.
- **Telemetry stack.** Every service exports OTLP traces and metrics through `spring-boot-starter-opentelemetry` (Boot-managed version). The compose backend is `grafana/otel-lgtm` 0.41.0. Logs are structured JSON (ECS).
- **Health.** Actuator liveness and readiness. Readiness reflects the database and Kafka, and each service supplies its own Kafka health indicator.
- **Test placement.** Cross-service checks live in `e2e-tests` and run against compose. Build order everywhere is: package and unit tests, then images, then integration, contract and API tests, then end to end.
- **Layering.** Tracing and messaging code stays in `adapter`/`config`. `domain` and `application` import no Spring Kafka, JDBC or OTel framework classes, and ArchUnit enforces this.

## Cross-Story Dependencies

- Story 7.1 builds on the outbox and relay (Epic 1), the categoriser's consume and produce (Epic 3), and both `query-api` projections (Epics 1 and 3).
- The README (Story 7.3, done) already lists traces under known limitations. Story 7.1 adds the observability section and removes that limitation. It must keep the e2e walkthrough test in step with the README.
- The docs (Story 7.2, done) must keep matching the built system: if 7.1 changes the relay or adds an ADR for the span-link outcome, the ADR index and C4 diagrams need updating.

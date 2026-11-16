- source_spec: `_bmad-output/implementation-artifacts/spec-1-1-system-starts-with-one-command.md`
  summary: Nothing automated checks that traces and metrics from each service reach the OTLP backend.
  evidence: Export is switched off in `PlatformIT` and `MockSourcesApplicationTest`; a misspelt property or wrong endpoint leaves CI green. Checked by hand in Story 1.1. Fits the end-to-end trace test of Story 7.1.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-1-system-starts-with-one-command.md`
  summary: Kafka and the schema registry have no volume, so `docker compose down` loses topics, offsets and schemas while PostgreSQL keeps its rows.
  evidence: `compose.yaml` declares only `postgres-data`. Harmless while nothing is stored; Story 1.8 requires a restart on existing volumes, and the registry needs a persistent storage variant.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-2-source-contracts-and-the-card-mock.md`
  summary: The CASH_VOUCHER description types `value` as a JSON number with `multipleOf: 0.01`, which a float-based validator may reject for valid amounts such as `19.99` (medium, unverified).
  evidence: Settle it in Story 2.2 by validating mock responses with values like `0.07` and `19.99` through the Atlassian validator; if they fail, drop `multipleOf` or switch to a pattern-checked decimal string.

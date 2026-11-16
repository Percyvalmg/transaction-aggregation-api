- source_spec: `_bmad-output/implementation-artifacts/spec-1-1-system-starts-with-one-command.md`
  summary: Nothing automated checks that traces and metrics from each service reach the OTLP backend.
  evidence: Export is switched off in `PlatformIT` and `MockSourcesApplicationTest`; a misspelt property or wrong endpoint leaves CI green. Checked by hand in Story 1.1. Fits the end-to-end trace test of Story 7.1.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-1-system-starts-with-one-command.md`
  summary: Kafka and the schema registry have no volume, so `docker compose down` loses topics, offsets and schemas while PostgreSQL keeps its rows.
  evidence: `compose.yaml` declares only `postgres-data`. Harmless while nothing is stored; Story 1.8 requires a restart on existing volumes, and the registry needs a persistent storage variant.

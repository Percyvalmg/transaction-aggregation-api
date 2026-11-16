- source_spec: `_bmad-output/implementation-artifacts/spec-1-1-system-starts-with-one-command.md`
  summary: Nothing automated checks that traces and metrics from each service reach the OTLP backend.
  evidence: Export is switched off in `PlatformIT` and `MockSourcesApplicationTest`; a misspelt property or wrong endpoint leaves CI green. Checked by hand in Story 1.1. Fits the end-to-end trace test of Story 7.1.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-1-system-starts-with-one-command.md`
  summary: Kafka and the schema registry have no volume, so `docker compose down` loses topics, offsets and schemas while PostgreSQL keeps its rows.
  evidence: `compose.yaml` declares only `postgres-data`. Harmless while nothing is stored; Story 1.8 requires a restart on existing volumes, and the registry needs a persistent storage variant.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-2-source-contracts-and-the-card-mock.md`
  summary: The CASH_VOUCHER description types `value` as a JSON number with `multipleOf: 0.01`, which a float-based validator may reject for valid amounts such as `19.99` (medium, unverified).
  evidence: Settle it in Story 2.2 by validating mock responses with values like `0.07` and `19.99` through the Atlassian validator; if they fail, drop `multipleOf` or switch to a pattern-checked decimal string.

- source_spec: `_bmad-output/implementation-artifacts/spec-1-3-source-records-are-stored-once-each-whatever-the-source.md`
  summary: No automated check that the packaged ingestion-service under compose registers the three fixture customers (demo seed found inside the Boot jar).
  evidence: Medium, unverified as a regression risk. MigrationsIT runs from exploded classes and SmokeIT checks only health; the Boot-jar scan was confirmed by a manual compose run on 2026-11-16. An e2e assertion on `ingestion.customer_registry` (or an ingestion e2e in Story 1.4/1.6) would settle it.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-4-card-transactions-are-collected-on-a-schedule.md`
  summary: A card cursor ahead of the source (mock-sources restarted and re-seeded, so fewer records than the stored cursor position) silently skips the next records until the source grows past it (medium, unverified).
  evidence: `CardTransactionSource.fetchPage` returns an empty page when `content.size() <= position` and ignores `totalElements`. The card contract promises append-only arrival order, so only the in-memory mock breaks it on restart. Settle by restarting `mock-sources` under compose after a poll, emitting records, and checking whether they are stored; if not, give the mock persistent or restart-stable records, or detect `totalElements` below the cursor.

- source_spec: `_bmad-output/implementation-artifacts/spec-1-5-every-stored-transaction-is-published-and-nothing-else.md`
  summary: Prove that each service's `main` sets `org.apache.avro.SERIALIZABLE_PACKAGES`; tests start contexts without `main` and inherit the property from surefire/failsafe.
  evidence: Deleting the `setProperty` line in any `main` leaves every test green; a deployed consumer would then fail to instantiate `TransactionIngested`. Close it when the first consumer (Story 1.6 / Epic 3) lands, e.g. an e2e check against the running container.

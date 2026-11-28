package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The service's migrations on an empty database, with and without the {@code demo} profile. Each
 * test starts the service on a database of its own.
 */
class MigrationsIT {

    private static final List<String> TABLES =
            List.of("canonical_transaction", "customer_registry", "flyway_schema_history", "outbox", "source_cursor",
                    "sync_job", "sync_source_status");

    private static ConfigurableApplicationContext start(IngestionDatabase database, String... profiles) {
        return new SpringApplicationBuilder(IngestionServiceApplication.class)
                .web(WebApplicationType.NONE)
                .profiles(profiles)
                .run(IngestionDatabase.arguments(database.properties()));
    }

    @Test
    void withoutTheDemoProfileTheStoreTablesExistAndTheRegistryIsEmpty() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        try (ConfigurableApplicationContext context = start(database)) {
            assertThat(database.asAdmin(
                            "select tablename from pg_tables where schemaname = 'ingestion' order by 1"))
                    .containsExactlyElementsOf(TABLES);
            assertThat(database.asAdmin("select count(*) from pg_tables where tablename in "
                            + "('canonical_transaction', 'customer_registry', 'outbox', 'source_cursor')"
                            + " and schemaname <> 'ingestion'"))
                    .containsExactly("0");
            assertThat(context.getBean(IngestionStore.class).registeredCustomers()).isEmpty();
        }
    }

    @Test
    void keysAndNullabilityAreThoseOfTheStore() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        try (var _ = start(database)) {
            assertThat(database.asAdmin("""
                            select pg_get_constraintdef(c.oid) from pg_constraint c
                              join pg_class t on t.oid = c.conrelid
                              join pg_namespace n on n.oid = t.relnamespace
                             where n.nspname = 'ingestion' and c.contype in ('p', 'u', 'c')
                               and t.relname in ('source_cursor', 'canonical_transaction')
                             order by t.relname, c.contype, c.conname"""))
                    .containsExactly(
                            "CHECK ((amount > (0)::numeric))",
                            "CHECK ((currency ~ '^[A-Z]{3}$'::text))",
                            "CHECK ((direction = ANY (ARRAY['CREDIT'::text, 'DEBIT'::text])))",
                            "CHECK ((masked_card_ref ~ '^\\*{4}[0-9]{4}$'::text))",
                            "CHECK ((mcc ~ '^[0-9]{4}$'::text))",
                            "CHECK ((source = ANY (ARRAY['CARD'::text, 'EFT'::text, 'CASH_VOUCHER'::text, 'POS'::text])))",
                            "PRIMARY KEY (id)",
                            "UNIQUE (source, source_txn_id)",
                            "CHECK (((locked_until IS NULL) = (lease_holder IS NULL)))",
                            "CHECK ((source = ANY (ARRAY['CARD'::text, 'EFT'::text, 'CASH_VOUCHER'::text, 'POS'::text])))",
                            "PRIMARY KEY (source, customer_id)");
            assertThat(database.asAdmin("""
                            select column_name || ':' || is_nullable || ':' || data_type
                              from information_schema.columns
                             where table_schema = 'ingestion' and table_name = 'source_cursor'
                             order by ordinal_position"""))
                    .containsExactly(
                            "source:NO:text",
                            "customer_id:NO:uuid",
                            "cursor:YES:text",
                            "locked_until:YES:timestamp with time zone",
                            "lease_holder:YES:uuid");
            assertThat(database.asAdmin("""
                            select column_name || ':' || is_nullable || ':' || data_type
                                   || coalesce(':' || numeric_precision || ',' || numeric_scale, '')
                              from information_schema.columns
                             where table_schema = 'ingestion' and table_name = 'canonical_transaction'
                               and column_name in ('amount', 'mcc', 'masked_card_ref', 'transacted_at')
                             order by ordinal_position"""))
                    .containsExactly(
                            "amount:NO:numeric:19,4",
                            "transacted_at:NO:timestamp with time zone",
                            "mcc:YES:character",
                            "masked_card_ref:YES:text");
        }
    }

    @Test
    void outboxHoldsTheEventIdentityAndNoPayload() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        try (var _ = start(database)) {
            assertThat(database.asAdmin("""
                            select column_name || ':' || is_nullable || ':' || data_type
                              from information_schema.columns
                             where table_schema = 'ingestion' and table_name = 'outbox'
                             order by ordinal_position"""))
                    .containsExactly(
                            "id:NO:bigint",
                            "event_id:NO:uuid",
                            "transaction_id:NO:uuid",
                            "occurred_at:NO:timestamp with time zone",
                            "traceparent:YES:text",
                            "published_at:YES:timestamp with time zone",
                            "attempts:NO:integer",
                            "failed_at:YES:timestamp with time zone");
            assertThat(database.asAdmin("""
                            select pg_get_constraintdef(c.oid) from pg_constraint c
                              join pg_class t on t.oid = c.conrelid
                              join pg_namespace n on n.oid = t.relnamespace
                             where n.nspname = 'ingestion' and t.relname = 'outbox'
                               and c.contype in ('p', 'u', 'f', 'c')
                             order by c.contype, c.conname"""))
                    .containsExactly(
                            "CHECK ((attempts >= 0))",
                            "CHECK (((failed_at IS NULL) OR (published_at IS NULL)))",
                            "CHECK ((traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$'::text))",
                            "FOREIGN KEY (transaction_id) REFERENCES ingestion.canonical_transaction(id)",
                            "PRIMARY KEY (id)",
                            "UNIQUE (event_id)",
                            "UNIQUE (transaction_id)");
            assertThat(database.asAdmin(
                            "select indexdef from pg_indexes where schemaname = 'ingestion' and indexname = 'outbox_pending_ix'"))
                    .singleElement().asString().endsWith("(id) WHERE ((published_at IS NULL) AND (failed_at IS NULL))");
            assertThat(database.asAdmin(
                            "select indexdef from pg_indexes where schemaname = 'ingestion' and indexname = 'outbox_parked_ix'"))
                    .singleElement().asString().endsWith("(id) WHERE (failed_at IS NOT NULL)");
            assertThat(database.asAdmin("select version from ingestion.flyway_schema_history"
                            + " where version is not null order by installed_rank"))
                    .containsExactly("1", "2", "3", "4", "5", "6");
        }
    }

    @Test
    void transactionsStoredBeforeTheOutboxGetOnePendingRowEach() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        Map<String, Object> beforeOutbox = new HashMap<>(database.properties());
        beforeOutbox.put("spring.flyway.target", "1");
        // No sync table yet: nothing to fail at start-up.
        beforeOutbox.put("txagg.sync.recovery.enabled", false);
        try (var _ = new SpringApplicationBuilder(IngestionServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run(IngestionDatabase.arguments(beforeOutbox))) {
            // A Story 1.4 database: the store without the outbox.
        }
        String id = UUID.randomUUID().toString();
        database.asAdmin("""
                insert into ingestion.canonical_transaction (
                    id, source, source_txn_id, customer_id, amount, currency, direction,
                    transacted_at, description, ingested_at)
                values ('%s', 'CARD', 'C-1', '%s', 12.34, 'ZAR', 'DEBIT',
                    '2026-11-15T22:30:00Z', 'Synthetic purchase', '2026-11-16T10:00:00Z')"""
                .formatted(id, UUID.randomUUID()));

        try (var _ = start(database)) {
            assertThat(database.asAdmin("select transaction_id || ':' || (published_at is null) || ':'"
                            + " || (traceparent is null) || ':' || (occurred_at = '2026-11-16T10:00:00Z')"
                            + " from ingestion.outbox"))
                    .containsExactly(id + ":true:true:true");
        }
    }

    @Test
    void theDemoProfileRegistersExactlyTheFixtureCustomers() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        List<UUID> fixture = fixtureIds();
        assertThat(fixture).hasSize(3);

        try (ConfigurableApplicationContext context = start(database, "demo")) {
            assertThat(context.getBean(IngestionStore.class).registeredCustomers())
                    .containsExactlyInAnyOrderElementsOf(fixture);
        }
        // Started again on the same database, the seed changes nothing.
        try (ConfigurableApplicationContext context = start(database, "demo")) {
            assertThat(context.getBean(IngestionStore.class).registeredCustomers())
                    .containsExactlyInAnyOrderElementsOf(fixture);
        }
        assertThat(database.asAdmin(
                        "select tablename from pg_tables where schemaname = 'ingestion' order by 1"))
                .containsExactlyElementsOf(TABLES);
    }

    @Test
    void aDatabaseSeededUnderDemoStillStartsWithoutTheProfile() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        try (var _ = start(database, "demo")) {
            // Seeds the registry and records the repeatable migration as applied.
        }

        try (ConfigurableApplicationContext context = start(database)) {
            assertThat(context.getBean(IngestionStore.class).registeredCustomers())
                    .containsExactlyInAnyOrderElementsOf(fixtureIds());
        }
    }

    @Test
    void theSyncMigrationCreatesTheTwoSyncTablesAndNoOther() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        Map<String, Object> beforeSync = new HashMap<>(database.properties());
        beforeSync.put("spring.flyway.target", "3");
        beforeSync.put("txagg.sync.recovery.enabled", false);
        try (var _ = new SpringApplicationBuilder(IngestionServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run(IngestionDatabase.arguments(beforeSync))) {
            // A Story 2.5 database: everything before on-demand sync.
        }
        String tables = "select tablename from pg_tables where schemaname = 'ingestion' order by 1";
        List<String> before = database.asAdmin(tables);

        try (var _ = start(database)) {
            List<String> added = new ArrayList<>(database.asAdmin(tables));
            added.removeAll(before);
            assertThat(added).containsExactly("sync_job", "sync_source_status");
            assertThat(database.asAdmin("""
                            select pg_get_constraintdef(c.oid) from pg_constraint c
                              join pg_class t on t.oid = c.conrelid
                              join pg_namespace n on n.oid = t.relnamespace
                             where n.nspname = 'ingestion' and t.relname in ('sync_job', 'sync_source_status')
                               and c.contype in ('p', 'f')
                             order by t.relname, c.contype"""))
                    .containsExactly(
                            "PRIMARY KEY (id)",
                            "FOREIGN KEY (sync_id) REFERENCES ingestion.sync_job(id)",
                            "PRIMARY KEY (sync_id, source)");
        }
    }

    @Test
    void oneSyncInFlightPerCustomerFailsTheSupersededOnesOfAnEarlierDatabaseThenHoldsByIndex() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        Map<String, Object> beforeIndex = new HashMap<>(database.properties());
        beforeIndex.put("spring.flyway.target", "4");
        beforeIndex.put("txagg.sync.recovery.enabled", false);
        try (var _ = new SpringApplicationBuilder(IngestionServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run(IngestionDatabase.arguments(beforeIndex))) {
            // A Story 6.1 database: a customer may have several syncs in flight.
        }
        UUID customer = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        // Two of the customer's syncs in flight, the older with one source done; one of another customer's.
        database.asAdmin("""
                insert into ingestion.sync_job (id, customer_id, status, requested_at) values
                    ('00000000-0000-4000-8000-000000000001', '%1$s', 'IN_PROGRESS', '2026-11-20T10:00:00Z'),
                    ('00000000-0000-4000-8000-000000000002', '%1$s', 'IN_PROGRESS', '2026-11-20T10:00:05Z'),
                    ('00000000-0000-4000-8000-000000000003', '%2$s', 'IN_PROGRESS', '2026-11-20T10:00:00Z');
                insert into ingestion.sync_source_status (sync_id, source, status, last_outbox_id) values
                    ('00000000-0000-4000-8000-000000000001', 'CARD', 'DONE', 4),
                    ('00000000-0000-4000-8000-000000000001', 'EFT', 'IN_PROGRESS', 0),
                    ('00000000-0000-4000-8000-000000000002', 'CARD', 'IN_PROGRESS', 0),
                    ('00000000-0000-4000-8000-000000000003', 'CARD', 'IN_PROGRESS', 0)"""
                .formatted(customer, other));
        Map<String, Object> noRecovery = new HashMap<>(database.properties());
        noRecovery.put("txagg.sync.recovery.enabled", false);

        try (var _ = new SpringApplicationBuilder(IngestionServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run(IngestionDatabase.arguments(noRecovery))) {
            assertThat(database.asAdmin("select right(id::text, 1) || ':' || status || ':' || (completed_at is not null)"
                            + " from ingestion.sync_job order by id"))
                    .containsExactly("1:FAILED:true", "2:IN_PROGRESS:false", "3:IN_PROGRESS:false");
            assertThat(database.asAdmin("select right(sync_id::text, 1) || ':' || source || ':' || status || ':'"
                            + " || coalesce(failure_reason, '-') from ingestion.sync_source_status order by 1"))
                    .containsExactly("1:CARD:DONE:-", "1:EFT:FAILED:-", "2:CARD:IN_PROGRESS:-", "3:CARD:IN_PROGRESS:-");
            assertThat(database.asAdmin("select indexdef from pg_indexes where schemaname = 'ingestion'"
                            + " and indexname = 'sync_job_one_in_flight_ux'"))
                    .singleElement().asString()
                    .startsWith("CREATE UNIQUE INDEX")
                    .endsWith("(customer_id) WHERE (status = 'IN_PROGRESS'::text)");
        }
    }

    private static List<UUID> fixtureIds() throws IOException {
        try (InputStream in = MigrationsIT.class.getClassLoader().getResourceAsStream("fixtures/demo-customers.json")) {
            List<UUID> ids = new ArrayList<>();
            for (JsonNode customer : JsonMapper.shared().readTree(in).path("customers")) {
                ids.add(UUID.fromString(customer.path("customerId").asString()));
            }
            return ids;
        }
    }
}
